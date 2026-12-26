/*
 * Modified by the ArkUI Project on 2026-12-25 (Apache-2.0, see NOTICE):
 * UI-process controller that watches the `:meeting` service broadcasts, imports the final
 * Markdown into the open note and supports speaker renaming with voiceprint memory.
 */
package com.markleaf.notes.meeting

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class MeetingPhase { IDLE, RECORDING, DONE, ERROR }

data class MeetingUiState(
    val phase: MeetingPhase = MeetingPhase.IDLE,
    val sessionId: String? = null,
    val noteId: String? = null,
    val startedAt: Long = 0L,
    val durationMs: Long = 0L,
    val segments: List<MeetingSegment> = emptyList(),
    val speakers: List<String> = emptyList(),
    val markdown: String = "",
    val partial: String = "",
    val proofreading: Boolean = false,
    val error: String? = null,
    val imported: Boolean = false
)

class MeetingController(
    private val context: Context,
    private val scope: CoroutineScope
) {
    var state by mutableStateOf(MeetingUiState())
        private set

    /** Called on the main thread when a finished transcript should be appended to the note. */
    var onImport: ((String) -> Unit)? = null

    /** Called on the main thread when a speaker was renamed so the note text can follow. */
    var onRenameInNote: ((String, String) -> Unit)? = null

    private var registered = false
    private val importedSessions = mutableSetOf<String>()

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            if (intent == null) return
            val sid = intent.getStringExtra(MeetingStore.EXTRA_SESSION_ID) ?: return
            when (intent.action) {
                MeetingStore.ACTION_UPDATE -> scope.launch {
                    val s = withContext(Dispatchers.IO) { MeetingStore.readSession(context, sid) }
                    if (s != null) applySession(s, allowImport = false)
                }
                MeetingStore.ACTION_DONE -> scope.launch {
                    val s = withContext(Dispatchers.IO) { MeetingStore.readSession(context, sid) }
                    if (s != null) applySession(s, allowImport = true)
                }
                MeetingStore.ACTION_ERROR -> scope.launch {
                    val msg = intent.getStringExtra(MeetingStore.EXTRA_ERROR) ?: "录音转写失败"
                    val s = withContext(Dispatchers.IO) { MeetingStore.readSession(context, sid) }
                    val current = state
                    if (current.sessionId == null || current.sessionId == sid) {
                        if (s != null) {
                            state = s.toUi(MeetingPhase.ERROR, error = msg, imported = current.imported || s.imported)
                        } else {
                            state = MeetingUiState(
                                phase = MeetingPhase.ERROR,
                                sessionId = sid,
                                noteId = intent.getStringExtra(MeetingStore.EXTRA_NOTE_ID),
                                error = msg
                            )
                        }
                    }
                }
            }
        }
    }

    fun register() {
        if (registered) return
        val filter = IntentFilter().apply {
            addAction(MeetingStore.ACTION_UPDATE)
            addAction(MeetingStore.ACTION_DONE)
            addAction(MeetingStore.ACTION_ERROR)
        }
        ContextCompat.registerReceiver(
            context, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED
        )
        registered = true
    }

    fun unregister() {
        if (!registered) return
        runCatching { context.unregisterReceiver(receiver) }
        registered = false
    }

    /** Restores the panel after leaving and re-entering the editor, or imports a missed result. */
    fun refreshForNote(noteId: String?) {
        if (state.phase != MeetingPhase.IDLE) return
        scope.launch {
            val pair = withContext(Dispatchers.IO) {
                val list = MeetingStore.listSessions(context)
                val now = System.currentTimeMillis()
                val active = list
                    .filter {
                        (it.state == MeetingStore.STATE_RECORDING ||
                            it.state == MeetingStore.STATE_PROOFREADING) &&
                            it.noteId == noteId &&
                            now - it.updatedAt < 30_000L
                    }
                    .maxByOrNull { it.updatedAt }
                val done = list
                    .filter {
                        it.state == MeetingStore.STATE_DONE && !it.imported &&
                            it.markdown.isNotBlank() && it.noteId == noteId
                    }
                    .maxByOrNull { it.updatedAt }
                active to done
            }
            if (state.phase != MeetingPhase.IDLE) return@launch
            val active = pair.first
            val done = pair.second
            if (active != null) {
                applySession(active, allowImport = false)
            } else if (done != null) {
                applySession(done, allowImport = true)
            }
        }
    }

    fun start(noteId: String?) {
        try {
            // Microphone only: the meeting service streams AudioRecord straight into STT.
            val sid = MeetingCaptureService.start(context, noteId)
            state = MeetingUiState(
                phase = MeetingPhase.RECORDING,
                sessionId = sid,
                noteId = noteId,
                startedAt = System.currentTimeMillis()
            )
        } catch (t: Throwable) {
            state = MeetingUiState(
                phase = MeetingPhase.ERROR,
                noteId = noteId,
                error = "无法启动会议录音：${t.message ?: t.javaClass.simpleName}"
            )
        }
    }

    fun stop() {
        MeetingCaptureService.stop(context)
    }

    fun dismiss() {
        if (state.phase == MeetingPhase.RECORDING) {
            MeetingCaptureService.stop(context)
        }
        state = MeetingUiState()
    }

    /** UI watchdog: the service stopped writing heartbeats, so leave the recording state. */
    fun markStale(message: String) {
        if (state.phase != MeetingPhase.RECORDING) return
        state = state.copy(
            phase = MeetingPhase.ERROR,
            partial = "",
            proofreading = false,
            error = message
        )
    }

    fun renameSpeaker(oldName: String, newName: String, rememberVoice: Boolean) {
        val clean = newName.trim()
        if (clean.isEmpty() || clean == oldName) return
        val sid = state.sessionId ?: return
        state = state.copy(
            speakers = state.speakers.map { if (it == oldName) clean else it }.distinct(),
            segments = state.segments.map { if (it.speaker == oldName) it.copy(speaker = clean) else it }
        )
        onRenameInNote?.invoke(oldName, clean)
        scope.launch {
            withContext(Dispatchers.IO) {
                val session = MeetingStore.readSession(context, sid) ?: return@withContext
                val info = session.speakers.firstOrNull { it.name == oldName }
                val updated = session.copy(
                    segments = session.segments.map {
                        if (it.speaker == oldName) it.copy(speaker = clean) else it
                    },
                    speakers = session.speakers.map {
                        if (it.name == oldName) it.copy(name = clean) else it
                    }
                )
                val md = MeetingStore.markdownFrom(updated.segments)
                val wasImported = session.imported || importedSessions.contains(sid)
                MeetingStore.writeSession(
                    context,
                    updated.copy(markdown = md, imported = wasImported)
                )
                if (rememberVoice && info != null && info.embedding.isNotEmpty()) {
                    SpeakerProfileStore.remember(
                        context, clean, info.embedding, VoiceGender.fromKey(info.gender)
                    )
                }
                withContext(Dispatchers.Main) {
                    state = state.copy(markdown = md)
                }
            }
        }
    }

    private fun applySession(session: MeetingSession, allowImport: Boolean) {
        val current = state
        // Ignore broadcasts from an older session once a newer one is on screen.
        if (current.sessionId != null && current.sessionId != session.sessionId &&
            current.phase != MeetingPhase.IDLE
        ) {
            return
        }
        val phase = when (session.state) {
            MeetingStore.STATE_DONE -> MeetingPhase.DONE
            MeetingStore.STATE_ERROR -> MeetingPhase.ERROR
            else -> MeetingPhase.RECORDING
        }
        val wasImported = importedSessions.contains(session.sessionId) || session.imported
        state = session.toUi(phase, imported = wasImported)
        if (phase == MeetingPhase.DONE && allowImport && !wasImported && session.markdown.isNotBlank()) {
            importedSessions.add(session.sessionId)
            state = state.copy(imported = true)
            onImport?.invoke(session.markdown)
            scope.launch {
                withContext(Dispatchers.IO) { MeetingStore.markImported(context, session.sessionId) }
            }
        }
    }

    private fun MeetingSession.toUi(
        phase: MeetingPhase,
        error: String? = this.error,
        imported: Boolean = this.imported
    ): MeetingUiState = MeetingUiState(
        phase = phase,
        sessionId = sessionId,
        noteId = noteId,
        startedAt = startedAt,
        durationMs = durationMs,
        segments = segments,
        // All speech is labelled 讲述人 now; hide the legacy speaker chips and rename entry.
        speakers = emptyList(),
        markdown = markdown,
        partial = partial,
        proofreading = phase == MeetingPhase.RECORDING && state == MeetingStore.STATE_PROOFREADING,
        error = error,
        imported = imported
    )
}

