/*
 * Modified by the ArkUI Project on 2026-12-25 (Apache-2.0, see NOTICE):
 * foreground service in its own `:meeting` process: records 16 kHz PCM to WAV and
 * streams it straight into the heavy on-device STT (live partial text plus a final
 * speaker-labelled segment as soon as each utterance ends).
 */
package com.markleaf.notes.meeting

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.IBinder
import android.os.PowerManager
import android.os.Process
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.markleaf.notes.MainActivity
import java.io.Closeable
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID
import kotlin.concurrent.thread

class MeetingCaptureService : Service() {

    private val audioLock = Object()
    private val queue = ArrayDeque<FloatArray>()
    private var queuedSamples = 0L
    private var recordingFinished = false

    @Volatile
    private var stopRequested = false

    @Volatile
    private var active = false

    @Volatile
    private var recordingError: String? = null

    // Watchdog: the worker bumps this every loop; a separate thread logs stack traces and
    // aborts + restarts the session if ONNX/JNI ever blocks the worker for too long.
    @Volatile
    private var lastHeartbeatMs = 0L

    @Volatile
    private var watchdogTripped = false

    private var sessionId: String = ""
    private var noteId: String? = null
    private var startedAt: Long = 0L
    private var currentWakeLock: PowerManager.WakeLock? = null
    private var worker: Thread? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            MeetingStore.ACTION_START -> {
                if (!active) {
                    if (!ArkAiGate.isEnabled(this)) {
                        // ArkAI switched off: no on-device STT may start, whatever launched us.
                        val deniedSid = intent.getStringExtra(MeetingStore.EXTRA_SESSION_ID)
                            ?: UUID.randomUUID().toString()
                        broadcastError(
                            deniedSid,
                            intent.getStringExtra(MeetingStore.EXTRA_NOTE_ID),
                            "ArkAI 已关闭，语音转写不可用"
                        )
                        stopSelf()
                        return START_NOT_STICKY
                    }
                    active = true
                    stopRequested = false
                    recordingFinished = false
                    synchronized(audioLock) {
                        queue.clear()
                        queuedSamples = 0L
                    }
                    sessionId = intent.getStringExtra(MeetingStore.EXTRA_SESSION_ID)
                        ?: UUID.randomUUID().toString()
                    noteId = intent.getStringExtra(MeetingStore.EXTRA_NOTE_ID)
                    startedAt = System.currentTimeMillis()
                    recordingError = null
                    if (!startForegroundCompat()) {
                        active = false
                        stopSelf()
                        return START_NOT_STICKY
                    }
                    worker = thread(name = "meeting-worker") { runSession() }
                }
            }
            MeetingStore.ACTION_STOP -> {
                stopRequested = true
                synchronized(audioLock) { audioLock.notifyAll() }
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        stopRequested = true
        synchronized(audioLock) {
            recordingFinished = true
            audioLock.notifyAll()
        }
        runCatching {
            if (currentWakeLock?.isHeld == true) currentWakeLock?.release()
        }
        super.onDestroy()
    }

