/*
 * Modified by the ArkUI Project on 2026-12-26 (Apache-2.0, see NOTICE):
 * constants for ArkAssistant's signature-protected AI gateway (mirrors
 * frameworks/base/packages/ArkAssistant/protocol/.../AiGatewayProtocol.java).
 */
package com.markleaf.notes.meeting

object AiGatewayProtocol {
    const val PACKAGE = "org.arkui.assistant"
    const val SERVICE = "$PACKAGE.AiGatewayService"
    const val ACTION = "$PACKAGE.action.AI_GATEWAY"
    const val PERMISSION = "$PACKAGE.permission.AI_GATEWAY"

    const val MSG_REQUEST = 1
    const val MSG_RESULT = 2
    const val MSG_ERROR = 3

    const val TASK_TRANSCRIPT_CORRECT = "transcript_correct"

    const val KEY_ID = "id"
    const val KEY_TASK = "task"
    const val KEY_PAYLOAD = "payload"
    const val KEY_CONTENT = "content"
    const val KEY_ERROR = "error"
    const val KEY_RETRYABLE = "retryable"
}
