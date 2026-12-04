package com.zenit.chatapex

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.DownloadManager
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentProviderOperation
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Color
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.ContactsContract
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.provider.Settings
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.telephony.SmsManager
import android.util.Base64
import android.webkit.JavascriptInterface
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Locale
import kotlin.concurrent.thread

class MainActivity : AppCompatActivity(), TextToSpeech.OnInitListener {

    enum class MicState {
        IDLE, STARTING, LISTENING, PROCESSING, COOLDOWN
    }

    companion object {
        private const val REQ_CORE_PERMISSIONS = 1001
        private const val REQ_AUDIO_PERMISSION = 1002
        private const val MIC_COOLDOWN_MS = 1000L

        const val ACTION_OPEN_VOICE_LIVE = "com.zenit.chatapex.OPEN_VOICE_LIVE"
        const val ACTION_OPEN_SCREEN_SHARE = "com.zenit.chatapex.OPEN_SCREEN_SHARE"
        const val ACTION_OPEN_CHAT = "com.zenit.chatapex.OPEN_CHAT"
    }

    private lateinit var webView: WebView
    private val mainHandler = Handler(Looper.getMainLooper())

    // Native SpeechRecognizer (Zero-Loop Clean State Machine)
    private var speechRecognizer: SpeechRecognizer? = null
    private var micState: MicState = MicState.IDLE
    private var lastMicStopMs: Long = 0L
    private var lastRmsEmitMs: Long = 0L
    private var currentSpeechLang: String = "en-IN"
    private var isLiveMode: Boolean = false

    // AudioFocus for crisp Voice Live sessions
    private var audioManager: AudioManager? = null
    private var focusRequest: AudioFocusRequest? = null

    // Offline Android Hindi/English TTS Fallback
    private var tts: TextToSpeech? = null
    private var ttsReady: Boolean = false

    // WebView <input type="file"> callback (for Reference Images, Code/Docs & .apextheme.json)
    private var webFileCallback: ValueCallback<Array<Uri>>? = null

    // Activity Result Launchers (Android 14 safe)
    private val fileChooserLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val cb = webFileCallback
        webFileCallback = null
        if (cb == null) return@registerForActivityResult

        if (result.resultCode != Activity.RESULT_OK || result.data == null) {
            cb.onReceiveValue(null)
            return@registerForActivityResult
        }

