/*
 * Modified by the ArkUI Project on 2026-12-25 (Apache-2.0, see NOTICE):
 * wraps sherpa-onnx Silero VAD + SenseVoice-Small + CAM++ for on-device meeting transcription.
 */
package com.markleaf.notes.meeting

import com.k2fsa.sherpa.onnx.FastClusteringConfig
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OfflineSenseVoiceModelConfig
import com.k2fsa.sherpa.onnx.OfflineSpeakerDiarization
import com.k2fsa.sherpa.onnx.OfflineSpeakerDiarizationConfig
import com.k2fsa.sherpa.onnx.OfflineSpeakerSegmentationModelConfig
import com.k2fsa.sherpa.onnx.OfflineSpeakerSegmentationPyannoteModelConfig
import com.k2fsa.sherpa.onnx.OnlineModelConfig
import com.k2fsa.sherpa.onnx.OnlineRecognizer
import com.k2fsa.sherpa.onnx.OnlineRecognizerConfig
import com.k2fsa.sherpa.onnx.OnlineTransducerModelConfig
import com.k2fsa.sherpa.onnx.SileroVadModelConfig
import com.k2fsa.sherpa.onnx.SpeakerEmbeddingExtractor
import com.k2fsa.sherpa.onnx.SpeakerEmbeddingExtractorConfig
import com.k2fsa.sherpa.onnx.Vad
import com.k2fsa.sherpa.onnx.VadModelConfig
import java.io.File

/** One pyannote speaker-turn piece inside a VAD segment, in 16 kHz sample offsets. */
data class DiarPiece(val startSample: Int, val endSample: Int, val cluster: Int)

/** Streaming Zipformer used only for the live partial line while a sentence is being spoken. */
class StreamingRecognizer private constructor(
    private val recognizer: OnlineRecognizer
) {
    private var stream = recognizer.createStream()

    /** Feeds audio and returns the current partial transcription (may be empty). */
    fun accept(samples: FloatArray): String {
        stream.acceptWaveform(samples, HeavySttEngine.SAMPLE_RATE)
        while (recognizer.isReady(stream)) recognizer.decode(stream)
        return HeavySttEngine.cleanStreaming(recognizer.getResult(stream).text)
    }

    /** Starts a fresh utterance once the VAD has closed the previous one. */
    fun reset() {
        val old = stream
        stream = recognizer.createStream()
        runCatching { old.release() }
    }

    fun release() {
        runCatching { stream.release() }
        runCatching { recognizer.release() }
    }

    companion object {
        private const val TAG = "MarkleafMeeting"

        fun load(dir: File, threads: Int = 2): StreamingRecognizer? {
            return try {
                val encoder = File(dir, ModelLocator.STREAM_ENCODER)
                val decoder = File(dir, ModelLocator.STREAM_DECODER)
                val joiner = File(dir, ModelLocator.STREAM_JOINER)
                val tokens = File(dir, ModelLocator.STREAM_TOKENS)
                if (!listOf(encoder, decoder, joiner, tokens).all { it.isFile && it.length() > 0L }) {
                    android.util.Log.w(TAG, "streaming models missing in ${dir.absolutePath}")
                    return null
                }
                val recognizer = OnlineRecognizer(
                    assetManager = null,
                    config = OnlineRecognizerConfig(
                        featConfig = FeatureConfig(sampleRate = HeavySttEngine.SAMPLE_RATE, featureDim = 80),
                        modelConfig = OnlineModelConfig(
                            transducer = OnlineTransducerModelConfig(
                                encoder = encoder.absolutePath,
                                decoder = decoder.absolutePath,
                                joiner = joiner.absolutePath
                            ),
                            tokens = tokens.absolutePath,
                            numThreads = threads,
                            debug = false,
                            provider = "cpu",
                            modelType = "zipformer"
                        ),
                        enableEndpoint = true
                    )
                )
                android.util.Log.i(TAG, "streaming recognizer loaded from ${dir.absolutePath}")
                StreamingRecognizer(recognizer)
            } catch (t: Throwable) {
                android.util.Log.w(TAG, "streaming recognizer unavailable", t)
                null
            }
        }
    }
}

