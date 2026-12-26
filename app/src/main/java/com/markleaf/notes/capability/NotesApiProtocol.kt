/*
 * Modified by the ArkUI Project on 2026-12-27 (Apache-2.0, see NOTICE):
 * constants for the signature-protected app capability bus mirrored from
 * frameworks/base/packages/ArkAssistant/protocol/.../AppCapabilityProtocol.java.
 */
package com.markleaf.notes.capability

object NotesApiProtocol {
    const val PERMISSION = "org.arkui.assistant.permission.APP_CAPABILITY"
    const val CALLER_PACKAGE = "org.arkui.assistant"
    const val ACTION = "com.markleaf.notes.action.NOTES_API"
    const val CAPABILITY_NOTES = "notes"

    const val MSG_CALL = 1
    const val MSG_RESULT = 2
    const val MSG_ERROR = 3

    const val KEY_ID = "id"
    const val KEY_CAPABILITY = "capability"
    const val KEY_METHOD = "method"
    const val KEY_ARGS = "args"
    const val KEY_RESULT = "result"
    const val KEY_ERROR = "error"

    const val MAX_ARGS_CHARS = 8192
    const val MAX_RESULT_CHARS = 16384
}
