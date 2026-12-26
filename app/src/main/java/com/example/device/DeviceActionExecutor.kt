package com.example.device

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.StatFs
import android.provider.AlarmClock
import android.provider.CalendarContract
import android.provider.MediaStore
import android.provider.Settings
import android.util.Log
import com.example.data.ActionExecutionResult
import com.example.data.DeviceActionType
import com.example.data.DeviceStatus
import com.example.data.InstalledAppInfo
import com.example.data.MobileAction
import java.net.URLEncoder
import java.util.Calendar
import java.util.Locale

private const val TAG = "DeviceActionExecutor"

class DeviceActionExecutor(private val context: Context) {

    private val cameraManager: CameraManager? =
        context.getSystemService(Context.CAMERA_SERVICE) as? CameraManager
    private val audioManager: AudioManager? =
        context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    private val clipboardManager: ClipboardManager? =
        context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
    private val connectivityManager: ConnectivityManager? =
        context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager

    private val torchCameraId: String? by lazy {
        runCatching {
            cameraManager?.cameraIdList?.firstOrNull { id ->
                val chars = cameraManager.getCameraCharacteristics(id)
                val hasFlash = chars.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
                val facing = chars.get(CameraCharacteristics.LENS_FACING)
                hasFlash && facing == CameraCharacteristics.LENS_FACING_BACK
            }
        }.getOrNull()
    }

    @Volatile
    private var torchEnabled: Boolean = false

    private val torchCallback = object : CameraManager.TorchCallback() {
        override fun onTorchModeChanged(cameraId: String, enabled: Boolean) {
            if (cameraId == torchCameraId) {
                torchEnabled = enabled
            }
        }

        override fun onTorchModeUnavailable(cameraId: String) {
            if (cameraId == torchCameraId) {
                torchEnabled = false
            }
        }
    }

    init {
        runCatching {
            cameraManager?.registerTorchCallback(torchCallback, Handler(Looper.getMainLooper()))
        }
    }

    fun release() {
        runCatching {
            cameraManager?.unregisterTorchCallback(torchCallback)
        }
    }

    fun hasFlashlight(): Boolean = torchCameraId != null

    fun isFlashlightOn(): Boolean = currentTorchState()

    private fun currentTorchState(): Boolean = torchEnabled

    fun readDeviceStatus(): DeviceStatus {
        val batteryIntent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = batteryIntent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = batteryIntent?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
        val batteryPercent = if (level >= 0 && scale > 0) (level * 100) / scale else 0
        val status = batteryIntent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val isCharging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
            status == BatteryManager.BATTERY_STATUS_FULL

        val activeNetwork = connectivityManager?.activeNetwork
        val caps = activeNetwork?.let { connectivityManager?.getNetworkCapabilities(it) }
        val (connected, netLabel) = when {
            caps == null -> false to "Offline"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> true to "Wi-Fi"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> true to "Mobile Data"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> true to "Ethernet"
            else -> true to "Connected"
        }

        val statFs = runCatching { StatFs(Environment.getDataDirectory().path) }.getOrNull()
        val gb = 1024f * 1024f * 1024f
        val freeGb = statFs?.let { (it.availableBytes / gb) } ?: 0f
        val totalGb = statFs?.let { (it.totalBytes / gb) } ?: 0f

        val maxVol = audioManager?.getStreamMaxVolume(AudioManager.STREAM_MUSIC)?.coerceAtLeast(1) ?: 1
        val curVol = audioManager?.getStreamVolume(AudioManager.STREAM_MUSIC) ?: 0
        val volPercent = (curVol * 100) / maxVol

        return DeviceStatus(
            batteryPercent = batteryPercent,
            isCharging = isCharging,
            networkLabel = netLabel,
            isConnected = connected,
            freeStorageGb = freeGb,
            totalStorageGb = totalGb,
            mediaVolumePercent = volPercent,
            hasFlashlight = hasFlashlight(),
            isFlashlightOn = currentTorchState()
        )
    }

