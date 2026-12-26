/*
 * Modified by the ArkUI Project on 2026-12-25 (Apache-2.0, see NOTICE):
 * on-device meeting transcription state, sidecar JSON and Markdown formatting.
 */
package com.markleaf.notes.meeting

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** A speaker as recorded for one session, including the voice embedding used to remember a name. */
data class MeetingSpeakerInfo(
    val key: String,
    val name: String,
    val gender: String = "unknown",
    val embedding: FloatArray = FloatArray(0)
)

/** One VAD-delimited utterance (or diarized turn) with its speaker label. */
data class MeetingSegment(
    val startMs: Long,
    val endMs: Long,
    val speakerKey: String,
    val speaker: String,
    val text: String,
    /** True when [text] was rewritten by LLM correction; [originalText] keeps the STT output. */
    val corrected: Boolean = false,
    val originalText: String? = null
)

/** The sidecar stored at `filesDir/meetings/<sessionId>/transcript.json`. */
data class MeetingSession(
    val sessionId: String,
    val noteId: String? = null,
    val state: String = MeetingStore.STATE_RECORDING,
    val startedAt: Long = 0L,
    val updatedAt: Long = 0L,
    val durationMs: Long = 0L,
    val segments: List<MeetingSegment> = emptyList(),
    val speakers: List<MeetingSpeakerInfo> = emptyList(),
    val markdown: String = "",
    val partial: String = "",
    val error: String? = null,
    val imported: Boolean = false
)

object MeetingStore {
    const val DIR = "meetings"
    const val TRANSCRIPT_FILE = "transcript.json"
    const val AUDIO_FILE = "audio.wav"
    const val PROFILES_FILE = "speaker_profiles.json"

    const val STATE_RECORDING = "recording"
    const val STATE_PROOFREADING = "proofreading"
    const val STATE_DONE = "done"
    const val STATE_ERROR = "error"

    /** All speech is labelled as one narrator; speaker diarisation is not used. */
    const val SPEAKER_KEY = "host"
    const val SPEAKER_LABEL = "讲述人"

    const val ACTION_START = "com.markleaf.notes.meeting.action.START"
    const val ACTION_STOP = "com.markleaf.notes.meeting.action.STOP"
    const val ACTION_UPDATE = "com.markleaf.notes.meeting.action.UPDATE"
    const val ACTION_DONE = "com.markleaf.notes.meeting.action.DONE"
    const val ACTION_ERROR = "com.markleaf.notes.meeting.action.ERROR"
    const val EXTRA_SESSION_ID = "sessionId"
    const val EXTRA_NOTE_ID = "noteId"
    const val EXTRA_ERROR = "error"

    fun root(context: Context): File = File(context.filesDir, DIR)

    fun sessionDir(context: Context, sessionId: String): File = File(root(context), sessionId)

    fun audioFile(context: Context, sessionId: String): File =
        File(sessionDir(context, sessionId), AUDIO_FILE)

    fun transcriptFile(context: Context, sessionId: String): File =
        File(sessionDir(context, sessionId), TRANSCRIPT_FILE)

    fun profilesFile(context: Context): File = File(root(context), PROFILES_FILE)

    /** Writes atomically (tmp + rename) so the UI process never reads a half-written file. */
    fun writeSession(context: Context, session: MeetingSession) {
        val dir = sessionDir(context, session.sessionId).apply { mkdirs() }
        val target = File(dir, TRANSCRIPT_FILE)
        val tmp = File(dir, "$TRANSCRIPT_FILE.tmp")
        tmp.writeText(toJson(session), Charsets.UTF_8)
        if (!tmp.renameTo(target)) {
            target.delete()
            tmp.renameTo(target)
        }
    }

    fun readSession(context: Context, sessionId: String): MeetingSession? =
        runCatching {
            val f = transcriptFile(context, sessionId)
            if (!f.isFile) null else parse(f.readText(Charsets.UTF_8))
        }.getOrNull()

    fun listSessions(context: Context): List<MeetingSession> {
        val dirs = root(context).listFiles() ?: return emptyList()
        return dirs.filter { it.isDirectory }
            .mapNotNull { d ->
                val f = File(d, TRANSCRIPT_FILE)
                if (!f.isFile) null else runCatching { parse(f.readText(Charsets.UTF_8)) }.getOrNull()
            }
            .sortedByDescending { it.updatedAt }
    }

    /** Latest still-recording session for the note (used to restore the panel after leaving the editor). */
    fun activeSessionForNote(context: Context, noteId: String?): MeetingSession? =
        listSessions(context)
            .filter { it.state == STATE_RECORDING && it.noteId == noteId }
            .maxByOrNull { it.updatedAt }

    /** An un-imported completed session for this note, if the editor was gone when it finished. */
    fun pendingDoneSessionForNote(context: Context, noteId: String?): MeetingSession? =
        listSessions(context)
            .filter { it.state == STATE_DONE && !it.imported && it.markdown.isNotBlank() && it.noteId == noteId }
            .maxByOrNull { it.updatedAt }

