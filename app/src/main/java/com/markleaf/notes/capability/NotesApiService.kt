/*
 * Copyright (C) 2026 The ArkUI Project; SPDX-License-Identifier: Apache-2.0
 *
 * Read/write notes capability for ArkAssistant, exposed over a Messenger
 * interface protected by the signature permission APP_CAPABILITY. The service
 * runs in Markleaf's main process and reuses the app's Room database through
 * suspend DAO queries on a dedicated handler thread. Locked (passcode-gated)
 * notes, trashed notes and deleted data are never returned; deletion is not
 * exposed at all.
 */
package com.markleaf.notes.capability

import android.app.Service
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Binder
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Message
import android.os.Messenger
import android.os.Parcel
import android.os.Process
import android.util.Log
import androidx.room.withTransaction
import com.markleaf.notes.core.text.NoteTitleSource
import com.markleaf.notes.core.text.TitleExtractor
import com.markleaf.notes.data.local.AppDatabase
import com.markleaf.notes.data.local.entity.NoteEntity
import com.markleaf.notes.meeting.ArkAiGate
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

class NotesApiService : Service() {
    private lateinit var thread: HandlerThread
    private lateinit var messenger: Messenger
    private val database by lazy { AppDatabase.getInstance(this) }
    private val dao get() = database.noteDao()

