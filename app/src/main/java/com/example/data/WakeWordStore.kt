package com.example.data

import android.content.Context
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Locale

enum class WakeWordPhase {
    STOPPED,
    LISTENING_FOR_NAME,
    GREETING,
    LISTENING_COMMAND,
    PAUSED,
    ERROR
}

data class WakeWordSettings(
    val enabled: Boolean = false,
    val wakeName: String = "Saathi",
    val greetingPrompt: String = "Haan ji, boliye kya karna hai?"
)

data class WakeWordState(
    val phase: WakeWordPhase = WakeWordPhase.STOPPED,
    val wakeName: String = "Saathi",
    val statusText: String = "Off — tap to enable",
    val lastTranscript: String = "",
    val errorMessage: String? = null
)

data class WakeMatch(
    val matchedWord: String,
    val commandAfter: String
)

object WakeWordStore {

    private const val PREFS_NAME = "saathi_prefs"
    private const val KEY_WAKE_ENABLED = "wake_word_enabled"
    private const val KEY_WAKE_NAME = "wake_word_name"
    private const val KEY_WAKE_GREETING = "wake_word_greeting"

    private val _state = MutableStateFlow(WakeWordState())
    val state: StateFlow<WakeWordState> = _state.asStateFlow()

    private val _commandEvents = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val commandEvents: SharedFlow<String> = _commandEvents.asSharedFlow()

    private val _pendingCommand = MutableStateFlow<String?>(null)
    val pendingCommand: StateFlow<String?> = _pendingCommand.asStateFlow()

    fun loadSettings(context: Context): WakeWordSettings {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val rawName = prefs.getString(KEY_WAKE_NAME, "Saathi")?.trim().orEmpty()
        val rawGreeting = prefs.getString(KEY_WAKE_GREETING, "Haan ji, boliye kya karna hai?")?.trim().orEmpty()
        return WakeWordSettings(
            enabled = prefs.getBoolean(KEY_WAKE_ENABLED, false),
            wakeName = rawName.ifEmpty { "Saathi" },
            greetingPrompt = rawGreeting.ifEmpty { "Haan ji, boliye kya karna hai?" }
        )
    }

    fun saveSettings(context: Context, settings: WakeWordSettings) {
        val safeName = settings.wakeName.trim().take(24).ifEmpty { "Saathi" }
        val safeGreeting = settings.greetingPrompt.trim().take(120)
            .ifEmpty { "Haan ji, boliye kya karna hai?" }
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_WAKE_ENABLED, settings.enabled)
            .putString(KEY_WAKE_NAME, safeName)
            .putString(KEY_WAKE_GREETING, safeGreeting)
            .apply()
        _state.value = _state.value.copy(wakeName = safeName)
    }

    fun updateState(
        phase: WakeWordPhase,
        wakeName: String = _state.value.wakeName,
        statusText: String = defaultStatusText(phase, wakeName),
        lastTranscript: String = _state.value.lastTranscript,
        errorMessage: String? = null
    ) {
        _state.value = WakeWordState(
            phase = phase,
            wakeName = wakeName,
            statusText = statusText,
            lastTranscript = lastTranscript,
            errorMessage = errorMessage
        )
    }

    fun emitCommand(command: String) {
        val cleaned = command.trim()
        if (cleaned.isEmpty()) return
        val emitted = _commandEvents.tryEmit(cleaned)
        if (!emitted || !IncomingMessageStore.isAppInForeground.value) {
            _pendingCommand.value = cleaned
        }
    }

    fun consumePendingCommand(): String? {
        val cmd = _pendingCommand.value
        _pendingCommand.value = null
        return cmd
    }

    private fun defaultStatusText(phase: WakeWordPhase, wakeName: String): String = when (phase) {
        WakeWordPhase.STOPPED -> "Off — tap to enable"
        WakeWordPhase.LISTENING_FOR_NAME -> "Sun raha hoon: \"$wakeName\" bolein"
        WakeWordPhase.GREETING -> "Poocch raha hoon: Kya karna hai?"
        WakeWordPhase.LISTENING_COMMAND -> "Boliye kya karna hai…"
        WakeWordPhase.PAUSED -> "Paused (mic in use)"
        WakeWordPhase.ERROR -> "Wake word ruk gaya"
    }

    fun matchWakePhrase(transcript: String, wakeName: String): WakeMatch? {
        val trimmedTranscript = transcript.trim()
        if (trimmedTranscript.isEmpty()) return null

        val lowerWake = wakeName.trim().lowercase(Locale.ROOT).ifEmpty { "saathi" }
        val candidates = buildList {
            add(lowerWake)
            if (lowerWake == "saathi" || lowerWake == "sathi") {
                add("saathi")
                add("sathi")
                add("saati")
                add("sathy")
                add("साथी")
            }
        }.distinct()

        val lowerTranscript = trimmedTranscript.lowercase(Locale.ROOT)
        for (word in candidates) {
            val idx = findStandaloneMatchIndex(lowerTranscript, word)
            if (idx >= 0) {
                val afterRaw = trimmedTranscript.substring((idx + word.length).coerceAtMost(trimmedTranscript.length))
                val cleanedAfter = afterRaw
                    .trimStart(' ', ',', '.', '!', '?', ':', ';', '-')
                    .trim()
                return WakeMatch(matchedWord = word, commandAfter = cleanedAfter)
            }
        }
        return null
    }

    private fun findStandaloneMatchIndex(text: String, target: String): Int {
        var startIndex = 0
        while (startIndex <= text.length - target.length) {
            val idx = text.indexOf(target, startIndex)
            if (idx < 0) return -1
            val beforeOk = idx == 0 || !text[idx - 1].isLetterOrDigit()
            val end = idx + target.length
            val afterOk = end >= text.length || !text[end].isLetterOrDigit()
            if (beforeOk && afterOk) return idx
            startIndex = idx + 1
        }
        return -1
    }
}
