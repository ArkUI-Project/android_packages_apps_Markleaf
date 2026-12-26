/*
 * Modified by the ArkUI Project on 2026-12-26 (Apache-2.0, see NOTICE):
 * client for ArkAssistant's signature-protected AI gateway. Markleaf holds no INTERNET
 * permission; chat requests leave the device only from ArkAssistant with its stored key.
 */
package com.markleaf.notes.meeting

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Message
import android.os.Messenger
import android.util.Log
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class AiGatewayClient(context: Context) {
    private val appContext = context.applicationContext

    sealed class Result {
        data class Ok(val content: String) : Result()
        data class Error(val message: String, val retryable: Boolean) : Result()
        object Unavailable : Result()
    }

    private class Await(val id: String) {
        val latch = CountDownLatch(1)
        @Volatile var content: String? = null
        @Volatile var error: String? = null
        @Volatile var retryable = false
    }

    private val replyThread = HandlerThread("ai-gateway-reply").apply { start() }
    private val replyMessenger = Messenger(Handler(replyThread.looper) { message ->
        onReply(message)
        true
    })

    private var messenger: Messenger? = null
    private var bound = false
    private var bindLatch: CountDownLatch? = null
    private var awaiting: Await? = null

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            messenger = service?.let { Messenger(it) }
            bindLatch?.countDown()
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            messenger = null
        }

        override fun onBindingDied(name: ComponentName?) {
            messenger = null
        }
    }

    private fun onReply(message: Message) {
        val await = awaiting ?: return
        val data = message.data ?: return
        val id = runCatching { data.getString(AiGatewayProtocol.KEY_ID) }.getOrNull() ?: return
        if (id != await.id) return
        when (message.what) {
            AiGatewayProtocol.MSG_RESULT ->
                await.content = runCatching { data.getString(AiGatewayProtocol.KEY_CONTENT) }.getOrNull()
            AiGatewayProtocol.MSG_ERROR -> {
                await.error = runCatching { data.getString(AiGatewayProtocol.KEY_ERROR) }.getOrNull()
                await.retryable = data.getBoolean(AiGatewayProtocol.KEY_RETRYABLE, false)
            }
            else -> return
        }
        await.latch.countDown()
    }

    private fun ensureBound(): Boolean {
        messenger?.let { return true }
        if (!bound) {
            val intent = Intent(AiGatewayProtocol.ACTION).apply {
                component = ComponentName(AiGatewayProtocol.PACKAGE, AiGatewayProtocol.SERVICE)
            }
            val latch = CountDownLatch(1)
            bindLatch = latch
            val accepted = runCatching {
                appContext.bindService(intent, connection, Context.BIND_AUTO_CREATE)
            }.getOrDefault(false)
            if (!accepted) {
                bindLatch = null
                return false
            }
            bound = true
        }
        val latch = bindLatch
        if (messenger == null && latch != null) {
            val signaled = runCatching { latch.await(BIND_TIMEOUT_MS, TimeUnit.MILLISECONDS) }.getOrDefault(false)
            if (!signaled) return false
        }
        return messenger != null
    }

    /** Blocking call, meant for the corrector's single background thread. */
    fun correct(payload: JSONObject): Result {
        if (!ensureBound()) return Result.Unavailable
        val target = messenger ?: return Result.Unavailable
        val id = UUID.randomUUID().toString()
        val await = Await(id)
        awaiting = await
        try {
            val data = Bundle().apply {
                putString(AiGatewayProtocol.KEY_ID, id)
                putString(AiGatewayProtocol.KEY_TASK, AiGatewayProtocol.TASK_TRANSCRIPT_CORRECT)
                putString(AiGatewayProtocol.KEY_PAYLOAD, payload.toString())
            }
            target.send(
                Message.obtain(null, AiGatewayProtocol.MSG_REQUEST).apply {
                    this.data = data
                    replyTo = replyMessenger
                }
            )
        } catch (t: Throwable) {
            awaiting = null
            messenger = null
            Log.w(TAG, "gateway send failed", t)
            return Result.Unavailable
        }
        val done = runCatching { await.latch.await(REPLY_TIMEOUT_MS, TimeUnit.MILLISECONDS) }.getOrDefault(false)
        awaiting = null
        if (!done) return Result.Error("AI 纠错超时", retryable = true)
        val content = await.content
        if (content != null) return Result.Ok(content)
        return Result.Error(await.error ?: "AI 纠错失败", await.retryable)
    }

    fun release() {
        awaiting = null
        bound = false
        messenger = null
        bindLatch = null
        runCatching { appContext.unbindService(connection) }
        runCatching { replyThread.quitSafely() }
    }

    companion object {
        private const val TAG = "MarkleafMeeting"
        private const val BIND_TIMEOUT_MS = 3_000L
        private const val REPLY_TIMEOUT_MS = 50_000L
    }
}
