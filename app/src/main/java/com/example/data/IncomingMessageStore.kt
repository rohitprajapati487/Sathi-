package com.example.data

import android.app.Notification
import android.app.RemoteInput
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.util.Log
import androidx.core.app.NotificationManagerCompat
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.abs

private const val TAG = "IncomingMessageStore"
private const val MAX_STORED_MESSAGES = 30
private const val DUPLICATE_WINDOW_MS = 10_000L

data class IncomingMessage(
    val id: String,
    val notificationKey: String,
    val packageName: String,
    val appLabel: String,
    val sender: String,
    val text: String,
    val timestampMillis: Long,
    val replyAction: Notification.Action? = null,
    val remoteInput: RemoteInput? = null,
    val isReplied: Boolean = false,
    val replySentText: String? = null,
    val isDismissed: Boolean = false
) {
    val canDirectReply: Boolean
        get() = replyAction != null && remoteInput != null
}

data class MessageReplySettings(
    val announceEnabled: Boolean = true,
    val readBodyAloud: Boolean = true,
    val autoListenAfterPrompt: Boolean = false
)

object IncomingMessageStore {

    private val _messages = MutableStateFlow<List<IncomingMessage>>(emptyList())
    val messages: StateFlow<List<IncomingMessage>> = _messages.asStateFlow()

    private val _latestPromptEvent = MutableSharedFlow<IncomingMessage>(extraBufferCapacity = 8)
    val latestPromptEvent: SharedFlow<IncomingMessage> = _latestPromptEvent.asSharedFlow()

    private val _isListenerConnected = MutableStateFlow(false)
    val isListenerConnected: StateFlow<Boolean> = _isListenerConnected.asStateFlow()

    private val _isAppInForeground = MutableStateFlow(false)
    val isAppInForeground: StateFlow<Boolean> = _isAppInForeground.asStateFlow()

    private const val PREFS_NAME = "saathi_prefs"
    private const val KEY_MSG_ANNOUNCE = "msg_announce_enabled"
    private const val KEY_MSG_READ_BODY = "msg_read_body"
    private const val KEY_MSG_AUTO_LISTEN = "msg_auto_listen"

    fun setListenerConnected(connected: Boolean) {
        _isListenerConnected.value = connected
    }

    fun setAppInForeground(inForeground: Boolean) {
        _isAppInForeground.value = inForeground
    }

    fun isNotificationAccessEnabled(context: Context): Boolean {
        return runCatching {
            val enabledPackages = NotificationManagerCompat.getEnabledListenerPackages(context)
            enabledPackages.contains(context.packageName)
        }.getOrElse {
            val flat = Settings.Secure.getString(
                context.contentResolver,
                "enabled_notification_listeners"
            ).orEmpty()
            flat.split(":").any { it.trim() == context.packageName }
        }
    }

    fun loadSettings(context: Context): MessageReplySettings {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return MessageReplySettings(
            announceEnabled = prefs.getBoolean(KEY_MSG_ANNOUNCE, true),
            readBodyAloud = prefs.getBoolean(KEY_MSG_READ_BODY, true),
            autoListenAfterPrompt = prefs.getBoolean(KEY_MSG_AUTO_LISTEN, false)
        )
    }

    fun saveSettings(context: Context, settings: MessageReplySettings) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_MSG_ANNOUNCE, settings.announceEnabled)
            .putBoolean(KEY_MSG_READ_BODY, settings.readBodyAloud)
            .putBoolean(KEY_MSG_AUTO_LISTEN, settings.autoListenAfterPrompt)
            .apply()
    }

    fun onMessageReceived(message: IncomingMessage): Boolean {
        val current = _messages.value
        val duplicate = current.firstOrNull { existing ->
            existing.packageName == message.packageName &&
                existing.sender.equals(message.sender, ignoreCase = true) &&
                existing.text == message.text &&
                abs(message.timestampMillis - existing.timestampMillis) <= DUPLICATE_WINDOW_MS
        }
        if (duplicate != null) {
            return false
        }

        val updated = (listOf(message) + current)
            .distinctBy { it.id }
            .take(MAX_STORED_MESSAGES)
        _messages.value = updated
        _latestPromptEvent.tryEmit(message)
        return true
    }

    fun sendDirectReply(
        context: Context,
        messageId: String,
        replyText: String
    ): Result<String> {
        val trimmed = replyText.trim()
        if (trimmed.isEmpty()) {
            return Result.failure(IllegalArgumentException("Reply message khaali hai."))
        }
        val target = _messages.value.firstOrNull { it.id == messageId }
            ?: return Result.failure(IllegalStateException("Message ab available nahi hai."))

        val action = target.replyAction
        val remoteInput = target.remoteInput
        if (action == null || remoteInput == null) {
            return Result.failure(
                IllegalStateException("${target.appLabel} mein direct reply available nahi hai.")
            )
        }

        return runCatching {
            val fillIntent = Intent()
            val bundle = Bundle().apply {
                putCharSequence(remoteInput.resultKey, trimmed)
            }
            RemoteInput.addResultsToIntent(arrayOf(remoteInput), fillIntent, bundle)
            action.actionIntent.send(context, 0, fillIntent)

            _messages.value = _messages.value.map { msg ->
                if (msg.id == messageId) {
                    msg.copy(isReplied = true, replySentText = trimmed, isDismissed = true)
                } else {
                    msg
                }
            }
            "${target.sender} ko reply bhej diya gaya!"
        }.onFailure { err ->
            Log.e(TAG, "Failed to send direct reply", err)
        }
    }

    fun dismissMessage(messageId: String) {
        _messages.value = _messages.value.map { msg ->
            if (msg.id == messageId) msg.copy(isDismissed = true) else msg
        }
    }

    fun removeMessage(messageId: String) {
        _messages.value = _messages.value.filterNot { it.id == messageId }
    }

    fun clearAll() {
        _messages.value = emptyList()
    }

    fun buildPromptAnnouncement(
        message: IncomingMessage,
        readBodyAloud: Boolean
    ): String {
        val sender = message.sender.ifBlank { "Kisi" }
        val app = message.appLabel.ifBlank { "message" }
        return if (readBodyAloud && message.text.isNotBlank()) {
            val snippet = message.text.take(140)
            "$sender ka $app message aaya hai: $snippet. Kya reply karna hai?"
        } else {
            "$sender ka $app message aaya hai. Kya reply karna hai?"
        }
    }
}
