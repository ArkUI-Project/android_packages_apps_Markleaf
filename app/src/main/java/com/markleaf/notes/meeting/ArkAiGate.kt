/*
 * Modified by the ArkUI Project on 2026-12-26 (Apache-2.0, see NOTICE):
 * reads ArkAssistant's master switch so the note app keeps only basic editing when ArkAI is off.
 */
package com.markleaf.notes.meeting

import android.content.Context
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext

/**
 * ArkAI's master switch, owned by ArkAssistant (its settings page writes
 * [ENABLED_KEY] through Settings.Secure, the same key ArkAssistant's
 * `ConfigStore.enabled` reads). When it is off — or the key was never set —
 * the note app keeps only basic note editing: the microphone entry, the heavy
 * on-device STT service and the ArkAI summary button are all removed.
 *
 * Reading a custom Settings.Secure key needs no permission, and ArkAssistant
 * always writes it with WRITE_SECURE_SETTINGS, so no IPC or shared file is needed.
 */
object ArkAiGate {
    /** Matches org.arkui.assistant.protocol.AssistantProtocol.ENABLED. */
    const val ENABLED_KEY = "arkui_assistant_enabled"

    fun isEnabled(context: Context): Boolean = runCatching {
        Settings.Secure.getInt(context.contentResolver, ENABLED_KEY, 0) == 1
    }.getOrDefault(false)
}

/**
 * Observed variant for Compose: refreshes when ArkAssistant toggles the switch
 * (Settings.Secure notifies on write) and on first composition of the screen.
 */
@Composable
fun rememberArkAiEnabled(): State<Boolean> {
    val context = LocalContext.current
    val enabled = remember { mutableStateOf(ArkAiGate.isEnabled(context)) }
    DisposableEffect(context) {
        val resolver = context.contentResolver
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                enabled.value = ArkAiGate.isEnabled(context)
            }
        }
        runCatching {
            resolver.registerContentObserver(
                Settings.Secure.getUriFor(ArkAiGate.ENABLED_KEY), false, observer
            )
        }
        onDispose {
            runCatching { resolver.unregisterContentObserver(observer) }
        }
    }
    return enabled
}
