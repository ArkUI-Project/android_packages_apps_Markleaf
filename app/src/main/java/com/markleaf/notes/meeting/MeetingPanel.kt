/*
 * Modified by the ArkUI Project on 2026-12-25 (Apache-2.0, see NOTICE):
 * bottom panel showing live on-device meeting transcription, stop/close and speaker rename.
 */
package com.markleaf.notes.meeting

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

@Composable
fun MeetingPanel(
    state: MeetingUiState,
    onStop: () -> Unit,
    onDismiss: () -> Unit,
    onRename: (oldName: String, newName: String, rememberVoice: Boolean) -> Unit,
    modifier: Modifier = Modifier
) {
    if (state.phase == MeetingPhase.IDLE) return

    var renameTarget by remember { mutableStateOf<String?>(null) }
    val preview = remember(state.segments, state.markdown) {
        val fromSegments = MeetingStore.markdownFrom(state.segments)
        fromSegments.ifEmpty { state.markdown }
    }
    val recording = state.phase == MeetingPhase.RECORDING
    var now by remember { mutableStateOf(System.currentTimeMillis()) }
    LaunchedEffect(recording, state.sessionId) {
        if (recording) {
            while (true) {
                now = System.currentTimeMillis()
                delay(500)
            }
        }
    }
    val scroll = rememberScrollState()
    LaunchedEffect(preview.length, state.partial) {
        scroll.animateScrollTo(scroll.maxValue)
    }

    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        tonalElevation = 4.dp,
        shadowElevation = 10.dp,
        color = MaterialTheme.colorScheme.surfaceContainerHigh
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 16.dp, vertical = 10.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (recording) {
                    Icon(
                        Icons.Default.Mic,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.error
                    )
                    Spacer(Modifier.width(8.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            "会议录音与本地转写",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold
                        )
                        val elapsed = if (state.proofreading) state.durationMs
                        else maxOf(now - state.startedAt, state.durationMs)
                        Text(
                            if (state.proofreading) "AI 整体校对中，请稍候…"
                            else "已录 ${MeetingStore.formatElapsed(elapsed)} · 实时转写中",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    FilledTonalButton(onClick = onStop, enabled = !state.proofreading) {
                        Text(if (state.proofreading) "校对中" else "停止")
                    }
                } else {
                    val failed = state.phase == MeetingPhase.ERROR
                    Icon(
                        if (failed) Icons.Default.Error else Icons.Default.CheckCircle,
                        contentDescription = null,
                        tint = if (failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
                    )
                    Spacer(Modifier.width(8.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            when {
                                failed -> "转写未完成"
                                state.imported -> "转写已写入笔记"
                                else -> "转写完成"
                            },
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            "时长 " + MeetingStore.formatElapsed(state.durationMs) +
                                if (state.speakers.isNotEmpty()) " · 说话人：" + state.speakers.joinToString("、") else "",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    TextButton(onClick = onDismiss) { Text("关闭") }
                }
            }

            if (preview.isNotEmpty() || (recording && state.partial.isNotBlank())) {
                Spacer(Modifier.height(6.dp))
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 150.dp)
                        .verticalScroll(scroll)
                ) {
                    Column {
                        if (preview.isNotEmpty()) {
                            Text(boldMarkdown(preview), style = MaterialTheme.typography.bodyMedium)
                        }
                        if (recording && state.partial.isNotBlank()) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                StreamingDots(color = MaterialTheme.colorScheme.primary)
                                Spacer(Modifier.width(6.dp))
                                SmoothStreamingText(
                                    target = state.partial,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.weight(1f)
                                )
                            }
                        }
                    }
                }
            }

            if (!recording && state.speakers.isNotEmpty()) {
                Spacer(Modifier.height(6.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        "改名 / 记住声音：",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    state.speakers.forEach { name ->
                        AssistChip(
                            onClick = { renameTarget = name },
                            label = { Text(name) }
                        )
                    }
                }
            }

            state.error?.let { message ->
                Spacer(Modifier.height(6.dp))
                Text(
                    message,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
            }
        }
    }

    renameTarget?.let { oldName ->
        RenameSpeakerDialog(
            oldName = oldName,
            onDismiss = { renameTarget = null },
            onConfirm = { newName, rememberVoice ->
                renameTarget = null
                onRename(oldName, newName, rememberVoice)
            }
        )
    }
}

