package com.example.omnilive.sandbox

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Message
import android.os.Messenger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

class PythonSandboxClient(private val context: Context) {
    private val json = Json { ignoreUnknownKeys = true }

    /** Uses Messenger/Handler to avoid custom Binder parcel contracts and to support timeouts. */
    suspend fun execute(source: String) = withContext(Dispatchers.IO) {
        require(source.isNotBlank()) { "script must not be empty" }
        require(source.toByteArray().size <= 65_536) { "script exceeds 64 KiB" }
        val binder = CompletableDeferred<IBinder>()
        val response = CompletableDeferred<JsonObject>()
        val started = System.nanoTime()
        val clientThread = HandlerThread("python-sandbox-client").also { it.start() }
        val clientMessenger = Messenger(Handler(clientThread.looper) { message ->
            val payload = message.data.getString("result")
            if (payload != null) response.complete(runCatching { json.parseToJsonElement(payload) as JsonObject }.getOrElse {
                buildJsonObject {
                    put("ok", false)
                    put("error_type", "sandbox_protocol_error")
                    put("error", "Invalid sandbox response")
                }
            })
            true
        })
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, service: IBinder) {
                binder.complete(service)
                runCatching {
                    Messenger(service).send(Message.obtain(null, PythonSandboxService.EXECUTE).also {
                        it.data = android.os.Bundle().apply { putString("code", source) }
                        it.replyTo = clientMessenger
                    })
                }.onFailure { if (!response.isCompleted) response.completeExceptionally(it) }
            }
            override fun onServiceDisconnected(name: ComponentName) {
                val error = IllegalStateException("Python sandbox disconnected")
                if (!binder.isCompleted) binder.completeExceptionally(error)
                if (!response.isCompleted) response.completeExceptionally(error)
            }
            override fun onBindingDied(name: ComponentName) {
                val error = IllegalStateException("Python sandbox crashed")
                if (!binder.isCompleted) binder.completeExceptionally(error)
                if (!response.isCompleted) response.completeExceptionally(error)
            }
            override fun onNullBinding(name: ComponentName) {
                val error = IllegalStateException("Python sandbox is unavailable")
                if (!binder.isCompleted) binder.completeExceptionally(error)
                if (!response.isCompleted) response.completeExceptionally(error)
            }
        }
        var bound = false
        try {
            val intent = Intent().setClassName(context.packageName, PythonSandboxService::class.java.name)
            bound = context.bindService(intent, connection, Context.BIND_AUTO_CREATE)
            require(bound) { "Python sandbox could not start" }
            withTimeout(15_000) { binder.await() }
            withTimeout(15_000) { response.await() }
        } catch (error: Exception) {
            buildJsonObject {
                put("ok", false)
                put("error_type", if (error is kotlinx.coroutines.TimeoutCancellationException) "sandbox_timeout" else "sandbox_error")
                put("error", error.message ?: "Python sandbox failed")
                put("stdout", "")
                put("stderr", "")
                put("duration_ms", (System.nanoTime() - started) / 1_000_000.0)
            }
        } finally {
            if (bound) context.unbindService(connection)
            clientThread.quitSafely()
        }
    }
}
