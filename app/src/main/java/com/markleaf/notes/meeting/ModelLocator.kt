/*
 * Modified by the ArkUI Project on 2026-12-25 (Apache-2.0, see NOTICE):
 * finds the on-device heavy STT models shipped with the ROM.
 */
package com.markleaf.notes.meeting

import android.content.Context
import java.io.File

object ModelLocator {
    const val SENSE_VOICE = "sense-voice-int8.onnx"
    const val TOKENS = "tokens.txt"
    const val SILERO_VAD = "silero_vad.onnx"
    const val PYANNOTE = "pyannote-seg-int8.onnx"
    const val CAM_PLUS = "campplus-zh-en.onnx"

    // Streaming Zipformer (the same model ArkVoice uses for the assistant): live partial text.
    const val STREAM_ENCODER = "encoder-epoch-99-avg-1.int8.onnx"
    const val STREAM_DECODER = "decoder-epoch-99-avg-1.onnx"
    const val STREAM_JOINER = "joiner-epoch-99-avg-1.int8.onnx"
    const val STREAM_TOKENS = "tokens.txt"

    /** Models required to record and transcribe; pyannote is optional for now. */
    val REQUIRED = listOf(SENSE_VOICE, TOKENS, SILERO_VAD, CAM_PLUS)

    val STREAMING = listOf(STREAM_ENCODER, STREAM_DECODER, STREAM_JOINER, STREAM_TOKENS)

    /**
     * Probe order: the ROM product dir (same tree as ArkVoice stt/tts), then system_ext,
     * then the app's external files dir (development via adb push) and internal files dir.
     */
    fun candidates(context: Context): List<File> {
        val list = ArrayList<File>()
        list.add(File("/product/etc/arkvoice/heavy"))
        list.add(File("/system_ext/etc/arkvoice/heavy"))
        context.getExternalFilesDir("models/heavy")?.let { list.add(it) }
        list.add(File(context.filesDir, "models/heavy"))
        return list
    }

    fun find(context: Context): File? = candidates(context).firstOrNull { dir ->
        REQUIRED.all { name -> File(dir, name).isFile && File(dir, name).length() > 0L }
    }

    /**
     * Where the streaming Zipformer lives: a `streaming/` subdir next to the heavy models
     * (development) or the `stt/` dir ArkVoice already ships in `/product/etc/arkvoice`.
     */
    fun streamingDir(heavyDir: File): File? {
        val candidates = ArrayList<File>()
        candidates.add(File(heavyDir, "streaming"))
        candidates.add(File("/product/etc/arkvoice/stt"))
        candidates.add(File("/system_ext/etc/arkvoice/stt"))
        return candidates.firstOrNull { dir ->
            STREAMING.all { name -> File(dir, name).isFile && File(dir, name).length() > 0L }
        }
    }
}
