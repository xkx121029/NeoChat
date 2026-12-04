@file:Suppress("FunctionNaming", "DEPRECATION")

package com.neochat.app.ui.chat

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.neochat.app.R
import com.neochat.app.prompt.PromptCategory
import com.neochat.app.prompt.PromptSearch
import com.neochat.app.prompt.PromptSettings
import com.neochat.app.prompt.PromptTemplate
import com.neochat.app.ui.theme.ListMetrics
import com.neochat.app.ui.theme.LocalNeoColors
import com.neochat.app.ui.theme.Metrics
import com.neochat.app.ui.theme.Radii
import com.neochat.app.ui.theme.Space
import com.neochat.app.ui.theme.Stroke
import com.neochat.app.ui.theme.TypeScale
import com.neochat.app.ui.theme.neoStyle

/**
 * 输入 "/" 弹出的提示词面板：全屏 Dialog 承载（与会话列表面板同一种承载方式，不引入导航框架）。
 *
 * 结构：顶栏（关闭 / 标题 / 新建 / 设置）→ 搜索框 → 分类筛选 chips → 结果列表。
 * 搜索按标题与分类名（中英都命中）过滤，分类是精确筛选，两者同时生效；
 * [initialQuery] 是输入框里 "/" 之后那段文字，打开即作为搜索词。
 * 选中即回调 [onSelect] 并关闭；用户自建的行带删除入口，内置行只读。
 */
// 面板同时承担列表/编辑/设置三态，回调即它的 API
@Suppress("LongParameterList")
@Composable
public fun PromptPanel(
    templates: List<PromptTemplate>,
    settings: PromptSettings,
    chinese: Boolean,
    onSelect: (PromptTemplate) -> Unit,
    onCreate: (String, PromptCategory, String) -> Unit,
    onDelete: (String) -> Unit,
    onSaveSettings: (PromptSettings) -> Unit,
    onClose: () -> Unit,
    initialQuery: String = "",
) {
    var query by remember(initialQuery) { mutableStateOf(initialQuery) }
    var category by remember { mutableStateOf<PromptCategory?>(null) }
    var settingsOpen by remember { mutableStateOf(false) }
    var createOpen by remember { mutableStateOf(false) }
    val results = remember(templates, query, category) { PromptSearch.filter(templates, query, category) }
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Box(modifier = Modifier.fillMaxSize()) {
            PanelSurface {
                PromptPanelHeader(
                    count = results.size,
                    onCreate = { createOpen = true },
                    onSettings = { settingsOpen = true },
                    onClose = onClose,
                )
                HorizontalDivider(thickness = Stroke.hairline, color = LocalNeoColors.current.rule)
                PromptSearchField(query = query, onQueryChange = { query = it })
                CategoryRow(selected = category, chinese = chinese, onSelect = { category = it })
                if (results.isEmpty()) {
                    PromptPanelEmpty()
                } else {
                    PromptResults(
                        results = results,
                        chinese = chinese,
                        onSelect = { template ->
                            onSelect(template)
                            onClose()
                        },
                        onDelete = onDelete,
                    )
                }
            }
            if (settingsOpen) {
                PromptSettingsDialog(
                    initial = settings,
                    onSave = { next ->
                        settingsOpen = false
                        onSaveSettings(next)
                    },
                    onDismiss = { settingsOpen = false },
                )
            }
            if (createOpen) {
                PromptEditDialog(
                    chinese = chinese,
                    onSave = { title, chosen, body ->
                        createOpen = false
                        onCreate(title, chosen, body)
                    },
                    onDismiss = { createOpen = false },
                )
            }
        }
    }
}

@Composable
private fun PanelSurface(content: @Composable () -> Unit) {
    val colors = LocalNeoColors.current
    Surface(modifier = Modifier.fillMaxSize(), color = colors.pageFallback) {
        Column(modifier = Modifier.fillMaxSize()) { content() }
    }
}

@Composable
private fun PromptPanelHeader(
    count: Int,
    onCreate: () -> Unit,
    onSettings: () -> Unit,
    onClose: () -> Unit,
) {
    val colors = LocalNeoColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(Metrics.headerBarHeight)
            .padding(horizontal = Metrics.headerPaddingH),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Space.sm),
    ) {
        HeaderIconKey(R.drawable.ic_close, stringResource(R.string.prompt_library_close), onClose)
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = stringResource(R.string.prompt_library_title),
                style = neoStyle(TypeScale.titleMedium).copy(color = colors.ink),
                maxLines = 1,
            )
            Text(
                text = stringResource(R.string.prompt_library_count, count),
                style = neoStyle(TypeScale.labelSmall).copy(color = colors.inkFaint),
                maxLines = 1,
            )
        }
        HeaderIconKey(R.drawable.ic_new_chat, stringResource(R.string.prompt_new), onCreate)
        HeaderIconKey(R.drawable.ic_settings, stringResource(R.string.prompt_library_settings), onSettings)
    }
}

