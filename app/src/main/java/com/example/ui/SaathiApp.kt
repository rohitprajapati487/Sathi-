package com.example.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.FilterChip
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.ChatBubble
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Dashboard
import androidx.compose.material.icons.filled.StickyNote2
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.outlined.Dashboard
import androidx.compose.material.icons.outlined.StickyNote2
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Surface
import androidx.compose.ui.Alignment
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.credentials.CredentialManager
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.example.BuildConfig
import com.example.R
import com.example.auth.signOutUser
import com.example.readDebugAppCheckToken
import com.example.data.SaathiFirestoreRepository
import com.example.data.WakeWordPhase
import com.example.ui.components.VoiceListeningBanner
import com.example.ui.components.WakeWordStatusBanner
import com.example.ui.screens.ActionHubScreen
import com.example.ui.screens.AssistantScreen
import com.example.ui.screens.AuthScreen
import com.example.ui.screens.IncomingReplyPromptCard
import com.example.ui.screens.MessagesScreen
import com.example.ui.screens.MiniAppPlayerDialog
import com.example.ui.screens.NotesScreen
import com.example.ui.screens.WebsiteAuditDialog
import com.example.ui.theme.SaathiTheme
import com.google.firebase.Firebase
import com.google.firebase.FirebaseApp
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.auth.auth
import com.google.firebase.firestore.FirebaseFirestore
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow

private enum class SaathiTab(
    val route: String,
    val labelRes: Int,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector
) {
    ASSISTANT("assistant", R.string.nav_assistant, Icons.Filled.AutoAwesome, Icons.Outlined.AutoAwesome),
    MESSAGES("messages", R.string.nav_messages, Icons.Filled.ChatBubble, Icons.Outlined.ChatBubbleOutline),
    CONTROLS("controls", R.string.nav_controls, Icons.Filled.Dashboard, Icons.Outlined.Dashboard),
    NOTES("notes", R.string.nav_notes, Icons.Filled.StickyNote2, Icons.Outlined.StickyNote2)
}

internal fun FirebaseAuth.authStateFlow(): Flow<FirebaseUser?> = callbackFlow {
    val listener = FirebaseAuth.AuthStateListener { auth ->
        trySend(auth.currentUser)
    }
    addAuthStateListener(listener)
    awaitClose { removeAuthStateListener(listener) }
}

@Composable
fun AppContent(auth: FirebaseAuth? = null) {
    val context = LocalContext.current
    val resolvedAuth = remember(auth, context) {
        auth ?: runCatching {
            if (FirebaseApp.getApps(context).isNotEmpty()) Firebase.auth else null
        }.getOrNull()
    }

    if (resolvedAuth == null) {
        SaathiTheme(darkTheme = true) {
            FirebaseConfigMissingScreen()
        }
        return
    }

    val currentUser by resolvedAuth.authStateFlow()
        .collectAsStateWithLifecycle(initialValue = resolvedAuth.currentUser)
    val user = currentUser

    if (user == null) {
        SaathiTheme(darkTheme = true) {
            AuthScreen(onAuthSuccess = { /* AuthStateListener updates automatically */ })
        }
    } else {
        key(user.uid) {
            val saathiViewModel: SaathiViewModel = viewModel(
                key = user.uid,
                factory = viewModelFactory {
                    initializer {
                        val app = checkNotNull(this[APPLICATION_KEY]) {
                            "APPLICATION_KEY missing from CreationExtras"
                        }
                        val databaseId = app.getString(R.string.firestore_database_id)
                        val db = FirebaseFirestore.getInstance(databaseId)
                        SaathiViewModel(
                            appContext = app.applicationContext,
                            firestoreRepository = SaathiFirestoreRepository(db = db, auth = resolvedAuth),
                            currentUserId = user.uid,
                            userDisplayName = user.displayName ?: "User",
                            userEmail = user.email ?: ""
                        )
                    }
                }
            )
            val isDarkTheme by saathiViewModel.isDarkTheme.collectAsStateWithLifecycle()
            SaathiTheme(darkTheme = isDarkTheme) {
                SaathiApp(
                    viewModel = saathiViewModel,
                    isDarkTheme = isDarkTheme
                )
            }
        }
    }
}

