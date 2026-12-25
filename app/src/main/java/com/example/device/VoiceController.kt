package com.example.device

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.os.Handler
import android.os.Looper
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Locale

private const val TAG = "VoiceController"

data class VoiceUiState(
    val isListening: Boolean = false,
    val partialTranscript: String = "",
    val rmsLevel: Float = 0f,
    val errorMessage: String? = null
)

class VoiceController(private val context: Context) {

    private val _voiceState = MutableStateFlow(VoiceUiState())
    val voiceState: StateFlow<VoiceUiState> = _voiceState.asStateFlow()

    private var speechRecognizer: SpeechRecognizer? = null
    private var tts: TextToSpeech? = null
    private var isTtsReady = false

    init {
        runCatching {
            tts = TextToSpeech(context.applicationContext) { status ->
                if (status == TextToSpeech.SUCCESS) {
                    val indianEnglish = Locale("en", "IN")
                    val res = tts?.setLanguage(indianEnglish)
                    if (res == TextToSpeech.LANG_MISSING_DATA || res == TextToSpeech.LANG_NOT_SUPPORTED) {
                        tts?.language = Locale.getDefault()
                    }
                    tts?.setSpeechRate(1.02f)
                    isTtsReady = true
                }
            }
        }.onFailure {
            Log.w(TAG, "TTS unavailable", it)
        }
    }

    fun isSpeechRecognitionAvailable(): Boolean {
        return runCatching { SpeechRecognizer.isRecognitionAvailable(context) }.getOrDefault(false)
    }

    fun startListening(onFinalResult: (String) -> Unit) {
        if (!isSpeechRecognitionAvailable()) {
            _voiceState.value = VoiceUiState(
                isListening = false,
                errorMessage = "Is device par Voice Recognition available nahi hai."
            )
            return
        }

        stopListening()

        runCatching {
            speechRecognizer = SpeechRecognizer.createSpeechRecognizer(context).apply {
                setRecognitionListener(object : RecognitionListener {
                    override fun onReadyForSpeech(params: Bundle?) {
                        _voiceState.value = VoiceUiState(isListening = true, partialTranscript = "")
                    }

                    override fun onBeginningOfSpeech() {}

                    override fun onRmsChanged(rmsdB: Float) {
                        val normalized = ((rmsdB + 2f) / 12f).coerceIn(0f, 1f)
                        _voiceState.value = _voiceState.value.copy(rmsLevel = normalized)
                    }

                    override fun onBufferReceived(buffer: ByteArray?) {}

                    override fun onEndOfSpeech() {
                        _voiceState.value = _voiceState.value.copy(isListening = false)
                    }

                    override fun onError(error: Int) {
                        val msg = when (error) {
                            SpeechRecognizer.ERROR_AUDIO -> "Audio recording issue."
                            SpeechRecognizer.ERROR_NO_MATCH -> "Awaaz samajh nahi aayi — phir se boliye."
                            SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "Kuch sunai nahi diya — mic tap karke boliye."
                            SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT ->
                                "Network error during speech recognition."
                            SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS ->
                                "Microphone permission required."
                            else -> "Voice input ruk gaya. Phir se try karein."
                        }
                        _voiceState.value = VoiceUiState(isListening = false, errorMessage = msg)
                    }

                    override fun onResults(results: Bundle?) {
                        val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        val best = matches?.firstOrNull()?.trim().orEmpty()
                        _voiceState.value = VoiceUiState(isListening = false, partialTranscript = "")
                        if (best.isNotEmpty()) {
                            onFinalResult(best)
                        }
                    }

                    override fun onPartialResults(partialResults: Bundle?) {
                        val partial = partialResults
                            ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                            ?.firstOrNull()
                            .orEmpty()
                        if (partial.isNotEmpty()) {
                            _voiceState.value = _voiceState.value.copy(partialTranscript = partial)
                        }
                    }

                    override fun onEvent(eventType: Int, params: Bundle?) {}
                })
            }

            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, "en-IN")
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            }
            _voiceState.value = VoiceUiState(isListening = true)
            speechRecognizer?.startListening(intent)
        }.onFailure { e ->
            Log.e(TAG, "Failed to start speech recognizer", e)
            _voiceState.value = VoiceUiState(
                isListening = false,
                errorMessage = "Mic start nahi ho saka: ${e.localizedMessage ?: "unknown"}"
            )
        }
    }

    fun stopListening() {
        runCatching {
            speechRecognizer?.stopListening()
            speechRecognizer?.destroy()
        }
        speechRecognizer = null
        _voiceState.value = _voiceState.value.copy(isListening = false, rmsLevel = 0f)
    }

    fun clearError() {
        _voiceState.value = _voiceState.value.copy(errorMessage = null)
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private var pendingOnDone: (() -> Unit)? = null

    fun speak(text: String, onDone: (() -> Unit)? = null) {
        if (!isTtsReady || text.isBlank()) {
            onDone?.invoke()
            return
        }
        runCatching {
            val utteranceId = "saathi_tts_${System.nanoTime()}"
            pendingOnDone = onDone
            tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(id: String?) {}
                override fun onDone(id: String?) {
                    if (id == utteranceId) {
                        val callback = pendingOnDone
                        pendingOnDone = null
                        if (callback != null) {
                            mainHandler.post { callback() }
                        }
                    }
                }
                @Deprecated("Deprecated in Java")
                override fun onError(id: String?) {
                    if (id == utteranceId) {
                        pendingOnDone = null
                    }
                }
            })
            val containsDevanagari = text.any { it in '\u0900'..'\u097F' }
            val desiredLocale = if (containsDevanagari) {
                Locale.Builder().setLanguage("hi").setRegion("IN").build()
            } else {
                Locale.Builder().setLanguage("en").setRegion("IN").build()
            }
            val result = tts?.setLanguage(desiredLocale)
            if (result == TextToSpeech.LANG_MISSING_DATA || result == TextToSpeech.LANG_NOT_SUPPORTED) {
                tts?.language = Locale.getDefault()
            }
            val clean = text.replace(Regex("[*_`#]"), "").take(600)
            tts?.speak(clean, TextToSpeech.QUEUE_FLUSH, null, utteranceId)
        }.onFailure {
            Log.w(TAG, "TTS speak failed", it)
            pendingOnDone = null
        }
    }

    fun stopSpeaking() {
        pendingOnDone = null
        runCatching { tts?.stop() }
    }

    fun release() {
        stopListening()
        stopSpeaking()
        runCatching { tts?.shutdown() }
        tts = null
    }
}
