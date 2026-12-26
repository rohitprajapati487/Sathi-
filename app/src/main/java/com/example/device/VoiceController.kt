package com.example.device

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import com.example.data.AppLanguage
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Locale
import kotlin.math.abs

private const val TAG = "VoiceController"
private const val RMS_THROTTLE_MS = 90L
private const val RMS_MIN_DELTA = 0.04f
private const val LISTEN_WATCHDOG_MS = 16_000L

data class VoiceUiState(
    val isListening: Boolean = false,
    val partialTranscript: String = "",
    val rmsLevel: Float = 0f,
    val errorMessage: String? = null
)

class VoiceController(private val context: Context) {

    private val _voiceState = MutableStateFlow(VoiceUiState())
    val voiceState: StateFlow<VoiceUiState> = _voiceState.asStateFlow()

    private val mainHandler = Handler(Looper.getMainLooper())
    private var speechRecognizer: SpeechRecognizer? = null
    private var tts: TextToSpeech? = null
    private var isTtsReady = false
    private var lastRmsUpdateMs = 0L
    private var watchdogRunnable: Runnable? = null

    private var activeUtteranceId: String? = null
    private var pendingOnDone: (() -> Unit)? = null
    private var activeOnEnded: (() -> Unit)? = null
    private var activeSessionActive = false

