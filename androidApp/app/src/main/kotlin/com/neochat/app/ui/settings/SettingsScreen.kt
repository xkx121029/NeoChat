@file:Suppress("FunctionNaming", "DEPRECATION")

package com.neochat.app.ui.settings

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.border
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import com.neochat.app.R
import com.neochat.app.chat.DisplayCurrency
import com.neochat.app.chat.ExportOutcome
import com.neochat.app.chat.ModelEntry
import com.neochat.app.chat.ProviderEntry
import com.neochat.app.chat.ProviderProtocol
import com.neochat.app.chat.SettingsController
import com.neochat.app.chat.ThemeMode
import com.neochat.app.ui.theme.ListMetrics
import com.neochat.app.ui.theme.LocalNeoColors
import com.neochat.app.ui.theme.Metrics
import com.neochat.app.ui.theme.Radii
import com.neochat.app.ui.theme.Space
import com.neochat.app.ui.theme.Stroke
import com.neochat.app.ui.theme.TypeScale
import com.neochat.app.ui.theme.neoStyle

/**
 * 设置页：模型与提供商（增删改 + 选中）、外观（亮/暗/跟随系统）、用量行的显示货币、数据（导出 / 清空）。
 *
 * 每一项都落到 `provider` / `model` / `app_setting`，没有只改内存的开关：
 * 外观改完立刻重组主题，模型改完顶栏胶囊与下一轮请求一起变。
 */