    private fun startForegroundCompat(): Boolean {
        return try {
            val nm = getSystemService(NotificationManager::class.java)
            val channel = NotificationChannel(
                CHANNEL_ID,
                "会议录音",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "会议录音与本地转写进度"
                setShowBadge(false)
            }
            nm.createNotificationChannel(channel)

            val openIntent = Intent(this, MainActivity::class.java)
            val openPending = PendingIntent.getActivity(
                this, 0, openIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val stopPending = PendingIntent.getService(
                this, 1,
                Intent(this, MeetingCaptureService::class.java)
                    .setAction(MeetingStore.ACTION_STOP)
                    .setPackage(packageName),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val notification = NotificationCompat.Builder(this, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.ic_btn_speak_now)
                .setContentTitle("会议录音中")
                .setContentText("本地流式转写进行中")
                .setUsesChronometer(true)
                .setWhen(startedAt)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setCategory(NotificationCompat.CATEGORY_SERVICE)
                .setContentIntent(openPending)
                .addAction(0, "停止", stopPending)
                .build()
            ServiceCompat.startForeground(
                this,
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            )
            true
        } catch (t: Throwable) {
            broadcastError(sessionId, noteId, "无法启动录音通知：${t.message ?: t.javaClass.simpleName}")
            false
        }
    }

    private fun runSession() {
        val sessionDir = MeetingStore.sessionDir(this, sessionId).apply { mkdirs() }
        val audioFile = File(sessionDir, MeetingStore.AUDIO_FILE)
        val wallStart = startedAt

        currentWakeLock = try {
            (getSystemService(Context.POWER_SERVICE) as PowerManager)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Markleaf:meeting")
                .apply {
                    setReferenceCounted(false)
                    acquire(3 * 60 * 60 * 1000L)
                }
        } catch (t: Throwable) {
            null
        }

        // Recording starts first so no audio is lost while the models load.
        val recorderThread = thread(name = "meeting-recorder") { recordAudio(audioFile) }

        runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO) }
        var engine: HeavySttEngine? = null
        var transcriber: IncrementalTranscriber? = null
        var corrector: TranscriptCorrector? = null
        var engineError: String? = null
        val modelDir = ModelLocator.find(this)
        if (modelDir == null) {
            engineError = "未找到本地语音模型（/product/etc/arkvoice/heavy）"
        } else {
            try {
                engine = HeavySttEngine.load(modelDir, THREADS)
                transcriber = IncrementalTranscriber(engine)
                // LLM correction via ArkAssistant's gateway; wakes this worker when a job finishes.
                corrector = TranscriptCorrector(this) {
                    synchronized(audioLock) { audioLock.notifyAll() }
                }
            } catch (t: Throwable) {
                engineError = "本地语音模型加载失败：${t.message ?: t.javaClass.simpleName}"
                runCatching { corrector?.release() }
                runCatching { engine?.release() }
                corrector = null
                engine = null
                transcriber = null
            }
        }
        startWatchdog()
        lastHeartbeatMs = System.currentTimeMillis()
        if (engineError != null) {
            broadcastError(sessionId, noteId, engineError)
        }
        MeetingStore.writeSession(
            this,
            buildSession(MeetingStore.STATE_RECORDING, transcriber, 0L, null)
        )

        var lastWrite = 0L
        var lastPartial = ""
        var lastSegCount = -1
        try {
            while (true) {
                lastHeartbeatMs = System.currentTimeMillis()
                if (!ArkAiGate.isEnabled(this)) {
                    recordingError = "ArkAI 已关闭，录音已停止"
                    stopRequested = true
                    synchronized(audioLock) {
                        recordingFinished = true
                        audioLock.notifyAll()
                    }
                    break
                }
                val batch: FloatArray
                var endNow = false
                synchronized(audioLock) {
                    // Stream: hand over audio as soon as ~100 ms has arrived; wake at least
                    // every 200 ms so finished LLM corrections are applied while silent.
                    if (queuedSamples == 0L && !recordingFinished) audioLock.wait(200)
                    endNow = recordingFinished && queuedSamples == 0L
                    batch = drainLocked()
                }

                if (batch.isNotEmpty() && transcriber != null) {
                    runCatching { transcriber.feed(batch) }
                }

                var corrected = false
                if (transcriber != null && corrector != null) {
                    corrected = runCatching {
                        corrector.tick(transcriber.segments, finished = false)
                    }.getOrDefault(false)
                }

                val now = System.currentTimeMillis()
                val segCount = transcriber?.segments?.size ?: 0
                val partial = transcriber?.partial ?: ""
                val segmentAdded = segCount != lastSegCount
                val partialChanged = partial != lastPartial
                // Final segments are written immediately; partial text at most every ~400 ms.
                // A ~2 s heartbeat write lets the UI watchdog tell a quiet room from a dead service.
                if (endNow || segmentAdded || corrected ||
                    (partialChanged && now - lastWrite >= PARTIAL_WRITE_MS) ||
                    now - lastWrite >= HEARTBEAT_WRITE_MS
                ) {
                    val elapsed = now - wallStart
                    MeetingStore.writeSession(
                        this,
                        buildSession(MeetingStore.STATE_RECORDING, transcriber, elapsed, null)
                    )
                    broadcastUpdate(sessionId, noteId)
                    lastWrite = now
                    lastSegCount = segCount
                    lastPartial = partial
                }
                if (endNow) break
            }

            // Final flush of VAD leftovers and the last partial chunk.
            if (transcriber != null) {
                runCatching { transcriber.finish() }
            }
            // LLM correction: finish the last turn and any cut-off tail, but never hold the
            // transcript (STATE_DONE) hostage for longer than FINAL_CORRECTION_TIMEOUT_MS.
            if (transcriber != null && corrector != null && recordingError == null) {
                val proofStart = System.currentTimeMillis()
                var proofWrite = 0L
                MeetingStore.writeSession(
                    this,
                    buildSession(
                        MeetingStore.STATE_PROOFREADING,
                        transcriber,
                        proofStart - wallStart,
                        null
                    )
                )
                broadcastUpdate(sessionId, noteId)
                proofWrite = proofStart
                val deadline = proofStart + FINAL_CORRECTION_TIMEOUT_MS
                while (System.currentTimeMillis() < deadline) {
                    lastHeartbeatMs = System.currentTimeMillis()
                    val changed = runCatching {
                        corrector.tick(transcriber.segments, finished = true)
                    }.getOrDefault(false)
                    val now = System.currentTimeMillis()
                    if (changed || now - proofWrite >= HEARTBEAT_WRITE_MS) {
                        MeetingStore.writeSession(
                            this,
                            buildSession(
                                MeetingStore.STATE_PROOFREADING,
                                transcriber,
                                now - wallStart,
                                null
                            )
                        )
                        broadcastUpdate(sessionId, noteId)
                        proofWrite = now
                    }
                    if (corrector.isIdle(transcriber.segments)) break
                    Thread.sleep(80)
                }
                if (!corrector.isIdle(transcriber.segments)) {
                    android.util.Log.w("MarkleafMeeting", "final proofread timed out; keeping current text")
                }
            }
            val elapsed = System.currentTimeMillis() - wallStart
            val finalError = engineError ?: recordingError
            if (finalError != null) {
                MeetingStore.writeSession(
                    this,
                    buildSession(MeetingStore.STATE_ERROR, transcriber, elapsed, finalError)
                )
                broadcastError(sessionId, noteId, finalError)
            } else {
                MeetingStore.writeSession(
                    this,
                    buildSession(MeetingStore.STATE_DONE, transcriber, elapsed, null)
                )
                broadcastDone(sessionId, noteId, elapsed)
            }
        } catch (t: Throwable) {
            val msg = "录音转写失败：${t.message ?: t.javaClass.simpleName}"
            MeetingStore.writeSession(
                this,
                buildSession(MeetingStore.STATE_ERROR, transcriber, System.currentTimeMillis() - wallStart, msg)
            )
            broadcastError(sessionId, noteId, msg)
        } finally {
            runCatching { corrector?.release() }
            runCatching { recorderThread.join(1500) }
            runCatching { engine?.release() }
            runCatching {
                if (currentWakeLock?.isHeld == true) currentWakeLock?.release()
            }
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            active = false
            stopSelf()
        }
    }

