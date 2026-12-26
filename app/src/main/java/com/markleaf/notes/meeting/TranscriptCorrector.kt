/*
 * Modified by the ArkUI Project on 2026-12-26 (Apache-2.0, see NOTICE):
 * LLM transcript correction and final paragraph merging through ArkAssistant's AI gateway.
 */
package com.markleaf.notes.meeting

import android.content.Context
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * LLM post-processing policy for live meetings (requests go to ArkAssistant's AI gateway):
 *  1. while recording: the current turn is corrected once it lasts [CUT_MS] (30 s), and
 *     the tail is finished when recording stops;
 *  2. after stop: the whole transcript is proofread once more from start to end, every
 *     segment included;
 *  3. after the proofread: one more pass asks the LLM to merge the fragmented utterances
 *     into coherent paragraphs by context (all speech is labelled 讲述人).
 *
 * Network requests run on one background thread; every mutation of the transcript list
 * happens on the caller's (transcription worker) thread inside [tick]. Corrected segments
 * keep their STT output in [MeetingSegment.originalText].
 */
class TranscriptCorrector(
    context: Context,
    private val onWorkDone: () -> Unit
) {
    private val gateway = AiGatewayClient(context)
    private val executor: ExecutorService = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "meeting-correct").apply { isDaemon = true }
    }
    private val completed = ConcurrentLinkedQueue<JobResult>()

    private enum class JobKind { TURN, PROOFREAD, MERGE }

    private data class JobSpec(
        val id: Long,
        val kind: JobKind,
        val startIndex: Int,
        val originals: List<MeetingSegment>,
        val before: String,
        val mergeText: String = ""
    )

    private data class JobResult(
        val spec: JobSpec,
        val texts: List<String?>?,
        val paragraphs: List<String>?,
        val error: String?,
        val unavailable: Boolean,
        val retryable: Boolean
    )

    private var cursor = 0
    private var inFlight: JobSpec? = null
    private var disabled = false
    private var attempts = 0
    private var retryAfterNanos = 0L
    private var consecutiveFailures = 0
    private var nextJobId = 1L

    // Overall proofread after stop: every segment is sent once more from index 0.
    private var fullPassActive = false
    private var fullPassDone = false
    private var fullIndex = 0

    // Final merge pass: fragmented segments -> coherent paragraphs (by context).
    private var mergeActive = false
    private var mergeDone = false
    private var mergeChunks: List<String> = emptyList()
    private var mergeIndex = 0
    private var mergeFailed = false
    private val mergeParagraphs = ArrayList<String>()

    /** Worker thread only: applies finished corrections, then starts the next batch when idle. */
    fun tick(segments: MutableList<MeetingSegment>, finished: Boolean): Boolean {
        val changed = drainCompleted(segments)
        if (disabled || inFlight != null) return changed
        if (System.nanoTime() < retryAfterNanos) return changed

        if (!finished) {
            if (fullPassDone) return changed
            val range = pickBatch(segments, finished) ?: return changed
            startTurnJob(segments, range)
            return changed
        }

        if (!fullPassDone) {
            // Tail of the last turn first, then the full-transcript proofread.
            if (cursor < segments.size) {
                pickBatch(segments, finished = true)?.let { startTurnJob(segments, it) }
                return changed
            }
            if (!fullPassActive) {
                if (segments.isEmpty()) {
                    fullPassDone = true
                    mergeDone = true
                    return changed
                }
                fullPassActive = true
                fullIndex = 0
                attempts = 0
                retryAfterNanos = 0L
            }
            if (fullIndex >= segments.size) {
                fullPassActive = false
                fullPassDone = true
                return changed
            }
            startProofreadJob(segments)
            return changed
        }

        if (mergeDone) return changed

        if (!mergeActive) {
            mergeChunks = buildMergeChunks(segments)
            mergeIndex = 0
            mergeParagraphs.clear()
            mergeFailed = false
            mergeActive = true
            attempts = 0
            retryAfterNanos = 0L
        }
        if (mergeFailed || mergeChunks.isEmpty()) {
            mergeActive = false
            mergeDone = true
            return changed
        }
        if (mergeIndex >= mergeChunks.size) {
            val applied = applyMerge(segments)
            mergeActive = false
            mergeDone = true
            return changed || applied
        }
        startMergeJob(mergeChunks[mergeIndex])
        return changed
    }

    /** True when nothing is pending (tail, proofread and merge finished) or correction is off. */
    fun isIdle(segments: List<MeetingSegment>): Boolean =
        disabled || (inFlight == null && completed.isEmpty() && cursor >= segments.size &&
            fullPassDone && mergeDone)

    fun release() {
        runCatching { executor.shutdownNow() }
        runCatching { gateway.release() }
    }

    /**
     * Next batch of segments to correct, always starting at [cursor]: the contiguous run of
     * the same speaker. It is ready when that turn is over (another speaker follows, or
     * recording finished) or when the run has already lasted [CUT_MS].
     */
    private fun pickBatch(segments: List<MeetingSegment>, finished: Boolean): IntRange? {
        if (cursor >= segments.size) return null
        val speaker = segments[cursor].speakerKey
        var end = cursor
        while (end < segments.size && segments[end].speakerKey == speaker) end++
        val closed = end < segments.size || finished
        val duration = segments[end - 1].endMs - segments[cursor].startMs
        return if (closed || duration >= CUT_MS) IntRange(cursor, end - 1) else null
    }

    /** Chunk for the overall proofread: in order, bounded by characters and segment count. */
    private fun pickFullBatch(segments: List<MeetingSegment>): IntRange {
        var end = fullIndex
        var chars = 0
        while (end < segments.size && end - fullIndex < MAX_FULL_SEGMENTS) {
            val length = segments[end].text.length
            if (end > fullIndex && chars + length > FULL_CHUNK_CHARS) break
            chars += length
            end++
        }
        if (end == fullIndex) end = fullIndex + 1
        return IntRange(fullIndex, end - 1)
    }

    private fun startTurnJob(segments: List<MeetingSegment>, range: IntRange) {
        val originals = range.map { segments[it] }
        val before = buildContext(segments, range.first)
        val spec = JobSpec(nextJobId++, JobKind.TURN, range.first, originals, before)
        submit(spec, correctionPayload(before, range.first, originals))
    }

    private fun startProofreadJob(segments: List<MeetingSegment>) {
        val range = pickFullBatch(segments)
        val originals = range.map { segments[it] }
        val before = buildContext(segments, range.first)
        val spec = JobSpec(nextJobId++, JobKind.PROOFREAD, range.first, originals, before)
        submit(spec, correctionPayload(before, range.first, originals))
    }

    private fun correctionPayload(context: String, startIndex: Int, originals: List<MeetingSegment>): JSONObject =
        JSONObject().apply {
            put("context", context)
            val arr = JSONArray()
            originals.forEachIndexed { i, seg ->
                arr.put(
                    JSONObject()
                        .put("id", (startIndex + i).toString())
                        .put("speaker", seg.speaker)
                        .put("text", seg.text)
                )
            }
            put("segments", arr)
        }

    private fun startMergeJob(chunk: String) {
        val spec = JobSpec(nextJobId++, JobKind.MERGE, mergeIndex, emptyList(), "", mergeText = chunk)
        val payload = JSONObject().apply {
            put("mode", "merge")
            put("text", chunk)
        }
        submit(spec, payload)
    }

    private fun submit(spec: JobSpec, payload: JSONObject) {
        inFlight = spec
        executor.execute {
            val result = runJob(spec, payload)
            completed.add(result)
            runCatching { onWorkDone() }
        }
    }

    private fun runJob(spec: JobSpec, payload: JSONObject): JobResult =
        when (val result = gateway.correct(payload)) {
            is AiGatewayClient.Result.Ok -> {
                if (spec.kind == JobKind.MERGE) {
                    val paragraphs = parseMerge(result.content, spec.mergeText)
                    if (paragraphs == null) {
                        Log.w(TAG, "unusable AI merge: ${result.content.take(120)}")
                        JobResult(spec, null, null, "AI 返回格式无效", unavailable = false, retryable = true)
                    } else {
                        JobResult(spec, null, paragraphs, null, unavailable = false, retryable = false)
                    }
                } else {
                    val texts = parseAndValidate(result.content, spec)
                    if (texts == null) {
                        Log.w(TAG, "unusable AI response: ${result.content.take(120)}")
                        JobResult(spec, null, null, "AI 返回格式无效", unavailable = false, retryable = true)
                    } else {
                        JobResult(spec, texts, null, null, unavailable = false, retryable = false)
                    }
                }
            }
            is AiGatewayClient.Result.Error ->
                JobResult(spec, null, null, result.message, unavailable = false, retryable = result.retryable)
            AiGatewayClient.Result.Unavailable ->
                JobResult(spec, null, null, "未找到 ArkAI 在线服务", unavailable = true, retryable = false)
        }

    private fun drainCompleted(segments: MutableList<MeetingSegment>): Boolean {
        var changed = false
        while (true) {
            val result = completed.poll() ?: break
            val current = inFlight ?: continue
            if (result.spec.id != current.id) continue
            inFlight = null
            if (result.spec.kind == JobKind.MERGE) {
                when {
                    result.unavailable -> {
                        disabled = true
                        Log.i(TAG, "LLM correction off for this session: ${result.error}")
                    }
                    result.paragraphs != null -> {
                        attempts = 0
                        consecutiveFailures = 0
                        mergeParagraphs.addAll(result.paragraphs)
                        mergeIndex++
                        Log.i(TAG, "merged chunk ${result.spec.startIndex} -> ${result.paragraphs.size} paragraph(s)")
                    }
                    else -> {
                        if (result.retryable && attempts < MAX_RETRIES) {
                            attempts++
                            retryAfterNanos = System.nanoTime() + RETRY_DELAY_NANOS
                        } else {
                            attempts = 0
                            mergeFailed = true
                            consecutiveFailures++
                            Log.w(TAG, "merge failed: ${result.error}; keeping segmented text")
                            if (!result.retryable || consecutiveFailures >= MAX_CONSECUTIVE_FAILURES) {
                                disabled = true
                            }
                        }
                    }
                }
                continue
            }
            val end = result.spec.startIndex + result.spec.originals.size
            val tag = if (result.spec.kind == JobKind.PROOFREAD) "proofread" else "corrected"
            when {
                result.unavailable -> {
                    disabled = true
                    Log.i(TAG, "LLM correction off for this session: ${result.error}")
                }
                result.texts != null -> {
                    attempts = 0
                    consecutiveFailures = 0
                    var applied = 0
                    for ((i, original) in result.spec.originals.withIndex()) {
                        val index = result.spec.startIndex + i
                        val text = result.texts[i] ?: continue
                        if (index !in segments.indices) continue
                        val segment = segments[index]
                        if (segment.text != original.text) continue
                        val firstOriginal = if (segment.corrected) {
                            segment.originalText ?: segment.text
                        } else {
                            segment.text
                        }
                        segments[index] = segment.copy(
                            text = text,
                            corrected = true,
                            originalText = firstOriginal
                        )
                        applied++
                    }
                    if (applied > 0) changed = true
                    advance(result.spec, end)
                    Log.i(TAG, "$tag [${result.spec.startIndex}..${end - 1}] applied=$applied")
                }
                else -> {
                    if (result.retryable && attempts < MAX_RETRIES) {
                        attempts++
                        retryAfterNanos = System.nanoTime() + RETRY_DELAY_NANOS
                    } else {
                        attempts = 0
                        advance(result.spec, end)
                        consecutiveFailures++
                        if (!result.retryable || consecutiveFailures >= MAX_CONSECUTIVE_FAILURES) {
                            disabled = true
                        }
                    }
                    Log.w(TAG, "$tag failed [${result.spec.startIndex}..${end - 1}]: ${result.error}")
                }
            }
        }
        return changed
    }

    private fun advance(spec: JobSpec, end: Int) {
        if (spec.kind == JobKind.PROOFREAD) fullIndex = maxOf(fullIndex, end) else cursor = maxOf(cursor, end)
    }

    /** Up to two preceding turns, for pronoun/term disambiguation only. */
    private fun buildContext(segments: List<MeetingSegment>, before: Int): String {
        if (before <= 0) return ""
        val sb = StringBuilder()
        for (i in maxOf(0, before - 2) until before) {
            val text = segments[i].text.trim()
            if (text.isEmpty()) continue
            if (sb.isNotEmpty()) sb.append(' ')
            sb.append(segments[i].speaker).append("：").append(text.take(160))
        }
        return sb.toString().takeLast(400)
    }

    /** Returns per-segment replacements; null entries keep the original text. */
    private fun parseAndValidate(content: String, spec: JobSpec): List<String?>? {
        val json = extractJson(content) ?: return null
        val arr = runCatching { JSONObject(json).getJSONArray("segments") }.getOrNull() ?: return null
        val expected = (spec.startIndex until spec.startIndex + spec.originals.size).map { it.toString() }.toSet()
        val byId = HashMap<String, String>()
        for (i in 0 until arr.length()) {
            val item = arr.optJSONObject(i) ?: continue
            val id = item.optString("id").trim()
            val text = item.optString("text").trim()
            if (id in expected && text.isNotEmpty()) byId[id] = text
        }
        if (byId.isEmpty()) return null
        val out = arrayOfNulls<String>(spec.originals.size)
        for ((i, segment) in spec.originals.withIndex()) {
            val candidate = byId[(spec.startIndex + i).toString()] ?: continue
            if (acceptable(segment.text, candidate)) out[i] = candidate
        }
        return out.toList()
    }

    /** Conservative guard: a correction must stay close to what was actually spoken. */
    private fun acceptable(original: String, candidate: String): Boolean {
        if (candidate.isEmpty() || candidate == original) return false
        val ratio = candidate.length.toFloat() / original.length.coerceAtLeast(1)
        if (ratio < 0.55f || ratio > 1.6f) return false
        if (numbers(original) != numbers(candidate)) return false
        val distance = editDistance(original, candidate)
        return distance <= maxOf(2, (original.length * 0.45f).toInt())
    }

    // ---- final merge pass: fragmented utterances -> coherent paragraphs ----

    private fun buildMergeChunks(segments: List<MeetingSegment>): List<String> {
        val out = ArrayList<String>()
        val sb = StringBuilder()
        for (seg in segments) {
            val t = seg.text.trim()
            if (t.isEmpty()) continue
            if (sb.isNotEmpty() && sb.length + t.length + 1 > MERGE_CHUNK_CHARS) {
                out.add(sb.toString())
                sb.setLength(0)
            }
            if (sb.isNotEmpty()) sb.append('\n')
            sb.append(t)
        }
        if (sb.isNotEmpty()) out.add(sb.toString())
        return out
    }

    private fun parseMerge(content: String, input: String): List<String>? {
        val json = extractJson(content) ?: return null
        val arr = runCatching { JSONObject(json).getJSONArray("paragraphs") }.getOrNull() ?: return null
        val paragraphs = ArrayList<String>()
        for (i in 0 until arr.length()) {
            val p = arr.optString(i).trim()
            if (p.isNotEmpty()) paragraphs.add(p)
        }
        if (paragraphs.isEmpty()) return null
        val compactIn = WHITESPACE.replace(input, "")
        val compactOut = WHITESPACE.replace(paragraphs.joinToString(""), "")
        if (compactIn.isEmpty()) return null
        val ratio = compactOut.length.toFloat() / compactIn.length
        if (ratio < 0.6f || ratio > 1.25f) return null
        if (numbers(input) != numbers(compactOut)) return null
        return paragraphs
    }

    private fun applyMerge(segments: MutableList<MeetingSegment>): Boolean {
        val paragraphs = mergeParagraphs.map { it.trim() }.filter { it.isNotEmpty() }
        if (paragraphs.isEmpty() || segments.isEmpty()) return false
        val start = segments.first().startMs
        val end = segments.last().endMs
        val total = paragraphs.sumOf { it.length }.coerceAtLeast(1)
        var acc = 0
        val out = ArrayList<MeetingSegment>(paragraphs.size)
        for (p in paragraphs) {
            val a = start + (end - start) * acc / total
            acc += p.length
            val b = maxOf(a, start + (end - start) * acc / total)
            out.add(
                MeetingSegment(
                    startMs = a,
                    endMs = b,
                    speakerKey = MeetingStore.SPEAKER_KEY,
                    speaker = MeetingStore.SPEAKER_LABEL,
                    text = p,
                    corrected = true,
                    originalText = null
                )
            )
        }
        segments.clear()
        segments.addAll(out)
        Log.i(TAG, "merged transcript into ${out.size} paragraph(s) from ${paragraphs.sumOf { it.length }} chars")
        return true
    }

    private fun numbers(text: String): String =
        NUMBER.findAll(text).joinToString(",") { it.value }

    private fun extractJson(raw: String): String? {
        var text = raw.trim()
        if (text.startsWith("```")) {
            text = text.removePrefix("```json").removePrefix("```JSON").removePrefix("```")
            val fence = text.lastIndexOf("```")
            if (fence >= 0) text = text.substring(0, fence)
            text = text.trim()
        }
        val start = text.indexOf('{')
        val end = text.lastIndexOf('}')
        if (start < 0 || end <= start) return null
        return text.substring(start, end + 1)
    }

    private fun editDistance(a: String, b: String): Int {
        var previous = IntArray(b.length + 1) { it }
        var current = IntArray(b.length + 1)
        for (i in 1..a.length) {
            current[0] = i
            for (j in 1..b.length) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                current[j] = minOf(previous[j] + 1, current[j - 1] + 1, previous[j - 1] + cost)
            }
            val swap = previous
            previous = current
            current = swap
        }
        return previous[b.length]
    }

    companion object {
        private const val TAG = "MarkleafMeeting"
        private const val CUT_MS = 30_000L
        private const val MAX_RETRIES = 2
        private const val RETRY_DELAY_NANOS = 2_000_000_000L
        private const val MAX_CONSECUTIVE_FAILURES = 3
        private const val FULL_CHUNK_CHARS = 1000
        private const val MAX_FULL_SEGMENTS = 20
        private const val MERGE_CHUNK_CHARS = 3500
        private val NUMBER = Regex("\\d+(?:[.,]\\d+)*")
        private val WHITESPACE = Regex("\\s+")
    }
}
