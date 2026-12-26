/*
 * Modified by the ArkUI Project on 2026-12-25 (Apache-2.0, see NOTICE):
 * CAM++ embedding clustering for the current session, plus remembered named voices.
 */
package com.markleaf.notes.meeting

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import kotlin.math.sqrt

/** A named voice the user asked to remember; matched by cosine similarity on CAM++ embeddings. */
data class SpeakerProfile(
    val name: String,
    val gender: VoiceGender,
    val embedding: FloatArray,
    val count: Int = 1
)

/** A speaker discovered in the running session; [embedding] is its current centroid. */
class SessionSpeaker(
    val key: String,
    var name: String,
    var gender: VoiceGender,
    var centroid: FloatArray,
    var count: Int,
    var embedding: FloatArray
)

object SpeakerProfileStore {
    fun load(context: Context): MutableList<SpeakerProfile> {
        val file = MeetingStore.profilesFile(context)
        if (!file.isFile) return mutableListOf()
        return runCatching {
            val root = JSONObject(file.readText(Charsets.UTF_8))
            val arr = root.optJSONArray("profiles") ?: return mutableListOf()
            val out = mutableListOf<SpeakerProfile>()
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val name = o.optString("name").trim()
                if (name.isEmpty()) continue
                val embArr = o.optJSONArray("embedding") ?: continue
                val emb = FloatArray(embArr.length()) { embArr.optDouble(it).toFloat() }
                if (emb.isEmpty()) continue
                out.add(
                    SpeakerProfile(
                        name = name,
                        gender = VoiceGender.fromKey(o.optString("gender")),
                        embedding = emb,
                        count = o.optInt("count", 1).coerceAtLeast(1)
                    )
                )
            }
            out
        }.getOrDefault(mutableListOf())
    }

    fun save(context: Context, profiles: List<SpeakerProfile>) {
        val arr = JSONArray()
        profiles.forEach { p ->
            val emb = JSONArray()
            p.embedding.forEach { emb.put(it.toDouble()) }
            arr.put(
                JSONObject()
                    .put("name", p.name)
                    .put("gender", p.gender.key)
                    .put("embedding", emb)
                    .put("count", p.count)
            )
        }
        val dir = MeetingStore.root(context).apply { mkdirs() }
        val target = File(dir, MeetingStore.PROFILES_FILE)
        val tmp = File(dir, "${MeetingStore.PROFILES_FILE}.tmp")
        tmp.writeText(JSONObject().put("profiles", arr).toString(), Charsets.UTF_8)
        if (!tmp.renameTo(target)) {
            target.delete()
            tmp.renameTo(target)
        }
    }

    /** Adds or refreshes the voiceprint for [name] so later recordings label this voice with it. */
    fun remember(context: Context, name: String, embedding: FloatArray, gender: VoiceGender) {
        if (name.isBlank() || embedding.isEmpty()) return
        val profiles = load(context)
        val existing = profiles.indexOfFirst { it.name == name }
        if (existing >= 0) {
            val p = profiles[existing]
            val n = p.count.toFloat()
            val merged = FloatArray(embedding.size) { i ->
                val a = if (i < p.embedding.size) p.embedding[i] else 0f
                (a * n + embedding[i]) / (n + 1f)
            }
            normalize(merged)
            profiles[existing] = p.copy(embedding = merged, count = p.count + 1)
        } else {
            val copy = embedding.copyOf()
            normalize(copy)
            profiles.add(SpeakerProfile(name = name, gender = gender, embedding = copy, count = 1))
        }
        save(context, profiles)
    }

    private fun normalize(v: FloatArray) {
        var sum = 0f
        for (x in v) sum += x * x
        val len = sqrt(sum)
        if (len > 1e-6f) for (i in v.indices) v[i] /= len
    }
}

/**
 * Assigns each utterance to a speaker. Match order:
 * 1. a speaker already heard in this session (cosine >= [SESSION_THRESHOLD]),
 * 2. a remembered named profile (cosine >= [PROFILE_THRESHOLD]) -> reuse its name,
 * 3. a new speaker, labelled from the F0 guess (`女声 1`, `男声 1`, ...).
 */