    private fun buildSession(
        state: String,
        transcriber: IncrementalTranscriber?,
        durationMs: Long,
        error: String?
    ): MeetingSession {
        val segments = transcriber?.segments?.toList() ?: emptyList()
        return MeetingSession(
            sessionId = sessionId,
            noteId = noteId,
            state = state,
            startedAt = startedAt,
            updatedAt = System.currentTimeMillis(),
            durationMs = durationMs,
            segments = segments,
            speakers = emptyList(),
            markdown = MeetingStore.markdownFrom(segments),
            partial = transcriber?.partial ?: "",
            error = error,
            imported = false
        )
    }

    /** Logs worker stalls and force-recovers a session whose worker thread stopped responding. */
    private fun startWatchdog() {
        watchdogTripped = false
        thread(name = "meeting-watchdog", isDaemon = true) {
            while (active) {
                Thread.sleep(WATCHDOG_POLL_MS)
                if (!active) break
                val idle = System.currentTimeMillis() - lastHeartbeatMs
                if (idle < WATCHDOG_WARN_MS) continue
                val frames = worker?.stackTrace
                    ?.take(WATCHDOG_STACK_FRAMES)
                    ?.joinToString("\n  at ") { it.toString() } ?: "(worker not started)"
                android.util.Log.w(TAG_WATCHDOG, "worker silent ${idle}ms; thread \"${worker?.name}\":\n  at $frames")
                if (idle >= WATCHDOG_FATAL_MS && !watchdogTripped) {
                    watchdogTripped = true
                    android.util.Log.e(TAG_WATCHDOG, "worker stalled ${idle}ms; aborting session")
                    val msg = "录音转写服务无响应，已自动中止"
                    runCatching {
                        val current = MeetingStore.readSession(this@MeetingCaptureService, sessionId)
                        if (current != null) {
                            MeetingStore.writeSession(
                                this@MeetingCaptureService,
                                current.copy(
                                    state = MeetingStore.STATE_ERROR,
                                    updatedAt = System.currentTimeMillis(),
                                    error = msg
                                )
                            )
                        }
                        broadcastError(sessionId, noteId, msg)
                    }
                    runCatching { worker?.interrupt() }
                    stopRequested = true
                    synchronized(audioLock) { audioLock.notifyAll() }
                    runCatching { Thread.sleep(400) }
                    runCatching { Process.killProcess(Process.myPid()) }
                    return@thread
                }
            }
        }
    }

