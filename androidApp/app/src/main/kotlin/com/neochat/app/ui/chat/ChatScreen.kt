@file:Suppress("FunctionNaming")

package com.neochat.app.ui.chat

import android.app.Activity
import android.content.ClipData
import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.DrawerState
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import com.neochat.app.R
import com.neochat.app.chat.ChatMessageUi
import com.neochat.app.chat.ChatUiState
import com.neochat.app.chat.ChatViewModel
import com.neochat.app.chat.ProviderConfigStore
import com.neochat.app.chat.SettingsController
import com.neochat.app.ui.AppScreen
import com.neochat.app.ui.NavigationState
import com.neochat.app.ui.theme.LocalNeoColors
import com.neochat.app.ui.theme.Space
import com.neochat.protocol.errors.ErrorAction
import com.neochat.protocol.errors.ErrorObject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 普通对话整屏：渐变页面底（L01→L02）、顶栏、消息列表/空态、输入栏，外加提示条与消息菜单。
 *
 * 历史会话不占整页：左滑或点顶栏左键拉出 [ConversationDrawer]，选中就在原地换会话。
 * 这里只做"把意图转给 ViewModel + 把状态画出来"，没有任何请求逻辑。
 */
// 整屏组合根：顶栏/列表/输入器共享同一 recomposition 作用域与状态读点，拆开只是把读点变成参数
@Suppress("LongMethod", "CyclomaticComplexMethod")
@Composable
public fun ChatScreen(
    viewModel: ChatViewModel,
    store: ProviderConfigStore,
    settings: SettingsController,
    navigation: NavigationState,
    drawer: DrawerState,
) {
    val state by viewModel.state.collectAsState()
    val conversations by viewModel.conversations.collectAsState()
    val archived by viewModel.archivedConversations.collectAsState()
    val settingsState by settings.state.collectAsState()
    val models by viewModel.models.collectAsState()
    val currency by viewModel.currency.collectAsState()
    val promptSettings by viewModel.promptSettings.collectAsState()
    val promptTemplates by viewModel.promptTemplates.collectAsState()
    val context = LocalContext.current
    val snackbarHost = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val copiedNotice = stringResource(R.string.error_diagnostics_copied)
    var rawText by remember { mutableStateOf<String?>(null) }
    var menuTarget by remember { mutableStateOf<ChatMessageUi?>(null) }
    var modelPickerOpen by remember { mutableStateOf(false) }
    var promptPanelOpen by remember { mutableStateOf(false) }
    var seededQuery by remember { mutableStateOf("") }
    val messageCopiedNotice = stringResource(R.string.chat_copied)
    val codeCopiedNotice = stringResource(R.string.chat_copied_code)
    val messageDeletedNotice = stringResource(R.string.chat_deleted)
    val attachFailedNotice = stringResource(R.string.attachment_pick_failed)
    val unresolvedPromptNotice = stringResource(R.string.prompt_unresolved)
    val currentModel = store.config.model
    val chinese = LocalResources.current.configuration.locales[0].language.startsWith("zh")
    val choices = modelChoices(settingsState.providers, models.models)

    fun openSettings() {
        navigation.show(AppScreen.SETTINGS)
    }

    fun requireProvider() {
        openSettings()
    }

    val screen = ScreenCallbacks(
        onStart = {
            viewModel.startSession()
            if (!store.isReady) requireProvider()
        },
        onSuggestion = { text ->
            viewModel.updateDraft(text)
            if (store.isReady) viewModel.submit() else requireProvider()
        },
        onNewChat = viewModel::startNewConversation,
        onOpenProvider = ::openSettings,
        onAction = { error, action ->
            when (val effect = effectOf(error, action, context)) {
                ActionEffect.Retry -> viewModel.retry()
                ActionEffect.Configure -> openSettings()
                is ActionEffect.Copied -> copyDiagnostics(context, effect, copiedNotice, scope, snackbarHost)
                is ActionEffect.ShowRaw -> rawText = effect.text
                is ActionEffect.Unavailable -> scope.launch { snackbarHost.showSnackbar(effect.actionLabel) }
            }
        },
        onDismissError = { viewModel.dismissError(it) },
    )
    // 选择器的回执只能回到 Activity：这里登记一个接收者，换会话/退出时撤掉，避免拿着旧 ViewModel。
    val activity = context as? Activity
    val onPicked: (android.net.Uri) -> Unit = remember(context, viewModel, attachFailedNotice) {
        { uri ->
            scope.launch {
                val document = withContext(Dispatchers.IO) { readDocument(context, uri) }
                if (document == null) {
                    snackbarHost.showSnackbar(attachFailedNotice)
                } else {
                    viewModel.attach(document.name, document.mime, document.bytes)
                }
            }
        }
    }
    DisposableEffect(context, onPicked) {
        AttachmentPicker.register(onPicked)
        onDispose { AttachmentPicker.unregister(onPicked) }
    }
    val input = InputCallbacks(
        onDraftChange = viewModel::updateDraft,
        onSend = {
            if (store.isReady) viewModel.submit() else requireProvider()
        },
        onStop = viewModel::stop,
        onPickImage = { activity?.let(AttachmentPicker::pickImage) },
        onPickFile = { activity?.let(AttachmentPicker::pickFile) },
        onRemoveAttachment = viewModel::removeAttachment,
    )

    // "/" 开头即为提示词面板的触发：把斜杠之后那段文字带进搜索框，草稿本身清空。
    LaunchedEffect(state.draft) {
        val query = promptQuery(state.draft) ?: return@LaunchedEffect
        seededQuery = query
        viewModel.clearDraft()
        promptPanelOpen = true
    }

    ModalNavigationDrawer(
        drawerState = drawer,
        drawerContent = {
            ModalDrawerSheet(drawerContainerColor = LocalNeoColors.current.raisedSurface) {
                ConversationDrawer(
                    conversations = conversations,
                    archived = archived,
                    activeId = state.conversationId,
                    now = remember(conversations.size, archived.size) { System.currentTimeMillis() },
                    onNew = {
                        scope.launch { drawer.close() }
                        viewModel.startNewConversation()
                        if (!store.isReady) requireProvider()
                    },
                    onSelect = { id ->
                        scope.launch { drawer.close() }
                        viewModel.openConversation(id)
                    },
                    onDelete = viewModel::deleteConversation,
                    onArchive = viewModel::archiveConversation,
                    onUnarchive = viewModel::unarchiveConversation,
                    onOpenSettings = {
                        scope.launch { drawer.close() }
                        openSettings()
                    },
                )
            }
        },
    ) {
        CompositionLocalProvider(
            LocalDisplayCurrency provides currency,
            LocalCurrencyToggle provides viewModel::toggleCurrency,
        ) {
            ChatFrame(
                state = state,
                modelName = settingsState.activeModelLabel().ifBlank { currentModel }
                    .ifBlank { stringResource(R.string.chat_model_unset) },
                screen = screen,
                input = input,
                snackbarHost = snackbarHost,
                onOpenList = { scope.launch { drawer.open() } },
                onOpenModelPicker = {
                    modelPickerOpen = true
                    viewModel.refreshModels()
                },
                onLongPressMessage = { menuTarget = it },
            )
        }
    }

    if (modelPickerOpen) {
        ModelPickerDialog(
            // 库里已有候选就先画清单：端点清单在拉的时候不挡路，也没有空转的进度圈。
            state = models.copy(models = choices, loading = models.loading && choices.isEmpty()),
            currentModel = currentModel,
            onSelect = { model ->
                settings.selectModelKey(model)
                modelPickerOpen = false
            },
            onRefresh = viewModel::refreshModels,
            onOpenProvider = {
                modelPickerOpen = false
                openSettings()
            },
            onDismiss = { modelPickerOpen = false },
        )
    }
    if (promptPanelOpen) {
        PromptPanel(
            templates = promptTemplates,
            settings = promptSettings,
            chinese = chinese,
            onSelect = { template ->
                val unresolved = viewModel.applyPrompt(template)
                if (unresolved.isNotEmpty()) {
                    val tokens = unresolved.joinToString(" ") { it.placeholder }
                    scope.launch { snackbarHost.showSnackbar(unresolvedPromptNotice.format(tokens)) }
                }
                promptPanelOpen = false
            },
            onCreate = viewModel::createPrompt,
            onDelete = viewModel::deletePrompt,
            onSaveSettings = viewModel::updatePromptSettings,
            onClose = { promptPanelOpen = false },
            initialQuery = seededQuery,
        )
    }
    rawText?.let { raw ->
        RawErrorDialog(raw = raw, onDismiss = { rawText = null })
    }
    menuTarget?.let { message ->
        val codeBlocks = remember(message.id, message.text) { codeBlocksOf(message.text) }
        MessageMenu(
            message = message,
            codeBlocks = codeBlocks,
            onDismiss = { menuTarget = null },
            onCopyAll = {
                copyPlainText(context, message.text)
                menuTarget = null
                scope.launch { snackbarHost.showSnackbar(messageCopiedNotice) }
            },
            onCopyCode = { index ->
                codeBlocks.getOrNull(index)?.let { copyPlainText(context, it) }
                menuTarget = null
                scope.launch { snackbarHost.showSnackbar(codeCopiedNotice) }
            },
            onRegenerate = {
                viewModel.regenerate(message.id)
                menuTarget = null
            },
            onDelete = {
                viewModel.deleteMessage(message.id)
                menuTarget = null
                scope.launch { snackbarHost.showSnackbar(messageDeletedNotice) }
            },
        )
    }
}