// 设置页组合根：六个分区共享同一 controller 读点，拆开会让读点与生命周期错位
@Suppress("LongMethod", "CyclomaticComplexMethod", "LongParameterList")
@Composable
public fun SettingsScreen(
    controller: SettingsController,
    currency: DisplayCurrency,
    onToggleCurrency: () -> Unit,
    onBack: () -> Unit,
    onClearConversations: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val state by controller.state.collectAsState()
    val failure by controller.failure.collectAsState()
    val exported by controller.exported.collectAsState()
    val colors = LocalNeoColors.current
    val resources = LocalResources.current
    val snackbarHost = remember { SnackbarHostState() }
    val storageFailed = stringResource(R.string.settings_storage_failed)
    val exportFailed = stringResource(R.string.settings_export_failed)
    var providerDraft by remember { mutableStateOf<ProviderDraft?>(null) }
    var modelDraft by remember { mutableStateOf<ModelDraft?>(null) }
    var pendingProviderDelete by remember { mutableStateOf<ProviderEntry?>(null) }
    var pendingModelDelete by remember { mutableStateOf<ModelEntry?>(null) }
    var clearOpen by remember { mutableStateOf(false) }

    LaunchedEffect(failure) {
        if (failure != null) {
            controller.consumeFailure()
            snackbarHost.showSnackbar(storageFailed)
        }
    }
    LaunchedEffect(exported) {
        when (val outcome = exported) {
            is ExportOutcome.Written -> {
                controller.consumeExport()
                snackbarHost.showSnackbar(resources.getString(R.string.settings_export_done, outcome.path))
            }
            ExportOutcome.Failed -> {
                controller.consumeExport()
                snackbarHost.showSnackbar(exportFailed)
            }
            null -> Unit
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(Brush.verticalGradient(listOf(colors.pageTop, colors.pageBottom)))
            .windowInsetsPadding(WindowInsets.systemBars),
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            SettingsTopBar(onBack = onBack)
            LazyColumn(
                modifier = Modifier.weight(1f),
                contentPadding = PaddingValues(
                    start = Space.gutter,
                    end = Space.gutter,
                    top = Space.sm,
                    bottom = Space.xxl,
                ),
                verticalArrangement = Arrangement.spacedBy(Space.sm),
            ) {
                item { SectionHeader(stringResource(R.string.settings_section_models)) }
                if (state.providers.isEmpty()) {
                    item { SectionHint(stringResource(R.string.settings_provider_empty)) }
                }
                state.providers.forEach { provider ->
                    item(key = provider.id) {
                        ProviderCard(
                            provider = provider,
                            activeModelId = state.activeModelId,
                            onSelectModel = controller::selectModel,
                            onAddModel = { modelDraft = ModelDraft(provider.id, null, "", "") },
                            onEditModel = { model ->
                                modelDraft = ModelDraft(provider.id, model.id, model.modelKey, model.displayName)
                            },
                            onDeleteModel = { pendingModelDelete = it },
                            onEditProvider = {
                                providerDraft = ProviderDraft(
                                    id = provider.id,
                                    name = provider.name,
                                    protocol = provider.protocol,
                                    baseUrl = provider.baseUrl,
                                )
                            },
                            onDeleteProvider = { pendingProviderDelete = provider },
                        )
                    }
                }
                item {
                    ActionRow(
                        title = stringResource(R.string.settings_add_provider),
                        summary = stringResource(R.string.settings_add_provider_hint),
                        accent = true,
                        onClick = { providerDraft = ProviderDraft(null, "", ProviderProtocol.OPENAI_COMPATIBLE, "") },
                    )
                }
                item { SectionHeader(stringResource(R.string.settings_section_appearance)) }
                ThemeMode.entries.forEach { mode ->
                    item(key = mode.wire) {
                        AppearanceRow(
                            mode = mode,
                            selected = state.theme == mode,
                            onClick = { controller.setTheme(mode) },
                        )
                    }
                }
                item {
                    ActionRow(
                        title = stringResource(R.string.settings_currency_title, currency.code),
                        summary = stringResource(R.string.settings_currency_summary),
                        onClick = onToggleCurrency,
                    )
                }
                item { SectionHeader(stringResource(R.string.settings_section_data)) }
                item {
                    ActionRow(
                        title = stringResource(R.string.settings_export_title),
                        summary = stringResource(R.string.settings_export_summary),
                        onClick = controller::export,
                    )
                }
                item {
                    ActionRow(
                        title = stringResource(R.string.settings_clear_title),
                        summary = stringResource(R.string.settings_clear_summary),
                        danger = true,
                        onClick = { clearOpen = true },
                    )
                }
            }
        }
        SnackbarHost(
            hostState = snackbarHost,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(horizontal = Space.gutter, vertical = Space.xxl),
        )
    }

    providerDraft?.let { draft ->
        ProviderEditor(
            draft = draft,
            onDismiss = { providerDraft = null },
            onSave = {
                if (draft.id == null) {
                    controller.addProvider(draft.name, draft.protocol, draft.baseUrl, draft.apiKey)
                } else {
                    controller.updateProvider(
                        id = draft.id,
                        name = draft.name,
                        protocol = draft.protocol,
                        baseUrl = draft.baseUrl,
                        apiKey = draft.apiKey.takeIf { it.isNotBlank() },
                    )
                }
                providerDraft = null
            },
        )
    }
    modelDraft?.let { draft ->
        ModelEditor(
            draft = draft,
            onDismiss = { modelDraft = null },
            onSave = {
                if (draft.id == null) {
                    controller.addModel(draft.providerId, draft.modelKey, draft.displayName)
                } else {
                    controller.updateModel(draft.id, draft.modelKey, draft.displayName)
                }
                modelDraft = null
            },
        )
    }
    pendingProviderDelete?.let { provider ->
        ConfirmDialog(
            title = stringResource(R.string.settings_provider_delete_title),
            body = stringResource(R.string.settings_provider_delete_confirm),
            confirmLabel = stringResource(R.string.settings_delete),
            danger = true,
            onConfirm = {
                pendingProviderDelete = null
                controller.deleteProvider(provider.id)
            },
            onCancel = { pendingProviderDelete = null },
        )
    }
    pendingModelDelete?.let { model ->
        ConfirmDialog(
            title = stringResource(R.string.settings_model_delete_title),
            body = stringResource(R.string.settings_model_delete_confirm),
            confirmLabel = stringResource(R.string.settings_delete),
            danger = true,
            onConfirm = {
                pendingModelDelete = null
                controller.deleteModel(model.id)
            },
            onCancel = { pendingModelDelete = null },
        )
    }
    if (clearOpen) {
        ConfirmDialog(
            title = stringResource(R.string.settings_clear_title),
            body = stringResource(R.string.settings_clear_confirm),
            confirmLabel = stringResource(R.string.settings_clear_action),
            danger = true,
            onConfirm = {
                clearOpen = false
                onClearConversations()
            },
            onCancel = { clearOpen = false },
        )
    }
}

@Composable
private fun SettingsTopBar(onBack: () -> Unit) {
    val colors = LocalNeoColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(Metrics.headerBarHeight)
            .padding(horizontal = Metrics.headerPaddingH),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Space.sm),
    ) {
        IconKey(
            icon = R.drawable.ic_arrow_back,
            description = stringResource(R.string.settings_back),
            onClick = onBack,
        )
        Text(
            text = stringResource(R.string.settings_title),
            style = neoStyle(TypeScale.headerTitle).copy(color = colors.ink),
        )
    }
}

