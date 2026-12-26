/*
 * Modified by the ArkUI Project on 2026-12-25 (Apache-2.0, see NOTICE):
 * streaming VAD + recognition over a live audio feed.
 * Updated 2026-12-26 (2.79.9):
 *  - no speaker diarisation / embeddings: every segment is labelled 讲述人 (pyannote
 *    crashed natively on device and CAM++ probes cost CPU/latency for no user value);
 *  - software AGC copy for Silero VAD only, raw-audio ring buffer owned here;
 *  - speech-gated live preview with energy fallback when the VAD misses weak speech.
 */
package com.markleaf.notes.meeting

import android.util.Log
import java.util.Arrays
import kotlin.math.log10
import kotlin.math.sqrt

class IncrementalTranscriber(
    private val engine: HeavySttEngine
) {
    val segments = mutableListOf<MeetingSegment>()

    /** Live text of the utterance currently being spoken; empty when silent. */
    var partial: String = ""
        private set

    // ---- raw audio ring: every 512-sample window fed since the session started ----
    private val ring = ArrayDeque<FloatArray>()
    private var ringStart = 0L      // absolute sample index of ring.first()[0]
    private var totalFed = 0L       // absolute sample index one past the last window

    // window assembly + AGC copy for the VAD
    private val window = FloatArray(WINDOW)
    private var windowFill = 0
    private val agcBuf = FloatArray(WINDOW)
    private var agcGain = 1f

    // current utterance bookkeeping (absolute sample indices)
    private var uttStart = 0L
    private var lastSpeechEnd = 0L
    private var silenceSamples = 0L
    private var uttRawSpeech = 0L
    private var uttVadSpeech = 0L

    // live preview
    private var streamHyp = ""
    private var previewText = ""
    private var lastPreviewNanos = 0L
    private var previewIntervalNanos = PREVIEW_MIN_INTERVAL_NANOS

    private var logWindows = 0

    fun feed(samples: FloatArray): List<MeetingSegment> {
        val before = segments.size
        var i = 0
        while (i < samples.size) {
            val n = minOf(WINDOW - windowFill, samples.size - i)
            System.arraycopy(samples, i, window, windowFill, n)
            windowFill += n
            i += n
            if (windowFill == WINDOW) {
                processWindow(window)
                windowFill = 0
            }
        }
        if (previewAllowed()) {
            maybePreview()
            partial = previewText.ifEmpty { streamHyp }
        } else {
            previewText = ""
            partial = ""
        }
        return segments.subList(before, segments.size).toList()
    }

    /** Flushes the remaining buffered audio and returns any segments finished by the flush. */
    fun finish(): List<MeetingSegment> {
        val before = segments.size
        if (windowFill > 0) {
            Arrays.fill(window, windowFill, WINDOW, 0f)
            val tail = window.copyOf(WINDOW)
            windowFill = 0
            processWindow(tail)
        }
        runCatching { engine.vad.flush() }
        drainVad()
        // Speech still open (stop pressed mid-sentence, or VAD missed it): close it now.
        val end = minOf(maxOf(lastSpeechEnd, uttStart), totalFed)
        if (end - uttStart >= MIN_SEGMENT_SAMPLES) {
            finalizeRange(uttStart, end, "stop")
        }
        partial = ""
        return segments.subList(before, segments.size).toList()
    }

    private fun processWindow(raw: FloatArray) {
        ring.addLast(raw.copyOf())
        totalFed += WINDOW

        var sum = 0.0
        for (v in raw) sum += v * v
        val rms = sqrt(sum / WINDOW).toFloat()

        // AGC for the VAD copy only: gain is clamped to [1, 8] (never attenuate, at most +18 dB),
        // attacks instantly so loud speech is not clipped, releases slowly, and leaves
        // near-digital-silence (< -66 dBFS) untouched so the noise floor is not amplified.
        val targetGain = if (rms < AGC_MIN_RMS) 1f else (AGC_TARGET_RMS / rms).coerceIn(1f, AGC_MAX_GAIN)
        agcGain = if (targetGain < agcGain) targetGain else agcGain + (targetGain - agcGain) * AGC_RELEASE
        for (k in 0 until WINDOW) agcBuf[k] = raw[k] * agcGain

        engine.vad.acceptWaveform(agcBuf)
        drainVad()

        val rawActive = rms >= ENERGY_SPEECH_RMS
        val vadSpeech = runCatching { engine.vad.isSpeechDetected() }.getOrDefault(false)
        val speechNow = rawActive || vadSpeech
        if (speechNow) {
            lastSpeechEnd = totalFed
            silenceSamples = 0
            if (rawActive) uttRawSpeech += WINDOW
            if (vadSpeech) uttVadSpeech += WINDOW
        } else {
            silenceSamples += WINDOW
        }

        // Silence that belongs to no utterance yet: keep the next utterance free of a long
        // silent prefix so the ring stays small and ASR never decodes minutes of silence.
        if (!speechNow && uttRawSpeech == 0L && uttVadSpeech == 0L &&
            silenceSamples >= LEADING_SILENCE_KEEP && uttStart < totalFed
        ) {
            uttStart = totalFed
        }

        // Streaming Zipformer hypothesis for the live preview; reset over silence so it
        // cannot keep hallucinating after the speaker stopped.
        val stream = engine.streaming
        if (stream != null) {
            if (!speechNow && silenceSamples > PREVIEW_HOLD_SAMPLES) {
                if (streamHyp.isNotEmpty()) {
                    runCatching { stream.reset() }
                    streamHyp = ""
                }
            } else {
                val text = runCatching { stream.accept(raw) }.getOrNull()
                if (text != null) streamHyp = text
            }
        }

        maybeLeakCut()
        trimRing()

        if (++logWindows >= LEVEL_LOG_WINDOWS) {
            logWindows = 0
            Log.d(
                TAG,
                "level rms=${"%.1f".format(20f * log10(rms + 1e-7f))}dB gain=${"%.1f".format(agcGain)} " +
                    "vad=${if (vadSpeech) 1 else 0} raw=${if (rawActive) 1 else 0} " +
                    "vadSpeech=${uttVadSpeech * 1000 / SAMPLE_RATE}ms rawSpeech=${uttRawSpeech * 1000 / SAMPLE_RATE}ms " +
                    "silence=${silenceSamples * 1000 / SAMPLE_RATE}ms utt=${(totalFed - uttStart) * 1000 / SAMPLE_RATE}ms"
            )
        }
    }

    private fun previewAllowed(): Boolean {
        if (uttRawSpeech <= 0L && uttVadSpeech <= 0L) return false
        return totalFed - lastSpeechEnd <= PREVIEW_HOLD_SAMPLES
    }

    /**
     * VAD segments give absolute sample offsets; the raw audio for [max(segStart, uttStart),
     * segEnd) is what gets transcribed. A cut created by the energy fallback simply moves
     * [uttStart] forward, so a later VAD segment overlapping the cut is sliced from
     * [uttStart] and never duplicates audio.
     */
    private fun drainVad() {
        while (!engine.vad.empty()) {
            val seg = engine.vad.front()
            engine.vad.pop()
            val segStart = seg.start.toLong()
            val segEnd = segStart + seg.samples.size
            val from = maxOf(segStart, uttStart)
            if (segEnd <= from) continue
            finalizeRange(from, segEnd, "vad")
        }
    }

    private fun maybeLeakCut() {
        // The VAD is handling this utterance; its own silence / maxSpeechDuration cuts apply.
        if (uttVadSpeech > 0L) return
        if (uttRawSpeech >= LEAK_CAP_SAMPLES) {
            Log.w(
                TAG,
                "VAD missed continuous speech for ${uttRawSpeech * 1000 / SAMPLE_RATE}ms; forcing cut"
            )
            finalizeRange(uttStart, totalFed, "leak-cap")
            return
        }
        if (uttRawSpeech >= LEAK_MIN_SPEECH_SAMPLES && silenceSamples >= LEAK_SILENCE_SAMPLES) {
            val cut = minOf(lastSpeechEnd, totalFed)
            if (cut - uttStart >= MIN_SEGMENT_SAMPLES) {
                Log.w(
                    TAG,
                    "VAD missed utterance (speech ${uttRawSpeech * 1000 / SAMPLE_RATE}ms, " +
                        "silence ${silenceSamples * 1000 / SAMPLE_RATE}ms); finalising by energy"
                )
                finalizeRange(uttStart, cut, "leak-end")
            } else {
                uttStart = maxOf(uttStart, cut)
                uttRawSpeech = 0L
            }
        }
    }

    private fun finalizeRange(start: Long, end: Long, reason: String) {
        val from = maxOf(start, ringStart)
        val audio = slice(from, end)
        if (audio.size >= MIN_SEGMENT_SAMPLES) {
            val beforeCount = segments.size
            emitPiece(audio, from)
            Log.i(
                TAG,
                "final[$reason] ${ms(from)}-${ms(end)}ms dur=${audio.size * 1000 / SAMPLE_RATE}ms " +
                    "rms=${"%.1f".format(rmsDb(audio))}dB segs=${segments.size - beforeCount}"
            )
        } else {
            Log.d(TAG, "final[$reason] ${ms(from)}-${ms(end)}ms too short (${audio.size} samples)")
        }
        resetUtteranceState()
        uttStart = maxOf(uttStart, end)
    }

    /** Starts a fresh utterance: no leftover preview text, stream or counters. */
    private fun resetUtteranceState() {
        previewText = ""
        streamHyp = ""
        lastPreviewNanos = 0L
        previewIntervalNanos = PREVIEW_MIN_INTERVAL_NANOS
        runCatching { engine.streaming?.reset() }
        uttRawSpeech = 0L
        uttVadSpeech = 0L
    }

    /** Throttled SenseVoice re-decode of the current utterance for the live preview. */
    private fun maybePreview() {
        val now = System.nanoTime()
        if (now - lastPreviewNanos < previewIntervalNanos) return
        val from = maxOf(uttStart, totalFed - MAX_PREVIEW_SAMPLES)
        if (totalFed - from < PREVIEW_MIN_SAMPLES) return
        val buf = slice(from, totalFed)
        if (buf.size < PREVIEW_MIN_SAMPLES) return
        val started = System.nanoTime()
        val text = runCatching { engine.recognize(buf) }.getOrDefault("").trim()
        val cost = System.nanoTime() - started
        lastPreviewNanos = System.nanoTime()
        // Keep the preview at most ~25% of the worker's time, however slow the device is.
        previewIntervalNanos = maxOf(PREVIEW_MIN_INTERVAL_NANOS, cost * PREVIEW_DUTY_FACTOR)
        if (text.isNotBlank()) {
            previewText = text
            Log.d(
                TAG,
                "preview ${buf.size * 1000 / SAMPLE_RATE}ms " +
                    "cost=${cost / 1_000_000}ms next=${previewIntervalNanos / 1_000_000}ms"
            )
        }
    }

    private fun emitPiece(samples: FloatArray, baseSample: Long) {
        if (samples.size < MIN_SEGMENT_SAMPLES) return
        val text = runCatching { engine.recognize(samples) }.getOrDefault("").trim()
        if (text.isBlank()) return
        val startMs = baseSample * 1000L / SAMPLE_RATE
        val endMs = startMs + samples.size.toLong() * 1000L / SAMPLE_RATE
        Log.d(TAG, "piece ${ms(baseSample)}-${ms(baseSample + samples.size)}ms chars=${text.length}")
        segments.add(
            MeetingSegment(
                startMs = startMs,
                endMs = endMs,
                speakerKey = MeetingStore.SPEAKER_KEY,
                speaker = MeetingStore.SPEAKER_LABEL,
                text = text
            )
        )
    }

    private fun slice(from: Long, to: Long): FloatArray {
        val a = maxOf(from, ringStart)
        val b = minOf(to, totalFed)
        if (b <= a) return FloatArray(0)
        val out = FloatArray((b - a).toInt())
        var pos = 0
        var winStart = ringStart
        for (w in ring) {
            val winEnd = winStart + w.size
            if (winEnd > a && winStart < b) {
                val s = (maxOf(a, winStart) - winStart).toInt()
                val e = (minOf(b, winEnd) - winStart).toInt()
                System.arraycopy(w, s, out, pos, e - s)
                pos += e - s
            }
            winStart = winEnd
            if (winStart >= b) break
        }
        return if (pos == out.size) out else out.copyOf(pos)
    }

    private fun trimRing() {
        // Keep everything from the current utterance start plus enough tail for a preview slice.
        val keepFrom = minOf(uttStart, totalFed - MAX_PREVIEW_SAMPLES)
        while (ring.isNotEmpty() && ringStart + ring.first().size <= keepFrom) {
            ringStart += ring.removeFirst().size
        }
        // Hard bound (~60 s) so a pathological session can never grow without limit.
        while (ring.size > MAX_RING_WINDOWS) {
            ringStart += ring.removeFirst().size
        }
    }

    private fun ms(sample: Long): Long = sample * 1000L / SAMPLE_RATE

    private fun rmsDb(samples: FloatArray): Float {
        if (samples.isEmpty()) return -120f
        var s = 0.0
        for (x in samples) s += x * x
        val rms = sqrt(s / samples.size).toFloat()
        return 20f * log10(rms + 1e-7f)
    }

    companion object {
        private const val TAG = "MarkleafMeeting"
        private const val WINDOW = HeavySttEngine.VAD_WINDOW
        private const val SAMPLE_RATE = HeavySttEngine.SAMPLE_RATE
        private const val MIN_SEGMENT_SAMPLES = 3200    // 0.2 s

        // AGC (VAD copy only)
        private const val AGC_TARGET_RMS = 0.126f   // -18 dBFS
        private const val AGC_MAX_GAIN = 8f          // +18 dB
        private const val AGC_MIN_RMS = 0.0005f      // ~-66 dBFS: below this leave untouched
        private const val AGC_RELEASE = 0.25f

        // speech activity / energy fallback for VAD misses
        private const val ENERGY_SPEECH_RMS = 0.001f     // ~-60 dBFS on the raw signal
        private const val LEADING_SILENCE_KEEP = 8_000L  // 0.5 s
        private const val LEAK_MIN_SPEECH_SAMPLES = 19_200L  // 1.2 s
        private const val LEAK_SILENCE_SAMPLES = 12_800L     // 0.8 s
        private const val LEAK_CAP_SAMPLES = 128_000L        // 8 s

        // live preview
        private const val PREVIEW_MIN_SAMPLES = 19_200       // 1.2 s
        private const val MAX_PREVIEW_SAMPLES = 16L * SAMPLE_RATE
        private const val PREVIEW_HOLD_SAMPLES = 12_800L     // 0.8 s after last speech
        private const val PREVIEW_MIN_INTERVAL_NANOS = 1_000_000_000L
        private const val PREVIEW_DUTY_FACTOR = 4L

        private const val LEVEL_LOG_WINDOWS = 50              // ~1.6 s
        private const val MAX_RING_WINDOWS = 1900             // ~60 s
    }
}