    fun toggleFlashlight(targetState: Boolean? = null): ActionExecutionResult {
        val camId = torchCameraId
            ?: return ActionExecutionResult(
                success = false,
                statusLabel = "Unavailable",
                feedbackMessage = "Is device mein flashlight available nahi hai.",
                torchStateAfter = false
            )
        val newState = targetState ?: !currentTorchState()
        return try {
            cameraManager?.setTorchMode(camId, newState)
            torchEnabled = newState
            val stateText = if (newState) "ON" else "OFF"
            ActionExecutionResult(
                success = true,
                statusLabel = "Torch $stateText",
                feedbackMessage = "Flashlight $stateText kar di gayi hai.",
                torchStateAfter = newState
            )
        } catch (e: Exception) {
            Log.e(TAG, "Failed to toggle flashlight", e)
            ActionExecutionResult(
                success = false,
                statusLabel = "Error",
                feedbackMessage = "Flashlight toggle nahi ho saki: ${e.localizedMessage ?: "unknown error"}",
                torchStateAfter = currentTorchState()
            )
        }
    }

    fun adjustVolume(action: String?): ActionExecutionResult {
        val manager = audioManager ?: return ActionExecutionResult(
            success = false,
            statusLabel = "Unavailable",
            feedbackMessage = "Audio controls available nahi hain."
        )
        return try {
            when (action?.lowercase(Locale.ROOT)) {
                "up", "increase", "badhao", "high" -> {
                    manager.adjustStreamVolume(
                        AudioManager.STREAM_MUSIC,
                        AudioManager.ADJUST_RAISE,
                        AudioManager.FLAG_SHOW_UI
                    )
                    ActionExecutionResult(true, "Volume Up", "Media volume badha diya gaya.")
                }
                "down", "decrease", "kam", "low" -> {
                    manager.adjustStreamVolume(
                        AudioManager.STREAM_MUSIC,
                        AudioManager.ADJUST_LOWER,
                        AudioManager.FLAG_SHOW_UI
                    )
                    ActionExecutionResult(true, "Volume Down", "Media volume kam kar diya gaya.")
                }
                "mute", "silent", "band" -> {
                    manager.adjustStreamVolume(
                        AudioManager.STREAM_MUSIC,
                        AudioManager.ADJUST_MUTE,
                        AudioManager.FLAG_SHOW_UI
                    )
                    ActionExecutionResult(true, "Muted", "Media volume mute kar diya gaya.")
                }
                "unmute" -> {
                    manager.adjustStreamVolume(
                        AudioManager.STREAM_MUSIC,
                        AudioManager.ADJUST_UNMUTE,
                        AudioManager.FLAG_SHOW_UI
                    )
                    ActionExecutionResult(true, "Unmuted", "Media volume unmute kar diya gaya.")
                }
                else -> {
                    manager.adjustStreamVolume(
                        AudioManager.STREAM_MUSIC,
                        AudioManager.ADJUST_SAME,
                        AudioManager.FLAG_SHOW_UI
                    )
                    ActionExecutionResult(true, "Volume Panel", "Volume panel khol diya gaya.")
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Volume adjust failed", e)
            ActionExecutionResult(false, "Error", "Volume change nahi ho saka.")
        }
    }

    private fun queryLauncherActivities(): List<android.content.pm.ResolveInfo> {
        val pm = context.packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        // Do NOT pass MATCH_DEFAULT_ONLY for CATEGORY_LAUNCHER — many apps (e.g. WhatsApp)
        // omit CATEGORY_DEFAULT on their launcher activity and would be filtered out.
        return runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.queryIntentActivities(intent, PackageManager.ResolveInfoFlags.of(0L))
            } else {
                @Suppress("DEPRECATION")
                pm.queryIntentActivities(intent, 0)
            }
        }.getOrDefault(emptyList())
    }

    fun getTopInstalledApps(limit: Int = 18): List<InstalledAppInfo> {
        val pm = context.packageManager
        val activities = queryLauncherActivities()

        val myPkg = context.packageName
        return activities
            .mapNotNull { info ->
                val pkg = info.activityInfo?.packageName ?: return@mapNotNull null
                if (pkg == myPkg) return@mapNotNull null
                val label = info.loadLabel(pm)?.toString()?.trim().orEmpty()
                if (label.isEmpty()) return@mapNotNull null
                val icon = runCatching { info.loadIcon(pm) }.getOrNull()
                InstalledAppInfo(label = label, packageName = pkg, icon = icon)
            }
            .distinctBy { it.packageName }
            .sortedBy { it.label.lowercase(Locale.ROOT) }
            .take(limit)
    }

    fun launchPackage(packageName: String, label: String): ActionExecutionResult {
        val launchIntent = context.packageManager.getLaunchIntentForPackage(packageName)
            ?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            ?: return ActionExecutionResult(false, "Not Found", "$label open nahi ho saka.")
        return startSafe(launchIntent, "Opened", "$label khol diya gaya.")
    }

