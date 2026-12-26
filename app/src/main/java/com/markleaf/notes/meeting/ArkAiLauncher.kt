/*
 * Modified by the ArkUI Project on 2026-12-26 (Apache-2.0, see NOTICE):
 * hands a finished meeting note to ArkAssistant's assistant overlay for summarising.
 */
package com.markleaf.notes.meeting

import android.content.Context
import android.content.Intent

/** Opens ArkAI with the note text followed by [SUMMARY_INSTRUCTION] as the prompt. */
object ArkAiLauncher {
    const val PACKAGE = "org.arkui.assistant"
    const val SEND_ACTIVITY = "$PACKAGE.AssistantSendActivity"
    const val EXTRA_PROMPT = "prompt"
    const val SUMMARY_INSTRUCTION = "请总结这份录音转写"
    /** Matches AssistantSendActivity.MAX_PROMPT_CHARS; keeps the instruction at the end. */
    const val MAX_PROMPT_CHARS = 16000

    fun summarize(context: Context, noteText: String): Boolean {
        val body = noteText.trim()
        val tail = "\n\n" + SUMMARY_INSTRUCTION
        val separator = "\n……（略）……\n"
        val room = (MAX_PROMPT_CHARS - tail.length).coerceAtLeast(0)
        val fitted = if (body.length <= room) {
            body
        } else {
            // Keep the beginning and the end of a long note so the instruction stays intact.
            val content = (room - separator.length).coerceAtLeast(1)
            val head = content * 2 / 3
            val rest = content - head
            body.take(head) + separator + (if (rest > 0) body.takeLast(rest) else "")
        }
        val prompt = fitted + tail
        val intent = Intent().apply {
            setClassName(PACKAGE, SEND_ACTIVITY)
            putExtra(EXTRA_PROMPT, prompt)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)
        }
        return runCatching {
            context.startActivity(intent)
            true
        }.getOrDefault(false)
    }
}
