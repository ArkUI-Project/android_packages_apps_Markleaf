/*
 * Modified by the ArkUI Project on 2026-12-25 (Apache-2.0, see NOTICE):
 * lightweight F0-based male/female hint used to label a new speaker.
 */
package com.markleaf.notes.meeting

import kotlin.math.sqrt

/** A hint only: the user can rename any speaker, and names are remembered by voiceprint. */
enum class VoiceGender(val key: String, val label: String) {
    FEMALE("female", "女声"),
    MALE("male", "男声"),
    UNKNOWN("unknown", "说话人");

    companion object {
        fun fromKey(key: String?): VoiceGender = entries.firstOrNull { it.key == key } ?: UNKNOWN
    }
}

/**
 * Estimates a speaker's gender from the median fundamental frequency of voiced frames.
 * Chinese male speech typically sits around 100-150 Hz, female around 180-250 Hz;
 * anything close to the boundary or too short to judge stays [VoiceGender.UNKNOWN].
 */
object VoiceGenderEstimator {
    fun estimate(samples: FloatArray, sampleRate: Int = 16000): VoiceGender {
        if (samples.size < sampleRate / 4) return VoiceGender.UNKNOWN
        val maxLen = minOf(samples.size, sampleRate * 4)
        val frame = (sampleRate * 0.04).toInt()
        val hop = (sampleRate * 0.03).toInt()
        val minLag = sampleRate / 350
        val maxLag = sampleRate / 70
        val f0s = ArrayList<Float>()
        var start = 0
        var frames = 0
        while (start + frame <= maxLen && frames < 100) {
            frames++
            var energy = 0f
            for (i in 0 until frame) {
                val v = samples[start + i]
                energy += v * v
            }
            val rms = sqrt(energy / frame)
            if (rms > 0.012f) {
                var bestLag = -1
                var bestCorr = 0f
                for (lag in minLag..maxLag) {
                    var corr = 0f
                    var e1 = 0f
                    var e2 = 0f
                    val n = frame - lag
                    var i = 0
                    while (i < n) {
                        val a = samples[start + i]
                        val b = samples[start + i + lag]
                        corr += a * b
                        e1 += a * a
                        e2 += b * b
                        i++
                    }
                    val norm = corr / (sqrt(e1 * e2) + 1e-9f)
                    if (norm > bestCorr) {
                        bestCorr = norm
                        bestLag = lag
                    }
                }
                if (bestLag > 0 && bestCorr > 0.45f) {
                    f0s.add(sampleRate.toFloat() / bestLag)
                }
            }
            start += hop
        }
        if (f0s.size < 6) return VoiceGender.UNKNOWN
        f0s.sort()
        val median = f0s[f0s.size / 2]
        return when {
            median < 160f -> VoiceGender.MALE
            median > 172f -> VoiceGender.FEMALE
            else -> VoiceGender.UNKNOWN
        }
    }
}