@Composable
private fun HeaderIconKey(icon: Int, description: String, onClick: () -> Unit) {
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

@Composable
private fun PromptSearchField(query: String, onQueryChange: (String) -> Unit) {
    val colors = LocalNeoColors.current
    val style: TextStyle = neoStyle(TypeScale.bodyMedium).copy(color = colors.ink)
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = ListMetrics.panelPaddingH, vertical = Space.sm),
        shape = RoundedCornerShape(Radii.md),
        color = colors.chromeFill,
        border = BorderStroke(Stroke.hairline, colors.chromeHairline),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = Space.md, vertical = Space.sm),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Space.sm),
        ) {
            Icon(
                painter = painterResource(R.drawable.ic_search),
                contentDescription = null,
                modifier = Modifier.size(Metrics.sendIcon),
                tint = colors.inkFaint,
            )
            Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                if (query.isEmpty()) {
                    Text(
                        text = stringResource(R.string.prompt_library_search),
                        style = style.copy(color = colors.inkFaint),
                        maxLines = 1,
                    )
                }
                BasicTextField(
                    value = query,
                    onValueChange = onQueryChange,
                    modifier = Modifier.fillMaxWidth(),
                    textStyle = style,
                    cursorBrush = SolidColor(colors.accent),
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                )
            }
        }
    }
}

@Composable
private fun CategoryRow(selected: PromptCategory?, chinese: Boolean, onSelect: (PromptCategory?) -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = ListMetrics.panelPaddingH),
        horizontalArrangement = Arrangement.spacedBy(Space.sm),
    ) {
        CategoryChip(
            label = stringResource(R.string.prompt_category_all),
            selected = selected == null,
            onClick = { onSelect(null) },
        )
        PromptCategory.entries.forEach { category ->
            CategoryChip(
                label = category.label(chinese),
                selected = selected == category,
                onClick = { onSelect(category) },
            )
        }
    }
}

@Composable
private fun CategoryChip(label: String, selected: Boolean, onClick: () -> Unit) {
    val colors = LocalNeoColors.current
    Box(
        modifier = Modifier
            .heightIn(min = Metrics.emptyChipHeight)
            .clip(RoundedCornerShape(Radii.md))
            .background(if (selected) colors.accentContainer else colors.chromeFill)
            .clickable(onClick = onClick)
            .padding(horizontal = Space.md, vertical = Space.sm),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            style = neoStyle(TypeScale.labelMedium).copy(
                color = if (selected) colors.onAccentContainer else colors.inkMuted,
            ),
            maxLines = 1,
        )
    }
}

@Composable
private fun PromptResults(
    results: List<PromptTemplate>,
    chinese: Boolean,
    onSelect: (PromptTemplate) -> Unit,
    onDelete: (String) -> Unit,
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            start = ListMetrics.panelPaddingH,
            end = ListMetrics.panelPaddingH,
            top = Space.sm,
            bottom = Space.xxl,
        ),
        verticalArrangement = Arrangement.spacedBy(ListMetrics.rowGap),
    ) {
        items(items = results, key = { it.id }) { template ->
            PromptRow(
                template = template,
                chinese = chinese,
                onClick = { onSelect(template) },
                onDelete = if (template.builtIn) null else ({ onDelete(template.id) }),
            )
        }
    }
}

@Composable
private fun PromptRow(
    template: PromptTemplate,
    chinese: Boolean,
    onClick: () -> Unit,
    onDelete: (() -> Unit)?,
) {
    val colors = LocalNeoColors.current
    val userTag = stringResource(R.string.prompt_user_tag)
    val meta = if (template.builtIn) {
        "${template.category.label(chinese)} · ${template.locale.label(chinese)}"
    } else {
        "${template.category.label(chinese)} · ${template.locale.label(chinese)} · $userTag"
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = ListMetrics.rowMinHeight)
            .clip(RoundedCornerShape(ListMetrics.rowRadius))
            .clickable(onClick = onClick)
            .padding(horizontal = ListMetrics.rowPaddingH, vertical = ListMetrics.rowPaddingV),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = template.title,
                style = neoStyle(TypeScale.titleMedium).copy(color = colors.ink),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(ListMetrics.rowTitleGap))
            Text(
                text = meta,
                style = neoStyle(TypeScale.labelSmall).copy(color = colors.inkFaint),
                maxLines = 1,
            )
            Spacer(Modifier.height(Space.xxs))
            Text(
                text = template.body,
                style = neoStyle(TypeScale.bodySmall).copy(color = colors.inkMuted),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        onDelete?.let { delete ->
            val label = stringResource(R.string.prompt_delete)
            Box(
                modifier = Modifier
                    .size(ListMetrics.deleteKey)
                    .semantics { contentDescription = label }
                    .clickable(onClick = delete),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    painter = painterResource(R.drawable.ic_trash),
                    contentDescription = null,
                    modifier = Modifier.size(ListMetrics.deleteIcon),
                    tint = colors.inkFaint,
                )
            }
        }
    }
}

