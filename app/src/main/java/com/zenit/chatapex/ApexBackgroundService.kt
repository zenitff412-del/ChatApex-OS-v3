package com.zenit.chatapex

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.ImageReader
import android.media.MediaRecorder
import android.media.ToneGenerator
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.util.Base64
import android.util.DisplayMetrics
import android.view.WindowManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import java.io.ByteArrayOutputStream
import kotlin.concurrent.thread
import kotlin.math.sqrt

class ApexBackgroundService : Service() {

    companion object {
        const val CHANNEL_ID = "chatapex_os_core"
        const val NOTIFICATION_ID = 7001

        const val ACTION_START = "com.zenit.chatapex.ACTION_START_BG"
        const val ACTION_STOP = "com.zenit.chatapex.ACTION_STOP_BG"
        const val ACTION_UPDATE_WAKE_WORD = "com.zenit.chatapex.ACTION_UPDATE_WAKE_WORD"
        const val ACTION_WAKE_WORD_DETECTED = "com.zenit.chatapex.ACTION_WAKE_WORD_DETECTED"
        const val ACTION_START_SCREEN_PROJECTION = "com.zenit.chatapex.ACTION_START_SCREEN_PROJECTION"
        const val ACTION_STOP_SCREEN_PROJECTION = "com.zenit.chatapex.ACTION_STOP_SCREEN_PROJECTION"

        const val EXTRA_WAKE_WORD_ENABLED = "wake_word_enabled"
        const val EXTRA_RESULT_CODE = "mp_result_code"
        const val EXTRA_RESULT_DATA = "mp_result_data"

        const val PREFS_NAME = "chatapex_prefs"
        const val KEY_BG_ENABLED = "bg_service_enabled"
        const val KEY_WAKE_WORD_ENABLED = "wake_word_enabled"
        const val KEY_OVERLAY_ON_WAKE = "overlay_on_wake_enabled"

        @Volatile var instance: ApexBackgroundService? = null
        @Volatile var isRunning: Boolean = false
        @Volatile var isForegroundMicActive: Boolean = false
        @Volatile var isScreenShareActive: Boolean = false
        @Volatile var latestScreenFrameBase64: String? = null
    }

    private val handler = Handler(Looper.getMainLooper())
    private var wakeLock: PowerManager.WakeLock? = null

    // VAD-Gated Wake Word Engine (SpeechRecognizer ONLY fires when speech energy > threshold!)
    @Volatile private var wakeWordEnabled = false
    @Volatile private var vadRunning = false
    @Volatile private var isCheckingWakeSpeech = false
    private var audioRecord: AudioRecord? = null
    private var wakeRecognizer: SpeechRecognizer? = null
    private var lastWakeTriggerMs = 0L

    // MediaProjection Live Screen Share
    private var mediaProjection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null

    private val wakeTriggers = listOf(
        "hey apex", "ok apex", "okay apex", "hi apex", "hello apex",
        "hey a packs", "a pex", "hey epics", "apex",
        "हे एपेक्स", "ओके एपेक्स", "एपेक्स", "अपेक्स"
    )

