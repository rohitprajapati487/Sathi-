package com.example.data

import android.graphics.Bitmap
import android.graphics.drawable.Drawable
import org.json.JSONObject

enum class DeviceActionType(val wireName: String, val displayLabel: String) {
    NONE("NONE", "Answer"),
    OPEN_APP("OPEN_APP", "Open App"),
    SET_ALARM("SET_ALARM", "Set Alarm"),
    SET_TIMER("SET_TIMER", "Set Timer"),
    TOGGLE_FLASHLIGHT("TOGGLE_FLASHLIGHT", "Flashlight"),
    DIAL_NUMBER("DIAL_NUMBER", "Dial Call"),
    SEND_SMS("SEND_SMS", "Compose SMS"),
    SEND_WHATSAPP("SEND_WHATSAPP", "WhatsApp"),
    SEND_EMAIL("SEND_EMAIL", "Send Email"),
    OPEN_CAMERA("OPEN_CAMERA", "Open Camera"),
    WEB_SEARCH("WEB_SEARCH", "Web Search"),
    OPEN_URL("OPEN_URL", "Open Link"),
    OPEN_MAPS("OPEN_MAPS", "Maps"),
    PLAY_MEDIA("PLAY_MEDIA", "Play Media"),
    OPEN_SETTINGS("OPEN_SETTINGS", "Settings"),
    CREATE_CALENDAR_EVENT("CREATE_CALENDAR_EVENT", "Calendar Event"),
    SAVE_NOTE("SAVE_NOTE", "Save Note"),
    COPY_TEXT("COPY_TEXT", "Copy Text"),
    SHARE_TEXT("SHARE_TEXT", "Share Text"),
    SHOW_DEVICE_STATUS("SHOW_DEVICE_STATUS", "Device Status"),
    ADJUST_VOLUME("ADJUST_VOLUME", "Volume");

    companion object {
        fun fromWireName(value: String?): DeviceActionType {
            if (value.isNullOrBlank()) return NONE
            return entries.firstOrNull { it.wireName.equals(value.trim(), ignoreCase = true) } ?: NONE
        }
    }
}

data class MobileAction(
    val type: DeviceActionType,
    val title: String,
    val summary: String,
    val appName: String? = null,
    val phoneNumber: String? = null,
    val emailAddress: String? = null,
    val subject: String? = null,
    val message: String? = null,
    val hour: Int? = null,
    val minute: Int? = null,
    val durationSeconds: Int? = null,
    val settingTarget: String? = null,
    val query: String? = null,
    val url: String? = null,
    val noteTitle: String? = null,
    val noteContent: String? = null,
    val torchOn: Boolean? = null,
    val volumeAction: String? = null
) {
    fun toJsonString(): String {
        return JSONObject().apply {
            put("type", type.wireName)
            put("title", title)
            put("summary", summary)
            appName?.let { put("appName", it) }
            phoneNumber?.let { put("phoneNumber", it) }
            emailAddress?.let { put("emailAddress", it) }
            subject?.let { put("subject", it) }
            message?.let { put("message", it) }
            hour?.let { put("hour", it) }
            minute?.let { put("minute", it) }
            durationSeconds?.let { put("durationSeconds", it) }
            settingTarget?.let { put("settingTarget", it) }
            query?.let { put("query", it) }
            url?.let { put("url", it) }
            noteTitle?.let { put("noteTitle", it) }
            noteContent?.let { put("noteContent", it) }
            torchOn?.let { put("torchOn", it) }
            volumeAction?.let { put("volumeAction", it) }
        }.toString()
    }

    companion object {
        fun fromJsonString(raw: String): MobileAction? {
            return runCatching {
                val obj = JSONObject(raw)
                val type = DeviceActionType.fromWireName(obj.optString("type"))
                if (type == DeviceActionType.NONE) return@runCatching null
                MobileAction(
                    type = type,
                    title = obj.optString("title", type.displayLabel),
                    summary = obj.optString("summary", ""),
                    appName = obj.optString("appName").takeIf { it.isNotBlank() },
                    phoneNumber = obj.optString("phoneNumber").takeIf { it.isNotBlank() },
                    emailAddress = obj.optString("emailAddress").takeIf { it.isNotBlank() },
                    subject = obj.optString("subject").takeIf { it.isNotBlank() },
                    message = obj.optString("message").takeIf { it.isNotBlank() },
                    hour = if (obj.has("hour") && !obj.isNull("hour")) obj.optInt("hour") else null,
                    minute = if (obj.has("minute") && !obj.isNull("minute")) obj.optInt("minute") else null,
                    durationSeconds = if (obj.has("durationSeconds") && !obj.isNull("durationSeconds")) obj.optInt("durationSeconds") else null,
                    settingTarget = obj.optString("settingTarget").takeIf { it.isNotBlank() },
                    query = obj.optString("query").takeIf { it.isNotBlank() },
                    url = obj.optString("url").takeIf { it.isNotBlank() },
                    noteTitle = obj.optString("noteTitle").takeIf { it.isNotBlank() },
                    noteContent = obj.optString("noteContent").takeIf { it.isNotBlank() },
                    torchOn = if (obj.has("torchOn") && !obj.isNull("torchOn")) obj.optBoolean("torchOn") else null,
                    volumeAction = obj.optString("volumeAction").takeIf { it.isNotBlank() }
                )
            }.getOrNull()
        }
    }
}

data class ActionExecutionResult(
    val success: Boolean,
    val statusLabel: String,
    val feedbackMessage: String,
    val torchStateAfter: Boolean? = null
)

data class ChatMessage(
    val id: String,
    val isUser: Boolean,
    val text: String,
    val timestampMillis: Long = System.currentTimeMillis(),
    val attachedImage: Bitmap? = null,
    val action: MobileAction? = null,
    val actionResult: ActionExecutionResult? = null,
    val followUps: List<String> = emptyList(),
    val codeSnippet: String? = null,
    val codeLanguage: String? = null,
    val isError: Boolean = false
)

data class DeviceStatus(
    val batteryPercent: Int = 0,
    val isCharging: Boolean = false,
    val networkLabel: String = "Offline",
    val isConnected: Boolean = false,
    val freeStorageGb: Float = 0f,
    val totalStorageGb: Float = 0f,
    val mediaVolumePercent: Int = 0,
    val hasFlashlight: Boolean = false,
    val isFlashlightOn: Boolean = false
)

data class InstalledAppInfo(
    val label: String,
    val packageName: String,
    val icon: Drawable?
)

data class SmartToolPrompt(
    val id: String,
    val title: String,
    val subtitle: String,
    val prompt: String
)

sealed interface AssistantUiState {
    data object Idle : AssistantUiState
    data object Thinking : AssistantUiState
    data class Error(val message: String) : AssistantUiState
}