@Composable
private fun SectionHeader(text: String) {
    val colors = LocalNeoColors.current
    Text(
        text = text,
        style = neoStyle(TypeScale.titleSmall).copy(color = colors.inkMuted),
        modifier = Modifier.padding(top = Space.md, start = Space.xs, bottom = Space.xxs),
    )
}

@Composable
private fun SectionHint(text: String) {
    val colors = LocalNeoColors.current
    Text(
        text = text,
        style = neoStyle(TypeScale.bodySmall).copy(color = colors.inkFaint),
        modifier = Modifier.padding(start = Space.xs, bottom = Space.sm),
    )
}

// provider 卡片的七个回调对应七种行内操作，收成对象只是搬运
@Suppress("LongMethod", "LongParameterList")
@Composable
private fun ProviderCard(
    provider: ProviderEntry,
    activeModelId: String?,
    onSelectModel: (String) -> Unit,
    onAddModel: () -> Unit,
    onEditModel: (ModelEntry) -> Unit,
    onDeleteModel: (ModelEntry) -> Unit,
    onEditProvider: () -> Unit,
    onDeleteProvider: () -> Unit,
) {
    val colors = LocalNeoColors.current
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(Radii.md))
            .background(colors.raisedSurface)
            .border(BorderStroke(Stroke.hairline, colors.rule), RoundedCornerShape(Radii.md))
            .padding(Space.md),
        verticalArrangement = Arrangement.spacedBy(Space.sm),
    ) {
        Row(verticalAlignment = Alignment.Top) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = provider.name,
                    style = neoStyle(TypeScale.titleMedium).copy(color = colors.ink),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = protocolLabel(provider.protocol) + " · " + provider.baseUrl,
                    style = neoStyle(TypeScale.bodySmall).copy(color = colors.inkFaint),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = stringResource(
                        if (provider.hasKey) {
                            R.string.settings_provider_key_present
                        } else {
                            R.string.settings_provider_key_missing
                        },
                    ),
                    style = neoStyle(TypeScale.labelMedium).copy(
                        color = if (provider.hasKey) colors.inkMuted else colors.warning,
                    ),
                )
            }
            IconKey(
                icon = R.drawable.ic_edit,
                description = stringResource(R.string.settings_edit),
                onClick = onEditProvider,
            )
            IconKey(
                icon = R.drawable.ic_trash,
                description = stringResource(R.string.settings_delete),
                onClick = onDeleteProvider,
            )
        }
        if (provider.models.isEmpty()) {
            Text(
                text = stringResource(R.string.settings_model_empty),
                style = neoStyle(TypeScale.bodySmall).copy(color = colors.inkFaint),
            )
        }
        provider.models.forEach { model ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = ListMetrics.rowMinHeight)
                    .clip(RoundedCornerShape(ListMetrics.rowRadius))
                    .clickable { onSelectModel(model.id) }
                    .padding(horizontal = Space.sm),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(Space.sm),
            ) {
                Icon(
                    painter = painterResource(R.drawable.ic_check),
                    contentDescription = null,
                    modifier = Modifier.size(Metrics.modelChipChevron),
                    tint = if (model.id == activeModelId) colors.accent else colors.rule,
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = model.displayName,
                        style = neoStyle(TypeScale.titleMedium).copy(color = colors.ink),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = model.modelKey,
                        style = neoStyle(TypeScale.bodySmall).copy(color = colors.inkFaint),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                IconKey(
                    icon = R.drawable.ic_edit,
                    description = stringResource(R.string.settings_edit),
                    onClick = { onEditModel(model) },
                )
                IconKey(
                    icon = R.drawable.ic_trash,
                    description = stringResource(R.string.settings_delete),
                    onClick = { onDeleteModel(model) },
                )
            }
        }
        TextButton(onClick = onAddModel) {
            Text(
                text = stringResource(R.string.settings_add_model),
                style = neoStyle(TypeScale.labelLarge).copy(color = colors.accent),
            )
        }
    }
}