@Composable
private fun FirebaseConfigMissingScreen() {
    val context = LocalContext.current
    Surface(
        modifier = Modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.background
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(24.dp),
            contentAlignment = Alignment.Center
        ) {
            Surface(
                modifier = Modifier.fillMaxWidth().widthIn(max = 460.dp),
                shape = RoundedCornerShape(24.dp),
                color = MaterialTheme.colorScheme.surfaceContainer,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
            ) {
                Column(
                    modifier = Modifier.padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Icon(
                        imageVector = Icons.Filled.CloudOff,
                        contentDescription = "Firebase configuration missing",
                        tint = MaterialTheme.colorScheme.primary
                    )
                    Text(
                        text = "Firebase Config Missing",
                        style = MaterialTheme.typography.headlineSmall,
                        color = MaterialTheme.colorScheme.onSurface,
                        fontWeight = FontWeight.SemiBold,
                        textAlign = TextAlign.Center
                    )
                    Text(
                        text = "Yeh APK GitHub Actions par bina google-services.json ke build hua hai, isliye Google Sign-In aur AI abhi connect nahi ho sakte.\n\n" +
                            "Fix karne ke 2 tareeke:\n" +
                            "1. Ready connected APK seedha AI Studio → Settings / Export se download karein.\n" +
                            "2. Ya GitHub repo → Settings → Secrets and variables → Actions mein GOOGLE_SERVICES_JSON secret add karke Build Debug APK dubara chalayein.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Start
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Button(
                        onClick = {
                            val cb = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                            cb.setPrimaryClip(ClipData.newPlainText("secret", "GOOGLE_SERVICES_JSON"))
                            Toast.makeText(context, "GOOGLE_SERVICES_JSON copied", Toast.LENGTH_SHORT).show()
                        },
                        modifier = Modifier.fillMaxWidth().testTag("copy_secret_name_button"),
                        shape = RoundedCornerShape(14.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Filled.ContentCopy,
                            contentDescription = null
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Copy GOOGLE_SERVICES_JSON")
                    }
                }
            }
        }
    }
}

@Composable
fun SaathiApp(
    viewModel: SaathiViewModel,
    isDarkTheme: Boolean
) {
    var currentTab by rememberSaveable { mutableStateOf(SaathiTab.ASSISTANT) }
    var showAccountDialog by remember { mutableStateOf(false) }
    var showAuditDialog by remember { mutableStateOf(false) }
    var playingMiniApp by remember { mutableStateOf<Pair<String, String>?>(null) }
    val snackbarHostState = remember { SnackbarHostState() }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val credentialManager = remember(context) { CredentialManager.create(context) }

    val messages by viewModel.messages.collectAsStateWithLifecycle()
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val inputText by viewModel.inputText.collectAsStateWithLifecycle()
    val attachedImage by viewModel.attachedImage.collectAsStateWithLifecycle()
    val deviceStatus by viewModel.deviceStatus.collectAsStateWithLifecycle()
    val installedApps by viewModel.installedApps.collectAsStateWithLifecycle()
    val voiceState by viewModel.voiceState.collectAsStateWithLifecycle()
    val isTtsEnabled by viewModel.isTtsEnabled.collectAsStateWithLifecycle()
    val isCodingMode by viewModel.isCodingMode.collectAsStateWithLifecycle()
    val notesState by viewModel.notesState.collectAsStateWithLifecycle()
    val actionLogsState by viewModel.actionLogsState.collectAsStateWithLifecycle()
    val incomingMessages by viewModel.incomingMessages.collectAsStateWithLifecycle()
    val isListenerConnected by viewModel.isListenerConnected.collectAsStateWithLifecycle()
    val isNotificationAccessEnabled by viewModel.isNotificationAccessEnabled.collectAsStateWithLifecycle()
    val replySettings by viewModel.replySettings.collectAsStateWithLifecycle()
    val activePromptMessage by viewModel.activePromptMessage.collectAsStateWithLifecycle()
    val activeReplyDraft by viewModel.activeReplyDraft.collectAsStateWithLifecycle()
    val replySuggestionsMap by viewModel.replySuggestionsMap.collectAsStateWithLifecycle()
    val loadingSuggestionId by viewModel.loadingSuggestionId.collectAsStateWithLifecycle()
    val wakeWordState by viewModel.wakeWordState.collectAsStateWithLifecycle()
    val wakeWordSettings by viewModel.wakeWordSettings.collectAsStateWithLifecycle()
    val auditUiState by viewModel.auditUiState.collectAsStateWithLifecycle()
    val selectedLanguage by viewModel.selectedLanguage.collectAsStateWithLifecycle()

    val unreadMsgCount = remember(incomingMessages) {
        incomingMessages.count { !it.isReplied && !it.isDismissed }
    }

    LaunchedEffect(viewModel) {
        viewModel.toastEvent.collect { msg ->
            snackbarHostState.showSnackbar(msg)
        }
    }

    if (currentTab != SaathiTab.ASSISTANT) {
        BackHandler {
            currentTab = SaathiTab.ASSISTANT
        }
    }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val useRail = maxWidth >= 720.dp

        Scaffold(
            modifier = Modifier.fillMaxSize(),
            containerColor = MaterialTheme.colorScheme.background,
            contentWindowInsets = WindowInsets.safeDrawing,
            snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
            bottomBar = {
                if (!useRail) {
                    NavigationBar(
                        containerColor = MaterialTheme.colorScheme.surfaceContainerLow
                    ) {
                        SaathiTab.entries.forEach { tab ->
                            val selected = currentTab == tab
                            NavigationBarItem(
                                selected = selected,
                                onClick = {
                                    currentTab = tab
                                    if (tab == SaathiTab.CONTROLS) viewModel.refreshDeviceStatus()
                                    if (tab == SaathiTab.MESSAGES) viewModel.refreshNotificationAccess()
                                },
                                icon = {
                                    val showBadge = tab == SaathiTab.MESSAGES && unreadMsgCount > 0
                                    if (showBadge) {
                                        BadgedBox(badge = { Badge { Text("$unreadMsgCount") } }) {
                                            Icon(
                                                imageVector = if (selected) tab.selectedIcon else tab.unselectedIcon,
                                                contentDescription = stringResource(tab.labelRes)
                                            )
                                        }
                                    } else {
                                        Icon(
                                            imageVector = if (selected) tab.selectedIcon else tab.unselectedIcon,
                                            contentDescription = stringResource(tab.labelRes)
                                        )
                                    }
                                },
                                label = { Text(stringResource(tab.labelRes)) },
                                modifier = Modifier.testTag("nav_${tab.route}")
                            )
                        }
                    }
                }
            }
        ) { innerPadding ->
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            ) {
                if (useRail) {
                    NavigationRail(
                        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                        modifier = Modifier.fillMaxHeight()
                    ) {
                        SaathiTab.entries.forEach { tab ->
                            val selected = currentTab == tab
                            NavigationRailItem(
                                selected = selected,
                                onClick = {
                                    currentTab = tab
                                    if (tab == SaathiTab.CONTROLS) viewModel.refreshDeviceStatus()
                                    if (tab == SaathiTab.MESSAGES) viewModel.refreshNotificationAccess()
                                },
                                icon = {
                                    val showBadge = tab == SaathiTab.MESSAGES && unreadMsgCount > 0
                                    if (showBadge) {
                                        BadgedBox(badge = { Badge { Text("$unreadMsgCount") } }) {
                                            Icon(
                                                imageVector = if (selected) tab.selectedIcon else tab.unselectedIcon,
                                                contentDescription = stringResource(tab.labelRes)
                                            )
                                        }
                                    } else {
                                        Icon(
                                            imageVector = if (selected) tab.selectedIcon else tab.unselectedIcon,
                                            contentDescription = stringResource(tab.labelRes)
                                        )
                                    }
                                },
                                label = { Text(stringResource(tab.labelRes)) },
                                modifier = Modifier.testTag("rail_${tab.route}")
                            )
                        }
                    }
                }

                Column(modifier = Modifier.weight(1f).fillMaxHeight()) {
                    val promptMsg = activePromptMessage
                    AnimatedVisibility(visible = promptMsg != null) {
                        if (promptMsg != null) {
                            IncomingReplyPromptCard(
                                message = promptMsg,
                                replyDraft = activeReplyDraft,
                                suggestions = replySuggestionsMap[promptMsg.id].orEmpty(),
                                isLoadingSuggestions = loadingSuggestionId == promptMsg.id,
                                onDraftChange = viewModel::onActiveReplyDraftChanged,
                                onSendReply = { text -> viewModel.sendIncomingReply(promptMsg.id, text) },
                                onSpeakReplyClick = { viewModel.startVoiceReplyFor(promptMsg) },
                                onRequestSuggestions = { viewModel.requestQuickReplies(promptMsg) },
                                onReadAloud = { viewModel.speakIncomingMessagePrompt(promptMsg) },
                                onDismiss = viewModel::dismissActivePrompt,
                                onShowMessage = viewModel::showToast,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                            )
                        }
                    }

                    AnimatedVisibility(
                        visible = wakeWordState.phase != WakeWordPhase.STOPPED &&
                            wakeWordState.phase != WakeWordPhase.ERROR
                    ) {
                        WakeWordStatusBanner(
                            state = wakeWordState,
                            onStop = { viewModel.setWakeWordEnabled(false) },
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)
                        )
                    }

                    AnimatedVisibility(visible = currentTab != SaathiTab.ASSISTANT && voiceState.isListening) {
                        Column(modifier = Modifier.padding(horizontal = 12.dp)) {
                            VoiceListeningBanner(
                                partialText = voiceState.partialTranscript,
                                rmsLevel = voiceState.rmsLevel,
                                onStop = viewModel::stopVoiceCommand
                            )
                            Spacer(modifier = Modifier.height(6.dp))
                        }
                    }

                    Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                        when (currentTab) {
                            SaathiTab.ASSISTANT -> AssistantScreen(
                                messages = messages,
                                uiState = uiState,
                                inputText = inputText,
                                attachedImage = attachedImage,
                                deviceStatus = deviceStatus,
                                voiceState = voiceState,
                                isTtsEnabled = isTtsEnabled,
                                isDarkTheme = isDarkTheme,
                                isCodingMode = isCodingMode,
                                quickSuggestions = viewModel.quickSuggestions,
                                onInputChanged = viewModel::onInputChanged,
                                onSendMessage = { viewModel.sendMessage(overrideText = it) },
                                onAttachImageUri = viewModel::attachImageFromUri,
                                onRemoveAttachedImage = viewModel::clearAttachedImage,
                                onStartVoice = viewModel::startVoiceCommand,
                                onStopVoice = viewModel::stopVoiceCommand,
                                onClearVoiceError = viewModel::clearVoiceError,
                                onShowMessage = viewModel::showToast,
                                onToggleTts = viewModel::toggleTts,
                                onToggleTheme = viewModel::toggleTheme,
                                onToggleCodingMode = viewModel::toggleCodingMode,
                                onClearChat = viewModel::clearChat,
                                onOpenAccount = { showAccountDialog = true },
                                onToggleTorch = viewModel::toggleFlashlightQuick,
                                onOpenWifi = { viewModel.openSettingsQuick("wifi", "Wi-Fi Settings") },
                                onRerunAction = viewModel::rerunAction,
                                onSpeakMessage = viewModel::speakMessage,
                                onCopyText = viewModel::copyToClipboard,
                                onShareText = viewModel::shareText,
                                onSaveCodeNote = viewModel::saveCodeNote,
                                onPlayCode = { title, html -> playingMiniApp = title to html },
                                onRetry = viewModel::retryLastMessage
                            )

                            SaathiTab.MESSAGES -> MessagesScreen(
                                messages = incomingMessages,
                                isNotificationAccessEnabled = isNotificationAccessEnabled,
                                isListenerConnected = isListenerConnected,
                                settings = replySettings,
                                replySuggestionsMap = replySuggestionsMap,
                                loadingSuggestionId = loadingSuggestionId,
                                onRefreshAccess = viewModel::refreshNotificationAccess,
                                onUpdateSettings = viewModel::updateReplySettings,
                                onSendReply = viewModel::sendIncomingReply,
                                onStartVoiceReply = viewModel::startVoiceReplyFor,
                                onRequestSuggestions = viewModel::requestQuickReplies,
                                onReadAloud = viewModel::speakIncomingMessagePrompt,
                                onClearAll = viewModel::clearIncomingMessages,
                                onShowMessage = viewModel::showToast
                            )

                            SaathiTab.CONTROLS -> ActionHubScreen(
                                deviceStatus = deviceStatus,
                                installedApps = installedApps,
                                smartTools = viewModel.smartTools,
                                wakeWordState = wakeWordState,
                                wakeWordSettings = wakeWordSettings,
                                selectedLanguage = selectedLanguage,
                                onSelectLanguage = viewModel::setLanguage,
                                onToggleWakeWord = viewModel::setWakeWordEnabled,
                                onSaveWakeName = viewModel::saveWakeName,
                                onShowMessage = viewModel::showToast,
                                onRefreshStatus = viewModel::refreshDeviceStatus,
                                onToggleTorch = viewModel::toggleFlashlightQuick,
                                onOpenCamera = viewModel::openCameraQuick,
                                onAdjustVolume = viewModel::adjustVolumeQuick,
                                onOpenSettings = viewModel::openSettingsQuick,
                                onLaunchApp = viewModel::launchInstalledApp,
                                onRunSmartTool = { tool ->
                                    if (tool.id == "website_audit") {
                                        showAuditDialog = true
                                    } else {
                                        currentTab = SaathiTab.ASSISTANT
                                        viewModel.sendMessage(overrideText = tool.prompt)
                                    }
                                }
                            )

                            SaathiTab.NOTES -> NotesScreen(
                                notesState = notesState,
                                actionLogsState = actionLogsState,
                                onAddNote = { title, content -> viewModel.addNote(title, content) },
                                onToggleNoteDone = viewModel::toggleNoteDone,
                                onDeleteNote = viewModel::deleteNote,
                                onCopyNote = viewModel::copyToClipboard,
                                onShareNote = viewModel::shareText,
                                onAskAiWithNote = { note ->
                                    currentTab = SaathiTab.ASSISTANT
                                    viewModel.sendMessage(
                                        overrideText = "Mere is note par help karo: \"${note.title}\" — ${note.content}"
                                    )
                                },
                                onRerunLog = viewModel::rerunActionFromLog,
                                onClearHistory = viewModel::clearActionHistory
                            )
                        }
                    }
                }
            }
        }
    }

    if (showAccountDialog) {
        AlertDialog(
            onDismissRequest = { showAccountDialog = false },
            title = { Text(viewModel.userDisplayName) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(
                        text = if (viewModel.userEmail.isNotBlank()) {
                            "${viewModel.userEmail}\n\nAapke notes aur action logs Google Cloud mein safely synced hain."
                        } else {
                            "Aapke notes aur action logs Google Cloud mein safely synced hain."
                        }
                    )
                    Text(
                        text = "Language: ${selectedLanguage.displayName}",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    LazyRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        contentPadding = PaddingValues(end = 4.dp)
                    ) {
                        items(com.example.data.AppLanguage.entries, key = { it.code }) { lang ->
                            FilterChip(
                                selected = lang == selectedLanguage,
                                onClick = { viewModel.setLanguage(lang) },
                                label = { Text(lang.shortLabel) },
                                modifier = Modifier.testTag("dialog_lang_chip_${lang.code}")
                            )
                        }
                    }
                    if (BuildConfig.DEBUG) {
                        Button(
                            onClick = {
                                val token = readDebugAppCheckToken(context)
                                if (token != null) {
                                    viewModel.copyToClipboard(token)
                                    viewModel.showToast("Debug token copied! Firebase App Check → Manage debug tokens mein add karein.")
                                } else {
                                    viewModel.showToast("Pehle chat mein ek message bhejkar token generate karein.")
                                }
                            },
                            modifier = Modifier.fillMaxWidth().testTag("copy_app_check_token_button"),
                            shape = RoundedCornerShape(12.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Filled.ContentCopy,
                                contentDescription = null
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("Copy App Check Debug Token")
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showAccountDialog = false
                        signOutUser(credentialManager = credentialManager, scope = scope)
                    },
                    modifier = Modifier.testTag("sign_out_button")
                ) {
                    Text("Sign Out", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { showAccountDialog = false }) {
                    Text("Close")
                }
            }
        )
    }

    playingMiniApp?.let { (title, html) ->
        MiniAppPlayerDialog(
            title = title,
            htmlContent = html,
            onShareHtml = viewModel::shareText,
            onDismiss = { playingMiniApp = null }
        )
    }

    if (showAuditDialog) {
        WebsiteAuditDialog(
            state = auditUiState,
            onScanUrl = viewModel::runWebsiteAudit,
            onCopyReport = viewModel::copyToClipboard,
            onAskAiFix = { report ->
                showAuditDialog = false
                currentTab = SaathiTab.ASSISTANT
                viewModel.askAiToAnalyzeAudit(report)
            },
            onDismiss = { showAuditDialog = false }
        )
    }
}