@Composable
fun rememberMeetingController(noteId: String?, enabled: Boolean = true): MeetingController {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    val controller = remember(noteId) { MeetingController(context, scope) }
    DisposableEffect(controller) {
        controller.register()
        onDispose { controller.unregister() }
    }
    // With ArkAI off there is no speech feature at all: do not restore a panel or
    // import a transcript that was still pending from an earlier recording.
    LaunchedEffect(controller, noteId, enabled) {
        if (enabled) controller.refreshForNote(noteId)
    }
    // UI watchdog: the :meeting process can be killed (native crash) without any broadcast.
    // While recording, the service refreshes updatedAt every ~2 s; if it goes silent the
    // panel leaves the recording state instead of freezing at "实时转写中".
    LaunchedEffect(controller.state.phase, controller.state.sessionId) {
        val sid = controller.state.sessionId
        if (controller.state.phase != MeetingPhase.RECORDING || sid == null) return@LaunchedEffect
        while (true) {
            kotlinx.coroutines.delay(3_000)
            val cur = controller.state
            if (cur.phase != MeetingPhase.RECORDING || cur.sessionId != sid) break
            val session = withContext(Dispatchers.IO) { MeetingStore.readSession(context, sid) }
            val now = System.currentTimeMillis()
            when {
                session == null -> {
                    controller.markStale("录音服务无响应，已停止")
                    break
                }
                session.state == MeetingStore.STATE_RECORDING ||
                    session.state == MeetingStore.STATE_PROOFREADING -> {
                    if (now - session.updatedAt > STALE_SESSION_MS) {
                        controller.markStale("录音服务无响应，已停止")
                        break
                    }
                }
            }
        }
    }
    return controller
}

private const val STALE_SESSION_MS = 15_000L