@Composable
private fun AppearanceRow(mode: ThemeMode, selected: Boolean, onClick: () -> Unit) {
    val colors = LocalNeoColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = ListMetrics.rowMinHeight)
            .clip(RoundedCornerShape(ListMetrics.rowRadius))
            .clickable(onClick = onClick)
            .padding(horizontal = Space.md),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Space.md),
    ) {
        Text(
            text = when (mode) {
                ThemeMode.LIGHT -> stringResource(R.string.settings_theme_light)
                ThemeMode.DARK -> stringResource(R.string.settings_theme_dark)
                ThemeMode.SYSTEM -> stringResource(R.string.settings_theme_system)
            },
            style = neoStyle(TypeScale.titleMedium).copy(color = colors.ink),
            modifier = Modifier.weight(1f),
        )
        Icon(
            painter = painterResource(R.drawable.ic_check),
            contentDescription = null,
            modifier = Modifier.size(Metrics.modelChipChevron),
            tint = if (selected) colors.accent else colors.rule,
        )
    }
}

@Composable
private fun ActionRow(
    title: String,
    summary: String,
    onClick: () -> Unit,
    accent: Boolean = false,
    danger: Boolean = false,
) {
    val colors = LocalNeoColors.current
    val tone = when {
        danger -> colors.danger
        accent -> colors.accent
        else -> colors.ink
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = ListMetrics.rowMinHeight)
            .clip(RoundedCornerShape(ListMetrics.rowRadius))
            .background(if (accent) colors.accentContainer else colors.raisedSurface)
            .clickable(onClick = onClick)
            .padding(horizontal = Space.md, vertical = Space.sm),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(text = title, style = neoStyle(TypeScale.titleMedium).copy(color = tone))
            Text(
                text = summary,
                style = neoStyle(TypeScale.bodySmall).copy(color = colors.inkFaint),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Icon(
            painter = painterResource(R.drawable.ic_chevron_right),
            contentDescription = null,
            modifier = Modifier.size(Metrics.modelChipChevron),
            tint = colors.inkFaint,
        )
    }
}

@Composable
private fun IconKey(icon: Int, description: String, onClick: () -> Unit) {
    val colors = LocalNeoColors.current
    Box(
        modifier = Modifier
            .size(Metrics.headerKey)
            .semantics { contentDescription = description }
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            painter = painterResource(icon),
            contentDescription = null,
            modifier = Modifier.size(Metrics.headerIcon),
            tint = colors.inkMuted,
        )
    }
}

// 通用确认框的最小契约：标题/正文/按钮文案/危险级别/两个动作
@Suppress("LongParameterList")
@Composable
private fun ConfirmDialog(
    title: String,
    body: String,
    confirmLabel: String,
    danger: Boolean,
    onConfirm: () -> Unit,
    onCancel: () -> Unit,
) {
    val colors = LocalNeoColors.current
    AlertDialog(
        onDismissRequest = onCancel,
        title = { Text(text = title, style = neoStyle(TypeScale.titleSmall).copy(color = colors.ink)) },
        text = { Text(text = body, style = neoStyle(TypeScale.bodyMedium).copy(color = colors.inkMuted)) },
        confirmButton = {
            TextButton(onClick = onConfirm) {
                Text(
                    text = confirmLabel,
                    style = neoStyle(TypeScale.labelLarge).copy(
                        color = if (danger) colors.danger else colors.accent,
                    ),
                )
            }
        },
        dismissButton = {
            TextButton(onClick = onCancel) {
                Text(
                    text = stringResource(R.string.conversations_cancel),
                    style = neoStyle(TypeScale.labelLarge).copy(color = colors.inkMuted),
                )
            }
        },
        containerColor = colors.raisedSurface,
    )
}

/** 编辑中的 provider；`id == null` 表示新增。 */
private class ProviderDraft(
    val id: String?,
    name: String,
    protocol: ProviderProtocol,
    baseUrl: String,
) {
    var name: String by mutableStateOf(name)
    var protocol: ProviderProtocol by mutableStateOf(protocol)
    var baseUrl: String by mutableStateOf(baseUrl)
    var apiKey: String by mutableStateOf("")

    val canSave: Boolean
        get() = name.isNotBlank() && baseUrl.isNotBlank() && (id != null || apiKey.isNotBlank())
}