@Composable
private fun PromptPanelEmpty() {
    val colors = LocalNeoColors.current
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = ListMetrics.panelPaddingH),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text(
            text = stringResource(R.string.prompt_library_empty),
            style = neoStyle(TypeScale.titleMedium).copy(color = colors.inkMuted),
        )
        Spacer(Modifier.height(Space.xs))
        Text(
            text = stringResource(R.string.prompt_library_empty_hint),
            style = neoStyle(TypeScale.bodySmall).copy(color = colors.inkFaint),
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun PromptSettingsDialog(initial: PromptSettings, onSave: (PromptSettings) -> Unit, onDismiss: () -> Unit) {
    var enabled by remember(initial) { mutableStateOf(initial.autoApply) }
    var body by remember(initial) { mutableStateOf(initial.defaultBody) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.prompt_settings_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(Space.md)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(Space.md),
                ) {
                    Text(
                        text = stringResource(R.string.prompt_settings_auto),
                        modifier = Modifier.weight(1f),
                        style = neoStyle(TypeScale.bodyMedium),
                    )
                    Switch(checked = enabled, onCheckedChange = { enabled = it })
                }
                Text(
                    text = stringResource(R.string.prompt_settings_auto_hint),
                    style = neoStyle(TypeScale.bodySmall),
                )
                BasicTextField(
                    value = body,
                    onValueChange = { body = it },
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = Metrics.emptyPrimaryHeight)
                        .padding(Space.sm),
                    textStyle = neoStyle(TypeScale.bodyMedium),
                    cursorBrush = SolidColor(LocalNeoColors.current.accent),
                    maxLines = 8,
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { onSave(PromptSettings(enabled, body)) }) {
                Text(stringResource(R.string.prompt_save))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.prompt_cancel)) }
        },
        containerColor = LocalNeoColors.current.raisedSurface,
    )
}

// 编辑对话框的表单状态与三个动作在同一 remember 作用域内，拆开要往下传同一份可变状态
@Suppress("LongMethod")
@Composable
private fun PromptEditDialog(
    chinese: Boolean,
    onSave: (String, PromptCategory, String) -> Unit,
    onDismiss: () -> Unit,
) {
    var title by remember { mutableStateOf("") }
    var body by remember { mutableStateOf("") }
    var category by remember { mutableStateOf(PromptCategory.WRITING) }
    var menuOpen by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.prompt_new)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(Space.md)) {
                FieldBox {
                    BasicTextField(
                        value = title,
                        onValueChange = { title = it },
                        modifier = Modifier.fillMaxWidth(),
                        textStyle = neoStyle(TypeScale.bodyMedium),
                        cursorBrush = SolidColor(LocalNeoColors.current.accent),
                        singleLine = true,
                    )
                }
                Box {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = Metrics.emptyChipHeight)
                            .clip(RoundedCornerShape(Radii.md))
                            .clickable { menuOpen = true }
                            .padding(horizontal = Space.md, vertical = Space.sm),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = category.label(chinese),
                            modifier = Modifier.weight(1f),
                            style = neoStyle(TypeScale.bodyMedium),
                        )
                        Icon(
                            painter = painterResource(R.drawable.ic_chevron_down),
                            contentDescription = stringResource(R.string.prompt_new_category),
                            modifier = Modifier.size(Metrics.modelChipChevron),
                        )
                    }
                    DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                        PromptCategory.entries.forEach { option ->
                            DropdownMenuItem(
                                text = { Text(option.label(chinese)) },
                                onClick = {
                                    category = option
                                    menuOpen = false
                                },
                            )
                        }
                    }
                }
                FieldBox {
                    BasicTextField(
                        value = body,
                        onValueChange = { body = it },
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = Metrics.emptyPrimaryHeight * 3),
                        textStyle = neoStyle(TypeScale.bodyMedium),
                        cursorBrush = SolidColor(LocalNeoColors.current.accent),
                        maxLines = 6,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onSave(title, category, body) },
                enabled = title.isNotBlank() && body.isNotBlank(),
            ) {
                Text(stringResource(R.string.prompt_save))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.prompt_cancel)) }
        },
        containerColor = LocalNeoColors.current.raisedSurface,
    )
}

@Composable
private fun FieldBox(content: @Composable () -> Unit) {
    val colors = LocalNeoColors.current
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(Radii.md),
        color = colors.chromeFill,
        border = BorderStroke(Stroke.hairline, colors.chromeHairline),
    ) {
        Box(modifier = Modifier.padding(Space.md)) { content() }
    }
}