    /** Caller must hold [audioLock]. */
    private fun drainLocked(): FloatArray {
        if (queuedSamples <= 0L) return FloatArray(0)
        val out = FloatArray(queuedSamples.toInt())
        var pos = 0
        while (queue.isNotEmpty()) {
            val chunk = queue.removeFirst()
            System.arraycopy(chunk, 0, out, pos, chunk.size)
            pos += chunk.size
        }
        queuedSamples = 0L
        return out
    }

    private fun recordAudio(file: File) {
        runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO) }
        val minBuffer = AudioRecord.getMinBufferSize(
            HeavySttEngine.SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        val bufferSize = maxOf(minBuffer * 4, HeavySttEngine.SAMPLE_RATE * 2 * 2)
        var recorder: AudioRecord? = null
        var writer: WavFileWriter? = null
        try {
            recorder = AudioRecord(
                MediaRecorder.AudioSource.VOICE_RECOGNITION,
                HeavySttEngine.SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                bufferSize
            )
            if (recorder.state != AudioRecord.STATE_INITIALIZED) {
                recordingError = "无法初始化麦克风录音"
                broadcastError(sessionId, noteId, recordingError!!)
                return
            }
            writer = WavFileWriter(file, HeavySttEngine.SAMPLE_RATE)
            recorder.startRecording()
            val shortBuf = ShortArray(HeavySttEngine.SAMPLE_RATE / 10) // 100 ms
            val floatBuf = FloatArray(shortBuf.size)
            while (!stopRequested) {
                val n = recorder.read(shortBuf, 0, shortBuf.size)
                if (n < 0) break
                if (n == 0) continue
                for (i in 0 until n) floatBuf[i] = shortBuf[i] / 32768f
                val chunk = floatBuf.copyOf(n)
                writer.write(chunk)
                synchronized(audioLock) {
                    queue.addLast(chunk)
                    queuedSamples += n
                    audioLock.notifyAll()
                }
            }
            runCatching { recorder.stop() }
        } catch (t: Throwable) {
            recordingError = "录音失败：${t.message ?: t.javaClass.simpleName}"
            broadcastError(sessionId, noteId, recordingError!!)
        } finally {
            runCatching { recorder?.release() }
            runCatching { writer?.close() }
            synchronized(audioLock) {
                recordingFinished = true
                audioLock.notifyAll()
            }
        }
    }

    private fun broadcastUpdate(sid: String, nid: String?) {
        sendBroadcast(
            Intent(MeetingStore.ACTION_UPDATE)
                .setPackage(packageName)
                .putExtra(MeetingStore.EXTRA_SESSION_ID, sid)
                .putExtra(MeetingStore.EXTRA_NOTE_ID, nid)
        )
    }

    private fun broadcastDone(sid: String, nid: String?, durationMs: Long) {
        sendBroadcast(
            Intent(MeetingStore.ACTION_DONE)
                .setPackage(packageName)
                .putExtra(MeetingStore.EXTRA_SESSION_ID, sid)
                .putExtra(MeetingStore.EXTRA_NOTE_ID, nid)
                .putExtra("durationMs", durationMs)
        )
    }

    private fun broadcastError(sid: String, nid: String?, message: String) {
        sendBroadcast(
            Intent(MeetingStore.ACTION_ERROR)
                .setPackage(packageName)
                .putExtra(MeetingStore.EXTRA_SESSION_ID, sid)
                .putExtra(MeetingStore.EXTRA_NOTE_ID, nid)
                .putExtra(MeetingStore.EXTRA_ERROR, message)
        )
    }

    /** Minimal 16-bit mono PCM WAV writer; the header is back-filled on close. */
    private class WavFileWriter(file: File, private val sampleRate: Int) : Closeable {
        private val raf = RandomAccessFile(file, "rw")
        private var dataBytes = 0L

        init {
            raf.setLength(0)
            raf.write(ByteArray(44))
        }

        fun write(samples: FloatArray) {
            val buf = ByteBuffer.allocate(samples.size * 2).order(ByteOrder.LITTLE_ENDIAN)
            for (s in samples) {
                val v = (s.coerceIn(-1f, 1f) * 32767f).toInt().toShort()
                buf.putShort(v)
            }
            raf.write(buf.array())
            dataBytes += samples.size * 2L
        }

        override fun close() {
            try {
                raf.seek(0)
                val h = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
                h.put("RIFF".toByteArray(Charsets.US_ASCII))
                h.putInt((36 + dataBytes).toInt())
                h.put("WAVE".toByteArray(Charsets.US_ASCII))
                h.put("fmt ".toByteArray(Charsets.US_ASCII))
                h.putInt(16)
                h.putShort(1)
                h.putShort(1)
                h.putInt(sampleRate)
                h.putInt(sampleRate * 2)
                h.putShort(2)
                h.putShort(16)
                h.put("data".toByteArray(Charsets.US_ASCII))
                h.putInt(dataBytes.toInt())
                raf.seek(0)
                raf.write(h.array())
            } finally {
                runCatching { raf.close() }
            }
        }
    }

    companion object {
        const val CHANNEL_ID = "markleaf_meeting_recording"
        const val NOTIFICATION_ID = 7411
        private const val TAG_WATCHDOG = "MarkleafWatchdog"
        private const val PARTIAL_WRITE_MS = 400L
        private const val HEARTBEAT_WRITE_MS = 2_000L
        private const val FINAL_CORRECTION_TIMEOUT_MS = 150_000L
        private const val WATCHDOG_POLL_MS = 2_000L
        private const val WATCHDOG_WARN_MS = 15_000L
        private const val WATCHDOG_FATAL_MS = 40_000L
        private const val WATCHDOG_STACK_FRAMES = 14

        // More ONNX threads on big-core phones (capped at 4 to leave room for UI + audio).
        val THREADS: Int = runCatching {
            (Runtime.getRuntime().availableProcessors() / 2).coerceIn(2, 4)
        }.getOrDefault(2)

        /** Starts a new session and returns its id (also used as the transcript folder name). */
        fun start(context: Context, noteId: String?): String {
            val sid = UUID.randomUUID().toString()
            val intent = Intent(context, MeetingCaptureService::class.java)
                .setAction(MeetingStore.ACTION_START)
                .putExtra(MeetingStore.EXTRA_SESSION_ID, sid)
                .putExtra(MeetingStore.EXTRA_NOTE_ID, noteId)
            ContextCompat.startForegroundService(context, intent)
            return sid
        }

        fun stop(context: Context) {
            runCatching {
                context.startService(
                    Intent(context, MeetingCaptureService::class.java)
                        .setAction(MeetingStore.ACTION_STOP)
                )
            }
        }
    }
}