// 编辑表单分段太多，拆开要往下传同一份 draft，反而更容易漏更新
@Suppress("LongMethod")
@Composable
private fun ProviderEditor(draft: ProviderDraft, onDismiss: () -> Unit, onSave: () -> Unit) {
    var protocolOpen by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                text = stringResource(
                    if (draft.id == null) R.string.provider_add_title else R.string.provider_edit_title,
                ),
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(Space.md)) {
                OutlinedTextField(
                    value = draft.name,
                    onValueChange = { draft.name = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text(stringResource(R.string.provider_name)) },
                    singleLine = true,
                )
                Box {
                    OutlinedTextField(
                        value = protocolLabel(draft.protocol),
                        onValueChange = {},
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text(stringResource(R.string.provider_protocol)) },
                        readOnly = true,
                        singleLine = true,
                        trailingIcon = {
                            Icon(
                                painter = painterResource(R.drawable.ic_chevron_down),
                                contentDescription = null,
                                modifier = Modifier.size(Metrics.modelChipChevron),
                            )
                        },
                    )
                    Box(
                        modifier = Modifier
                            .matchParentSize()
                            .clickable { protocolOpen = true },
                    )
                    DropdownMenu(expanded = protocolOpen, onDismissRequest = { protocolOpen = false }) {
                        ProviderProtocol.entries.forEach { protocol ->
                            DropdownMenuItem(
                                text = { Text(protocolLabel(protocol)) },
                                onClick = {
                                    draft.protocol = protocol
                                    protocolOpen = false
                                },
                            )
                        }
                    }
                }
                OutlinedTextField(
                    value = draft.baseUrl,
                    onValueChange = { draft.baseUrl = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text(stringResource(R.string.provider_base_url)) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                )
                OutlinedTextField(
                    value = draft.apiKey,
                    onValueChange = { draft.apiKey = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text(stringResource(R.string.provider_api_key)) },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                )
                Text(
                    text = stringResource(
                        if (draft.id == null) {
                            R.string.provider_hint
                        } else {
                            R.string.provider_key_keep_hint
                        },
                    ),
                    style = neoStyle(TypeScale.bodySmall).copy(color = LocalNeoColors.current.inkFaint),
                )
            }
        },
        confirmButton = {
            TextButton(onClick = onSave, enabled = draft.canSave) {
                Text(stringResource(R.string.provider_save))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.provider_cancel)) }
        },
        containerColor = LocalNeoColors.current.raisedSurface,
    )
}

/** 编辑中的模型；`id == null` 表示新增。 */
private class ModelDraft(
    val providerId: String,
    val id: String?,
    modelKey: String,
    displayName: String,
) {
    var modelKey: String by mutableStateOf(modelKey)
    var displayName: String by mutableStateOf(displayName)

    val canSave: Boolean
        get() = modelKey.isNotBlank() && displayName.isNotBlank()
}

@Composable
private fun ModelEditor(draft: ModelDraft, onDismiss: () -> Unit, onSave: () -> Unit) {
    val colors = LocalNeoColors.current
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                text = stringResource(
                    if (draft.id == null) R.string.model_add_title else R.string.model_edit_title,
                ),
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(Space.md)) {
                OutlinedTextField(
                    value = draft.modelKey,
                    onValueChange = { draft.modelKey = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text(stringResource(R.string.model_key)) },
                    singleLine = true,
                )
                OutlinedTextField(
                    value = draft.displayName,
                    onValueChange = { draft.displayName = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text(stringResource(R.string.model_display_name)) },
                    singleLine = true,
                )
            }
        },
        confirmButton = {
            TextButton(onClick = onSave, enabled = draft.canSave) {
                Text(stringResource(R.string.provider_save))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.provider_cancel)) }
        },
        containerColor = colors.raisedSurface,
    )
}

/** 协议的中文标签；`wire` 仍按 spec 的 id 存库。 */
@Composable
private fun protocolLabel(protocol: ProviderProtocol): String = stringResource(
    when (protocol) {
        ProviderProtocol.OPENAI_CHAT -> R.string.provider_protocol_openai_chat
        ProviderProtocol.OPENAI_RESPONSES -> R.string.provider_protocol_openai_responses
        ProviderProtocol.ANTHROPIC -> R.string.provider_protocol_anthropic
        ProviderProtocol.GEMINI -> R.string.provider_protocol_gemini
        ProviderProtocol.OPENROUTER -> R.string.provider_protocol_openrouter
        ProviderProtocol.OPENAI_COMPATIBLE -> R.string.provider_protocol_openai_compatible
    },
)