    /** True once a finished transcript exists for [noteId]; shows the ArkAI summary button. */
    fun hasCompletedTranscript(context: Context, noteId: String?): Boolean {
        if (noteId == null) return false
        return listSessions(context).any {
            it.noteId == noteId && it.state == STATE_DONE && it.markdown.isNotBlank()
        }
    }

    fun markImported(context: Context, sessionId: String) {
        val session = readSession(context, sessionId) ?: return
        if (!session.imported) writeSession(context, session.copy(imported = true))
    }

    fun toJson(session: MeetingSession): String {
        val root = JSONObject()
        root.put("sessionId", session.sessionId)
        root.put("noteId", session.noteId ?: JSONObject.NULL)
        root.put("state", session.state)
        root.put("startedAt", session.startedAt)
        root.put("updatedAt", session.updatedAt)
        root.put("durationMs", session.durationMs)
        root.put("markdown", session.markdown)
        root.put("partial", session.partial)
        root.put("error", session.error ?: JSONObject.NULL)
        root.put("imported", session.imported)

        val segs = JSONArray()
        session.segments.forEach { s ->
            segs.put(
                JSONObject()
                    .put("startMs", s.startMs)
                    .put("endMs", s.endMs)
                    .put("speakerKey", s.speakerKey)
                    .put("speaker", s.speaker)
                    .put("text", s.text)
                    .put("corrected", s.corrected)
                    .put("originalText", s.originalText ?: JSONObject.NULL)
            )
        }
        root.put("segments", segs)

        val speakers = JSONArray()
        session.speakers.forEach { sp ->
            val emb = JSONArray()
            sp.embedding.forEach { emb.put(it.toDouble()) }
            speakers.put(
                JSONObject()
                    .put("key", sp.key)
                    .put("name", sp.name)
                    .put("gender", sp.gender)
                    .put("embedding", emb)
            )
        }
        root.put("speakers", speakers)
        return root.toString()
    }

    fun parse(text: String): MeetingSession {
        val root = JSONObject(text)
        val segments = ArrayList<MeetingSegment>()
        root.optJSONArray("segments")?.let { arr ->
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                segments.add(
                    MeetingSegment(
                        startMs = o.optLong("startMs"),
                        endMs = o.optLong("endMs"),
                        speakerKey = o.optString("speakerKey"),
                        speaker = o.optString("speaker"),
                        text = o.optString("text"),
                        corrected = o.optBoolean("corrected", false),
                        originalText = if (o.isNull("originalText")) null
                        else o.optString("originalText", "").ifEmpty { null }
                    )
                )
            }
        }
        val speakers = ArrayList<MeetingSpeakerInfo>()
        root.optJSONArray("speakers")?.let { arr ->
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                speakers.add(
                    MeetingSpeakerInfo(
                        key = o.optString("key"),
                        name = o.optString("name"),
                        gender = o.optString("gender", "unknown"),
                        embedding = floatArrayOf(o.optJSONArray("embedding"))
                    )
                )
            }
        }
        val noteId = if (root.isNull("noteId")) null else root.optString("noteId", "").ifBlank { null }
        return MeetingSession(
            sessionId = root.optString("sessionId"),
            noteId = noteId,
            state = root.optString("state", STATE_RECORDING),
            startedAt = root.optLong("startedAt"),
            updatedAt = root.optLong("updatedAt"),
            durationMs = root.optLong("durationMs"),
            segments = segments,
            speakers = speakers,
            markdown = root.optString("markdown", ""),
            partial = root.optString("partial", ""),
            error = if (root.isNull("error")) null else root.optString("error", "").ifBlank { null },
            imported = root.optBoolean("imported", false)
        )
    }

    /**
     * The Markdown the note receives: one `讲述人：内容` paragraph per segment.
     * After the final LLM pass segments are already merged into coherent paragraphs.
     */
    fun markdownFrom(segments: List<MeetingSegment>): String {
        if (segments.isEmpty()) return ""
        val out = StringBuilder()
        for (seg in segments) {
            val t = seg.text.trim()
            if (t.isEmpty()) continue
            if (out.isNotEmpty()) out.append("\n\n")
            out.append(SPEAKER_LABEL).append("：").append(t)
        }
        return out.toString()
    }

    fun formatElapsed(ms: Long): String {
        val totalSeconds = (ms.coerceAtLeast(0L)) / 1000
        val h = totalSeconds / 3600
        val m = (totalSeconds % 3600) / 60
        val s = totalSeconds % 60
        return if (h > 0) String.format("%d:%02d:%02d", h, m, s) else String.format("%02d:%02d", m, s)
    }

    private fun floatArrayOf(arr: JSONArray?): FloatArray {
        if (arr == null) return FloatArray(0)
        val out = FloatArray(arr.length())
        for (i in 0 until arr.length()) out[i] = arr.optDouble(i).toFloat()
        return out
    }
}
