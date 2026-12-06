package com.chatapex.os.voice

import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import com.chatapex.os.data.ApiConfigManager
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.util.Locale
import java.util.UUID
import java.util.concurrent.TimeUnit

class JarvisVoiceEngine(
    private val context: Context,
    private val config: ApiConfigManager,
    private val onCommandReady: (String) -> Unit
) {
    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val mainHandler = Handler(Looper.getMainLooper())
    private var speechRecognizer: SpeechRecognizer? = null
    private var tts: TextToSpeech? = null
    private var isTtsReady = false

    private var savedMusicVol = -1
    private var savedNotifVol = -1
    private var isMutedForBeep = false

    private val _isListening = MutableStateFlow(false)
    val isListening: StateFlow<Boolean> = _isListening

    private val _isSpeaking = MutableStateFlow(false)
    val isSpeaking: StateFlow<Boolean> = _isSpeaking

    private val _rmsDb = MutableStateFlow(0f)
    val rmsDb: StateFlow<Float> = _rmsDb

    private val _liveTranscript = MutableStateFlow("")
    val liveTranscript: StateFlow<String> = _liveTranscript

    private val client = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()

    // Hinglish & Indian Accent Auto-Correction Dictionary
    private val correctionMap = mapOf(
        "chats app" to "WhatsApp",
        "what's up" to "WhatsApp",
        "whats app" to "WhatsApp",
        "you tube" to "YouTube",
        "hey epics" to "Hey Apex",
        "hey a pex" to "Hey Apex",
        "chat epics" to "ChatApex",
        "jar vis" to "Jarvis",
        "insta gram" to "Instagram",
        "call karo" to "call karo",
        "kholo" to "open karo"
    )

    init {
        initTts()
        initRecognizer()
    }

    private fun initTts() {
        tts = TextToSpeech(context) { status ->
            if (status == TextToSpeech.SUCCESS) {
                val res = tts?.setLanguage(Locale("en", "IN"))
                if (res == TextToSpeech.LANG_MISSING_DATA || res == TextToSpeech.LANG_NOT_SUPPORTED) {
                    tts?.language = Locale.US
                }
                tts?.setSpeechRate(config.voiceSpeed)
                tts?.setPitch(0.95f)
                isTtsReady = true

                tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(utteranceId: String?) {
                        _isSpeaking.value = true
                    }

                    override fun onDone(utteranceId: String?) {
                        _isSpeaking.value = false
                    }

                    @Deprecated("Deprecated in Java")
                    override fun onError(utteranceId: String?) {
                        _isSpeaking.value = false
                    }
                })
            }
        }
    }

    private fun initRecognizer() {
        mainHandler.post {
            speechRecognizer?.destroy()
            speechRecognizer = SpeechRecognizer.createSpeechRecognizer(context).apply {
                setRecognitionListener(object : RecognitionListener {
                    override fun onReadyForSpeech(params: Bundle?) {
                        _isListening.value = true
                        mainHandler.postDelayed({ restoreSystemBeepVolume() }, 350)
                    }

                    override fun onBeginningOfSpeech() {}

                    override fun onRmsChanged(rmsdB: Float) {
                        _rmsDb.value = rmsdB.coerceIn(0f, 12f)
                    }

                    override fun onBufferReceived(buffer: ByteArray?) {}

                    override fun onEndOfSpeech() {
                        _isListening.value = false
                        _rmsDb.value = 0f
                    }

                    override fun onError(error: Int) {
                        restoreSystemBeepVolume()
                        _isListening.value = false
                        _rmsDb.value = 0f
                    }

                    override fun onResults(results: Bundle?) {
                        restoreSystemBeepVolume()
                        _isListening.value = false
                        val raw = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                            ?.firstOrNull().orEmpty()
                        val cleaned = applyHinglishCorrection(raw)
                        _liveTranscript.value = cleaned
                        if (cleaned.isNotBlank()) {
                            onCommandReady(cleaned)
                        }
                    }

                    override fun onPartialResults(partialResults: Bundle?) {
                        val partial = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                            ?.firstOrNull().orEmpty()
                        if (partial.isNotBlank()) {
                            _liveTranscript.value = applyHinglishCorrection(partial)
                        }
                    }

                    override fun onEvent(eventType: Int, params: Bundle?) {}
                })
            }
        }
    }

    private fun muteSystemBeepVolume() {
        if (!config.muteMicBeep || isMutedForBeep) return
        try {
            savedMusicVol = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
            savedNotifVol = audioManager.getStreamVolume(AudioManager.STREAM_NOTIFICATION)
            audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, 0, 0)
            audioManager.setStreamVolume(AudioManager.STREAM_NOTIFICATION, 0, 0)
            isMutedForBeep = true
        } catch (_: Exception) {
        }
    }

    private fun restoreSystemBeepVolume() {
        if (!isMutedForBeep) return
        try {
            if (savedMusicVol >= 0) {
                audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, savedMusicVol, 0)
            }
            if (savedNotifVol >= 0) {
                audioManager.setStreamVolume(AudioManager.STREAM_NOTIFICATION, savedNotifVol, 0)
            }
        } catch (_: Exception) {
        } finally {
            isMutedForBeep = false
        }
    }

    fun startListening() {
        mainHandler.post {
            tts?.stop()
            _isSpeaking.value = false
            muteSystemBeepVolume()

            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, "en-IN")
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 1100L)
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 900L)
            }
            try {
                speechRecognizer?.startListening(intent)
            } catch (_: Exception) {
                restoreSystemBeepVolume()
                initRecognizer()
            }
        }
    }

    fun stopListening() {
        mainHandler.post {
            speechRecognizer?.stopListening()
            restoreSystemBeepVolume()
            _isListening.value = false
        }
    }

    private fun applyHinglishCorrection(input: String): String {
        var text = input.trim()
        correctionMap.forEach { (wrong, right) ->
            text = text.replace(wrong, right, ignoreCase = true)
        }
        return text
    }

    suspend fun streamFastReply(
        userPrompt: String,
        onTokenUpdate: (String) -> Unit
    ) = withContext(Dispatchers.IO) {
        val apiKey = when (config.activeProvider) {
            "GROQ" -> config.groqApiKey
            "OPENROUTER" -> config.openRouterApiKey
            else -> config.geminiApiKey
        }

        if (apiKey.isBlank()) {
            val fallback = "API key missing, sir. Please add your ${config.activeProvider} key in Settings."
            onTokenUpdate(fallback)
            speakChunk(fallback, flush = true)
            return@withContext
        }

        val url = when (config.activeProvider) {
            "OPENROUTER" -> "https://openrouter.ai/api/v1/chat/completions"
            else -> "https://api.groq.com/openai/v1/chat/completions"
        }

        val payload = JSONObject().apply {
            put("model", config.selectedModel)
            put("stream", true)
            put("temperature", 0.5)
            put("max_tokens", 300)
            put("messages", JSONArray().apply {
                put(JSONObject().apply {
                    put("role", "system")
                    put(
                        "content",
                        "You are JARVIS (ChatApex OS), an ultra-fast, sharp, concise personal AI assistant. Reply in crisp Hinglish/English in 1-3 short sentences so voice output is instant."
                    )
                })
                put(JSONObject().apply {
                    put("role", "user")
                    put("content", userPrompt)
                })
            })
        }

        val request = Request.Builder()
            .url(url)
            .addHeader("Authorization", "Bearer $apiKey")
            .addHeader("Content-Type", "application/json")
            .post(payload.toString().toRequestBody("application/json".toMediaType()))
            .build()

        try {
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    val err = "Connection error ${response.code}, sir."
                    onTokenUpdate(err)
                    speakChunk(err, flush = true)
                    return@withContext
                }

                val reader = BufferedReader(InputStreamReader(response.body!!.byteStream()))
                val fullReply = StringBuilder()
                val sentenceBuffer = StringBuilder()
                var isFirstSentence = true

                var line: String?
                while (reader.readLine().also { line = it } != null) {
                    val trimmed = line?.trim() ?: continue
                    if (!trimmed.startsWith("data: ")) continue
                    val data = trimmed.removePrefix("data: ")
                    if (data == "[DONE]") break

                    val delta = JSONObject(data)
                        .getJSONArray("choices")
                        .getJSONObject(0)
                        .optJSONObject("delta")
                        ?.optString("content", "") ?: ""

                    if (delta.isNotEmpty()) {
                        fullReply.append(delta)
                        sentenceBuffer.append(delta)
                        withContext(Dispatchers.Main) {
                            onTokenUpdate(fullReply.toString())
                        }

                        if (delta.contains('.') || delta.contains('?') || delta.contains('!') || delta.contains('
')) {
                            val chunk = sentenceBuffer.toString().trim()
                            if (chunk.length > 2) {
                                speakChunk(chunk, flush = isFirstSentence)
                                isFirstSentence = false
                                sentenceBuffer.clear()
                            }
                        }
                    }
                }

                val tail = sentenceBuffer.toString().trim()
                if (tail.isNotEmpty()) {
                    speakChunk(tail, flush = isFirstSentence)
                }
            }
        } catch (e: Exception) {
            val errMsg = "Network timeout, sir."
            withContext(Dispatchers.Main) { onTokenUpdate(errMsg) }
            speakChunk(errMsg, flush = true)
        }
    }

    fun speakChunk(text: String, flush: Boolean = false) {
        if (!isTtsReady || text.isBlank()) return
        tts?.setSpeechRate(config.voiceSpeed)
        val mode = if (flush) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD
        tts?.speak(text, mode, null, UUID.randomUUID().toString())
    }

    fun destroy() {
        restoreSystemBeepVolume()
        speechRecognizer?.destroy()
        tts?.shutdown()
    }
}