    fun executeAction(
        action: MobileAction,
        onSaveNote: (title: String, content: String) -> Unit
    ): ActionExecutionResult {
        return when (action.type) {
            DeviceActionType.NONE -> ActionExecutionResult(true, "Done", "")

            DeviceActionType.TOGGLE_FLASHLIGHT -> toggleFlashlight(action.torchOn)

            DeviceActionType.ADJUST_VOLUME -> adjustVolume(action.volumeAction)

            DeviceActionType.SHOW_DEVICE_STATUS -> {
                val s = readDeviceStatus()
                val charge = if (s.isCharging) " (Charging)" else ""
                val msg = String.format(
                    Locale.getDefault(),
                    "Battery %d%%%s • %s • Storage %.1f GB free • Volume %d%%",
                    s.batteryPercent, charge, s.networkLabel, s.freeStorageGb, s.mediaVolumePercent
                )
                ActionExecutionResult(true, "Status Ready", msg)
            }

            DeviceActionType.OPEN_APP -> openAppByName(action.appName ?: action.query ?: action.title)

            DeviceActionType.SET_ALARM -> setAlarm(
                hour = action.hour ?: 7,
                minute = action.minute ?: 0,
                label = action.message ?: action.title.ifBlank { "Saathi Alarm" }
            )

            DeviceActionType.SET_TIMER -> setTimer(
                seconds = (action.durationSeconds ?: 300).coerceAtLeast(1),
                label = action.message ?: action.title.ifBlank { "Saathi Timer" }
            )

            DeviceActionType.DIAL_NUMBER -> dialNumber(action.phoneNumber.orEmpty())

            DeviceActionType.SEND_SMS -> composeSms(
                phone = action.phoneNumber.orEmpty(),
                body = action.message.orEmpty()
            )

            DeviceActionType.SEND_WHATSAPP -> openWhatsApp(
                phone = action.phoneNumber.orEmpty(),
                message = action.message.orEmpty()
            )

            DeviceActionType.SEND_EMAIL -> composeEmail(
                to = action.emailAddress.orEmpty(),
                subject = action.subject.orEmpty(),
                body = action.message.orEmpty()
            )

            DeviceActionType.OPEN_CAMERA -> openCamera()

            DeviceActionType.WEB_SEARCH -> webSearch(action.query ?: action.message ?: action.title)

            DeviceActionType.OPEN_URL -> openUrl(action.url ?: action.query.orEmpty())

            DeviceActionType.OPEN_MAPS -> openMaps(action.query ?: action.message.orEmpty())

            DeviceActionType.PLAY_MEDIA -> playMedia(action.query ?: action.message.orEmpty())

            DeviceActionType.OPEN_SETTINGS -> openSettings(action.settingTarget ?: action.query ?: "general")

            DeviceActionType.CREATE_CALENDAR_EVENT -> createCalendarEvent(
                title = action.title.ifBlank { action.noteTitle ?: "Event" },
                description = action.message ?: action.noteContent.orEmpty()
            )

            DeviceActionType.SAVE_NOTE -> {
                val title = action.noteTitle?.takeIf { it.isNotBlank() } ?: "Quick Note"
                val content = action.noteContent?.takeIf { it.isNotBlank() }
                    ?: action.message?.takeIf { it.isNotBlank() }
                    ?: action.summary
                onSaveNote(title, content)
                ActionExecutionResult(true, "Saved", "Note \"$title\" save ho gaya.")
            }

            DeviceActionType.COPY_TEXT -> {
                val text = action.message ?: action.noteContent ?: action.summary
                copyText(text)
            }

            DeviceActionType.SHARE_TEXT -> {
                val text = action.message ?: action.noteContent ?: action.summary
                shareText(text)
            }
        }
    }

    fun copyText(text: String): ActionExecutionResult {
        if (text.isBlank()) {
            return ActionExecutionResult(false, "Empty", "Copy karne ke liye text khaali hai.")
        }
        return try {
            clipboardManager?.setPrimaryClip(ClipData.newPlainText("Saathi AI", text))
            ActionExecutionResult(true, "Copied", "Text clipboard par copy ho gaya.")
        } catch (e: Exception) {
            Log.e(TAG, "Clipboard copy failed", e)
            ActionExecutionResult(false, "Error", "Copy nahi ho saka.")
        }
    }

