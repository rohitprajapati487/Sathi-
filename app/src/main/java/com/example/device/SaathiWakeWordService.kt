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
import android.media.AudioManager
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
import com.example.data.AppLanguage
import com.example.data.IncomingMessageStore
import com.example.data.LanguageStore
import com.example.data.WakeWordPhase
import com.example.data.WakeWordStore
import java.lang.ref.WeakReference
import java.util.Locale

private const val TAG = "SaathiWakeWordService"
private const val CHANNEL_ID = "saathi_wake_word_channel"
private const val COMMAND_CHANNEL_ID = "saathi_wake_command_channel"
private const val FOREGROUND_NOTIF_ID = 4101
private const val COMMAND_NOTIF_ID = 4102
private const val GREETING_FALLBACK_TIMEOUT_MS = 4_000L

class SaathiWakeWordService : Service() {

    companion object {
        const val ACTION_START = "com.example.action.WAKE_START"
        const val ACTION_STOP = "com.example.action.WAKE_STOP"
        const val ACTION_PAUSE = "com.example.action.WAKE_PAUSE"
        const val ACTION_RESUME = "com.example.action.WAKE_RESUME"
        const val EXTRA_WAKE_COMMAND = "extra_wake_command"

        @Volatile
        private var activeRef: WeakReference<SaathiWakeWordService>? = null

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
            // Pause synchronously in-process so manual mic immediately gets clean hardware access
            val instance = activeRef?.get()
            if (instance != null) {
                instance.pauseImmediate()
                return
            }
            if (WakeWordStore.state.value.phase == WakeWordPhase.STOPPED) return
            val intent = Intent(context, SaathiWakeWordService::class.java).apply {
                action = ACTION_PAUSE
            }
            runCatching { context.startService(intent) }
        }