        val data = result.data!!
        val uris = mutableListOf<Uri>()
        val clip = data.clipData
        if (clip != null) {
            for (i in 0 until clip.itemCount) {
                clip.getItemAt(i)?.uri?.let { uris.add(it) }
            }
        } else {
            data.data?.let { uris.add(it) }
        }
        cb.onReceiveValue(if (uris.isNotEmpty()) uris.toTypedArray() else null)
    }

    private val screenProjectionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK && result.data != null) {
            val svcIntent = Intent(this, ApexBackgroundService::class.java).apply {
                action = ApexBackgroundService.ACTION_START_SCREEN_PROJECTION
                putExtra(ApexBackgroundService.EXTRA_RESULT_CODE, result.resultCode)
                putExtra(ApexBackgroundService.EXTRA_RESULT_DATA, result.data)
            }
            ContextCompat.startForegroundService(this, svcIntent)
            evalJs("window.onNativeScreenShareState && window.onNativeScreenShareState(true, 'MediaProjection')")
        } else {
            evalJs("window.onNativeScreenShareState && window.onNativeScreenShareState(false, 'Denied')")
        }
    }

    private val ytVideoPickerLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK && result.data?.data != null) {
            val uri = result.data!!.data!!
            try {
                contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            } catch (_: Exception) {
            }
            val displayName = queryDisplayName(uri) ?: "selected_video.mp4"
            val payload = JSONObject().apply {
                put("uri", uri.toString())
                put("name", displayName)
            }
            evalJs("window.onNativeVideoPicked && window.onNativeVideoPicked(${payload})")
        }
    }

    private val wakeReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == ApexBackgroundService.ACTION_WAKE_WORD_DETECTED) {
                evalJs("window.onNativeWakeWord && window.onNativeWakeWord()")
            }
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        window.statusBarColor = Color.parseColor("#0B0C0E")
        window.navigationBarColor = Color.parseColor("#0B0C0E")
        audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager

        webView = WebView(this).apply {
            setBackgroundColor(Color.parseColor("#0B0C0E"))
            settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                databaseEnabled = true
                allowFileAccess = true
                allowContentAccess = true
                mediaPlaybackRequiresUserGesture = false
                mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
                cacheMode = WebSettings.LOAD_DEFAULT
                useWideViewPort = true
                loadWithOverviewMode = true
                builtInZoomControls = false
                displayZoomControls = false
            }
            webChromeClient = object : WebChromeClient() {
                override fun onShowFileChooser(
                    webView: WebView?,
                    filePathCallback: ValueCallback<Array<Uri>>?,
                    fileChooserParams: FileChooserParams?
                ): Boolean {
                    webFileCallback?.onReceiveValue(null)
                    webFileCallback = filePathCallback
                    return try {
                        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                            addCategory(Intent.CATEGORY_OPENABLE)
                            type = "*/*"
                            putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
                        }
                        fileChooserLauncher.launch(intent)
                        true
                    } catch (e: Exception) {
                        webFileCallback = null
                        false
                    }
                }
            }
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                    val url = request?.url?.toString() ?: return false
                    if (url.startsWith("http://") || url.startsWith("https://")) {
                        openExternalUrl(url)
                        return true
                    }
                    return false
                }
            }
            addJavascriptInterface(ApexNativeBridge(), "ApexNative")
        }

        setContentView(webView)
        tts = TextToSpeech(this, this)

        val filter = IntentFilter(ApexBackgroundService.ACTION_WAKE_WORD_DETECTED)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(wakeReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("UnspecifiedRegisterReceiverFlag")
            registerReceiver(wakeReceiver, filter)
        }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                evalJs("window.onNativeBackPress ? window.onNativeBackPress() : false")
            }
        })

        webView.loadUrl("file:///android_asset/index.html")

        val prefs = getSharedPreferences(ApexBackgroundService.PREFS_NAME, Context.MODE_PRIVATE)
        if (prefs.getBoolean(ApexBackgroundService.KEY_BG_ENABLED, false)) {
            startApexBackgroundService(prefs.getBoolean(ApexBackgroundService.KEY_WAKE_WORD_ENABLED, false))
        }

        handleIncomingIntent(intent)
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        handleIncomingIntent(intent)
    }

    private fun handleIncomingIntent(intent: Intent?) {
        val action = intent?.action ?: return

        // Handle Google OAuth 2.0 Redirect (com.zenit.chatapex://oauth2redirect#access_token=... or ?code=...)
        if (action == Intent.ACTION_VIEW && intent.data?.scheme == "com.zenit.chatapex") {
            val uri = intent.data!!
            val fragment = uri.fragment ?: ""
            val query = uri.query ?: ""
            val combined = if (fragment.isNotBlank()) fragment else query
            val params = JSONObject()
            combined.split("&").forEach { pair ->
                val parts = pair.split("=", limit = 2)
                if (parts.size == 2) {
                    params.put(parts[0], Uri.decode(parts[1]))
                }
            }
            mainHandler.postDelayed({
                evalJs("window.onNativeOAuthCallback && window.onNativeOAuthCallback(${params})")
            }, 400L)
            return
        }

        when (action) {
            ApexBackgroundService.ACTION_WAKE_WORD_DETECTED, ACTION_OPEN_VOICE_LIVE -> {
                mainHandler.postDelayed({ evalJs("window.onNativeWakeWord && window.onNativeWakeWord()") }, 450L)
            }
            ACTION_OPEN_SCREEN_SHARE -> {
                mainHandler.postDelayed({ evalJs("window.onNativeTriggerScreenShare && window.onNativeTriggerScreenShare()") }, 450L)
            }
        }
    }

    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) {
            ttsReady = true
            tts?.language = Locale("en", "IN")
            tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) {
                    runOnUiThread { evalJs("window.onNativeTtsStart && window.onNativeTtsStart()") }
                }
                override fun onDone(utteranceId: String?) {
                    runOnUiThread { evalJs("window.onNativeTtsDone && window.onNativeTtsDone()") }
                }
                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String?) {
                    runOnUiThread { evalJs("window.onNativeTtsDone && window.onNativeTtsDone()") }
                }
            })
        }
    }

    override fun onPause() {
        super.onPause()
        stopNativeSpeech(silent = true)
    }

    override fun onDestroy() {
        try { unregisterReceiver(wakeReceiver) } catch (_: Exception) {}
        abandonAudioFocus()
        destroySpeechRecognizer()
        tts?.stop()
        tts?.shutdown()
        super.onDestroy()
    }

    // =========================================================================
    // Native Android SpeechRecognizer + AudioFocus (Zero-Loop State Machine)
    // =========================================================================

    private fun requestMicAudioFocus() {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE)
                    .setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_ASSISTANT)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                            .build()
                    )
                    .build()
                focusRequest = req
                audioManager?.requestAudioFocus(req)
            }
        } catch (_: Exception) {
        }
    }

    private fun abandonAudioFocus() {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                focusRequest?.let { audioManager?.abandonAudioFocusRequest(it) }
            }
        } catch (_: Exception) {
        }
    }

    private fun setMicState(newState: MicState) {
        micState = newState
        evalJs("window.onNativeSpeechState && window.onNativeSpeechState(${JSONObject.quote(newState.name)})")
    }

    private fun startNativeSpeech(langTag: String) {
        runOnUiThread {
            if (micState == MicState.STARTING || micState == MicState.LISTENING) return@runOnUiThread

            val elapsed = System.currentTimeMillis() - lastMicStopMs
            if (elapsed < MIC_COOLDOWN_MS) {
                val wait = MIC_COOLDOWN_MS - elapsed
                setMicState(MicState.COOLDOWN)
                mainHandler.postDelayed({
                    if (micState == MicState.COOLDOWN) {
                        micState = MicState.IDLE
                        startNativeSpeech(langTag)
                    }
                }, wait)
                return@runOnUiThread
            }

            if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.RECORD_AUDIO), REQ_AUDIO_PERMISSION)
                evalJs("window.onNativeSpeechError && window.onNativeSpeechError(-1, ${JSONObject.quote("Microphone permission required.")})")
                return@runOnUiThread
            }

            if (!SpeechRecognizer.isRecognitionAvailable(this)) {
                evalJs("window.onNativeSpeechError && window.onNativeSpeechError(-2, ${JSONObject.quote("Speech Recognition unavailable on device.")})")
                return@runOnUiThread
            }

            tts?.stop()
            requestMicAudioFocus()
            ApexBackgroundService.isForegroundMicActive = true
            currentSpeechLang = langTag.ifBlank { "en-IN" }
            setMicState(MicState.STARTING)

            try {
                if (speechRecognizer == null) {
                    speechRecognizer = SpeechRecognizer.createSpeechRecognizer(this).apply {
                        setRecognitionListener(nativeRecognitionListener)
                    }
                }
                val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE, currentSpeechLang)
                    putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, currentSpeechLang)
                    putExtra(RecognizerIntent.EXTRA_ONLY_RETURN_LANGUAGE_PREFERENCE, false)
                    putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                    putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
                    putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 1750L)
                    putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 1450L)
                    putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS, 950L)
                }
                speechRecognizer?.startListening(intent)
            } catch (e: Exception) {
                destroySpeechRecognizer()
                abandonAudioFocus()
                ApexBackgroundService.isForegroundMicActive = false
                lastMicStopMs = System.currentTimeMillis()
                setMicState(MicState.IDLE)
                evalJs("window.onNativeSpeechError && window.onNativeSpeechError(-3, ${JSONObject.quote(e.message ?: "Mic error")})")
            }
        }
    }

    private fun stopNativeSpeech(silent: Boolean = false) {
        runOnUiThread {
            mainHandler.removeCallbacksAndMessages(null)
            try {
                speechRecognizer?.stopListening()
                speechRecognizer?.cancel()
            } catch (_: Exception) {}
            abandonAudioFocus()
            ApexBackgroundService.isForegroundMicActive = false
            lastMicStopMs = System.currentTimeMillis()
            if (silent) micState = MicState.IDLE else setMicState(MicState.IDLE)
        }
    }

    private fun destroySpeechRecognizer() {
        try {
            speechRecognizer?.cancel()
            speechRecognizer?.destroy()
        } catch (_: Exception) {
        } finally {
            speechRecognizer = null
        }
    }

    private val nativeRecognitionListener = object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) { setMicState(MicState.LISTENING) }
        override fun onBeginningOfSpeech() { setMicState(MicState.LISTENING) }
        override fun onRmsChanged(rmsdB: Float) {
            val now = System.currentTimeMillis()
            if (now - lastRmsEmitMs < 75L) return
            lastRmsEmitMs = now
            val norm = ((rmsdB + 2f) / 12f).coerceIn(0f, 1f)
            evalJs("window.onNativeSpeechRms && window.onNativeSpeechRms($norm)")
        }
        override fun onBufferReceived(buffer: ByteArray?) {}
        override fun onEndOfSpeech() { setMicState(MicState.PROCESSING) }

        override fun onError(error: Int) {
            abandonAudioFocus()
            ApexBackgroundService.isForegroundMicActive = false
            lastMicStopMs = System.currentTimeMillis()
            if (error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY || error == SpeechRecognizer.ERROR_CLIENT) {
                destroySpeechRecognizer()
            }
            setMicState(MicState.IDLE)
            val msg = when (error) {
                SpeechRecognizer.ERROR_AUDIO -> "Audio recording error"
                SpeechRecognizer.ERROR_CLIENT -> "Speech client reset"
                SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Microphone permission needed"
                SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "Network error"
                SpeechRecognizer.ERROR_NO_MATCH -> "NO_MATCH"
                SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "Recognizer busy"
                SpeechRecognizer.ERROR_SERVER -> "Speech server error"
                SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "SPEECH_TIMEOUT"
                else -> "Speech error ($error)"
            }
            evalJs("window.onNativeSpeechError && window.onNativeSpeechError($error, ${JSONObject.quote(msg)})")
        }

        override fun onResults(results: Bundle?) {
            abandonAudioFocus()
            ApexBackgroundService.isForegroundMicActive = false
            lastMicStopMs = System.currentTimeMillis()
            setMicState(MicState.IDLE)
            val text = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.trim() ?: ""
            if (text.isNotEmpty()) {
                evalJs("window.onNativeSpeechResult && window.onNativeSpeechResult(${JSONObject.quote(text)})")
            } else {
                evalJs("window.onNativeSpeechError && window.onNativeSpeechError(7, ${JSONObject.quote("NO_MATCH")})")
            }
        }

        override fun onPartialResults(partialResults: Bundle?) {
            val partial = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.trim()
            if (!partial.isNullOrEmpty()) {
                evalJs("window.onNativeSpeechPartial && window.onNativeSpeechPartial(${JSONObject.quote(partial)})")
            }
        }

        override fun onEvent(eventType: Int, params: Bundle?) {}
    }

    // =========================================================================
    // Offline Hindi / English TTS Helper
    // =========================================================================

    private fun speakOfflineTts(text: String, preferredLang: String) {
        runOnUiThread {
            if (!ttsReady || text.isBlank()) {
                evalJs("window.onNativeTtsDone && window.onNativeTtsDone()")
                return@runOnUiThread
            }
            stopNativeSpeech(silent = true)
            val hasDevanagari = text.any { it in '\u0900'..'\u097F' }
            val locale = when {
                hasDevanagari || preferredLang.startsWith("hi", ignoreCase = true) -> Locale("hi", "IN")
                preferredLang.startsWith("en-US", ignoreCase = true) -> Locale.US
                else -> Locale("en", "IN")
            }
            tts?.language = locale
            tts?.setSpeechRate(1.02f)
            tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "apex_utt_${System.currentTimeMillis()}")
        }
    }

    // =========================================================================
    // Helpers
    // =========================================================================

    private fun startApexBackgroundService(wakeWord: Boolean) {
        val prefs = getSharedPreferences(ApexBackgroundService.PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit()
            .putBoolean(ApexBackgroundService.KEY_BG_ENABLED, true)
            .putBoolean(ApexBackgroundService.KEY_WAKE_WORD_ENABLED, wakeWord)
            .apply()
        val intent = Intent(this, ApexBackgroundService::class.java).apply {
            action = ApexBackgroundService.ACTION_START
            putExtra(ApexBackgroundService.EXTRA_WAKE_WORD_ENABLED, wakeWord)
        }
        try {
            ContextCompat.startForegroundService(this, intent)
        } catch (e: Exception) {
            Toast.makeText(this, "Background Service error: ${e.message}", Toast.LENGTH_SHORT).show()
        }
    }

    private fun stopApexBackgroundService() {
        val prefs = getSharedPreferences(ApexBackgroundService.PREFS_NAME, Context.MODE_PRIVATE)
        prefs.edit()
            .putBoolean(ApexBackgroundService.KEY_BG_ENABLED, false)
            .putBoolean(ApexBackgroundService.KEY_WAKE_WORD_ENABLED, false)
            .apply()
        startService(Intent(this, ApexBackgroundService::class.java).apply {
            action = ApexBackgroundService.ACTION_STOP
        })
    }

    private fun isBatteryOptimized(): Boolean {
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        return !pm.isIgnoringBatteryOptimizations(packageName)
    }

    private fun openExternalUrl(url: String) {
        try {
            val formatted = if (url.startsWith("http://") || url.startsWith("https://")) url else "https://$url"
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(formatted)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (e: Exception) {
            Toast.makeText(this, "Cannot open URL: ${e.message}", Toast.LENGTH_SHORT).show()
        }
    }

    private fun queryDisplayName(uri: Uri): String? {
        return try {
            contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun resolvePhoneNumber(target: String): String {
        val cleaned = target.trim()
        val digitsOnly = cleaned.replace(Regex("[^+0-9]"), "")
        if (digitsOnly.length >= 7) return digitsOnly
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) {
            return cleaned
        }
        val cursor = contentResolver.query(
            ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
            arrayOf(ContactsContract.CommonDataKinds.Phone.NUMBER),
            "${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} LIKE ?",
            arrayOf("%$cleaned%"),
            null
        )
        cursor?.use {
            if (it.moveToFirst()) {
                val number = it.getString(0)
                if (!number.isNullOrBlank()) return number.replace(Regex("[^+0-9]"), "")
            }
        }
        return cleaned
    }

    private fun resolveAppPackage(rawQuery: String): String? {
        val q = rawQuery.trim().lowercase()
        if (q.contains(".") && packageManager.getLaunchIntentForPackage(q) != null) return q

        val aliases = mapOf(
            "whatsapp" to "com.whatsapp",
            "wa" to "com.whatsapp",
            "whatsapp business" to "com.whatsapp.w4b",
            "youtube" to "com.google.android.youtube",
            "yt" to "com.google.android.youtube",
            "instagram" to "com.instagram.android",
            "insta" to "com.instagram.android",
            "chrome" to "com.android.chrome",
            "facebook" to "com.facebook.katana",
            "fb" to "com.facebook.katana",
            "play store" to "com.android.vending",
            "playstore" to "com.android.vending",
            "gmail" to "com.google.android.gm",
            "maps" to "com.google.android.apps.maps",
            "google maps" to "com.google.android.apps.maps",
            "spotify" to "com.spotify.music",
            "telegram" to "org.telegram.messenger",
            "snapchat" to "com.snapchat.android",
            "gemini" to "com.google.android.apps.bard",
            "chatgpt" to "com.openai.chatgpt",
            "free fire" to "com.dts.freefireth",
            "free fire max" to "com.dts.freefiremax",
            "bgmi" to "com.pubg.imobile",
            "settings" to "com.android.settings"
        )
        aliases[q]?.let { pkg ->
            if (packageManager.getLaunchIntentForPackage(pkg) != null) return pkg
        }

        // Query all launchable apps (much faster and more accurate than getInstalledApplications)
        val mainIntent = Intent(Intent.ACTION_MAIN, null).apply { addCategory(Intent.CATEGORY_LAUNCHER) }
        val resolveInfos = packageManager.queryIntentActivities(mainIntent, 0)
        var partialPkg: String? = null
        for (ri in resolveInfos) {
            val label = ri.loadLabel(packageManager)?.toString()?.lowercase() ?: continue
            val pkg = ri.activityInfo?.packageName ?: continue
            if (label == q) return pkg
            if (partialPkg == null && (label.contains(q) || q.contains(label))) {
                partialPkg = pkg
            }
        }
        return partialPkg
    }

    private fun launchPackage(packageName: String): Boolean {
        return try {
            val launchIntent = packageManager.getLaunchIntentForPackage(packageName) ?: return false
            launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            startActivity(launchIntent)
            true
        } catch (_: Exception) {
            false
        }
    }

    private fun evalJs(script: String) {
        runOnUiThread { webView.evaluateJavascript(script, null) }
    }

    // =========================================================================
    // JavaScript Native Bridge (Exposed as window.ApexNative)
    // =========================================================================

    inner class ApexNativeBridge {

        // --- Voice & TTS ---
        @JavascriptInterface
        fun startListening(langTag: String) { startNativeSpeech(langTag) }

        @JavascriptInterface
        fun stopListening() { stopNativeSpeech(silent = false) }

        @JavascriptInterface
        fun setLiveMode(active: Boolean) {
            isLiveMode = active
            if (!active) stopNativeSpeech(silent = false)
        }

        @JavascriptInterface
        fun speakOffline(text: String, lang: String) { speakOfflineTts(text, lang) }

        @JavascriptInterface
        fun stopSpeaking() { runOnUiThread { tts?.stop() } }

        // --- Gemini-Style Floating Overlay ---
        @JavascriptInterface
        fun setOverlayOnWake(enabled: Boolean) {
            getSharedPreferences(ApexBackgroundService.PREFS_NAME, Context.MODE_PRIVATE)
                .edit().putBoolean(ApexBackgroundService.KEY_OVERLAY_ON_WAKE, enabled).apply()
        }

        @JavascriptInterface
        fun showFloatingOverlay() {
            runOnUiThread {
                if (!Settings.canDrawOverlays(this@MainActivity)) {
                    openOverlaySettings()
                    return@runOnUiThread
                }
                val i = Intent(this@MainActivity, ApexOverlayService::class.java).apply {
                    action = ApexOverlayService.ACTION_SHOW
                    putExtra(ApexOverlayService.EXTRA_STATUS, "ChatApex OS Active")
                    putExtra(ApexOverlayService.EXTRA_TRANSCRIPT, "Tap Ask Apex or Screen Share")
                }
                startService(i)
            }
        }

        @JavascriptInterface
        fun hideFloatingOverlay() {
            runOnUiThread {
                startService(Intent(this@MainActivity, ApexOverlayService::class.java).apply {
                    action = ApexOverlayService.ACTION_HIDE
                })
            }
        }

        @JavascriptInterface
        fun openOverlaySettings() {
            runOnUiThread {
                val intent = Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))
                startActivity(intent)
            }
        }

        // --- Live Screen Share (Dual Engine: Accessibility Instant + MediaProjection) ---
        @JavascriptInterface
        fun startScreenShare() {
            runOnUiThread {
                if (ApexAccessibilityService.isServiceEnabled() && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    evalJs("window.onNativeScreenShareState && window.onNativeScreenShareState(true, 'InstantAccessibility')")
                    captureScreenFrame()
                    return@runOnUiThread
                }
                try {
                    val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
                    screenProjectionLauncher.launch(mpm.createScreenCaptureIntent())
                } catch (e: Exception) {
                    evalJs("window.onNativeScreenShareState && window.onNativeScreenShareState(false, ${JSONObject.quote(e.message ?: "Error")})")
                }
            }
        }

        @JavascriptInterface
        fun stopScreenShare() {
            runOnUiThread {
                if (ApexBackgroundService.isScreenShareActive) {
                    startService(Intent(this@MainActivity, ApexBackgroundService::class.java).apply {
                        action = ApexBackgroundService.ACTION_STOP_SCREEN_PROJECTION
                    })
                }
                evalJs("window.onNativeScreenShareState && window.onNativeScreenShareState(false, 'Stopped')")
            }
        }

        @JavascriptInterface
        fun captureScreenFrame() {
            // Engine A: MediaProjection live virtual display
            if (ApexBackgroundService.isScreenShareActive) {
                val b64 = ApexBackgroundService.instance?.captureProjectionFrameBase64()
                if (!b64.isNullOrBlank()) {
                    evalJs("window.onNativeScreenFrame && window.onNativeScreenFrame(${JSONObject.quote(b64)})")
                    return
                }
            }
            // Engine B: Android 11+ Accessibility takeScreenshot
            val acc = ApexAccessibilityService.instance
            if (acc != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                acc.captureScreenBase64 { b64 ->
                    if (!b64.isNullOrBlank()) {
                        evalJs("window.onNativeScreenFrame && window.onNativeScreenFrame(${JSONObject.quote(b64)})")
                    } else {
                        evalJs("window.onNativeScreenFrame && window.onNativeScreenFrame('')")
                    }
                }
                return
            }
            evalJs("window.onNativeScreenFrame && window.onNativeScreenFrame('')")
        }

        // --- Gmail Login + YouTube Channel Connect & Scheduled Upload ---
        @JavascriptInterface
        fun startGoogleOAuth(clientId: String) {
            runOnUiThread {
                val cid = clientId.trim()
                if (cid.isEmpty()) {
                    Toast.makeText(this@MainActivity, "Please enter your Google OAuth Client ID first.", Toast.LENGTH_LONG).show()
                    return@runOnUiThread
                }
                val scopes = URLEncoder.encode(
                    "openid email profile https://www.googleapis.com/auth/youtube.upload https://www.googleapis.com/auth/youtube.readonly",
                    "UTF-8"
                )
                val redirect = URLEncoder.encode("com.zenit.chatapex:/oauth2redirect", "UTF-8")
                val authUrl = "https://accounts.google.com/o/oauth2/v2/auth" +
                    "?client_id=${URLEncoder.encode(cid, "UTF-8")}" +
                    "&redirect_uri=$redirect" +
                    "&response_type=token" +
                    "&scope=$scopes" +
                    "&include_granted_scopes=true" +
                    "&prompt=select_account"
                openExternalUrl(authUrl)
            }
        }

        @JavascriptInterface
        fun pickVideoForYouTube() {
            runOnUiThread {
                val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "video/*"
                }
                ytVideoPickerLauncher.launch(intent)
            }
        }

        @JavascriptInterface
        fun uploadVideoToYouTube(
            accessToken: String,
            sourceUriOrBase64: String,
            title: String,
            description: String,
            tagsCsv: String,
            privacyStatus: String,
            publishAtIso: String
        ) {
            thread(start = true) {
                try {
                    evalJs("window.onNativeYouTubeUploadProgress && window.onNativeYouTubeUploadProgress(10, 'Preparing video bytes...')")
                    val videoBytes: ByteArray = if (sourceUriOrBase64.startsWith("content://") || sourceUriOrBase64.startsWith("file://")) {
                        contentResolver.openInputStream(Uri.parse(sourceUriOrBase64))?.use { it.readBytes() }
                            ?: throw IllegalStateException("Cannot read selected video file")
                    } else {
                        val cleanB64 = sourceUriOrBase64.substringAfter("base64,", sourceUriOrBase64)
                        Base64.decode(cleanB64, Base64.DEFAULT)
                    }

                    // Build YouTube Data API v3 metadata (Scheduled videos require privacyStatus="private" + publishAt)
                    val tagsArray = JSONArray()
                    tagsCsv.split(",").map { it.trim() }.filter { it.isNotEmpty() }.forEach { tagsArray.put(it) }

                    val snippet = JSONObject().apply {
                        put("title", title.ifBlank { "ChatApex OS Video" })
                        put("description", description)
                        if (tagsArray.length() > 0) put("tags", tagsArray)
                        put("categoryId", "22")
                    }
                    val status = JSONObject().apply {
                        if (publishAtIso.isNotBlank()) {
                            put("privacyStatus", "private")
                            put("publishAt", publishAtIso)
                        } else {
                            put("privacyStatus", privacyStatus.ifBlank { "private" })
                        }
                        put("selfDeclaredMadeForKids", false)
                    }
                    val metaJson = JSONObject().apply {
                        put("snippet", snippet)
                        put("status", status)
                    }.toString()

                    // Step 1: Initiate Resumable Upload Session
                    evalJs("window.onNativeYouTubeUploadProgress && window.onNativeYouTubeUploadProgress(30, 'Connecting to YouTube Studio...')")
                    val initUrl = URL("https://www.googleapis.com/upload/youtube/v3/videos?uploadType=resumable&part=snippet,status")
                    val initConn = (initUrl.openConnection() as HttpURLConnection).apply {
                        requestMethod = "POST"
                        doOutput = true
                        setRequestProperty("Authorization", "Bearer $accessToken")
                        setRequestProperty("Content-Type", "application/json; charset=UTF-8")
                        setRequestProperty("X-Upload-Content-Length", videoBytes.size.toString())
                        setRequestProperty("X-Upload-Content-Type", "video/mp4")
                    }
                    initConn.outputStream.use { it.write(metaJson.toByteArray(Charsets.UTF_8)) }

                    val initCode = initConn.responseCode
                    if (initCode !in 200..299) {
                        val errBody = initConn.errorStream?.bufferedReader()?.readText() ?: "HTTP $initCode"
                        throw IllegalStateException("YouTube init failed ($initCode): $errBody")
                    }
                    val uploadLocation = initConn.getHeaderField("Location")
                        ?: throw IllegalStateException("Missing YouTube resumable upload URL")

                    // Step 2: Stream Video Payload
                    evalJs("window.onNativeYouTubeUploadProgress && window.onNativeYouTubeUploadProgress(65, 'Uploading video (${videoBytes.size / 1024} KB)...')")
                    val putConn = (URL(uploadLocation).openConnection() as HttpURLConnection).apply {
                        requestMethod = "PUT"
                        doOutput = true
                        setFixedLengthStreamingMode(videoBytes.size)
                        setRequestProperty("Authorization", "Bearer $accessToken")
                        setRequestProperty("Content-Type", "video/mp4")
                    }
                    putConn.outputStream.use { it.write(videoBytes) }

                    val putCode = putConn.responseCode
                    val respText = (if (putCode in 200..299) putConn.inputStream else putConn.errorStream)
                        ?.bufferedReader()?.readText() ?: ""
                    if (putCode !in 200..299) {
                        throw IllegalStateException("YouTube upload failed ($putCode): $respText")
                    }

                    val respObj = JSONObject(respText)
                    val videoId = respObj.optString("id", "")
                    evalJs("window.onNativeYouTubeUploadProgress && window.onNativeYouTubeUploadProgress(100, 'Uploaded!')")
                    evalJs("window.onNativeYouTubeUploadDone && window.onNativeYouTubeUploadDone(true, ${JSONObject.quote(videoId)}, ${JSONObject.quote(publishAtIso)})")
                } catch (e: Exception) {
                    evalJs("window.onNativeYouTubeUploadDone && window.onNativeYouTubeUploadDone(false, ${JSONObject.quote(e.message ?: "Upload failed")}, '')")
                }
            }
        }

        // --- Background Service & Wake Word ---
        @JavascriptInterface
        fun setBackgroundService(enabled: Boolean) {
            runOnUiThread {
                if (enabled) {
                    val prefs = getSharedPreferences(ApexBackgroundService.PREFS_NAME, Context.MODE_PRIVATE)
                    startApexBackgroundService(prefs.getBoolean(ApexBackgroundService.KEY_WAKE_WORD_ENABLED, false))
                } else {
                    stopApexBackgroundService()
                }
            }
        }

        @JavascriptInterface
        fun setWakeWord(enabled: Boolean) {
            runOnUiThread {
                val prefs = getSharedPreferences(ApexBackgroundService.PREFS_NAME, Context.MODE_PRIVATE)
                prefs.edit().putBoolean(ApexBackgroundService.KEY_WAKE_WORD_ENABLED, enabled).apply()
                if (enabled) {
                    startApexBackgroundService(true)
                } else if (ApexBackgroundService.isRunning) {
                    startService(Intent(this@MainActivity, ApexBackgroundService::class.java).apply {
                        action = ApexBackgroundService.ACTION_UPDATE_WAKE_WORD
                        putExtra(ApexBackgroundService.EXTRA_WAKE_WORD_ENABLED, false)
                    })
                }
            }
        }

        @JavascriptInterface
        fun getSystemStatus(): String {
            val prefs = getSharedPreferences(ApexBackgroundService.PREFS_NAME, Context.MODE_PRIVATE)
            return JSONObject().apply {
                put("accessibility", ApexAccessibilityService.isServiceEnabled())
                put("backgroundService", ApexBackgroundService.isRunning)
                put("wakeWord", prefs.getBoolean(ApexBackgroundService.KEY_WAKE_WORD_ENABLED, false))
                put("overlayOnWake", prefs.getBoolean(ApexBackgroundService.KEY_OVERLAY_ON_WAKE, true))
                put("overlayGranted", Settings.canDrawOverlays(this@MainActivity))
                put("batteryUnrestricted", !isBatteryOptimized())
                put("micGranted", ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED)
                put("callGranted", ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.CALL_PHONE) == PackageManager.PERMISSION_GRANTED)
                put("contactsGranted", ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED)
                put("allFilesGranted", if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) Environment.isExternalStorageManager() else true)
            }.toString()
        }

        // --- One-Tap Permission Manager ---
        @JavascriptInterface
        fun openAccessibilitySettings() {
            runOnUiThread { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        }

        @SuppressLint("BatteryLife")
        @JavascriptInterface
        fun openBatteryOptimizationSettings() {
            runOnUiThread {
                try {
                    startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
                } catch (_: Exception) {
                    startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
                }
            }
        }

        @JavascriptInterface
        fun requestCorePermissions() {
            runOnUiThread {
                val perms = mutableListOf(
                    Manifest.permission.RECORD_AUDIO,
                    Manifest.permission.CALL_PHONE,
                    Manifest.permission.SEND_SMS,
                    Manifest.permission.READ_CONTACTS,
                    Manifest.permission.WRITE_CONTACTS
                )
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    perms.add(Manifest.permission.POST_NOTIFICATIONS)
                    perms.add(Manifest.permission.READ_MEDIA_IMAGES)
                    perms.add(Manifest.permission.READ_MEDIA_VIDEO)
                    perms.add(Manifest.permission.READ_MEDIA_AUDIO)
                } else {
                    perms.add(Manifest.permission.READ_EXTERNAL_STORAGE)
                    if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.Q) perms.add(Manifest.permission.WRITE_EXTERNAL_STORAGE)
                }
                ActivityCompat.requestPermissions(this@MainActivity, perms.toTypedArray(), REQ_CORE_PERMISSIONS)
            }
        }

        @JavascriptInterface
        fun openAllFilesAccessSettings() {
            runOnUiThread {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    try {
                        startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:$packageName")))
                    } catch (_: Exception) {
                        startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
                    }
                } else {
                    requestCorePermissions()
                }
            }
        }

        // --- Full Device Automation (9 Categories) ---
        @JavascriptInterface
        fun whatsappMessage(target: String, message: String): String {
            return try {
                var phone = resolvePhoneNumber(target).replace(Regex("[^0-9]"), "")
                if (phone.length == 10) phone = "91$phone"
                val encodedMsg = URLEncoder.encode(message, "UTF-8")
                val url = if (phone.length >= 10) "https://wa.me/$phone?text=$encodedMsg" else "https://wa.me/?text=$encodedMsg"
                ApexAccessibilityService.instance?.scheduleWhatsAppSend(message)
                runOnUiThread { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                "Opening WhatsApp for $target."
            } catch (e: Exception) { "WhatsApp error: ${e.message}" }
        }

        @JavascriptInterface
        fun playYoutube(query: String): String {
            return try {
                ApexAccessibilityService.instance?.scheduleYouTubePlay(query)
                runOnUiThread {
                    val intent = Intent(Intent.ACTION_SEARCH).apply {
                        setPackage("com.google.android.youtube")
                        putExtra("query", query)
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    try { startActivity(intent) } catch (_: Exception) {
                        openExternalUrl("https://www.youtube.com/results?search_query=${URLEncoder.encode(query, "UTF-8")}")
                    }
                }
                "Playing \"$query\" on YouTube."
            } catch (e: Exception) { "YouTube error: ${e.message}" }
        }

        @JavascriptInterface
        fun installApp(appName: String): String {
            return try {
                ApexAccessibilityService.instance?.schedulePlayStoreInstall(appName)
                runOnUiThread {
                    val uri = Uri.parse("market://search?q=${URLEncoder.encode(appName, "UTF-8")}&c=apps")
                    try {
                        startActivity(Intent(Intent.ACTION_VIEW, uri).setPackage("com.android.vending").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    } catch (_: Exception) {
                        openExternalUrl("https://play.google.com/store/search?q=${URLEncoder.encode(appName, "UTF-8")}&c=apps")
                    }
                }
                "Opening Play Store for \"$appName\"."
            } catch (e: Exception) { "Play Store error: ${e.message}" }
        }

        @JavascriptInterface
        fun makeCall(target: String): String {
            return try {
                val number = resolvePhoneNumber(target)
                val hasCall = ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.CALL_PHONE) == PackageManager.PERMISSION_GRANTED
                runOnUiThread {
                    val action = if (hasCall) Intent.ACTION_CALL else Intent.ACTION_DIAL
                    startActivity(Intent(action, Uri.parse("tel:${Uri.encode(number)}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                }
                if (hasCall) "Calling $target ($number)." else "Opening dialer for $target."
            } catch (e: Exception) { "Call error: ${e.message}" }
        }

        @JavascriptInterface
        fun sendSms(target: String, message: String): String {
            return try {
                val number = resolvePhoneNumber(target)
                val hasSms = ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.SEND_SMS) == PackageManager.PERMISSION_GRANTED
                if (hasSms) {
                    val smsManager: SmsManager = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                        getSystemService(SmsManager::class.java)
                    } else {
                        @Suppress("DEPRECATION") SmsManager.getDefault()
                    }
                    smsManager.sendMultipartTextMessage(number, null, smsManager.divideMessage(message), null, null)
                    "SMS sent to $target."
                } else {
                    runOnUiThread {
                        startActivity(Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:${Uri.encode(number)}")).apply {
                            putExtra("sms_body", message); addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        })
                    }
                    "Opened SMS app for $target."
                }
            } catch (e: Exception) { "SMS error: ${e.message}" }
        }

        @JavascriptInterface
        fun saveContact(name: String, phone: String): String {
            return try {
                val hasWrite = ContextCompat.checkSelfPermission(this@MainActivity, Manifest.permission.WRITE_CONTACTS) == PackageManager.PERMISSION_GRANTED
                if (hasWrite) {
                    val ops = ArrayList<ContentProviderOperation>().apply {
                        add(ContentProviderOperation.newInsert(ContactsContract.RawContacts.CONTENT_URI).withValue(ContactsContract.RawContacts.ACCOUNT_TYPE, null).withValue(ContactsContract.RawContacts.ACCOUNT_NAME, null).build())
                        add(ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI).withValueBackReference(ContactsContract.Data.RAW_CONTACT_ID, 0).withValue(ContactsContract.Data.MIMETYPE, ContactsContract.CommonDataKinds.StructuredName.CONTENT_ITEM_TYPE).withValue(ContactsContract.CommonDataKinds.StructuredName.DISPLAY_NAME, name).build())
                        add(ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI).withValueBackReference(ContactsContract.Data.RAW_CONTACT_ID, 0).withValue(ContactsContract.Data.MIMETYPE, ContactsContract.CommonDataKinds.Phone.CONTENT_ITEM_TYPE).withValue(ContactsContract.CommonDataKinds.Phone.NUMBER, phone).withValue(ContactsContract.CommonDataKinds.Phone.TYPE, ContactsContract.CommonDataKinds.Phone.TYPE_MOBILE).build())
                    }
                    contentResolver.applyBatch(ContactsContract.AUTHORITY, ops)
                    "Saved contact \"$name\" ($phone)."
                } else {
                    runOnUiThread {
                        startActivity(Intent(ContactsContract.Intents.Insert.ACTION).apply {
                            type = ContactsContract.RawContacts.CONTENT_TYPE
                            putExtra(ContactsContract.Intents.Insert.NAME, name)
                            putExtra(ContactsContract.Intents.Insert.PHONE, phone)
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        })
                    }
                    "Opened Contacts for \"$name\"."
                }
            } catch (e: Exception) { "Save contact error: ${e.message}" }
        }

        @JavascriptInterface
        fun blockNumber(target: String): String {
            return try {
                val number = resolvePhoneNumber(target)
                ApexAccessibilityService.instance?.scheduleBlockNumber(number)
                runOnUiThread { startActivity(Intent(Intent.ACTION_DIAL, Uri.parse("tel:${Uri.encode(number)}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                "Opening Dialer to block $target."
            } catch (e: Exception) { "Block error: ${e.message}" }
        }

        @JavascriptInterface
        fun scrollReel(platform: String, continuous: Boolean, intervalSec: Int): String {
            val svc = ApexAccessibilityService.instance ?: return "Enable Accessibility Service to scroll Reels/Shorts."
            runOnUiThread {
                when (platform.lowercase().trim()) {
                    "instagram", "insta", "reels" -> launchPackage("com.instagram.android")
                    "youtube", "shorts", "yt" -> launchPackage("com.google.android.youtube")
                }
            }
            return if (continuous) {
                svc.startContinuousReelScroll(if (intervalSec > 0) intervalSec else 12)
                "Started auto-scroll (every ${if (intervalSec > 0) intervalSec else 12}s)."
            } else {
                mainHandler.postDelayed({ svc.swipeReelUp() }, if (platform.isNotBlank()) 1500L else 150L)
                "Swiped to next Reel/Short."
            }
        }

        @JavascriptInterface
        fun stopReelScroll(): String {
            ApexAccessibilityService.instance?.stopContinuousReelScroll()
            return "Stopped Reel auto-scroll."
        }

        @JavascriptInterface
        fun webSearch(query: String): String {
            runOnUiThread { openExternalUrl("https://www.google.com/search?q=${URLEncoder.encode(query, "UTF-8")}") }
            return "Searching Google for \"$query\"."
        }

        @JavascriptInterface
        fun openUrl(url: String): String {
            runOnUiThread { openExternalUrl(url) }
            return "Opening $url."
        }

        @JavascriptInterface
        fun openGoogleFlow(prompt: String): String {
            if (prompt.isNotBlank()) {
                copyToClipboard(prompt)
                ApexAccessibilityService.instance?.scheduleGoogleFlowPrompt(prompt)
            }
            runOnUiThread { openExternalUrl("https://labs.google/fx/tools/flow") }
            return "Opened Google Flow with prompt ready."
        }

        @JavascriptInterface
        fun commandAiApp(appName: String, prompt: String): String {
            val lower = appName.lowercase().trim()
            val pkg = if (lower.contains("gpt") || lower.contains("openai")) "com.openai.chatgpt" else "com.google.android.apps.bard"
            copyToClipboard(prompt)
            ApexAccessibilityService.instance?.scheduleCrossAiPrompt(pkg, prompt)
            val launched = launchPackage(pkg) || (pkg == "com.google.android.apps.bard" && launchPackage("com.google.android.googlequicksearchbox"))
            return if (launched) "Launched $appName and sent prompt." else {
                runOnUiThread { openExternalUrl(if (pkg.contains("chatgpt")) "https://chatgpt.com/" else "https://gemini.google.com/") }
                "Opened $appName web with prompt copied."
            }
        }

        @JavascriptInterface
        fun openApp(appNameOrPkg: String): String {
            val query = appNameOrPkg.trim()
            if (query.isEmpty()) return "Please specify an app name."
            if (query.equals("settings", ignoreCase = true) || query.equals("setting", ignoreCase = true)) {
                runOnUiThread { startActivity(Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                return "Opened Settings."
            }
            val resolvedPkg = resolveAppPackage(query)
            if (resolvedPkg != null && launchPackage(resolvedPkg)) {
                return "Opened $query."
            }
            return "Could not find installed app \"$query\"."
        }

        @JavascriptInterface
        fun closeApp(appName: String): String {
            val svc = ApexAccessibilityService.instance
                ?: return "Enable ChatApex OS Accessibility Service to close apps."
            val q = appName.trim().lowercase()
            if (q.contains("all") || q.contains("saare") || q.contains("sab") || q.contains("clear")) {
                svc.closeAllApps()
                return "Closing all recent apps."
            }
            if (q.isEmpty() || q == "current" || q == "this" || q == "app" || q == "current app") {
                svc.closeCurrentApp()
                return "Closed current app."
            }
            val pkg = resolveAppPackage(q)
            if (pkg != null) {
                svc.scheduleForceStopApp(q)
                runOnUiThread {
                    val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                        data = Uri.parse("package:$pkg")
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    startActivity(intent)
                }
                return "Closing $appName..."
            }
            svc.closeCurrentApp()
            return "Closed active app."
        }

        @JavascriptInterface
        fun tapScreen(x: Float, y: Float): String {
            val svc = ApexAccessibilityService.instance ?: return "Accessibility Service not enabled."
            svc.performTap(x, y)
            return "Tapped ($x, $y)."
        }

        @JavascriptInterface
        fun swipeScreen(x1: Float, y1: Float, x2: Float, y2: Float, durationMs: Long): String {
            val svc = ApexAccessibilityService.instance ?: return "Accessibility Service not enabled."
            svc.performSwipe(x1, y1, x2, y2, durationMs)
            return "Swiped screen."
        }

        @JavascriptInterface
        fun typeText(text: String): String {
            val svc = ApexAccessibilityService.instance ?: return "Accessibility Service not enabled."
            return if (svc.typeTextInFocusedField(text)) "Typed text." else "No editable field focused."
        }

        @JavascriptInterface
        fun globalAction(action: String): String {
            val svc = ApexAccessibilityService.instance ?: return "Accessibility Service not enabled."
            return if (svc.performGlobal(action)) "Executed $action." else "Unsupported global action."
        }

        @JavascriptInterface
        fun manageFile(action: String, path: String, targetPath: String, content: String): String {
            return try {
                val baseDir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOCUMENTS), "ChatApexOS")
                if (!baseDir.exists()) baseDir.mkdirs()
                fun resolve(p: String): File = if (p.trim().startsWith("/")) File(p.trim()) else File(baseDir, p.trim())
                val file = resolve(path)
                when (action.lowercase().trim()) {
                    "create_folder", "mkdir" -> { file.mkdirs(); "Folder created: ${file.absolutePath}" }
                    "create_file", "write" -> { file.parentFile?.mkdirs(); file.writeText(content); "Saved: ${file.absolutePath}" }
                    "move", "rename" -> { val d = resolve(targetPath); d.parentFile?.mkdirs(); if (file.renameTo(d)) "Moved to ${d.absolutePath}" else "Move failed" }
                    "delete", "remove" -> { val ok = if (file.isDirectory) file.deleteRecursively() else file.delete(); if (ok) "Deleted ${file.name}" else "Delete failed" }
                    else -> "Unknown file action: $action"
                }
            } catch (e: Exception) { "File error: ${e.message}" }
        }

        @JavascriptInterface
        fun downloadFile(url: String, filename: String): String {
            return try {
                val safeName = filename.ifBlank { "chatapex_${System.currentTimeMillis()}" }
                val req = DownloadManager.Request(Uri.parse(url)).apply {
                    setTitle(safeName)
                    setDescription("Downloading via ChatApex OS")
                    setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                    setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, safeName)
                }
                (getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager).enqueue(req)
                "Download started: $safeName"
            } catch (e: Exception) { "Download error: ${e.message}" }
        }

        // --- Unified Media Saver (PNG Image / MP4 Video / MP3-WAV Audio) ---
        @JavascriptInterface
        fun saveBase64Media(base64Data: String, filename: String, mimeType: String, mediaKind: String): String {
            return try {
                val cleanB64 = base64Data.substringAfter("base64,", base64Data)
                val bytes = Base64.decode(cleanB64, Base64.DEFAULT)
                val safeName = filename.ifBlank { "ChatApex_${System.currentTimeMillis()}" }
                val kind = mediaKind.lowercase().trim()

                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    val (collectionUri, relDir) = when (kind) {
                        "video" -> Pair(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, "${Environment.DIRECTORY_MOVIES}/ChatApexOS")
                        "audio", "music", "voice" -> Pair(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, "${Environment.DIRECTORY_MUSIC}/ChatApexOS")
                        else -> Pair(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, "${Environment.DIRECTORY_PICTURES}/ChatApexOS")
                    }
                    val values = ContentValues().apply {
                        put(MediaStore.MediaColumns.DISPLAY_NAME, safeName)
                        put(MediaStore.MediaColumns.MIME_TYPE, mimeType.ifBlank { "application/octet-stream" })
                        put(MediaStore.MediaColumns.RELATIVE_PATH, relDir)
                        put(MediaStore.MediaColumns.IS_PENDING, 1)
                    }
                    val uri = contentResolver.insert(collectionUri, values) ?: return "Failed to save $safeName"
                    contentResolver.openOutputStream(uri)?.use { it.write(bytes) }
                    values.clear()
                    values.put(MediaStore.MediaColumns.IS_PENDING, 0)
                    contentResolver.update(uri, values, null, null)
                } else {
                    val baseDir = when (kind) {
                        "video" -> Environment.DIRECTORY_MOVIES
                        "audio", "music", "voice" -> Environment.DIRECTORY_MUSIC
                        else -> Environment.DIRECTORY_PICTURES
                    }
                    val dir = File(Environment.getExternalStoragePublicDirectory(baseDir), "ChatApexOS")
                    if (!dir.exists()) dir.mkdirs()
                    FileOutputStream(File(dir, safeName)).use { it.write(bytes) }
                }
                runOnUiThread { Toast.makeText(this@MainActivity, "Saved: $safeName", Toast.LENGTH_SHORT).show() }
                "Saved $safeName to device."
            } catch (e: Exception) { "Save error: ${e.message}" }
        }

        @JavascriptInterface
        fun copyToClipboard(text: String) {
            runOnUiThread {
                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("ChatApex OS", text))
            }
        }

        @JavascriptInterface
        fun showToast(message: String) {
            runOnUiThread { Toast.makeText(this@MainActivity, message, Toast.LENGTH_SHORT).show() }
        }
    }
}