    fun shareText(text: String): ActionExecutionResult {
        if (text.isBlank()) {
            return ActionExecutionResult(false, "Empty", "Share karne ke liye text khaali hai.")
        }
        val sendIntent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, text)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val chooser = Intent.createChooser(sendIntent, "Share via Saathi AI").apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return startSafe(chooser, "Shared", "Share menu khul gaya.")
    }

    fun openSettings(target: String): ActionExecutionResult {
        val normalized = target.lowercase(Locale.ROOT)
        val settingsAction = when {
            "wifi" in normalized || "wi-fi" in normalized || "internet" in normalized -> Settings.ACTION_WIFI_SETTINGS
            "bluetooth" in normalized || "bt" in normalized -> Settings.ACTION_BLUETOOTH_SETTINGS
            "display" in normalized || "brightness" in normalized || "screen" in normalized -> Settings.ACTION_DISPLAY_SETTINGS
            "sound" in normalized || "volume" in normalized || "ringtone" in normalized -> Settings.ACTION_SOUND_SETTINGS
            "battery" in normalized || "power" in normalized -> Settings.ACTION_BATTERY_SAVER_SETTINGS
            "storage" in normalized || "memory" in normalized -> Settings.ACTION_INTERNAL_STORAGE_SETTINGS
            "location" in normalized || "gps" in normalized -> Settings.ACTION_LOCATION_SOURCE_SETTINGS
            "airplane" in normalized || "flight" in normalized -> Settings.ACTION_AIRPLANE_MODE_SETTINGS
            "app" in normalized -> Settings.ACTION_APPLICATION_SETTINGS
            "date" in normalized || "time" in normalized -> Settings.ACTION_DATE_SETTINGS
            "security" in normalized || "lock" in normalized -> Settings.ACTION_SECURITY_SETTINGS
            "hotspot" in normalized || "data" in normalized || "mobile" in normalized -> Settings.ACTION_WIRELESS_SETTINGS
            else -> Settings.ACTION_SETTINGS
        }
        val intent = Intent(settingsAction).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return startSafe(intent, "Opened", "Settings khol di gayi hai.")
    }

    fun openCamera(): ActionExecutionResult {
        val intent = Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val fallback = Intent(MediaStore.ACTION_IMAGE_CAPTURE)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return if (intent.resolveActivity(context.packageManager) != null) {
            startSafe(intent, "Opened", "Camera khol diya gaya.")
        } else {
            startSafe(fallback, "Opened", "Camera khol diya gaya.")
        }
    }

    private fun setAlarm(hour: Int, minute: Int, label: String): ActionExecutionResult {
        val safeHour = hour.coerceIn(0, 23)
        val safeMin = minute.coerceIn(0, 59)
        val intent = Intent(AlarmClock.ACTION_SET_ALARM).apply {
            putExtra(AlarmClock.EXTRA_HOUR, safeHour)
            putExtra(AlarmClock.EXTRA_MINUTES, safeMin)
            putExtra(AlarmClock.EXTRA_MESSAGE, label)
            putExtra(AlarmClock.EXTRA_SKIP_UI, false)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val formatted = String.format(Locale.getDefault(), "%02d:%02d", safeHour, safeMin)
        return startSafe(intent, "Alarm $formatted", "Clock app mein $formatted ka alarm set karne ja raha hoon.")
    }

    private fun setTimer(seconds: Int, label: String): ActionExecutionResult {
        val intent = Intent(AlarmClock.ACTION_SET_TIMER).apply {
            putExtra(AlarmClock.EXTRA_LENGTH, seconds)
            putExtra(AlarmClock.EXTRA_MESSAGE, label)
            putExtra(AlarmClock.EXTRA_SKIP_UI, false)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val mins = seconds / 60
        val remSec = seconds % 60
        val labelTime = if (mins > 0 && remSec == 0) "${mins}m" else if (mins > 0) "${mins}m ${remSec}s" else "${remSec}s"
        return startSafe(intent, "Timer $labelTime", "$labelTime ka timer open ho gaya.")
    }

    private fun dialNumber(phone: String): ActionExecutionResult {
        val cleaned = phone.filter { it.isDigit() || it == '+' || it == '*' || it == '#' }
        val uri = if (cleaned.isNotEmpty()) Uri.parse("tel:$cleaned") else Uri.parse("tel:")
        val intent = Intent(Intent.ACTION_DIAL, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return startSafe(intent, "Dialer Ready", if (cleaned.isNotEmpty()) "Dialer $cleaned ke saath khol diya gaya." else "Phone dialer khol diya gaya.")
    }

    private fun composeSms(phone: String, body: String): ActionExecutionResult {
        val cleaned = phone.filter { it.isDigit() || it == '+' }
        val intent = Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:$cleaned")).apply {
            putExtra("sms_body", body)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return startSafe(intent, "SMS Ready", "Messages app pre-filled text ke saath khul gaya.")
    }

    private fun openWhatsApp(phone: String, message: String): ActionExecutionResult {
        val cleaned = phone.filter { it.isDigit() }
        val encoded = URLEncoder.encode(message, "UTF-8")
        val url = if (cleaned.isNotEmpty()) {
            "https://api.whatsapp.com/send?phone=$cleaned&text=$encoded"
        } else {
            "https://api.whatsapp.com/send?text=$encoded"
        }
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return startSafe(intent, "WhatsApp", "WhatsApp message ready — open ho raha hai.")
    }

    private fun composeEmail(to: String, subject: String, body: String): ActionExecutionResult {
        val safeTo = Uri.encode(to.trim(), "@._-+")
        val intent = Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:$safeTo")).apply {
            putExtra(Intent.EXTRA_SUBJECT, subject)
            putExtra(Intent.EXTRA_TEXT, body)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return startSafe(intent, "Email Draft", "Email app draft ke saath khul gaya.")
    }

    private fun webSearch(query: String): ActionExecutionResult {
        val encoded = URLEncoder.encode(query.trim(), "UTF-8")
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse("https://www.google.com/search?q=$encoded"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return startSafe(intent, "Searching", "\"$query\" search ho raha hai.")
    }

    private fun openUrl(rawUrl: String): ActionExecutionResult {
        val trimmed = rawUrl.trim()
        if (trimmed.isEmpty()) return ActionExecutionResult(false, "Invalid URL", "Link khaali hai.")
        val normalized = if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) trimmed else "https://$trimmed"
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(normalized))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return startSafe(intent, "Opened Link", "Link browser mein khol diya gaya.")
    }

    private fun openMaps(query: String): ActionExecutionResult {
        val encoded = URLEncoder.encode(query.trim(), "UTF-8")
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=$encoded"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val webFallback = Intent(Intent.ACTION_VIEW, Uri.parse("https://www.google.com/maps/search/?api=1&query=$encoded"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return if (intent.resolveActivity(context.packageManager) != null) {
            startSafe(intent, "Maps Opened", "\"$query\" Maps mein khul raha hai.")
        } else {
            startSafe(webFallback, "Maps Opened", "\"$query\" browser Maps mein khul raha hai.")
        }
    }

    private fun playMedia(query: String): ActionExecutionResult {
        val encoded = URLEncoder.encode(query.trim(), "UTF-8")
        val ytIntent = Intent(Intent.ACTION_VIEW, Uri.parse("https://www.youtube.com/results?search_query=$encoded"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return startSafe(ytIntent, "Playing Search", "\"$query\" YouTube par search ho raha hai.")
    }

    private fun createCalendarEvent(title: String, description: String): ActionExecutionResult {
        val startMillis = Calendar.getInstance().apply { add(Calendar.HOUR_OF_DAY, 1) }.timeInMillis
        val intent = Intent(Intent.ACTION_INSERT).apply {
            data = CalendarContract.Events.CONTENT_URI
            putExtra(CalendarContract.Events.TITLE, title)
            putExtra(CalendarContract.Events.DESCRIPTION, description)
            putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, startMillis)
            putExtra(CalendarContract.EXTRA_EVENT_END_TIME, startMillis + 60 * 60 * 1000L)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return startSafe(intent, "Calendar", "Calendar event draft khul gaya.")
    }

    private fun openAppByName(rawName: String): ActionExecutionResult {
        val query = rawName.trim().lowercase(Locale.ROOT)
        if (query.isEmpty()) return ActionExecutionResult(false, "Missing App", "App ka naam specify nahi hua.")

        if ("setting" in query) return openSettings("general")
        if ("camera" in query) return openCamera()
        if ("alarm" in query || "clock" in query) {
            val intent = Intent(AlarmClock.ACTION_SHOW_ALARMS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (intent.resolveActivity(context.packageManager) != null) {
                return startSafe(intent, "Clock Opened", "Clock app khol diya gaya.")
            }
        }

        val aliases = mapOf(
            "whatsapp business" to listOf("com.whatsapp.w4b", "com.whatsapp", "whatsapp business", "whatsapp"),
            "whats app" to listOf("com.whatsapp", "com.whatsapp.w4b", "whatsapp"),
            "whatsapp" to listOf("com.whatsapp", "com.whatsapp.w4b", "whatsapp"),
            "व्हाट्सऐप" to listOf("com.whatsapp", "com.whatsapp.w4b", "whatsapp"),
            "व्हाट्सएप" to listOf("com.whatsapp", "com.whatsapp.w4b", "whatsapp"),
            "वाट्सएप" to listOf("com.whatsapp", "com.whatsapp.w4b", "whatsapp"),
            "youtube" to listOf("com.google.android.youtube", "youtube"),
            "यूट्यूब" to listOf("com.google.android.youtube", "youtube"),
            "insta" to listOf("com.instagram.android", "instagram"),
            "instagram" to listOf("com.instagram.android", "instagram"),
            "इंस्टाग्राम" to listOf("com.instagram.android", "instagram"),
            "chrome" to listOf("com.android.chrome", "chrome"),
            "maps" to listOf("com.google.android.apps.maps", "maps"),
            "map" to listOf("com.google.android.apps.maps", "maps"),
            "gmail" to listOf("com.google.android.gm", "gmail"),
            "mail" to listOf("com.google.android.gm", "gmail", "email"),
            "spotify" to listOf("com.spotify.music", "spotify"),
            "telegram" to listOf("org.telegram.messenger", "telegram"),
            "टेलीग्राम" to listOf("org.telegram.messenger", "telegram"),
            "facebook" to listOf("com.facebook.katana", "facebook"),
            "snapchat" to listOf("com.snapchat.android", "snapchat"),
            "phonepe" to listOf("com.phonepe.app", "phonepe"),
            "gpay" to listOf("com.google.android.apps.nbu.paisa.user", "gpay", "google pay"),
            "google pay" to listOf("com.google.android.apps.nbu.paisa.user", "gpay", "google pay"),
            "paytm" to listOf("net.one97.paytm", "paytm"),
            "calculator" to listOf("com.google.android.calculator", "calculator"),
            "calc" to listOf("com.google.android.calculator", "calculator"),
            "play store" to listOf("com.android.vending", "play store"),
            "gallery" to listOf("com.google.android.apps.photos", "photos", "gallery"),
            "photos" to listOf("com.google.android.apps.photos", "photos"),
            "calendar" to listOf("com.google.android.calendar", "calendar"),
            "phone" to listOf("com.google.android.dialer", "phone"),
            "dialer" to listOf("com.google.android.dialer", "phone"),
            "messages" to listOf("com.google.android.apps.messaging", "messages", "sms")
        )

        val candidates = aliases.entries
            .sortedByDescending { it.key.length }
            .firstOrNull { query.contains(it.key) }
            ?.value
            ?: listOf(query)

        val pm = context.packageManager

        // Try direct package lookup first (fastest and works even for apps without CATEGORY_DEFAULT)
        for (term in candidates) {
            if ('.' in term) {
                val directIntent = runCatching { pm.getLaunchIntentForPackage(term) }.getOrNull()
                if (directIntent != null) {
                    return startSafe(
                        directIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                        "Opened",
                        "$rawName khol diya gaya."
                    )
                }
            }
        }

        val installed = queryLauncherActivities()
        for (term in candidates) {
            val match = installed.firstOrNull { info ->
                val pkg = info.activityInfo?.packageName?.lowercase(Locale.ROOT).orEmpty()
                val label = info.loadLabel(pm)?.toString()?.lowercase(Locale.ROOT).orEmpty()
                pkg == term || label == term || label.contains(term) || pkg.contains(term)
            }
            if (match != null) {
                val label = match.loadLabel(pm)?.toString() ?: rawName
                return launchPackage(match.activityInfo.packageName, label)
            }
        }

        // Graceful fallback: open Google Play search for the app name
        val playFallback = Intent(
            Intent.ACTION_VIEW,
            Uri.parse("https://play.google.com/store/search?q=${URLEncoder.encode(rawName, "UTF-8")}&c=apps")
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return startSafe(
            playFallback,
            "Not Installed",
            "$rawName phone mein nahi mila — Play Store search khol raha hoon."
        )
    }

    private fun startSafe(intent: Intent, statusLabel: String, successMsg: String): ActionExecutionResult {
        return try {
            context.startActivity(intent)
            ActionExecutionResult(true, statusLabel, successMsg)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to start intent: ${intent.action}", e)
            ActionExecutionResult(
                success = false,
                statusLabel = "Not Available",
                feedbackMessage = "Is action ke liye koi app available nahi hai."
            )
        }
    }
}
