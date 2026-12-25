package com.example.device

import android.app.Notification
import android.app.RemoteInput
import android.content.pm.PackageManager
import android.os.Build
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.speech.tts.TextToSpeech
import android.util.Log
import com.example.data.IncomingMessage
import com.example.data.IncomingMessageStore
import java.util.Locale
import java.util.UUID

private const val TAG = "SaathiNotifListener"

class SaathiNotificationListener : NotificationListenerService() {

    private var backgroundTts: TextToSpeech? = null
    private var isTtsReady = false

    private val knownMessagingPackages = setOf(
        "com.whatsapp",
        "com.whatsapp.w4b",
        "org.telegram.messenger",
        "org.telegram.plus",
        "com.google.android.apps.messaging",
        "com.samsung.android.messaging",
        "com.android.mms",
        "com.instagram.android",
        "com.facebook.orca",
        "org.thoughtcrime.securesms",
        "com.snapchat.android"
    )

    override fun onCreate() {
        super.onCreate()
        runCatching {
            backgroundTts = TextToSpeech(applicationContext) { status ->
                if (status == TextToSpeech.SUCCESS) {
                    val indianEnglish = Locale.Builder().setLanguage("en").setRegion("IN").build()
                    val res = backgroundTts?.setLanguage(indianEnglish)
                    if (res == TextToSpeech.LANG_MISSING_DATA || res == TextToSpeech.LANG_NOT_SUPPORTED) {
                        backgroundTts?.language = Locale.getDefault()
                    }
                    backgroundTts?.setSpeechRate(1.02f)
                    isTtsReady = true
                }
            }
        }.onFailure {
            Log.w(TAG, "Background TTS init failed", it)
        }
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        IncomingMessageStore.setListenerConnected(true)
        Log.i(TAG, "Notification listener connected")
    }

    override fun onListenerDisconnected() {
        super.onListenerDisconnected()
        IncomingMessageStore.setListenerConnected(false)
        Log.i(TAG, "Notification listener disconnected")
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        runCatching { handleNotificationPosted(sbn) }.onFailure { error ->
            Log.w(TAG, "Failed to process notification", error)
        }
    }

    private fun handleNotificationPosted(sbn: StatusBarNotification?) {
        sbn ?: return
        val pkg = sbn.packageName ?: return
        if (pkg == packageName) return

        val notification = sbn.notification ?: return
        // Ignore ongoing notifications (e.g. media controls, calls in progress) and group summaries
        if ((notification.flags and Notification.FLAG_GROUP_SUMMARY) != 0) return
        if ((notification.flags and Notification.FLAG_ONGOING_EVENT) != 0) return

        val (replyAction, remoteInput) = findDirectReplyAction(notification)
        val isKnownMessenger = pkg in knownMessagingPackages
        // Only capture real messaging notifications or anything with a direct Reply action
        if (!isKnownMessenger && replyAction == null) return

        val (sender, text) = extractSenderAndText(notification)
        if (sender.isBlank() && text.isBlank()) return
        if (text.equals("Checking for new messages", ignoreCase = true)) return
        if (text.contains("new messages", ignoreCase = true) && replyAction == null) return

        val appLabel = resolveAppLabel(pkg)
        val incoming = IncomingMessage(
            id = "${sbn.key}_${sbn.postTime}_${UUID.randomUUID().toString().take(6)}",
            notificationKey = sbn.key,
            packageName = pkg,
            appLabel = appLabel,
            sender = sender.take(120).ifBlank { appLabel },
            text = text.take(2000).ifBlank { "(New message)" },
            timestampMillis = sbn.postTime.takeIf { it > 0L } ?: System.currentTimeMillis(),
            replyAction = replyAction,
            remoteInput = remoteInput
        )

        val accepted = IncomingMessageStore.onMessageReceived(incoming)
        if (!accepted) return

        // If the app is in background, announce directly from the listener service.
        // When foreground, SaathiViewModel handles TTS + interactive prompt card + optional auto-listen.
        if (!IncomingMessageStore.isAppInForeground.value) {
            val settings = IncomingMessageStore.loadSettings(applicationContext)
            if (settings.announceEnabled) {
                val announcement = IncomingMessageStore.buildPromptAnnouncement(
                    message = incoming,
                    readBodyAloud = settings.readBodyAloud
                )
                speakInBackground(announcement)
            }
        }
    }