class SpeakerRegistry(
    private val context: Context
) {
    private val profiles: List<SpeakerProfile> = SpeakerProfileStore.load(context)
    val speakers = mutableListOf<SessionSpeaker>()
    private var nextKey = 0
    private var last: SessionSpeaker? = null

    fun identify(embedding: FloatArray?, samples: FloatArray): SessionSpeaker {
        if (embedding == null || embedding.isEmpty()) {
            last?.let { return it }
            return newSpeaker(VoiceGender.UNKNOWN, FloatArray(0))
        }
        // 1. session speakers
        var best: SessionSpeaker? = null
        var bestSim = -1f
        for (s in speakers) {
            if (s.centroid.isEmpty() || s.centroid.size != embedding.size) continue
            val sim = cosine(s.centroid, embedding)
            if (sim > bestSim) {
                bestSim = sim
                best = s
            }
        }
        if (best != null && bestSim >= SESSION_THRESHOLD) {
            absorb(best, embedding)
            last = best
            return best
        }
        // 2. remembered profiles
        var bestProfile: SpeakerProfile? = null
        var bestProfileSim = -1f
        for (p in profiles) {
            if (p.embedding.isEmpty() || p.embedding.size != embedding.size) continue
            val sim = cosine(p.embedding, embedding)
            if (sim > bestProfileSim) {
                bestProfileSim = sim
                bestProfile = p
            }
        }
        if (bestProfile != null && bestProfileSim >= PROFILE_THRESHOLD) {
            val existing = speakers.firstOrNull { it.name == bestProfile.name }
            val spk = existing ?: newSpeaker(bestProfile.gender, embedding).also {
                it.name = bestProfile.name
            }
            absorb(spk, embedding)
            last = spk
            return spk
        }
        // 3. a new speaker
        val gender = VoiceGenderEstimator.estimate(samples)
        val spk = newSpeaker(gender, embedding)
        absorb(spk, embedding)
        last = spk
        return spk
    }

    private fun newSpeaker(gender: VoiceGender, embedding: FloatArray): SessionSpeaker {
        val used = (speakers.map { it.name } + profiles.map { it.name }).toSet()
        val prefix = gender.label
        var n = 1
        while ("$prefix $n" in used) n++
        val spk = SessionSpeaker(
            key = "s${nextKey++}",
            name = "$prefix $n",
            gender = gender,
            centroid = embedding.copyOf(),
            count = 0,
            embedding = embedding.copyOf()
        )
        speakers.add(spk)
        return spk
    }

    private fun absorb(spk: SessionSpeaker, embedding: FloatArray) {
        if (embedding.isEmpty()) return
        val n = spk.count
        if (n == 0 || spk.centroid.isEmpty() || spk.centroid.size != embedding.size) {
            spk.centroid = embedding.copyOf()
        } else {
            val c = spk.centroid
            val blended = FloatArray(c.size) { i -> (c[i] * n + embedding[i]) / (n + 1f) }
            normalize(blended)
            spk.centroid = blended
        }
        spk.embedding = spk.centroid.copyOf()
        spk.count = n + 1
    }

    fun snapshot(): List<MeetingSpeakerInfo> = speakers.map {
        MeetingSpeakerInfo(it.key, it.name, it.gender.key, it.embedding.copyOf())
    }

    companion object {
        private const val SESSION_THRESHOLD = 0.52f
        private const val PROFILE_THRESHOLD = 0.58f

        fun cosine(a: FloatArray, b: FloatArray): Float {
            if (a.size != b.size || a.isEmpty()) return -1f
            var dot = 0f
            var na = 0f
            var nb = 0f
            for (i in a.indices) {
                dot += a[i] * b[i]
                na += a[i] * a[i]
                nb += b[i] * b[i]
            }
            val denom = sqrt(na * nb)
            if (denom < 1e-6f) return -1f
            return dot / denom
        }

        private fun normalize(v: FloatArray) {
            var sum = 0f
            for (x in v) sum += x * x
            val len = sqrt(sum)
            if (len > 1e-6f) for (i in v.indices) v[i] /= len
        }
    }
}
