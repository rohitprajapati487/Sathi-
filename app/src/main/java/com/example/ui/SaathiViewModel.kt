package com.example.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.ai.SaathiAiRepository
import com.example.data.ActionExecutionResult
import com.example.data.ActionLogItem
import com.example.data.AppLanguage
import com.example.data.AssistantUiState
import com.example.data.ChatMessage
import com.example.data.CloudListState
import com.example.data.DeviceActionType
import com.example.data.DeviceStatus
import com.example.data.IncomingMessage
import com.example.data.IncomingMessageStore
import com.example.data.InstalledAppInfo
import com.example.data.LanguageStore
import com.example.data.MessageReplySettings
import com.example.data.MobileAction
import com.example.data.NoteItem
import com.example.data.ReplyConfirmation
import com.example.data.SaathiFirestoreRepository
import com.example.data.SmartToolPrompt
import com.example.data.WakeWordPhase
import com.example.data.WakeWordSettings
import com.example.data.WakeWordState
import com.example.data.WakeWordStore
import com.example.device.DeviceActionExecutor
import com.example.device.SaathiWakeWordService
import com.example.device.VoiceController
import com.example.device.VoiceUiState
import com.example.network.WebsiteAuditReport
import com.example.network.WebsiteAuditor
import com.example.ui.screens.WebsiteAuditUiState
import com.google.firebase.ai.type.Content
import com.google.firebase.ai.type.content
import com.google.firebase.firestore.FirebaseFirestoreException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

private const val TAG = "SaathiViewModel"
private const val PREFS_NAME = "saathi_prefs"
private const val KEY_DARK_THEME = "dark_theme"
private const val KEY_TTS_ENABLED = "tts_enabled"
private const val KEY_CODING_MODE = "coding_mode_enabled"
private const val STOP_TIMEOUT_MS = 5_000L