class HeavySttEngine private constructor(
    val vad: Vad,
    private val recognizer: OfflineRecognizer,
    private val extractor: SpeakerEmbeddingExtractor?,
    val streaming: StreamingRecognizer?,
    private val diarizer: OfflineSpeakerDiarization?
) {
    /**
     * pyannote speaker-turn boundaries inside one VAD segment (which may run up to
     * [VAD_MAX_SPEECH_SECONDS] of continuous speech). Returns null when the diarizer is
     * not loaded, the segment is too short to bother, or the call fails.
     */
    fun speakerPieces(samples: FloatArray): List<DiarPiece>? {
        val d = diarizer ?: return null
        if (samples.size < DIARIZE_MIN_SAMPLES) return null
        return try {
            val segs = d.process(samples)
            if (segs.isEmpty()) return null
            val out = ArrayList<DiarPiece>(segs.size)
            val n = samples.size
            for (s in segs) {
                val a = (s.start * SAMPLE_RATE).toInt().coerceIn(0, n)
                val b = (s.end * SAMPLE_RATE).toInt().coerceIn(0, n)
                if (b - a >= MIN_PIECE_SAMPLES) out.add(DiarPiece(a, b, s.speaker))
            }
            out.ifEmpty { null }
        } catch (t: Throwable) {
            android.util.Log.w(TAG, "diarization failed, keeping whole segment", t)
            null
        }
    }

    /** SenseVoice-Small offline recognition of one VAD speech segment (16 kHz mono float). */
    fun recognize(samples: FloatArray): String {
        if (samples.isEmpty()) return ""
        val stream = recognizer.createStream()
        try {
            stream.acceptWaveform(samples, SAMPLE_RATE)
            recognizer.decode(stream)
            return clean(recognizer.getResult(stream).text)
        } finally {
            runCatching { stream.release() }
        }
    }

    /** CAM++ speaker embedding (192-d for the zh-en model); null if the clip is too short. */
    fun embed(samples: FloatArray): FloatArray? {
        val ex = extractor ?: return null
        if (samples.isEmpty()) return null
        val stream = ex.createStream()
        try {
            stream.acceptWaveform(samples, SAMPLE_RATE)
            if (!ex.isReady(stream)) return null
            val emb = ex.compute(stream)
            return emb.takeIf { it.isNotEmpty() }
        } catch (t: Throwable) {
            return null
        } finally {
            runCatching { stream.release() }
        }
    }

    fun release() {
        runCatching { diarizer?.release() }
        runCatching { streaming?.release() }
        runCatching { recognizer.release() }
        runCatching { extractor?.release() }
        runCatching { vad.release() }
    }

    companion object {
        private const val TAG = "MarkleafMeeting"
        const val SAMPLE_RATE = 16000
        const val VAD_WINDOW = 512
        const val MIN_PIECE_SAMPLES = 3200 // 0.2 s
        /** Only run pyannote on segments long enough to plausibly hold a speaker turn. */
        const val DIARIZE_MIN_SAMPLES = 4 * SAMPLE_RATE
        /** Silero VAD hard-splits continuous speech here; lenient so long sentences stay whole. */
        const val VAD_MAX_SPEECH_SECONDS = 15f
        private val TAGS = Regex("<\\|[^|]*\\|>")
        // Streaming Zipformer sometimes emits a standalone SIL (silence) token mid-sentence.
        private val SIL_TOKEN = Regex("(?<![A-Za-z])SIL(?![A-Za-z])")
        private val SPACES = Regex("[ \\t]{2,}")

        fun clean(text: String): String = TAGS.replace(text, "").trim()

        fun cleanStreaming(text: String): String =
            SPACES.replace(SIL_TOKEN.replace(clean(text), ""), " ").trim()

        fun load(dir: File, threads: Int = 2): HeavySttEngine {
            val vad = Vad(
                assetManager = null,
                config = VadModelConfig(
                    sileroVadModelConfig = SileroVadModelConfig(
                        // The VAD copy is AGC-normalised by IncrementalTranscriber, so weaker
                        // far-field voices reach it at a usable level; lower thresholds let
                        // quiet speech through without waiting for a loud syllable.
                        model = File(dir, ModelLocator.SILERO_VAD).absolutePath,
                        threshold = 0.35f,
                        minSilenceDuration = 0.45f,
                        minSpeechDuration = 0.15f,
                        windowSize = VAD_WINDOW,
                        maxSpeechDuration = VAD_MAX_SPEECH_SECONDS
                    ),
                    sampleRate = SAMPLE_RATE,
                    numThreads = 1,
                    provider = "cpu",
                    debug = false
                )
            )
            val recognizer = OfflineRecognizer(
                assetManager = null,
                config = OfflineRecognizerConfig(
                    featConfig = FeatureConfig(sampleRate = SAMPLE_RATE, featureDim = 80),
                    modelConfig = OfflineModelConfig(
                        senseVoice = OfflineSenseVoiceModelConfig(
                            model = File(dir, ModelLocator.SENSE_VOICE).absolutePath,
                            // Chinese meetings only: "auto" language ID adds latency and mis-tags short turns.
                            language = "zh",
                            useInverseTextNormalization = true
                        ),
                        tokens = File(dir, ModelLocator.TOKENS).absolutePath,
                        numThreads = threads,
                        debug = false,
                        provider = "cpu",
                        modelType = "sense_voice"
                    ),
                    decodingMethod = "greedy_search"
                )
            )
            // Speaker identification is disabled: every segment is labelled 讲述人, so CAM++
            // is not loaded (saves ~30 MB and model init time).
            val extractor: SpeakerEmbeddingExtractor? = null
            // Optional: the streaming Zipformer from ArkVoice gives the live partial line.
            val streamDir = ModelLocator.streamingDir(dir)
            val streaming = if (streamDir != null) StreamingRecognizer.load(streamDir, threads) else null
            // Speaker diarisation is disabled: pyannote (OfflineSpeakerDiarization) crashed
            // natively (SIGSEGV in libsherpa-onnx-jni) on device, so it is never loaded.
            val diarizer: OfflineSpeakerDiarization? = null
            return HeavySttEngine(vad, recognizer, extractor, streaming, diarizer)
        }
    }
}
