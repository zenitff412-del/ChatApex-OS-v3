package com.chatapex.os.service

import android.app.*
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import com.chatapex.os.data.ApiConfigManager
import com.chatapex.os.voice.JarvisVoiceEngine
import kotlinx.coroutines.*

class JarvisBackgroundService : Service() {
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private lateinit var config: ApiConfigManager
    private lateinit var voiceEngine: JarvisVoiceEngine
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onCreate() {
        super.onCreate()
        config = ApiConfigManager(this)
        acquirePartialWakeLock()
        startForegroundNotification()

        voiceEngine = JarvisVoiceEngine(this, config) { transcript ->
            val lower = transcript.lowercase()
            if (lower.contains("apex") || lower.contains("jarvis")) {
                val command = lower
                    .replace("hey apex", "")
                    .replace("apex", "")
                    .replace("hey jarvis", "")
                    .replace("jarvis", "")
                    .trim()

                if (command.isBlank()) {
                    voiceEngine.speakChunk("Online and ready, sir.", flush = true)
                    restartFastLoop(delayMs = 900)
                } else {
                    serviceScope.launch {
                        voiceEngine.streamFastReply(command) {}
                        restartFastLoop(delayMs = 1200)
                    }
                }
            } else {
                restartFastLoop(delayMs = 150)
            }
        }

        if (config.alwaysActiveBg) {
            voiceEngine.startListening()
        }
    }

    private fun restartFastLoop(delayMs: Long) {
        if (!config.alwaysActiveBg) return
        serviceScope.launch {
            delay(delayMs)
            if (!voiceEngine.isListening.value && !voiceEngine.isSpeaking.value) {
                voiceEngine.startListening()
            }
        }
    }

    private fun acquirePartialWakeLock() {
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "ChatApex::JarvisCoreLock").apply {
            acquire(10 * 60 * 60 * 1000L)
        }
    }

    private fun startForegroundNotification() {
        val channelId = "chatapex_jarvis_core"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                channelId,
                "JARVIS Core Active",
                NotificationManager.IMPORTANCE_LOW
            )
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }

        val notification = NotificationCompat.Builder(this, channelId)
            .setContentTitle("CHATAPEX // JARVIS ONLINE")
            .setContentText("Wake-word listening active (Zero-Beep Mode)")
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setOngoing(true)
            .build()

        startForeground(101, notification)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        return START_STICKY
    }

    override fun onDestroy() {
        serviceScope.cancel()
        voiceEngine.destroy()
        if (wakeLock?.isHeld == true) wakeLock?.release()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