        fun resume(context: Context) {
            if (!WakeWordStore.loadSettings(context).enabled) return
            val instance = activeRef?.get()
            if (instance != null) {
                instance.resumeWithDelay(delayMs = 550L)
                return
            }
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
    private var activeUtteranceId: String? = null
    private var greetingTimeoutRunnable: Runnable? = null

    private var isPaused = false
    private var isDestroyed = false
    private var mode: ListenMode = ListenMode.WAKE_WORD
    private var restartRunnable: Runnable? = null
    private var consecutiveErrors = 0
    private var lastNotificationText: String? = null
    private var audioManager: AudioManager? = null
    private val mutedStreams = mutableSetOf<Int>()
    private var unmuteRunnable: Runnable? = null

    private enum class ListenMode {
        WAKE_WORD,
        COMMAND
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        activeRef = WeakReference(this)
        audioManager = getSystemService(AudioManager::class.java)
        createNotificationChannels()
        initTts()
    }

    private fun pauseImmediate() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post { pauseImmediate() }
            return
        }
        if (isDestroyed) return
        isPaused = true
        cancelScheduledRestart()
        cancelGreetingTimeout()
        activeUtteranceId = null
        runCatching { tts?.stop() }
        destroyRecognizer()
        restoreMutedStreams()
        val name = WakeWordStore.loadSettings(this).wakeName
        WakeWordStore.updateState(WakeWordPhase.PAUSED, wakeName = name)
        updateForegroundNotification("Paused — mic free hone ka intezaar")
    }

    private fun resumeWithDelay(delayMs: Long) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post { resumeWithDelay(delayMs) }
            return
        }
        if (isDestroyed || !isPaused) return
        isPaused = false
        consecutiveErrors = 0
        startListeningLoop(ListenMode.WAKE_WORD, delayMs = delayMs)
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
                pauseImmediate()
                return START_STICKY
            }
            ACTION_RESUME -> {
                resumeWithDelay(delayMs = 550L)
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
                val initialText = "Sun raha hoon: \"${settings.wakeName}\" bolein"
                lastNotificationText = initialText
                val notification = buildForegroundNotification(initialText)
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
                consecutiveErrors = 0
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

                startListeningLoop(ListenMode.WAKE_WORD, delayMs = 350L)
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
                    tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                        override fun onStart(id: String?) {}
                        override fun onDone(id: String?) {
                            if (id != null && id == activeUtteranceId && !isDestroyed && !isPaused) {
                                activeUtteranceId = null
                                mainHandler.post {
                                    cancelGreetingTimeout()
                                    startListeningLoop(ListenMode.COMMAND, delayMs = 200L)
                                }
                            }
                        }

                        @Deprecated("Deprecated in Java")
                        override fun onError(id: String?) {
                            if (id != null && id == activeUtteranceId && !isDestroyed && !isPaused) {
                                activeUtteranceId = null
                                mainHandler.post {
                                    cancelGreetingTimeout()
                                    startListeningLoop(ListenMode.COMMAND, delayMs = 250L)
                                }
                            }
                        }
                    })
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

    private fun nextBackoffDelayMs(baseMs: Long): Long {
        consecutiveErrors = (consecutiveErrors + 1).coerceAtMost(5)
        return when (consecutiveErrors) {
            1 -> maxOf(baseMs, 1_800L)
            2 -> maxOf(baseMs, 2_400L)
            3 -> 3_400L
            4 -> 4_600L
            else -> 6_000L
        }
    }

    private fun muteBeepStreamsTemporarily(durationMs: Long) {
        if (mode != ListenMode.WAKE_WORD) return
        val am = audioManager ?: return
        cancelUnmute()
        val candidateStreams = buildList {
            add(AudioManager.STREAM_SYSTEM)
            add(AudioManager.STREAM_NOTIFICATION)
            val musicActive = runCatching { am.isMusicActive }.getOrDefault(false)
            if (!musicActive) {
                add(AudioManager.STREAM_MUSIC)
            }
        }
        for (stream in candidateStreams) {
            runCatching {
                val alreadyMuted = am.isStreamMute(stream)
                if (!alreadyMuted && mutedStreams.add(stream)) {
                    am.adjustStreamVolume(stream, AudioManager.ADJUST_MUTE, 0)
                }
            }
        }
        if (mutedStreams.isNotEmpty()) {
            val runnable = Runnable { restoreMutedStreams() }
            unmuteRunnable = runnable
            mainHandler.postDelayed(runnable, durationMs)
        }
    }

    private fun restoreMutedStreams() {
        cancelUnmute()
        val am = audioManager ?: return
        if (mutedStreams.isEmpty()) return
        val toRestore = mutedStreams.toList()
        mutedStreams.clear()
        for (stream in toRestore) {
            runCatching {
                am.adjustStreamVolume(stream, AudioManager.ADJUST_UNMUTE, 0)
            }
        }
    }

    private fun cancelUnmute() {
        unmuteRunnable?.let { mainHandler.removeCallbacks(it) }
        unmuteRunnable = null
    }

    private fun launchRecognizer() {
        if (isDestroyed || isPaused) return
        runCatching {
            val recognizer = speechRecognizer ?: SpeechRecognizer.createSpeechRecognizer(this).also {
                speechRecognizer = it
            }
            recognizer.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) {}
                override fun onBeginningOfSpeech() {}
                override fun onRmsChanged(rmsdB: Float) {}
                override fun onBufferReceived(buffer: ByteArray?) {}
                override fun onEndOfSpeech() {
                    if (mode == ListenMode.WAKE_WORD) {
                        muteBeepStreamsTemporarily(durationMs = 450L)
                    }
                }
                override fun onEvent(eventType: Int, params: Bundle?) {}
                override fun onPartialResults(partialResults: Bundle?) {}

                override fun onResults(results: Bundle?) {
                    if (isDestroyed || isPaused) return
                    consecutiveErrors = 0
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
                            // Calm delay to avoid thrashing SpeechRecognizer or triggering chimes rapidly
                            startListeningLoop(ListenMode.WAKE_WORD, delayMs = 1_500L)
                        }
                    } else {
                        if (text.isNotBlank()) {
                            handleCapturedCommand(text)
                        } else {
                            startListeningLoop(ListenMode.WAKE_WORD, delayMs = 1_500L)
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
                            destroyRecognizer()
                            startListeningLoop(mode, delayMs = nextBackoffDelayMs(2_500L))
                        }
                        SpeechRecognizer.ERROR_AUDIO, SpeechRecognizer.ERROR_CLIENT -> {
                            destroyRecognizer()
                            startListeningLoop(ListenMode.WAKE_WORD, delayMs = nextBackoffDelayMs(2_200L))
                        }
                        SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> {
                            startListeningLoop(ListenMode.WAKE_WORD, delayMs = nextBackoffDelayMs(2_800L))
                        }
                        else -> {
                            // No match / speech timeout — back off gently instead of tight loop
                            val delay = nextBackoffDelayMs(1_800L)
                            startListeningLoop(ListenMode.WAKE_WORD, delayMs = delay)
                        }
                    }
                }
            })

            val selectedLang = LanguageStore.load(this)
            val recIntent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, selectedLang.speechLocale)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, selectedLang.speechLocale)
                putExtra(RecognizerIntent.EXTRA_ONLY_RETURN_LANGUAGE_PREFERENCE, false)
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false)
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
                putExtra(
                    RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS,
                    if (mode == ListenMode.COMMAND) 2_200L else 1_600L
                )
            }
            if (mode == ListenMode.WAKE_WORD) {
                muteBeepStreamsTemporarily(durationMs = 600L)
            } else {
                restoreMutedStreams()
            }
            recognizer.startListening(recIntent)
        }.onFailure { err ->
            Log.e(TAG, "Failed to start wake recognizer", err)
            restoreMutedStreams()
            destroyRecognizer()
            startListeningLoop(ListenMode.WAKE_WORD, delayMs = nextBackoffDelayMs(2_500L))
        }
    }

    private fun onWakeWordDetected(commandAfter: String) {
        cancelScheduledRestart()
        cancelGreetingTimeout()
        restoreMutedStreams()
        consecutiveErrors = 0
        runCatching { speechRecognizer?.cancel() }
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
        restoreMutedStreams()
        if (!isTtsReady) {
            startListeningLoop(ListenMode.COMMAND, delayMs = 250L)
            return
        }
        runCatching {
            val utteranceId = "saathi_wake_${System.nanoTime()}"
            activeUtteranceId = utteranceId
            val selectedLang = LanguageStore.load(this)
            val desiredLocale = if (selectedLang == AppLanguage.AUTO) {
                val containsDevanagari = greeting.any { it in '\u0900'..'\u097F' }
                if (containsDevanagari) {
                    Locale.Builder().setLanguage("hi").setRegion("IN").build()
                } else {
                    Locale.Builder().setLanguage("en").setRegion("IN").build()
                }
            } else {
                Locale.Builder().setLanguage(selectedLang.ttsLanguage).setRegion(selectedLang.ttsRegion).build()
            }
            val langRes = tts?.setLanguage(desiredLocale)
            if (langRes == TextToSpeech.LANG_MISSING_DATA || langRes == TextToSpeech.LANG_NOT_SUPPORTED) {
                tts?.language = Locale.getDefault()
            }
            tts?.speak(greeting, TextToSpeech.QUEUE_FLUSH, null, utteranceId)

            // Safety fallback in case TTS never invokes onDone on certain OEM engines
            val fallback = Runnable {
                if (activeUtteranceId == utteranceId && !isDestroyed && !isPaused) {
                    activeUtteranceId = null
                    startListeningLoop(ListenMode.COMMAND, delayMs = 150L)
                }
            }
            greetingTimeoutRunnable = fallback
            mainHandler.postDelayed(fallback, GREETING_FALLBACK_TIMEOUT_MS)
        }.onFailure {
            activeUtteranceId = null
            startListeningLoop(ListenMode.COMMAND, delayMs = 250L)
        }
    }

    private fun cancelGreetingTimeout() {
        greetingTimeoutRunnable?.let { mainHandler.removeCallbacks(it) }
        greetingTimeoutRunnable = null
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

        // Return to passive wake-word listening after a comfortable pause
        startListeningLoop(ListenMode.WAKE_WORD, delayMs = 2_000L)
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
            .setOnlyAlertOnce(true)
            .setContentIntent(openPi)
            .addAction(0, "Stop", stopPi)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
    }

    private fun updateForegroundNotification(contentText: String) {
        if (contentText == lastNotificationText) return
        lastNotificationText = contentText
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
            speechRecognizer?.cancel()
            speechRecognizer?.destroy()
        }
        speechRecognizer = null
    }

    private fun shutdownService() {
        isDestroyed = true
        if (activeRef?.get() === this) activeRef = null
        cancelScheduledRestart()
        cancelGreetingTimeout()
        activeUtteranceId = null
        destroyRecognizer()
        restoreMutedStreams()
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
            if (activeRef?.get() === this) activeRef = null
            cancelScheduledRestart()
            cancelGreetingTimeout()
            activeUtteranceId = null
            destroyRecognizer()
            restoreMutedStreams()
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