class SaathiViewModel(
    private val appContext: Context,
    private val firestoreRepository: SaathiFirestoreRepository,
    val currentUserId: String,
    val userDisplayName: String,
    val userEmail: String
) : ViewModel() {

    private val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val executor = DeviceActionExecutor(appContext)
    private val voiceController = VoiceController(appContext)
    private val aiRepository = SaathiAiRepository()

    private val conversationHistory = mutableListOf<Content>()

    private val _isDarkTheme = MutableStateFlow(prefs.getBoolean(KEY_DARK_THEME, true))
    val isDarkTheme: StateFlow<Boolean> = _isDarkTheme.asStateFlow()

    private val _isTtsEnabled = MutableStateFlow(prefs.getBoolean(KEY_TTS_ENABLED, false))
    val isTtsEnabled: StateFlow<Boolean> = _isTtsEnabled.asStateFlow()

    private val _isCodingMode = MutableStateFlow(prefs.getBoolean(KEY_CODING_MODE, false))
    val isCodingMode: StateFlow<Boolean> = _isCodingMode.asStateFlow()

    private val _messages = MutableStateFlow<List<ChatMessage>>(emptyList())
    val messages: StateFlow<List<ChatMessage>> = _messages.asStateFlow()

    private val _uiState = MutableStateFlow<AssistantUiState>(AssistantUiState.Idle)
    val uiState: StateFlow<AssistantUiState> = _uiState.asStateFlow()

    private val _inputText = MutableStateFlow("")
    val inputText: StateFlow<String> = _inputText.asStateFlow()

    private val _attachedImage = MutableStateFlow<Bitmap?>(null)
    val attachedImage: StateFlow<Bitmap?> = _attachedImage.asStateFlow()

    private val _deviceStatus = MutableStateFlow(executor.readDeviceStatus())
    val deviceStatus: StateFlow<DeviceStatus> = _deviceStatus.asStateFlow()

    private val _installedApps = MutableStateFlow<List<InstalledAppInfo>>(emptyList())
    val installedApps: StateFlow<List<InstalledAppInfo>> = _installedApps.asStateFlow()

    val voiceState: StateFlow<VoiceUiState> = voiceController.voiceState

    val incomingMessages: StateFlow<List<IncomingMessage>> = IncomingMessageStore.messages
    val isListenerConnected: StateFlow<Boolean> = IncomingMessageStore.isListenerConnected

    private val _isNotificationAccessEnabled = MutableStateFlow(
        IncomingMessageStore.isNotificationAccessEnabled(appContext)
    )
    val isNotificationAccessEnabled: StateFlow<Boolean> = _isNotificationAccessEnabled.asStateFlow()

    private val _replySettings = MutableStateFlow(IncomingMessageStore.loadSettings(appContext))
    val replySettings: StateFlow<MessageReplySettings> = _replySettings.asStateFlow()

    private val _activePromptMessage = MutableStateFlow<IncomingMessage?>(null)
    val activePromptMessage: StateFlow<IncomingMessage?> = _activePromptMessage.asStateFlow()

    private val _activeReplyDraft = MutableStateFlow("")
    val activeReplyDraft: StateFlow<String> = _activeReplyDraft.asStateFlow()

    private val _replySuggestionsMap = MutableStateFlow<Map<String, List<String>>>(emptyMap())
    val replySuggestionsMap: StateFlow<Map<String, List<String>>> = _replySuggestionsMap.asStateFlow()

    private val _loadingSuggestionId = MutableStateFlow<String?>(null)
    val loadingSuggestionId: StateFlow<String?> = _loadingSuggestionId.asStateFlow()

    val wakeWordState: StateFlow<WakeWordState> = WakeWordStore.state

    private val _wakeWordSettings = MutableStateFlow(WakeWordStore.loadSettings(appContext))
    val wakeWordSettings: StateFlow<WakeWordSettings> = _wakeWordSettings.asStateFlow()

    private val _auditUiState = MutableStateFlow<WebsiteAuditUiState>(WebsiteAuditUiState.Idle)
    val auditUiState: StateFlow<WebsiteAuditUiState> = _auditUiState.asStateFlow()

    private val _selectedLanguage = MutableStateFlow(LanguageStore.load(appContext))
    val selectedLanguage: StateFlow<AppLanguage> = _selectedLanguage.asStateFlow()

    val notesState: StateFlow<CloudListState<List<NoteItem>>> =
        firestoreRepository.observeNotes(currentUserId)
            .map<List<NoteItem>, CloudListState<List<NoteItem>>> { CloudListState.Success(it) }
            .catch { error ->
                val firestoreError = generateSequence(error) { it.cause }
                    .filterIsInstance<FirebaseFirestoreException>()
                    .firstOrNull()
                if (firestoreError == null && error is CancellationException) throw error
                val rootError = firestoreError ?: error
                Log.w(TAG, "Error observing notes", rootError)
                emit(CloudListState.Error(rootError.message ?: "Failed to load notes"))
            }
            .stateIn(
                scope = viewModelScope,
                started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS),
                initialValue = CloudListState.Loading
            )

    val actionLogsState: StateFlow<CloudListState<List<ActionLogItem>>> =
        firestoreRepository.observeActionLogs(currentUserId)
            .map<List<ActionLogItem>, CloudListState<List<ActionLogItem>>> { CloudListState.Success(it) }
            .catch { error ->
                val firestoreError = generateSequence(error) { it.cause }
                    .filterIsInstance<FirebaseFirestoreException>()
                    .firstOrNull()
                if (firestoreError == null && error is CancellationException) throw error
                val rootError = firestoreError ?: error
                Log.w(TAG, "Error observing action logs", rootError)
                emit(CloudListState.Error(rootError.message ?: "Failed to load action log"))
            }
            .stateIn(
                scope = viewModelScope,
                started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS),
                initialValue = CloudListState.Loading
            )

    private val _toastEvent = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val toastEvent = _toastEvent.asSharedFlow()

    val quickSuggestions = listOf(
        "Subah 7 baje alarm lagao",
        "Flashlight on karo",
        "YouTube kholo",
        "Battery aur storage check karo",
        "Kal milk lene ka note save karo",
        "WhatsApp par ek friendly message likho"
    )

    val smartTools = listOf(
        SmartToolPrompt(
            id = "writer",
            title = "Message Writer",
            subtitle = "WhatsApp, SMS ya Email draft",
            prompt = "Ek polite aur professional leave message draft karo boss ke liye WhatsApp par bhejne ke liye."
        ),
        SmartToolPrompt(
            id = "translate",
            title = "Hinglish Translator",
            subtitle = "Hindi ↔ English instantly",
            prompt = "Mujhe Hindi aur English mein translation help chahiye — is sentence ko professional English mein likho: Kal meeting thodi late shuru hogi."
        ),
        SmartToolPrompt(
            id = "planner",
            title = "Day Planner",
            subtitle = "Smart aaj ka schedule",
            prompt = "Mera aaj ka simple productive schedule bana do morning se night tak aur note mein save kar do."
        ),
        SmartToolPrompt(
            id = "study",
            title = "Study Helper",
            subtitle = "Kisi bhi topic ko simple samjho",
            prompt = "AI aur Machine Learning ka difference bahut hi simple Hinglish mein samjhao."
        ),
        SmartToolPrompt(
            id = "coder",
            title = "Code Helper",
            subtitle = "Code likho, fix ya explain karo",
            prompt = "Python mein ek simple calculator program likho jo add, subtract, multiply aur divide kare, aur short Hinglish explanation do."
        ),
        SmartToolPrompt(
            id = "game_maker",
            title = "Game Maker",
            subtitle = "Playable HTML5 game seedha app mein khelo",
            prompt = "Ek fun, colorful, mobile-friendly Snake game banao single-file HTML5 + CSS + JavaScript mein (no external links), big on-screen arrow buttons aur score/restart ke saath taaki main Play dabakar yahin khel sakun."
        ),
        SmartToolPrompt(
            id = "apk_workflow",
            title = "APK Build Workflow",
            subtitle = "GitHub Actions se cloud APK banao",
            prompt = "Ek ready-to-use GitHub Actions workflow YAML file banao (.github/workflows/build-apk.yml) jo Android project ke push ya manual trigger par debug APK build karke downloadable artifact upload kare (JDK 21, Gradle wrapper, least-privilege permissions). Hinglish mein 2 line mein batao isey GitHub par kaise chalayein."
        ),
        SmartToolPrompt(
            id = "website_audit",
            title = "Website Bug Checker",
            subtitle = "URL daalkar bugs, speed, security & SEO check karo",
            prompt = ""
        )
    )

    private var lastFailedPrompt: Pair<String, Bitmap?>? = null

    init {
        refreshDeviceStatus()
        loadInstalledApps()
        observeIncomingMessagePrompts()
        observeWakeWordCommands()
    }

    private fun observeWakeWordCommands() {
        viewModelScope.launch {
            WakeWordStore.consumePendingCommand()?.let { pending ->
                sendMessage(overrideText = pending)
            }
            WakeWordStore.commandEvents.collect { command ->
                WakeWordStore.consumePendingCommand()
                if (command.isNotBlank()) {
                    sendMessage(overrideText = command)
                }
            }
        }
    }

    fun setWakeWordEnabled(enabled: Boolean) {
        val updated = _wakeWordSettings.value.copy(enabled = enabled)
        _wakeWordSettings.value = updated
        WakeWordStore.saveSettings(appContext, updated)
        if (enabled) {
            runCatching { SaathiWakeWordService.start(appContext) }
                .onSuccess {
                    _toastEvent.tryEmit("Wake Word ON — \"${updated.wakeName}\" bolein!")
                }
                .onFailure {
                    Log.e(TAG, "Failed to start wake word service", it)
                    val reverted = updated.copy(enabled = false)
                    _wakeWordSettings.value = reverted
                    WakeWordStore.saveSettings(appContext, reverted)
                    _toastEvent.tryEmit("Wake Word start nahi ho saka.")
                }
        } else {
            SaathiWakeWordService.stop(appContext)
            _toastEvent.tryEmit("Wake Word OFF")
        }
    }

    fun saveWakeName(name: String) {
        val cleaned = name.trim().take(24)
        if (cleaned.isEmpty()) return
        val updated = _wakeWordSettings.value.copy(wakeName = cleaned)
        _wakeWordSettings.value = updated
        WakeWordStore.saveSettings(appContext, updated)
        _toastEvent.tryEmit("Ab aap mujhe \"$cleaned\" bolkar bula sakte ho!")
    }

    private fun observeIncomingMessagePrompts() {
        viewModelScope.launch {
            IncomingMessageStore.latestPromptEvent.collect { msg ->
                // Guard against Android notification re-posts repeating the same announcement
                if (!IncomingMessageStore.markAndCheckShouldAnnounce(msg)) {
                    return@collect
                }
                _activePromptMessage.value = msg
                _activeReplyDraft.value = ""

                val currentSettings = _replySettings.value
                if (currentSettings.announceEnabled) {
                    val promptText = IncomingMessageStore.buildPromptAnnouncement(
                        message = msg,
                        readBodyAloud = currentSettings.readBodyAloud
                    )
                    voiceController.speak(promptText, language = _selectedLanguage.value) {
                        if (currentSettings.autoListenAfterPrompt &&
                            IncomingMessageStore.isAppInForeground.value &&
                            msg.canDirectReply &&
                            _activePromptMessage.value?.id == msg.id
                        ) {
                            startYesNoReplyFlow(msg)
                        }
                    }
                }
            }
        }
    }

    fun refreshNotificationAccess() {
        _isNotificationAccessEnabled.value =
            IncomingMessageStore.isNotificationAccessEnabled(appContext)
    }

    fun updateReplySettings(newSettings: MessageReplySettings) {
        _replySettings.value = newSettings
        IncomingMessageStore.saveSettings(appContext, newSettings)
    }

    fun onActiveReplyDraftChanged(text: String) {
        _activeReplyDraft.value = text
    }

    fun dismissActivePrompt() {
        val target = _activePromptMessage.value
        if (target != null) {
            IncomingMessageStore.dismissMessage(target.id)
        }
        _activePromptMessage.value = null
        _activeReplyDraft.value = ""
    }

    fun speakIncomingMessagePrompt(message: IncomingMessage) {
        val announcement = IncomingMessageStore.buildPromptAnnouncement(
            message = message,
            readBodyAloud = _replySettings.value.readBodyAloud
        )
        voiceController.speak(announcement, language = _selectedLanguage.value)
    }

    private fun pauseWakeWordAndRun(block: () -> Unit) {
        val wakeWasActive = wakeWordState.value.phase == WakeWordPhase.LISTENING_FOR_NAME ||
            wakeWordState.value.phase == WakeWordPhase.LISTENING_COMMAND ||
            wakeWordState.value.phase == WakeWordPhase.GREETING
        SaathiWakeWordService.pause(appContext)
        voiceController.stopSpeaking()
        if (wakeWasActive) {
            mainHandler.postDelayed(block, 160L)
        } else {
            block()
        }
    }

    private fun startYesNoReplyFlow(message: IncomingMessage) {
        if (_activePromptMessage.value?.id != message.id || !message.canDirectReply) return
        pauseWakeWordAndRun {
            if (_activePromptMessage.value?.id != message.id) {
                SaathiWakeWordService.resume(appContext)
                return@pauseWakeWordAndRun
            }
            var chainingToReply = false
            // Delay wake-word resume briefly so onFinalResult (which runs right after onEnded)
            // can cancel the resume when transitioning from "Yes" -> "What should I reply?".
            val pendingResume = Runnable {
                if (!chainingToReply) {
                    SaathiWakeWordService.resume(appContext)
                }
            }
            voiceController.startListening(
                language = _selectedLanguage.value,
                onEnded = {
                    mainHandler.removeCallbacks(pendingResume)
                    mainHandler.postDelayed(pendingResume, 220L)
                }
            ) { spoken ->
                when (val decision = IncomingMessageStore.parseReplyConfirmation(spoken)) {
                    is ReplyConfirmation.No -> {
                        chainingToReply = true
                        mainHandler.removeCallbacks(pendingResume)
                        dismissActivePrompt()
                        _toastEvent.tryEmit("Reply cancel kar diya.")
                        val resumed = AtomicBoolean(false)
                        val resumeOnce = {
                            if (resumed.compareAndSet(false, true)) {
                                SaathiWakeWordService.resume(appContext)
                            }
                        }
                        val fallback = Runnable { resumeOnce() }
                        mainHandler.postDelayed(fallback, 2_500L)
                        voiceController.speak("Theek hai.", language = _selectedLanguage.value) {
                            mainHandler.removeCallbacks(fallback)
                            resumeOnce()
                        }
                    }
                    is ReplyConfirmation.Yes -> {
                        chainingToReply = true
                        mainHandler.removeCallbacks(pendingResume)
                        if (decision.inlineReply.isNotBlank()) {
                            _activeReplyDraft.value = decision.inlineReply
                            sendIncomingReply(message.id, decision.inlineReply)
                            SaathiWakeWordService.resume(appContext)
                        } else {
                            val proceeded = AtomicBoolean(false)
                            val proceedOnce = {
                                if (proceeded.compareAndSet(false, true)) {
                                    if (_activePromptMessage.value?.id == message.id) {
                                        startVoiceReplyFor(message)
                                    } else {
                                        SaathiWakeWordService.resume(appContext)
                                    }
                                }
                            }
                            val fallback = Runnable { proceedOnce() }
                            mainHandler.postDelayed(fallback, 4_000L)
                            voiceController.speak(
                                "Kya reply bhejna hai? Boliye.",
                                language = _selectedLanguage.value
                            ) {
                                mainHandler.removeCallbacks(fallback)
                                proceedOnce()
                            }
                        }
                    }
                    ReplyConfirmation.Unclear -> {
                        // Stop quietly without repeating; user can reply or dismiss from the card
                        _toastEvent.tryEmit("Samajh nahi aaya — card se reply ya cancel karein.")
                    }
                }
            }
        }
    }

    fun startVoiceReplyFor(message: IncomingMessage) {
        pauseWakeWordAndRun {
            voiceController.startListening(
                language = _selectedLanguage.value,
                onEnded = { SaathiWakeWordService.resume(appContext) }
            ) { spoken ->
                val trimmed = spoken.trim()
                if (trimmed.isNotEmpty()) {
                    _activeReplyDraft.value = trimmed
                    sendIncomingReply(message.id, trimmed)
                }
            }
        }
    }

    fun sendIncomingReply(messageId: String, replyText: String) {
        IncomingMessageStore.sendDirectReply(appContext, messageId, replyText)
            .onSuccess { successMsg ->
                _toastEvent.tryEmit(successMsg)
                if (_activePromptMessage.value?.id == messageId) {
                    _activePromptMessage.value = null
                    _activeReplyDraft.value = ""
                }
                if (_isTtsEnabled.value || _replySettings.value.announceEnabled) {
                    voiceController.speak(successMsg, language = _selectedLanguage.value)
                }
                viewModelScope.launch {
                    firestoreRepository.addActionLog(
                        actionType = replyActionTypeFor(
                            IncomingMessageStore.messages.value.firstOrNull { it.id == messageId }?.packageName.orEmpty()
                        ).wireName,
                        title = "Message Reply",
                        summary = successMsg,
                        statusLabel = "Replied",
                        success = true,
                        actionJson = ""
                    )
                }
            }
            .onFailure { err ->
                _toastEvent.tryEmit(err.localizedMessage ?: "Reply nahi bhej saka.")
            }
    }

    private fun replyActionTypeFor(packageName: String): DeviceActionType = when {
        packageName.startsWith("com.whatsapp") -> DeviceActionType.SEND_WHATSAPP
        packageName == "com.google.android.apps.messaging" ||
            packageName == "com.samsung.android.messaging" ||
            packageName == "com.android.mms" -> DeviceActionType.SEND_SMS
        else -> DeviceActionType.NONE
    }

    fun requestQuickReplies(message: IncomingMessage) {
        if (_loadingSuggestionId.value == message.id) return
        _loadingSuggestionId.value = message.id
        viewModelScope.launch {
            try {
                val suggestions = aiRepository.suggestQuickReplies(
                    sender = message.sender,
                    appLabel = message.appLabel,
                    messageText = message.text,
                    language = _selectedLanguage.value
                )
                if (suggestions.isNotEmpty()) {
                    _replySuggestionsMap.value = _replySuggestionsMap.value + (message.id to suggestions)
                } else {
                    _toastEvent.tryEmit("Suggestions nahi mil sake — khud type ya bolkar reply karein.")
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Quick reply suggestion failed", e)
                _toastEvent.tryEmit("AI suggestions load nahi ho sake.")
            } finally {
                if (_loadingSuggestionId.value == message.id) {
                    _loadingSuggestionId.value = null
                }
            }
        }
    }

    fun clearIncomingMessages() {
        IncomingMessageStore.clearAll()
        _activePromptMessage.value = null
        _activeReplyDraft.value = ""
        _replySuggestionsMap.value = emptyMap()
    }

    fun refreshDeviceStatus() {
        _deviceStatus.value = executor.readDeviceStatus()
    }

    private fun loadInstalledApps() {
        viewModelScope.launch(Dispatchers.IO) {
            _installedApps.value = executor.getTopInstalledApps(limit = 18)
        }
    }

    fun toggleTheme() {
        val next = !_isDarkTheme.value
        _isDarkTheme.value = next
        prefs.edit().putBoolean(KEY_DARK_THEME, next).apply()
    }

    fun toggleTts() {
        val next = !_isTtsEnabled.value
        _isTtsEnabled.value = next
        prefs.edit().putBoolean(KEY_TTS_ENABLED, next).apply()
        if (!next) {
            voiceController.stopSpeaking()
        }
        _toastEvent.tryEmit(if (next) "Voice reply ON" else "Voice reply OFF")
    }

    fun toggleCodingMode() {
        val next = !_isCodingMode.value
        _isCodingMode.value = next
        prefs.edit().putBoolean(KEY_CODING_MODE, next).apply()
        _toastEvent.tryEmit(if (next) "Coding Mode ON" else "Coding Mode OFF")
    }

    fun saveCodeNote(language: String, code: String) {
        val title = "${language.uppercase()} Snippet"
        addNote(title = title, content = code, category = "Code")
    }

    fun runWebsiteAudit(rawUrl: String) {
        val trimmed = rawUrl.trim()
        if (trimmed.isEmpty()) return
        if (_auditUiState.value is WebsiteAuditUiState.Scanning) return
        _auditUiState.value = WebsiteAuditUiState.Scanning(trimmed)
        viewModelScope.launch {
            WebsiteAuditor.audit(trimmed)
                .onSuccess { report ->
                    _auditUiState.value = WebsiteAuditUiState.Success(report)
                }
                .onFailure { err ->
                    _auditUiState.value = WebsiteAuditUiState.Error(
                        err.localizedMessage?.takeIf { it.isNotBlank() }
                            ?: "Website scan nahi ho saki. URL aur internet check karein."
                    )
                }
        }
    }

    fun setLanguage(language: AppLanguage) {
        _selectedLanguage.value = language
        LanguageStore.save(appContext, language)
        _toastEvent.tryEmit("Language: ${language.displayName}")
    }

    fun askAiToAnalyzeAudit(report: WebsiteAuditReport) {
        if (_uiState.value is AssistantUiState.Thinking) return
        val userLabel = "Website audit & bug fix: ${report.finalUrl} (Score ${report.score}/100)"
        _messages.value = _messages.value + ChatMessage(
            id = UUID.randomUUID().toString(),
            isUser = true,
            text = userLabel
        )
        _uiState.value = AssistantUiState.Thinking
        viewModelScope.launch {
            try {
                val response = aiRepository.analyzeWebsiteAudit(report, language = _selectedLanguage.value)
                _messages.value = _messages.value + ChatMessage(
                    id = UUID.randomUUID().toString(),
                    isUser = false,
                    text = response.reply,
                    followUps = response.followUps,
                    codeSnippet = response.codeSnippet,
                    codeLanguage = response.codeLanguage
                )
                _uiState.value = AssistantUiState.Idle
                if (_isTtsEnabled.value) voiceController.speak(response.reply, language = _selectedLanguage.value)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "AI audit analysis failed", e)
                val msg = formatAiError(e)
                _uiState.value = AssistantUiState.Error(msg)
                appendErrorBubble(msg)
            }
        }
    }

    fun showToast(message: String) {
        if (message.isNotBlank()) {
            _toastEvent.tryEmit(message)
        }
    }

    fun speakMessage(text: String) {
        voiceController.speak(text, language = _selectedLanguage.value)
    }

    fun onInputChanged(value: String) {
        _inputText.value = value
    }

    fun attachImageFromUri(uri: Uri) {
        viewModelScope.launch(Dispatchers.IO) {
            val bitmap = decodeScaledBitmap(uri, maxDimension = 1024)
            if (bitmap != null) {
                _attachedImage.value = bitmap
            } else {
                _toastEvent.tryEmit("Photo load nahi ho saki.")
            }
        }
    }

    fun clearAttachedImage() {
        _attachedImage.value = null
    }

    private fun decodeScaledBitmap(uri: Uri, maxDimension: Int): Bitmap? {
        return runCatching {
            val resolver = appContext.contentResolver
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
            val maxSide = maxOf(bounds.outWidth, bounds.outHeight).coerceAtLeast(1)
            var sampleSize = 1
            while (maxSide / sampleSize > maxDimension) {
                sampleSize *= 2
            }
            val options = BitmapFactory.Options().apply { inSampleSize = sampleSize }
            resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }
        }.getOrNull()
    }

    fun startVoiceCommand() {
        val wakeWasActive = wakeWordState.value.phase == WakeWordPhase.LISTENING_FOR_NAME ||
            wakeWordState.value.phase == WakeWordPhase.LISTENING_COMMAND ||
            wakeWordState.value.phase == WakeWordPhase.GREETING
        SaathiWakeWordService.pause(appContext)
        voiceController.stopSpeaking()
        val launch = {
            voiceController.startListening(
                language = _selectedLanguage.value,
                onEnded = { SaathiWakeWordService.resume(appContext) }
            ) { spoken ->
                if (spoken.isNotBlank()) {
                    sendMessage(spoken)
                }
            }
        }
        if (wakeWasActive) {
            mainHandler.postDelayed(launch, 160L)
        } else {
            launch()
        }
    }

    fun stopVoiceCommand() {
        voiceController.stopListening()
        SaathiWakeWordService.resume(appContext)
    }

    fun clearVoiceError() {
        voiceController.clearError()
        SaathiWakeWordService.resume(appContext)
    }

    fun clearChat() {
        voiceController.stopSpeaking()
        conversationHistory.clear()
        _messages.value = emptyList()
        _uiState.value = AssistantUiState.Idle
        _attachedImage.value = null
        lastFailedPrompt = null
    }

    fun retryLastMessage() {
        val failed = lastFailedPrompt ?: return
        sendMessage(failed.first, failed.second, isRetry = true)
    }

    fun sendMessage(
        overrideText: String? = null,
        overrideImage: Bitmap? = null,
        isRetry: Boolean = false
    ) {
        val textToSend = (overrideText ?: _inputText.value).trim()
        val imageToSend = overrideImage ?: if (overrideText == null) _attachedImage.value else null

        if (textToSend.isEmpty() && imageToSend == null) return
        if (_uiState.value is AssistantUiState.Thinking) return

        voiceController.stopSpeaking()

        if (!isRetry) {
            _inputText.value = ""
            if (overrideText == null) _attachedImage.value = null
            val userMessage = ChatMessage(
                id = UUID.randomUUID().toString(),
                isUser = true,
                text = textToSend.ifEmpty { "Photo analyze karo" },
                attachedImage = imageToSend
            )
            _messages.value = _messages.value + userMessage
        }

        lastFailedPrompt = textToSend to imageToSend
        _uiState.value = AssistantUiState.Thinking

        viewModelScope.launch {
            try {
                val status = executor.readDeviceStatus()
                _deviceStatus.value = status

                val auditUrl = if (imageToSend == null) {
                    WebsiteAuditor.extractAuditUrlFromPrompt(textToSend)
                } else null

                val response = if (auditUrl != null) {
                    val report = WebsiteAuditor.audit(auditUrl).getOrElse { err ->
                        throw IllegalStateException(
                            err.localizedMessage?.takeIf { it.isNotBlank() }
                                ?: "Website scan nahi ho saki: $auditUrl"
                        )
                    }
                    _auditUiState.value = WebsiteAuditUiState.Success(report)
                    aiRepository.analyzeWebsiteAudit(report, language = _selectedLanguage.value)
                } else {
                    aiRepository.askSaathi(
                        userText = textToSend,
                        attachedBitmap = imageToSend,
                        history = conversationHistory.toList(),
                        deviceStatus = status,
                        codingMode = _isCodingMode.value,
                        language = _selectedLanguage.value
                    )
                }

                val execResult = response.action?.let { action ->
                    executeAndLogAction(action)
                }

                val assistantMessage = ChatMessage(
                    id = UUID.randomUUID().toString(),
                    isUser = false,
                    text = response.reply,
                    action = response.action,
                    actionResult = execResult,
                    followUps = response.followUps,
                    codeSnippet = response.codeSnippet,
                    codeLanguage = response.codeLanguage
                )

                _messages.value = _messages.value + assistantMessage
                _uiState.value = AssistantUiState.Idle
                lastFailedPrompt = null

                if (imageToSend == null && textToSend.isNotBlank()) {
                    conversationHistory.add(content("user") { text(textToSend) })
                    conversationHistory.add(content("model") { text(response.reply) })
                    if (conversationHistory.size > 16) {
                        repeat(2) { conversationHistory.removeAt(0) }
                    }
                }

                if (_isTtsEnabled.value) {
                    voiceController.speak(response.reply, language = _selectedLanguage.value)
                }
            } catch (e: TimeoutCancellationException) {
                Log.e(TAG, "AI request timed out", e)
                val msg = "Response timeout ho gaya. Please retry karein."
                _uiState.value = AssistantUiState.Error(msg)
                appendErrorBubble(msg)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "AI request failed", e)
                val msg = formatAiError(e)
                _uiState.value = AssistantUiState.Error(msg)
                appendErrorBubble(msg)
            }
        }
    }

    private fun formatAiError(e: Exception): String {
        val raw = e.localizedMessage?.takeIf { it.isNotBlank() }
            ?: "AI connect nahi ho saka. Internet aur try again check karein."
        return if (raw.contains("app check", ignoreCase = true)) {
            "$raw\n\nFix: Upar Profile icon → Copy App Check Debug Token dabao, aur Firebase Console → Security → App Check → Manage debug tokens mein add karke Retry karein."
        } else {
            raw
        }
    }

    private fun appendErrorBubble(message: String) {
        _messages.value = _messages.value + ChatMessage(
            id = UUID.randomUUID().toString(),
            isUser = false,
            text = message,
            isError = true
        )
    }

    private fun executeAndLogAction(action: MobileAction): ActionExecutionResult {
        val result = executor.executeAction(action) { title, content ->
            addNote(title = title, content = content, category = "AI Saved")
        }
        refreshDeviceStatus()
        viewModelScope.launch {
            val res = firestoreRepository.addActionLog(
                actionType = action.type.wireName,
                title = action.title,
                summary = result.feedbackMessage.ifBlank { action.summary },
                statusLabel = result.statusLabel,
                success = result.success,
                actionJson = action.toJsonString()
            )
            res.onFailure {
                Log.w(TAG, "Could not sync action log to Firestore", it)
            }
        }
        return result
    }

    fun rerunAction(action: MobileAction) {
        val result = executeAndLogAction(action)
        _toastEvent.tryEmit(result.feedbackMessage.ifBlank { result.statusLabel })
    }

    fun rerunActionFromLog(log: ActionLogItem) {
        val action = MobileAction.fromJsonString(log.actionJson)
        if (action != null) {
            rerunAction(action)
        } else {
            _toastEvent.tryEmit("Is action ko dubara run nahi kiya ja saka.")
        }
    }

    fun toggleFlashlightQuick() {
        val result = executor.toggleFlashlight()
        refreshDeviceStatus()
        _toastEvent.tryEmit(result.feedbackMessage)
        viewModelScope.launch {
            firestoreRepository.addActionLog(
                actionType = DeviceActionType.TOGGLE_FLASHLIGHT.wireName,
                title = result.statusLabel,
                summary = result.feedbackMessage,
                statusLabel = result.statusLabel,
                success = result.success,
                actionJson = MobileAction(
                    type = DeviceActionType.TOGGLE_FLASHLIGHT,
                    title = result.statusLabel,
                    summary = result.feedbackMessage,
                    torchOn = result.torchStateAfter.takeIf { result.success }
                ).toJsonString()
            )
        }
    }

    fun adjustVolumeQuick(direction: String) {
        val result = executor.adjustVolume(direction)
        refreshDeviceStatus()
        _toastEvent.tryEmit(result.feedbackMessage)
    }

    fun openSettingsQuick(target: String, label: String) {
        val result = executor.openSettings(target)
        _toastEvent.tryEmit(if (result.success) "$label opened" else result.feedbackMessage)
    }

    fun openCameraQuick() {
        val result = executor.openCamera()
        _toastEvent.tryEmit(result.feedbackMessage)
    }

    fun launchInstalledApp(app: InstalledAppInfo) {
        val result = executor.launchPackage(app.packageName, app.label)
        _toastEvent.tryEmit(result.feedbackMessage)
    }

    fun copyToClipboard(text: String) {
        val result = executor.copyText(text)
        _toastEvent.tryEmit(result.feedbackMessage)
    }

    fun shareText(text: String) {
        val result = executor.shareText(text)
        if (!result.success) _toastEvent.tryEmit(result.feedbackMessage)
    }

    fun addNote(title: String, content: String, category: String = "Personal") {
        val safeContent = content.trim()
        if (safeContent.isEmpty()) return
        viewModelScope.launch {
            firestoreRepository.addNote(title = title, content = safeContent, category = category)
                .onSuccess { _toastEvent.tryEmit("Note saved to cloud") }
                .onFailure { _toastEvent.tryEmit(it.localizedMessage ?: "Note save nahi ho saka.") }
        }
    }

    fun toggleNoteDone(note: NoteItem) {
        viewModelScope.launch {
            firestoreRepository.toggleNoteDone(note)
                .onFailure { _toastEvent.tryEmit(it.localizedMessage ?: "Update failed.") }
        }
    }

    fun deleteNote(note: NoteItem) {
        viewModelScope.launch {
            firestoreRepository.deleteNote(note.id)
                .onSuccess { _toastEvent.tryEmit("Note deleted") }
                .onFailure { _toastEvent.tryEmit(it.localizedMessage ?: "Delete failed.") }
        }
    }

    fun clearActionHistory() {
        val currentIds = (actionLogsState.value as? CloudListState.Success)?.data?.map { it.id }.orEmpty()
        if (currentIds.isEmpty()) return
        viewModelScope.launch {
            firestoreRepository.clearActionLogs(currentIds)
                .onSuccess { _toastEvent.tryEmit("Action log cleared") }
                .onFailure { _toastEvent.tryEmit(it.localizedMessage ?: "Clear failed.") }
        }
    }

    override fun onCleared() {
        super.onCleared()
        mainHandler.removeCallbacksAndMessages(null)
        executor.release()
        voiceController.release()
    }
}