    init {
        runCatching {
            tts = TextToSpeech(context.applicationContext) { status ->
                if (status == TextToSpeech.SUCCESS) {
                    val indianEnglish = Locale.Builder().setLanguage("en").setRegion("IN").build()
                    val res = tts?.setLanguage(indianEnglish)
                    if (res == TextToSpeech.LANG_MISSING_DATA || res == TextToSpeech.LANG_NOT_SUPPORTED) {
                        tts?.language = Locale.getDefault()
                    }
                    tts?.setSpeechRate(1.02f)
                    tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                        override fun onStart(id: String?) {}
                        override fun onDone(id: String?) {
                            if (id != null && id == activeUtteranceId) {
                                val callback = pendingOnDone
                                pendingOnDone = null
                                activeUtteranceId = null
                                if (callback != null) {
                                    mainHandler.post { callback() }
                                }
                            }
                        }

                        @Deprecated("Deprecated in Java")
                        override fun onError(id: String?) {
                            if (id != null && id == activeUtteranceId) {
                                pendingOnDone = null
                                activeUtteranceId = null
                            }
                        }
                    })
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

    fun startListening(
        language: AppLanguage = AppLanguage.AUTO,
        onEnded: () -> Unit = {},
        onFinalResult: (String) -> Unit
    ) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post { startListening(language, onEnded, onFinalResult) }
            return
        }

        if (!isSpeechRecognitionAvailable()) {
            _voiceState.value = VoiceUiState(
                isListening = false,
                errorMessage = "Is device par Voice Recognition available nahi hai."
            )
            onEnded()
            return
        }

        // Cleanly cancel any previous session before starting a new one
        cancelCurrentSession(notifyEnded = false)

        activeOnEnded = onEnded
        activeSessionActive = true
        lastRmsUpdateMs = 0L

        runCatching {
            val recognizer = speechRecognizer ?: SpeechRecognizer.createSpeechRecognizer(context).also {
                speechRecognizer = it
            }
            recognizer.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) {
                    _voiceState.value = VoiceUiState(isListening = true, partialTranscript = "")
                }

                override fun onBeginningOfSpeech() {}

                override fun onRmsChanged(rmsdB: Float) {
                    val now = SystemClock.uptimeMillis()
                    if (now - lastRmsUpdateMs < RMS_THROTTLE_MS) return
                    val normalized = ((rmsdB + 2f) / 12f).coerceIn(0f, 1f)
                    if (abs(normalized - _voiceState.value.rmsLevel) < RMS_MIN_DELTA) return
                    lastRmsUpdateMs = now
                    _voiceState.value = _voiceState.value.copy(rmsLevel = normalized)
                }

                override fun onBufferReceived(buffer: ByteArray?) {}

                override fun onEndOfSpeech() {
                    _voiceState.value = _voiceState.value.copy(isListening = false, rmsLevel = 0f)
                }

                override fun onError(error: Int) {
                    if (!activeSessionActive) return
                    cancelWatchdog()
                    val msg = when (error) {
                        SpeechRecognizer.ERROR_AUDIO -> "Audio recording issue."
                        SpeechRecognizer.ERROR_NO_MATCH -> "Awaaz samajh nahi aayi — phir se boliye."
                        SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "Kuch sunai nahi diya — mic tap karke boliye."
                        SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "Mic abhi busy hai — 2 second baad try karein."
                        SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT ->
                            "Network error during speech recognition."
                        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS ->
                            "Microphone permission required."
                        else -> "Voice input ruk gaya. Phir se try karein."
                    }
                    // Destroy recognizer on fatal/busy errors so next attempt starts fresh
                    if (error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY ||
                        error == SpeechRecognizer.ERROR_CLIENT ||
                        error == SpeechRecognizer.ERROR_AUDIO
                    ) {
                        destroyRecognizer()
                    }
                    _voiceState.value = VoiceUiState(isListening = false, errorMessage = msg)
                    finishSession()
                }

                override fun onResults(results: Bundle?) {
                    if (!activeSessionActive) return
                    cancelWatchdog()
                    val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    val best = matches?.firstOrNull()?.trim().orEmpty()
                    _voiceState.value = VoiceUiState(isListening = false, partialTranscript = "")
                    finishSession()
                    if (best.isNotEmpty()) {
                        onFinalResult(best)
                    }
                }

                override fun onPartialResults(partialResults: Bundle?) {
                    if (!activeSessionActive) return
                    val partial = partialResults
                        ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                        ?.firstOrNull()
                        .orEmpty()
                    if (partial.isNotEmpty() && partial != _voiceState.value.partialTranscript) {
                        _voiceState.value = _voiceState.value.copy(partialTranscript = partial)
                    }
                }

                override fun onEvent(eventType: Int, params: Bundle?) {}
            })

            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, language.speechLocale)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, language.speechLocale)
                putExtra(RecognizerIntent.EXTRA_ONLY_RETURN_LANGUAGE_PREFERENCE, false)
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 2000L)
            }
            _voiceState.value = VoiceUiState(isListening = true)
            scheduleWatchdog()
            recognizer.startListening(intent)
        }.onFailure { e ->
            Log.e(TAG, "Failed to start speech recognizer", e)
            destroyRecognizer()
            _voiceState.value = VoiceUiState(
                isListening = false,
                errorMessage = "Mic start nahi ho saka: ${e.localizedMessage ?: "unknown"}"
            )
            finishSession()
        }
    }

    fun stopListening() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post { stopListening() }
            return
        }
        cancelCurrentSession(notifyEnded = true)
    }

    private fun cancelCurrentSession(notifyEnded: Boolean) {
        cancelWatchdog()
        runCatching {
            speechRecognizer?.cancel()
        }
        _voiceState.value = _voiceState.value.copy(isListening = false, rmsLevel = 0f)
        if (notifyEnded) {
            finishSession()
        } else {
            activeSessionActive = false
            activeOnEnded = null
        }
    }

    private fun finishSession() {
        activeSessionActive = false
        val callback = activeOnEnded
        activeOnEnded = null
        callback?.invoke()
    }

    private fun scheduleWatchdog() {
        cancelWatchdog()
        val runnable = Runnable {
            if (!activeSessionActive) return@Runnable
            Log.w(TAG, "Speech recognition watchdog fired; resetting mic")
            destroyRecognizer()
            _voiceState.value = VoiceUiState(
                isListening = false,
                errorMessage = "Voice timeout — phir se mic dabakar boliye."
            )
            finishSession()
        }
        watchdogRunnable = runnable
        mainHandler.postDelayed(runnable, LISTEN_WATCHDOG_MS)
    }

    private fun cancelWatchdog() {
        watchdogRunnable?.let { mainHandler.removeCallbacks(it) }
        watchdogRunnable = null
    }

    private fun destroyRecognizer() {
        runCatching {
            speechRecognizer?.cancel()
            speechRecognizer?.destroy()
        }
        speechRecognizer = null
    }

    fun clearError() {
        _voiceState.value = _voiceState.value.copy(errorMessage = null)
    }

    fun speak(
        text: String,
        language: AppLanguage = AppLanguage.AUTO,
        onDone: (() -> Unit)? = null
    ) {
        if (!isTtsReady || text.isBlank()) {
            onDone?.invoke()
            return
        }
        runCatching {
            val utteranceId = "saathi_tts_${System.nanoTime()}"
            activeUtteranceId = utteranceId
            pendingOnDone = onDone
            val desiredLocale = if (language == AppLanguage.AUTO) {
                val containsDevanagari = text.any { it in '\u0900'..'\u097F' }
                if (containsDevanagari) {
                    Locale.Builder().setLanguage("hi").setRegion("IN").build()
                } else {
                    Locale.Builder().setLanguage("en").setRegion("IN").build()
                }
            } else {
                Locale.Builder().setLanguage(language.ttsLanguage).setRegion(language.ttsRegion).build()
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
            activeUtteranceId = null
        }
    }

    fun stopSpeaking() {
        pendingOnDone = null
        activeUtteranceId = null
        runCatching { tts?.stop() }
    }

    fun release() {
        cancelWatchdog()
        activeSessionActive = false
        activeOnEnded = null
        destroyRecognizer()
        stopSpeaking()
        runCatching { tts?.shutdown() }
        tts = null
    }
}