    /**
     * Checks the calling UID on every binder transaction: only ArkAssistant's
     * UID, signed with the same (platform) certificate as Markleaf, is accepted.
     */
    private val guardedBinder = object : Binder() {
        override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
            val uid = Binder.getCallingUid()
            if (!trustedCaller(uid)) {
                Log.w(TAG, "rejected capability transaction from uid $uid")
                return false
            }
            return messenger.binder.transact(code, data, reply, flags)
        }
    }

    override fun onCreate() {
        super.onCreate()
        thread = HandlerThread("markleaf-notes-api").apply { start() }
        messenger = Messenger(Handler(thread.looper) { message ->
            runCatching { handle(message) }.onFailure { Log.w(TAG, "capability request failed", it) }
            true
        })
    }

    override fun onBind(intent: Intent?): IBinder = guardedBinder

    override fun onDestroy() {
        thread.quitSafely()
        super.onDestroy()
    }

    private fun trustedCaller(uid: Int): Boolean {
        if (uid == Process.myUid() || uid <= 0) return false
        val pm = packageManager
        val assistantUid = runCatching { pm.getPackageUid(NotesApiProtocol.CALLER_PACKAGE, 0) }.getOrNull() ?: return false
        if (uid != assistantUid) return false
        return pm.checkSignatures(uid, Process.myUid()) == PackageManager.SIGNATURE_MATCH
    }

    private fun handle(message: Message) {
        val replyTo = message.replyTo ?: return
        val data = message.data ?: return
        val id = data.getString(NotesApiProtocol.KEY_ID) ?: return
        try {
            if (message.what != NotesApiProtocol.MSG_CALL) throw ApiError("Unsupported request")
            if (data.getString(NotesApiProtocol.KEY_CAPABILITY) != NotesApiProtocol.CAPABILITY_NOTES) {
                throw ApiError("Unknown capability")
            }
            val argsText = data.getString(NotesApiProtocol.KEY_ARGS) ?: "{}"
            if (argsText.length > NotesApiProtocol.MAX_ARGS_CHARS) throw ApiError("Arguments are too large")
            if (!ArkAiGate.isEnabled(this)) throw ApiError("ArkAI is turned off")
            val args = runCatching { JSONObject(argsText) }.getOrElse { throw ApiError("Invalid arguments") }
            val method = data.getString(NotesApiProtocol.KEY_METHOD) ?: throw ApiError("Missing method")
            val result = when (method) {
                "notes_search" -> notesSearch(args)
                "notes_recent" -> notesRecent(args)
                "notes_read" -> notesRead(args)
                "notes_create" -> notesCreate(args)
                "notes_append" -> notesAppend(args)
                "notes_rename" -> notesRename(args)
                else -> throw ApiError("Unknown method")
            }
            if (result.length > NotesApiProtocol.MAX_RESULT_CHARS) throw ApiError("Result is too large")
            reply(replyTo, id, NotesApiProtocol.MSG_RESULT) { putString(NotesApiProtocol.KEY_RESULT, result) }
        } catch (error: ApiError) {
            sendError(replyTo, id, error.message ?: "Request failed")
        } catch (error: NoSuchElementException) {
            sendError(replyTo, id, error.message ?: "Note not found")
        } catch (error: Throwable) {
            Log.w(TAG, "notes api error: ${error.message?.take(120)}")
            sendError(replyTo, id, "Notes request failed")
        }
    }

    private fun sendError(replyTo: Messenger, id: String, message: String) {
        reply(replyTo, id, NotesApiProtocol.MSG_ERROR) {
            putString(NotesApiProtocol.KEY_ERROR, message)
            putBoolean("retryable", false)
        }
    }

    private fun reply(replyTo: Messenger, id: String, what: Int, fill: Bundle.() -> Unit) {
        val data = Bundle().apply {
            putString(NotesApiProtocol.KEY_ID, id)
            fill()
        }
        runCatching {
            replyTo.send(Message.obtain(null, what).apply { this.data = data })
        }
    }

    // ---- methods -------------------------------------------------------------------------

    private fun notesSearch(args: JSONObject): String = runBlocking {
        val query = singleLine(args.optString("query", ""), 200)
        val tag = singleLine(args.optString("tag", ""), 60)
            .let { com.markleaf.notes.util.TagParser.normalizeTagName(it) }
        val limit = args.optInt("limit", DEFAULT_LIST_LIMIT).coerceIn(1, MAX_LIST_LIMIT)
        val includeArchived = args.optBoolean("include_archived", false)
        if (query.isEmpty() && tag.isEmpty()) throw ApiError("Give query or tag")
        val notes = when {
            tag.isNotEmpty() -> dao.visibleNotesByTag(tag, limit)
            includeArchived -> dao.searchVisibleNotesIncludingArchived(likePattern(query), limit)
            else -> dao.searchVisibleNotes(likePattern(query), limit)
        }
        summaryJson(notes)
    }

    private fun notesRecent(args: JSONObject): String = runBlocking {
        val limit = args.optInt("limit", DEFAULT_LIST_LIMIT).coerceIn(1, MAX_LIST_LIMIT)
        summaryJson(dao.recentVisibleNotes(limit))
    }

    private fun notesRead(args: JSONObject): String = runBlocking {
        val id = singleLine(args.optString("id", ""), 80)
        if (id.isEmpty()) throw ApiError("Missing note id")
        val maxChars = args.optInt("max_chars", DEFAULT_READ_CHARS).coerceIn(200, MAX_READ_CHARS)
        val note = dao.getVisibleNoteById(id) ?: throw ApiError("Note not found")
        val body = note.contentMarkdown
        var length = minOf(body.length, maxChars)
        fun build(n: Int): String = JSONObject()
            .put("id", note.id)
            .put("title", note.title)
            .put("content", body.take(n))
            .put("total_chars", body.length)
            .put("truncated", n < body.length)
            .put("updated_at", note.updatedAt)
            .put("archived", note.archived)
            .toString()
        var text = build(length)
        while (text.length > NotesApiProtocol.MAX_RESULT_CHARS && length > 0) {
            length = (length * 3) / 4
            text = build(length)
        }
        text
    }

    private fun notesCreate(args: JSONObject): String = runBlocking {
        val content = args.optString("content", "").trim()
        if (content.isEmpty()) throw ApiError("Content is empty")
        if (content.length > MAX_WRITE_CHARS) throw ApiError("Content is too long")
        val requestedTitle = singleLine(args.optString("title", ""), 200)
        val title = requestedTitle.ifEmpty {
            TitleExtractor.extractTitle(content, NoteTitleSource.FIRST_HEADING).ifBlank { "Untitled" }.take(200)
        }
        val excerpt = TitleExtractor.generateExcerpt(content, NoteTitleSource.FIRST_HEADING)
        val now = System.currentTimeMillis()
        val note = NoteEntity(
            id = UUID.randomUUID().toString(),
            title = title,
            contentMarkdown = content,
            excerpt = excerpt,
            createdAt = now,
            updatedAt = now,
        )
        dao.insertNote(note)
        JSONObject().put("id", note.id).put("title", note.title).put("updated_at", note.updatedAt).toString()
    }

    private fun notesAppend(args: JSONObject): String = runBlocking {
        val id = singleLine(args.optString("id", ""), 80)
        if (id.isEmpty()) throw ApiError("Missing note id")
        val text = args.optString("text", "").trim()
        if (text.isEmpty()) throw ApiError("Text is empty")
        if (text.length > MAX_APPEND_CHARS) throw ApiError("Text is too long")
        database.withTransaction {
            val note = dao.getVisibleNoteById(id) ?: throw ApiError("Note not found")
            val merged = if (note.contentMarkdown.isBlank()) text else note.contentMarkdown.trimEnd() + "\n\n" + text
            val updated = note.copy(
                contentMarkdown = merged,
                excerpt = TitleExtractor.generateExcerpt(merged, NoteTitleSource.FIRST_HEADING),
                updatedAt = System.currentTimeMillis(),
            )
            dao.updateNote(updated)
            JSONObject().put("id", updated.id).put("title", updated.title)
                .put("updated_at", updated.updatedAt).put("appended_chars", text.length).toString()
        }
    }

    private fun notesRename(args: JSONObject): String = runBlocking {
        val id = singleLine(args.optString("id", ""), 80)
        if (id.isEmpty()) throw ApiError("Missing note id")
        val title = singleLine(args.optString("title", ""), 200)
        if (title.isEmpty()) throw ApiError("Title is empty")
        database.withTransaction {
            val note = dao.getVisibleNoteById(id) ?: throw ApiError("Note not found")
            val updated = note.copy(title = title, updatedAt = System.currentTimeMillis())
            dao.updateNote(updated)
            JSONObject().put("id", updated.id).put("title", updated.title)
                .put("updated_at", updated.updatedAt).toString()
        }
    }

    // ---- helpers -------------------------------------------------------------------------

    private fun summaryJson(notes: List<NoteEntity>): String {
        val list = JSONArray()
        notes.forEach { note ->
            list.put(JSONObject()
                .put("id", note.id)
                .put("title", note.title.take(200))
                .put("excerpt", note.excerpt.take(120))
                .put("updated_at", note.updatedAt)
                .put("pinned", note.pinned)
                .put("archived", note.archived))
        }
        return JSONObject().put("notes", list).put("count", list.length()).toString()
    }

    private fun likePattern(raw: String): String =
        raw.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_")

    private fun singleLine(raw: String, max: Int): String =
        raw.replace(Regex("[\\r\\n\\t\\u0000-\\u001f]+"), " ").replace(Regex("\\s{2,}"), " ").trim().take(max)


    private class ApiError(message: String) : Exception(message)

    companion object {
        private const val TAG = "MarkleafNotesApi"
        private const val DEFAULT_LIST_LIMIT = 8
        private const val MAX_LIST_LIMIT = 20
        private const val DEFAULT_READ_CHARS = 4000
        private const val MAX_READ_CHARS = 8000
        private const val MAX_WRITE_CHARS = 8000
        private const val MAX_APPEND_CHARS = 4000
    }
}