    private fun findDirectReplyAction(
        notification: Notification
    ): Pair<Notification.Action?, RemoteInput?> {
        val actions = notification.actions ?: return null to null
        var fallbackAction: Notification.Action? = null
        var fallbackInput: RemoteInput? = null

        for (action in actions) {
            val inputs = action.remoteInputs ?: continue
            val textInput = inputs.firstOrNull { it.allowFreeFormInput } ?: inputs.firstOrNull()
            if (textInput != null && action.actionIntent != null) {
                val title = action.title?.toString()?.lowercase(Locale.ROOT).orEmpty()
                if ("reply" in title || "jawab" in title || "send" in title) {
                    return action to textInput
                }
                if (fallbackAction == null) {
                    fallbackAction = action
                    fallbackInput = textInput
                }
            }
        }
        return fallbackAction to fallbackInput
    }

    @Suppress("DEPRECATION")
    private fun extractSenderAndText(notification: Notification): Pair<String, String> {
        val extras = notification.extras ?: return "" to ""

        val rawMessages = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            extras.getParcelableArray(Notification.EXTRA_MESSAGES, android.os.Bundle::class.java)
        } else {
            extras.getParcelableArray(Notification.EXTRA_MESSAGES)
                ?.filterIsInstance<android.os.Bundle>()
                ?.toTypedArray()
        }

        if (!rawMessages.isNullOrEmpty()) {
            val last = rawMessages.last()
            val msgText = last.getCharSequence("text")?.toString()?.trim().orEmpty()
            val senderName = last.getCharSequence("sender")?.toString()?.trim().orEmpty()
                .ifBlank {
                    extras.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE)?.toString()?.trim().orEmpty()
                }
                .ifBlank {
                    extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
                }
            if (msgText.isNotEmpty()) {
                return senderName to msgText
            }
        }

        val title = extras.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE)?.toString()?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?: extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
        val bigText = extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString()?.trim()
            ?.takeIf { it.isNotEmpty() }
        val plainText = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim().orEmpty()

        return title to (bigText ?: plainText)
    }

    private fun resolveAppLabel(pkg: String): String {
        return when (pkg) {
            "com.whatsapp" -> "WhatsApp"
            "com.whatsapp.w4b" -> "WhatsApp Business"
            "org.telegram.messenger", "org.telegram.plus" -> "Telegram"
            "com.google.android.apps.messaging",
            "com.samsung.android.messaging",
            "com.android.mms" -> "SMS"
            "com.instagram.android" -> "Instagram"
            "com.facebook.orca" -> "Messenger"
            "org.thoughtcrime.securesms" -> "Signal"
            else -> runCatching {
                val appInfo = packageManager.getApplicationInfo(pkg, PackageManager.GET_META_DATA)
                packageManager.getApplicationLabel(appInfo).toString()
            }.getOrDefault("Message")
        }
    }

    private fun speakInBackground(text: String) {
        if (!isTtsReady || text.isBlank()) return
        runCatching {
            val containsDevanagari = text.any { it in '\u0900'..'\u097F' }
            val desiredLocale = if (containsDevanagari) {
                Locale.Builder().setLanguage("hi").setRegion("IN").build()
            } else {
                Locale.Builder().setLanguage("en").setRegion("IN").build()
            }
            val result = backgroundTts?.setLanguage(desiredLocale)
            if (result == TextToSpeech.LANG_MISSING_DATA || result == TextToSpeech.LANG_NOT_SUPPORTED) {
                backgroundTts?.language = Locale.getDefault()
            }
            backgroundTts?.speak(text, TextToSpeech.QUEUE_ADD, null, "saathi_bg_msg")
        }.onFailure {
            Log.w(TAG, "Background TTS speak failed", it)
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        IncomingMessageStore.setListenerConnected(false)
        runCatching {
            backgroundTts?.stop()
            backgroundTts?.shutdown()
        }
        backgroundTts = null
    }
}
