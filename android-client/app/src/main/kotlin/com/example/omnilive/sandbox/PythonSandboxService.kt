package com.example.omnilive.sandbox

import android.app.Service
import android.content.Intent
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.Process
import com.chaquo.python.Python
import com.chaquo.python.android.AndroidPlatform
import java.util.concurrent.atomic.AtomicBoolean

/** Dedicated Python service process, using Android's standard Messenger transport. */
class PythonSandboxService : Service() {
    private val executionLock = Any()
    private lateinit var workerThread: HandlerThread
    private lateinit var messenger: Messenger
    private var python: Python? = null
    private val watchdogRunning = AtomicBoolean(false)
    private val watchdog = Handler(Looper.getMainLooper())
    private val timeoutRunnable = Runnable {
        if (watchdogRunning.get()) {
            if (com.example.omnilive.BuildConfig.DEBUG) android.util.Log.w("OmniSandbox", "Watchdog terminating process ${Process.myPid()}")
            Process.killProcess(Process.myPid())
        }
    }

    override fun onCreate() {
        super.onCreate()
        if (!Python.isStarted()) Python.start(AndroidPlatform(this))
        python = Python.getInstance()
        workerThread = HandlerThread("python-sandbox-worker").also { it.start() }
        messenger = Messenger(IncomingHandler(this, workerThread.looper))
    }

    override fun onBind(intent: Intent): IBinder = messenger.binder

    fun execute(source: String): String {
        watchdogRunning.set(true)
        watchdog.postDelayed(timeoutRunnable, WATCHDOG_MS)
        try {
            return synchronized(executionLock) {
                python!!.getModule("sandbox_bootstrap").callAttr("execute", source).toString()
            }
        } catch (error: Exception) {
            val message = org.json.JSONObject.quote(error.message ?: error::class.java.simpleName ?: "Python execution failed") as String
            return """{"ok":false,"error_type":"python_exception","error":$message}"""
        } finally {
            watchdogRunning.set(false)
            watchdog.removeCallbacks(timeoutRunnable)
        }
    }

    override fun onDestroy() {
        watchdog.removeCallbacks(timeoutRunnable)
        watchdogRunning.set(false)
        workerThread.quitSafely()
        // A cancelled script cannot keep a native Python worker alive after
        // Android has stopped this dedicated service process.
        Process.killProcess(Process.myPid())
        super.onDestroy()
    }

    private class IncomingHandler(private val service: PythonSandboxService, looper: Looper) : Handler(looper) {
        override fun handleMessage(message: Message) {
            val source = message.data.getString("code") ?: return
            val result = synchronized(service.executionLock) { service.execute(source) }
            message.replyTo?.send(Message.obtain(null, RESPONSE).also { it.data = android.os.Bundle().apply { putString("result", result) } })
        }
    }

    companion object {
        const val EXECUTE = 1
        const val RESPONSE = 2
        private const val WATCHDOG_MS = 10_000L
    }
}