    override fun onCreate() {
        super.onCreate()
        instance = this
        isRunning = true
        createNotificationChannel()
        val prefs = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        wakeWordEnabled = prefs.getBoolean(KEY_WAKE_WORD_ENABLED, false)
        acquirePartialWakeLock()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopScreenProjection()
                stopWakeWordEngine()
                releaseWakeLock()
                isRunning = false
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_UPDATE_WAKE_WORD -> {
                wakeWordEnabled = intent.getBooleanExtra(EXTRA_WAKE_WORD_ENABLED, wakeWordEnabled)
                getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                    .edit().putBoolean(KEY_WAKE_WORD_ENABLED, wakeWordEnabled).apply()
            }
            ACTION_START_SCREEN_PROJECTION -> {
                val resCode = intent.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED)
                val resData: Intent? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
                } else {
                    @Suppress("DEPRECATION") intent.getParcelableExtra(EXTRA_RESULT_DATA)
                }
                startAsForeground(includeMediaProjection = true)
                if (resCode == Activity.RESULT_OK && resData != null) startScreenProjection(resCode, resData)
                return START_STICKY
            }
            ACTION_STOP_SCREEN_PROJECTION -> stopScreenProjection()
        }

        startAsForeground(includeMediaProjection = isScreenShareActive)
        if (wakeWordEnabled) startVadWakeMonitor() else stopWakeWordEngine()
        return START_STICKY
    }

    override fun onDestroy() {
        stopScreenProjection()
        stopWakeWordEngine()
        releaseWakeLock()
        isRunning = false
        instance = null
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun acquirePartialWakeLock() {
        try {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "ChatApexOS::CoreEngineLock").apply {
                setReferenceCounted(false)
                acquire(6 * 60 * 60 * 1000L)
            }
        } catch (_: Exception) {}
    }

    private fun releaseWakeLock() {
        try { if (wakeLock?.isHeld == true) wakeLock?.release() } catch (_: Exception) {}
        wakeLock = null
    }

    private fun startAsForeground(includeMediaProjection: Boolean) {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        val pi = PendingIntent.getActivity(this, 0, openIntent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

        val overlayIntent = Intent(this, ApexOverlayService::class.java).apply {
            action = ApexOverlayService.ACTION_SHOW
            putExtra(ApexOverlayService.EXTRA_STATUS, "ChatApex OS Ready")
            putExtra(ApexOverlayService.EXTRA_TRANSCRIPT, "Tap Ask Apex or Screen Share")
        }
        val overlayPi = PendingIntent.getService(this, 1, overlayIntent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

        val statusText = when {
            includeMediaProjection -> "Live Screen Share & Automation Active"
            wakeWordEnabled -> "\"Hey Apex\" Smart VAD Wake Word Ready"
            else -> "Always-Active Background Engine Running"
        }

        val notification: Notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("ChatApex OS Active")
            .setContentText(statusText)
            .setSmallIcon(R.drawable.ic_apex_notification)
            .setContentIntent(pi)
            .addAction(R.drawable.ic_apex_notification, "Overlay", overlayPi)
            .setOngoing(true)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()

        val hasMic = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            var fgsType = ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            if (hasMic && wakeWordEnabled) fgsType = fgsType or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            if (includeMediaProjection) fgsType = fgsType or ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
            startForeground(NOTIFICATION_ID, notification, fgsType)
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            var fgsType = 0
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && hasMic && wakeWordEnabled) fgsType = fgsType or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            if (includeMediaProjection) fgsType = fgsType or ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
            if (fgsType != 0) startForeground(NOTIFICATION_ID, notification, fgsType) else startForeground(NOTIFICATION_ID, notification)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(CHANNEL_ID, "ChatApex OS Background Engine", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Keeps ChatApex OS wake-word, screen share, and automation active"
                setShowBadge(false)
            }
            getSystemService(NotificationManager::class.java)?.createNotificationChannel(channel)
        }
    }

    // -------------------------------------------------------------------------
    // Live Screen Share (MediaProjection)
    // -------------------------------------------------------------------------

    private fun startScreenProjection(resultCode: Int, data: Intent) {
        stopScreenProjection()
        try {
            val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            val projection = mpm.getMediaProjection(resultCode, data) ?: return
            mediaProjection = projection
            val (rawW, rawH, dpi) = getScreenMetrics()
            val scale = minOf(1f, 720f / maxOf(rawW, rawH))
            val w = (rawW * scale).toInt().coerceAtLeast(360)
            val h = (rawH * scale).toInt().coerceAtLeast(360)
            imageReader = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 2)
            virtualDisplay = projection.createVirtualDisplay(
                "ChatApexScreenShare", w, h, dpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                imageReader?.surface, null, handler
            )
            isScreenShareActive = true
            handler.postDelayed({ captureProjectionFrameBase64() }, 450L)
        } catch (_: Exception) {
            isScreenShareActive = false
        }
    }

    fun captureProjectionFrameBase64(): String? {
        val reader = imageReader ?: return latestScreenFrameBase64
        var image: android.media.Image? = null
        return try {
            image = reader.acquireLatestImage() ?: return latestScreenFrameBase64
            val plane = image.planes[0]
            val pixelStride = plane.pixelStride
            val rowPadding = plane.rowStride - pixelStride * image.width
            val rawBmp = Bitmap.createBitmap(image.width + rowPadding / pixelStride, image.height, Bitmap.Config.ARGB_8888)
            rawBmp.copyPixelsFromBuffer(plane.buffer)
            val cropped = Bitmap.createBitmap(rawBmp, 0, 0, image.width, image.height)
            rawBmp.recycle()
            val baos = ByteArrayOutputStream()
            cropped.compress(Bitmap.CompressFormat.JPEG, 70, baos)
            cropped.recycle()
            val b64 = Base64.encodeToString(baos.toByteArray(), Base64.NO_WRAP)
            latestScreenFrameBase64 = b64
            b64
        } catch (_: Exception) {
            latestScreenFrameBase64
        } finally {
            try { image?.close() } catch (_: Exception) {}
        }
    }

    private fun stopScreenProjection() {
        isScreenShareActive = false
        latestScreenFrameBase64 = null
        try { virtualDisplay?.release() } catch (_: Exception) {}
        try { imageReader?.close() } catch (_: Exception) {}
        try { mediaProjection?.stop() } catch (_: Exception) {}
        virtualDisplay = null; imageReader = null; mediaProjection = null
    }

    @Suppress("DEPRECATION")
    private fun getScreenMetrics(): Triple<Int, Int, Int> {
        val wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val dm = DisplayMetrics()
        wm.defaultDisplay.getRealMetrics(dm)
        return Triple(dm.widthPixels, dm.heightPixels, dm.densityDpi)
    }

    // -------------------------------------------------------------------------
    // Smart VAD-Gated Wake Word Engine (ZERO Constant Mic On/Off Beeping!)
    // -------------------------------------------------------------------------

    @SuppressLint("MissingPermission")
    private fun startVadWakeMonitor() {
        if (vadRunning || !wakeWordEnabled) return
        val hasMic = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        if (!hasMic) return

        vadRunning = true
        thread(start = true, name = "ApexVadMonitor") {
            val sampleRate = 16000
            val minBuf = AudioRecord.getMinBufferSize(sampleRate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            val bufSize = maxOf(minBuf, 2048)
            val buffer = ShortArray(bufSize / 2)

            while (vadRunning && wakeWordEnabled) {
                if (isForegroundMicActive || isCheckingWakeSpeech || System.currentTimeMillis() - lastWakeTriggerMs < 5000L) {
                    releaseAudioRecord()
                    try { Thread.sleep(450L) } catch (_: InterruptedException) { break }
                    continue
                }

                try {
                    if (audioRecord == null) {
                        audioRecord = AudioRecord(
                            MediaRecorder.AudioSource.VOICE_RECOGNITION,
                            sampleRate,
                            AudioFormat.CHANNEL_IN_MONO,
                            AudioFormat.ENCODING_PCM_16BIT,
                            bufSize
                        )
                        if (audioRecord?.state == AudioRecord.STATE_INITIALIZED) {
                            audioRecord?.startRecording()
                        } else {
                            releaseAudioRecord()
                            Thread.sleep(1500L)
                            continue
                        }
                    }

                    val read = audioRecord?.read(buffer, 0, buffer.size) ?: 0
                    if (read > 0) {
                        var sum = 0.0
                        for (i in 0 until read) sum += (buffer[i] * buffer[i]).toDouble()
                        val rms = sqrt(sum / read)
                        // Trigger SpeechRecognizer ONLY when real speech energy is detected (threshold ~1600)
                        if (rms > 1600.0 && !isForegroundMicActive && !isCheckingWakeSpeech) {
                            releaseAudioRecord()
                            isCheckingWakeSpeech = true
                            handler.post { runSingleWakeRecognitionPass() }
                        }
                    }
                } catch (_: Exception) {
                    releaseAudioRecord()
                    try { Thread.sleep(1500L) } catch (_: InterruptedException) { break }
                }
            }
            releaseAudioRecord()
        }
    }

    private fun releaseAudioRecord() {
        try {
            audioRecord?.stop()
            audioRecord?.release()
        } catch (_: Exception) {}
        audioRecord = null
    }

    private fun runSingleWakeRecognitionPass() {
        if (!wakeWordEnabled || isForegroundMicActive || !SpeechRecognizer.isRecognitionAvailable(this)) {
            isCheckingWakeSpeech = false
            return
        }
        try {
            resetWakeRecognizer()
            wakeRecognizer = SpeechRecognizer.createSpeechRecognizer(this).apply {
                setRecognitionListener(wakeListener)
            }
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, "en-IN")
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 5)
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 1200L)
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 950L)
            }
            wakeRecognizer?.startListening(intent)

            // Safety timeout: never leave recognizer hanging more than 4.5s
            handler.postDelayed({
                if (isCheckingWakeSpeech) {
                    resetWakeRecognizer()
                    isCheckingWakeSpeech = false
                }
            }, 4500L)
        } catch (_: Exception) {
            resetWakeRecognizer()
            isCheckingWakeSpeech = false
        }
    }

    private fun stopWakeWordEngine() {
        vadRunning = false
        isCheckingWakeSpeech = false
        releaseAudioRecord()
        handler.post { resetWakeRecognizer() }
    }

    private fun resetWakeRecognizer() {
        try {
            wakeRecognizer?.cancel()
            wakeRecognizer?.destroy()
        } catch (_: Exception) {
        } finally {
            wakeRecognizer = null
        }
    }

    private fun playWakeChime() {
        try {
            val tg = ToneGenerator(AudioManager.STREAM_NOTIFICATION, 65)
            tg.startTone(ToneGenerator.TONE_PROP_ACK, 150)
            handler.postDelayed({ tg.release() }, 250L)
        } catch (_: Exception) {}
    }

    private fun checkAndTriggerWake(matches: List<String>?) {
        if (matches.isNullOrEmpty()) return
        val now = System.currentTimeMillis()
        if (now - lastWakeTriggerMs < 4500L) return
        val joined = matches.joinToString(" ").lowercase()
        if (wakeTriggers.any { joined.contains(it) }) {
            lastWakeTriggerMs = now
            resetWakeRecognizer()
            isCheckingWakeSpeech = false
            playWakeChime()

            val prefs = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val useOverlay = prefs.getBoolean(KEY_OVERLAY_ON_WAKE, true) && Settings.canDrawOverlays(this)
            if (useOverlay) {
                startService(Intent(this, ApexOverlayService::class.java).apply {
                    action = ApexOverlayService.ACTION_SHOW
                    putExtra(ApexOverlayService.EXTRA_STATUS, "Hey Apex Activated")
                    putExtra(ApexOverlayService.EXTRA_TRANSCRIPT, "Tap Ask Apex or Screen Share")
                })
            } else {
                startActivity(Intent(this, MainActivity::class.java).apply {
                    action = ACTION_WAKE_WORD_DETECTED
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
                })
            }
            sendBroadcast(Intent(ACTION_WAKE_WORD_DETECTED).setPackage(packageName))
        }
    }

    private val wakeListener = object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) {}
        override fun onBeginningOfSpeech() {}
        override fun onRmsChanged(rmsdB: Float) {}
        override fun onBufferReceived(buffer: ByteArray?) {}
        override fun onEndOfSpeech() {}
        override fun onError(error: Int) {
            resetWakeRecognizer()
            isCheckingWakeSpeech = false
        }
        override fun onResults(results: Bundle?) {
            checkAndTriggerWake(results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION))
            resetWakeRecognizer()
            isCheckingWakeSpeech = false
        }
        override fun onPartialResults(partialResults: Bundle?) {
            checkAndTriggerWake(partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION))
        }
        override fun onEvent(eventType: Int, params: Bundle?) {}
    }
}