/** Three-dot "typing" animation shown in front of the live streaming text. */
@Composable
private fun StreamingDots(color: Color) {
    val transition = rememberInfiniteTransition(label = "streamingDots")
    val phase by transition.animateFloat(
        initialValue = 0f,
        targetValue = 3f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 900, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "phase"
    )
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        repeat(3) { index ->
            val distance = (phase - index).let { d -> if (d < 0f) d + 3f else d }
            val dotAlpha = 0.25f + 0.75f * (1f - (distance / 1.4f)).coerceIn(0f, 1f)
            Box(
                modifier = Modifier
                    .size(4.dp)
                    .alpha(dotAlpha)
                    .background(color, CircleShape)
            )
        }
    }
}

/**
 * Reveals the live partial hypothesis character by character at a steady rate so updates
 * that arrive in ~400 ms chunks read as continuous typing instead of jumps. When the
 * recognizer revises earlier words, only the shared prefix is kept.
 */
@Composable
private fun SmoothStreamingText(
    target: String,
    style: TextStyle,
    color: Color,
    modifier: Modifier = Modifier
) {
    var shown by remember { mutableStateOf("") }
    LaunchedEffect(target) {
        if (target.isEmpty()) {
            shown = ""
            return@LaunchedEffect
        }
        var common = 0
        val maxCommon = minOf(shown.length, target.length)
        while (common < maxCommon && shown[common] == target[common]) common++
        shown = target.substring(0, common)
        if (common >= target.length) return@LaunchedEffect
        val startNanos = withFrameNanos { it }
        while (true) {
            val now = withFrameNanos { it }
            val elapsedSeconds = (now - startNanos) / 1_000_000_000f
            val reveal = (common + (elapsedSeconds * STREAM_REVEAL_CHARS_PER_SECOND).toInt())
                .coerceAtMost(target.length)
            if (reveal > shown.length) shown = target.substring(0, reveal)
            if (reveal >= target.length) break
        }
    }
    Text(shown, style = style, color = color, modifier = modifier)
}

private const val STREAM_REVEAL_CHARS_PER_SECOND = 45f

/** Renders the `**说话人**：内容` Markdown speaker prefix as bold text in the live preview. */
private fun boldMarkdown(text: String): AnnotatedString = buildAnnotatedString {
    var i = 0
    while (i < text.length) {
        val start = text.indexOf("**", i)
        if (start < 0) {
            append(text.substring(i))
            break
        }
        if (start > i) append(text.substring(i, start))
        val end = text.indexOf("**", start + 2)
        if (end < 0) {
            append(text.substring(start))
            break
        }
        withStyle(SpanStyle(fontWeight = FontWeight.Bold)) {
            append(text.substring(start + 2, end))
        }
        i = end + 2
    }
}

@Composable
private fun RenameSpeakerDialog(
    oldName: String,
    onDismiss: () -> Unit,
    onConfirm: (String, Boolean) -> Unit
) {
    var name by remember(oldName) { mutableStateOf("") }
    var rememberVoice by remember(oldName) { mutableStateOf(true) }
    val presets = listOf("中年女声", "青年女声", "中年男声", "青年男声")

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("给“" + oldName + "”改名") },
        text = {
            Column {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    singleLine = true,
                    label = { Text("新名字") },
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(8.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    presets.forEach { preset ->
                        AssistChip(onClick = { name = preset }, label = { Text(preset) })
                    }
                }
                Spacer(Modifier.height(4.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = rememberVoice, onCheckedChange = { rememberVoice = it })
                    Text(
                        "记住这个声音（以后自动识别）",
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = name.isNotBlank(),
                onClick = { onConfirm(name.trim(), rememberVoice) }
            ) { Text("确定") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        }
    )
}