/** 一屏三块：顶栏、内容区、输入栏；内容区在空态与消息列表之间二选一。 */
// 组合函数的参数就是它的 UI 契约，预览与入口可达性测试按它调用
@Suppress("LongParameterList")
@Composable
private fun ChatFrame(
    state: ChatUiState,
    modelName: String,
    screen: ScreenCallbacks,
    input: InputCallbacks,
    snackbarHost: SnackbarHostState,
    onOpenList: () -> Unit,
    onOpenModelPicker: () -> Unit,
    onLongPressMessage: (ChatMessageUi) -> Unit,
) {
    val colors = LocalNeoColors.current
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Brush.verticalGradient(listOf(colors.pageTop, colors.pageBottom)))
            .windowInsetsPadding(WindowInsets.systemBars)
            .imePadding(),
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            ChatTopBar(
                phase = state.phase,
                modelName = modelName,
                onOpenList = onOpenList,
                onOpenModelPicker = onOpenModelPicker,
            )
            Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.Center) {
                if (state.messages.isEmpty()) {
                    EmptyState(onStart = screen.onStart, onSuggestion = screen.onSuggestion)
                } else {
                    MessageList(
                        messages = state.messages,
                        onAction = screen.onAction,
                        onDismissError = screen.onDismissError,
                        onLongPressMessage = onLongPressMessage,
                    )
                }
            }
            Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                Composer(
                    state = state,
                    onDraftChange = input.onDraftChange,
                    onSend = input.onSend,
                    onStop = input.onStop,
                    onPickImage = input.onPickImage,
                    onPickFile = input.onPickFile,
                    onRemoveAttachment = input.onRemoveAttachment,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = Space.gutter)
                        .padding(bottom = Space.md)
                        .widthIn(max = Space.readingWidth),
                )
            }
        }
        SnackbarHost(
            hostState = snackbarHost,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(horizontal = Space.gutter, vertical = Space.xxl),
        )
    }
}

private fun copyDiagnostics(
    context: Context,
    effect: ActionEffect.Copied,
    notice: String,
    scope: CoroutineScope,
    snackbarHost: SnackbarHostState,
) {
    copyPlainText(context, effect.text, effect.label)
    scope.launch { snackbarHost.showSnackbar(notice) }
}

/** 写系统剪贴板；标签只用于无障碍朗读，不影响粘贴内容。 */
private fun copyPlainText(context: Context, text: String, label: String = "") {
    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
    clipboard.setPrimaryClip(ClipData.newPlainText(label, text))
}
