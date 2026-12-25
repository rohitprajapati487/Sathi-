package com.example.device

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.example.MainActivity
import com.example.R
import com.example.data.IncomingMessageStore
import com.example.data.WakeWordPhase
import com.example.data.WakeWordStore
import java.util.Locale

private const val TAG = "SaathiWakeWordService"
private const val CHANNEL_ID = "saathi_wake_word_channel"
private const val COMMAND_CHANNEL_ID = "saathi_wake_command_channel"
private const val FOREGROUND_NOTIF_ID = 4101
private const val COMMAND_NOTIF_ID = 4102

class SaathiWakeWordService : Service() {

    companion object {
        const val ACTION_START = "com.example.action.WAKE_START"
        const val ACTION_STOP = "com.example.action.WAKE_STOP"
        const val ACTION_PAUSE = "com.example.action.WAKE_PAUSE"
        const val ACTION_RESUME = "com.example.action.WAKE_RESUME"
        const val EXTRA_WAKE_COMMAND = "extra_wake_command"

        fun start(context: Context) {
            val intent = Intent(context, SaathiWakeWordService::class.java).apply {
                action = ACTION_START
            }
            ContextCompat.startForegroundService(context, intent)
        }

        fun stop(context: Context) {
            val intent = Intent(context, SaathiWakeWordService::class.java).apply {
                action = ACTION_STOP
            }
            runCatching { context.stopService(intent) }
            WakeWordStore.updateState(WakeWordPhase.STOPPED)
        }

        fun pause(context: Context) {
            if (WakeWordStore.state.value.phase == WakeWordPhase.STOPPED) return
            val intent = Intent(context, SaathiWakeWordService::class.java).apply {
                action = ACTION_PAUSE
            }
            runCatching { context.startService(intent) }
        }

        fun resume(context: Context) {
            if (!WakeWordStore.loadSettings(context).enabled) return
            val intent = Intent(context, SaathiWakeWordService::class.java).apply {
                action = ACTION_RESUME
            }
            runCatching { context.startService(intent) }
        }
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private var speechRecognizer: SpeechRecognizer? = null
    private var tts: TextToSpeech? = null
    private var isTtsReady = false
    private var isPaused = false
    private var isDestroyed = false
    private var mode: ListenMode = ListenMode.WAKE_WORD
    private var restartRunnable: Runnable? = null

    private enum class ListenMode {
        WAKE_WORD,
        COMMAND
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        createNotificationChannels()
        initTts()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                val settings = WakeWordStore.loadSettings(this)
                WakeWordStore.saveSettings(this, settings.copy(enabled = false))
                shutdownService()
                return START_NOT_STICKY
            }
            ACTION_PAUSE -> {
                isPaused = true
                cancelScheduledRestart()
                destroyRecognizer()
                val name = WakeWordStore.loadSettings(this).wakeName
                WakeWordStore.updateState(WakeWordPhase.PAUSED, wakeName = name)
                updateForegroundNotification("Paused — mic free hone ka intezaar")
                return START_STICKY
            }
            ACTION_RESUME -> {
                if (isPaused) {
                    isPaused = false
                    startListeningLoop(ListenMode.WAKE_WORD, delayMs = 250L)
                }
                return START_STICKY
            }
            else -> {
                val hasMic = ContextCompat.checkSelfPermission(
                    this,
                    Manifest.permission.RECORD_AUDIO
                ) == PackageManager.PERMISSION_GRANTED
                if (!hasMic) {
                    WakeWordStore.updateState(
                        phase = WakeWordPhase.ERROR,
                        statusText = "Microphone permission chahiye",
                        errorMessage = "Wake Word ke liye Microphone permission ON karein."
                    )
                    stopSelf()
                    return START_NOT_STICKY
                }

                val settings = WakeWordStore.loadSettings(this)
                val notification = buildForegroundNotification("Sun raha hoon: \"${settings.wakeName}\" bolein")
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    startForeground(
                        FOREGROUND_NOTIF_ID,
                        notification,
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
                    )
                } else {
                    startForeground(FOREGROUND_NOTIF_ID, notification)
                }

                isPaused = false
                if (!SpeechRecognizer.isRecognitionAvailable(this)) {
                    WakeWordStore.updateState(
                        phase = WakeWordPhase.ERROR,
                        wakeName = settings.wakeName,
                        statusText = "Speech Recognition unavailable",
                        errorMessage = "Is phone par Voice Recognition service available nahi hai."
                    )
                    stopSelf()
                    return START_NOT_STICKY
                }

                startListeningLoop(ListenMode.WAKE_WORD, delayMs = 200L)
                return START_STICKY
            }
        }
    }

    private fun initTts() {
        runCatching {
            tts = TextToSpeech(applicationContext) { status ->
                if (status == TextToSpeech.SUCCESS) {
                    val indianEnglish = Locale.Builder().setLanguage("en").setRegion("IN").build()
                    val res = tts?.setLanguage(indianEnglish)
                    if (res == TextToSpeech.LANG_MISSING_DATA || res == TextToSpeech.LANG_NOT_SUPPORTED) {
                        tts?.language = Locale.getDefault()
                    }
                    tts?.setSpeechRate(1.03f)
                    isTtsReady = true
                }
            }
        }.onFailure {
            Log.w(TAG, "Wake TTS init failed", it)
        }
    }

    private fun startListeningLoop(targetMode: ListenMode, delayMs: Long) {
        if (isDestroyed || isPaused) return
        cancelScheduledRestart()
        val runnable = Runnable {
            if (isDestroyed || isPaused) return@Runnable
            mode = targetMode
            val settings = WakeWordStore.loadSettings(this)
            if (targetMode == ListenMode.WAKE_WORD) {
                WakeWordStore.updateState(
                    phase = WakeWordPhase.LISTENING_FOR_NAME,
                    wakeName = settings.wakeName
                )
                updateForegroundNotification("Sun raha hoon: \"${settings.wakeName}\" bolein")
            } else {
                WakeWordStore.updateState(
                    phase = WakeWordPhase.LISTENING_COMMAND,
                    wakeName = settings.wakeName
                )
                updateForegroundNotification("Boliye kya karna hai…")
            }
            launchRecognizer()
        }
        restartRunnable = runnable
        mainHandler.postDelayed(runnable, delayMs)
    }

    private fun launchRecognizer() {
        destroyRecognizer()
        runCatching {
            speechRecognizer = SpeechRecognizer.createSpeechRecognizer(this).apply {
                setRecognitionListener(object : RecognitionListener {
                    override fun onReadyForSpeech(params: Bundle?) {}
                    override fun onBeginningOfSpeech() {}
                    override fun onRmsChanged(rmsdB: Float) {}
                    override fun onBufferReceived(buffer: ByteArray?) {}
                    override fun onEndOfSpeech() {}
                    override fun onEvent(eventType: Int, params: Bundle?) {}

                    override fun onPartialResults(partialResults: Bundle?) {
                        if (isDestroyed || isPaused) return
                        val text = partialResults
                            ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                            ?.firstOrNull()
                            .orEmpty()
                        if (text.isBlank()) return
                        if (mode == ListenMode.WAKE_WORD) {
                            val settings = WakeWordStore.loadSettings(this@SaathiWakeWordService)
                            val match = WakeWordStore.matchWakePhrase(text, settings.wakeName)
                            if (match != null && match.commandAfter.isEmpty()) {
                                // Trigger immediately on partial wake-word match for snappy response
                                onWakeWordDetected(match.commandAfter)
                            }
                        }
                    }

                    override fun onResults(results: Bundle?) {
                        if (isDestroyed || isPaused) return
                        val text = results
                            ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                            ?.firstOrNull()
                            ?.trim()
                            .orEmpty()
                        if (mode == ListenMode.WAKE_WORD) {
                            val settings = WakeWordStore.loadSettings(this@SaathiWakeWordService)
                            val match = WakeWordStore.matchWakePhrase(text, settings.wakeName)
                            if (match != null) {
                                onWakeWordDetected(match.commandAfter)
                            } else {
                                startListeningLoop(ListenMode.WAKE_WORD, delayMs = 350L)
                            }
                        } else {
                            if (text.isNotBlank()) {
                                handleCapturedCommand(text)
                            } else {
                                startListeningLoop(ListenMode.WAKE_WORD, delayMs = 450L)
                            }
                        }
                    }

                    override fun onError(error: Int) {
                        if (isDestroyed || isPaused) return
                        when (error) {
                            SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> {
                                WakeWordStore.updateState(
                                    phase = WakeWordPhase.ERROR,
                                    statusText = "Microphone permission removed",
                                    errorMessage = "Microphone permission required."
                                )
                                shutdownService()
                            }
                            SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> {
                                startListeningLoop(mode, delayMs = 900L)
                            }
                            SpeechRecognizer.ERROR_AUDIO -> {
                                startListeningLoop(ListenMode.WAKE_WORD, delayMs = 1200L)
                            }
                            else -> {
                                // No match / timeout — silently return to wake-word loop
                                startListeningLoop(ListenMode.WAKE_WORD, delayMs = 400L)
                            }
                        }
                    }
                })
            }

            val recIntent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, "en-IN")
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
                putExtra(
                    RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS,
                    if (mode == ListenMode.COMMAND) 1800L else 1200L
                )
            }
            speechRecognizer?.startListening(recIntent)
        }.onFailure { err ->
            Log.e(TAG, "Failed to start wake recognizer", err)
            startListeningLoop(ListenMode.WAKE_WORD, delayMs = 1200L)
        }
    }

    private fun onWakeWordDetected(commandAfter: String) {
        cancelScheduledRestart()
        destroyRecognizer()
        val settings = WakeWordStore.loadSettings(this)

        if (commandAfter.isNotBlank()) {
            WakeWordStore.updateState(
                phase = WakeWordPhase.LISTENING_COMMAND,
                wakeName = settings.wakeName,
                lastTranscript = commandAfter,
                statusText = "Command suna: $commandAfter"
            )
            handleCapturedCommand(commandAfter)
            return
        }

        WakeWordStore.updateState(
            phase = WakeWordPhase.GREETING,
            wakeName = settings.wakeName,
            statusText = settings.greetingPrompt
        )
        updateForegroundNotification(settings.greetingPrompt)
        speakPromptThenListen(settings.greetingPrompt)
    }

    private fun speakPromptThenListen(greeting: String) {
        if (!isTtsReady) {
            startListeningLoop(ListenMode.COMMAND, delayMs = 200L)
            return
        }
        runCatching {
            val utteranceId = "saathi_wake_${System.nanoTime()}"
            tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(id: String?) {}
                override fun onDone(id: String?) {
                    if (id == utteranceId && !isDestroyed && !isPaused) {
                        mainHandler.post {
                            startListeningLoop(ListenMode.COMMAND, delayMs = 120L)
                        }
                    }
                }
                @Deprecated("Deprecated in Java")
                override fun onError(id: String?) {
                    if (id == utteranceId && !isDestroyed && !isPaused) {
                        mainHandler.post {
                            startListeningLoop(ListenMode.COMMAND, delayMs = 200L)
                        }
                    }
                }
            })
            val containsDevanagari = greeting.any { it in '\u0900'..'\u097F' }
            val desiredLocale = if (containsDevanagari) {
                Locale.Builder().setLanguage("hi").setRegion("IN").build()
            } else {
                Locale.Builder().setLanguage("en").setRegion("IN").build()
            }
            tts?.setLanguage(desiredLocale)
            tts?.speak(greeting, TextToSpeech.QUEUE_FLUSH, null, utteranceId)
        }.onFailure {
            startListeningLoop(ListenMode.COMMAND, delayMs = 200L)
        }
    }

    private fun handleCapturedCommand(command: String) {
        val settings = WakeWordStore.loadSettings(this)
        WakeWordStore.updateState(
            phase = WakeWordPhase.LISTENING_FOR_NAME,
            wakeName = settings.wakeName,
            lastTranscript = command,
            statusText = "Chala raha hoon: $command"
        )
        WakeWordStore.emitCommand(command)

        if (!IncomingMessageStore.isAppInForeground.value) {
            postCommandReadyNotification(command)
        }

        // Return to passive wake-word listening after a brief pause
        startListeningLoop(ListenMode.WAKE_WORD, delayMs = 1400L)
    }

    private fun postCommandReadyNotification(command: String) {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
            putExtra(EXTRA_WAKE_COMMAND, command)
        }
        val pi = PendingIntent.getActivity(
            this,
            COMMAND_NOTIF_ID,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notif = NotificationCompat.Builder(this, COMMAND_CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle("Saathi command ready")
            .setContentText(command)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(pi)
            .build()
        val mgr = getSystemService(NotificationManager::class.java)
        runCatching { mgr?.notify(COMMAND_NOTIF_ID, notif) }
    }

    private fun buildForegroundNotification(contentText: String): Notification {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        val openPi = PendingIntent.getActivity(
            this,
            0,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val stopIntent = Intent(this, SaathiWakeWordService::class.java).apply {
            action = ACTION_STOP
        }
        val stopPi = PendingIntent.getService(
            this,
            1,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle("Saathi Wake Word Active")
            .setContentText(contentText)
            .setOngoing(true)
            .setContentIntent(openPi)
            .addAction(0, "Stop", stopPi)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
    }

    private fun updateForegroundNotification(contentText: String) {
        val mgr = getSystemService(NotificationManager::class.java)
        runCatching { mgr?.notify(FOREGROUND_NOTIF_ID, buildForegroundNotification(contentText)) }
    }

    private fun createNotificationChannels() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val mgr = getSystemService(NotificationManager::class.java) ?: return
            mgr.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_ID,
                    "Saathi Wake Word",
                    NotificationManager.IMPORTANCE_LOW
                ).apply {
                    description = "Shows when Saathi is listening for its wake name"
                }
            )
            mgr.createNotificationChannel(
                NotificationChannel(
                    COMMAND_CHANNEL_ID,
                    "Saathi Voice Commands",
                    NotificationManager.IMPORTANCE_HIGH
                ).apply {
                    description = "Opens captured voice commands when Saathi is in background"
                }
            )
        }
    }

    private fun cancelScheduledRestart() {
        restartRunnable?.let { mainHandler.removeCallbacks(it) }
        restartRunnable = null
    }

    private fun destroyRecognizer() {
        runCatching {
            speechRecognizer?.stopListening()
            speechRecognizer?.destroy()
        }
        speechRecognizer = null
    }

    private fun shutdownService() {
        isDestroyed = true
        cancelScheduledRestart()
        destroyRecognizer()
        runCatching {
            tts?.stop()
            tts?.shutdown()
        }
        tts = null
        WakeWordStore.updateState(WakeWordPhase.STOPPED)
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        if (!isDestroyed) {
            isDestroyed = true
            cancelScheduledRestart()
            destroyRecognizer()
            runCatching {
                tts?.stop()
                tts?.shutdown()
            }
            tts = null
            if (WakeWordStore.state.value.phase != WakeWordPhase.ERROR) {
                WakeWordStore.updateState(WakeWordPhase.STOPPED)
            }
        }
        super.onDestroy()
    }
}
