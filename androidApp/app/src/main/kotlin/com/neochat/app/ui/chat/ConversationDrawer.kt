@file:Suppress("FunctionNaming")

package com.neochat.app.ui.chat

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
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
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import com.neochat.app.R
import com.neochat.app.data.ConversationSummary
import com.neochat.app.ui.theme.ListMetrics
import com.neochat.app.ui.theme.LocalNeoColors
import com.neochat.app.ui.theme.Metrics
import com.neochat.app.ui.theme.Space
import com.neochat.app.ui.theme.Stroke
import com.neochat.app.ui.theme.TypeScale
import com.neochat.app.ui.theme.neoStyle
import java.time.Instant
import java.time.ZoneId

/** 列表时间戳的四档显示（今天 / 昨天 / 今年 / 更早），与 Windows 端同一分档。 */
internal sealed interface ConversationTime {

    data class Today(val hour: Int, val minute: Int) : ConversationTime
    data object Yesterday : ConversationTime
    data class SameYear(val month: Int, val day: Int) : ConversationTime
    data class Older(val year: Int, val month: Int, val day: Int) : ConversationTime

    companion object {
        fun of(at: Long, now: Long, zone: ZoneId = ZoneId.systemDefault()): ConversationTime {
            val moment = Instant.ofEpochMilli(at).atZone(zone)
            val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
            val day = moment.toLocalDate()
            return when {
                day == today -> Today(moment.hour, moment.minute)
                day == today.minusDays(1) -> Yesterday
                day.year == today.year -> SameYear(day.monthValue, day.dayOfMonth)
                else -> Older(day.year, day.monthValue, day.dayOfMonth)
            }
        }
    }
}

/**
 * 左侧栏内容：新建对话、未归档会话、可展开的已归档分组、底部设置入口。
 *
 * 会话切换只是把新的会话 id 交给 ViewModel 就地重绘，不跳页面、不新建 Activity。
 */
@Composable
internal fun ConversationDrawer(
    conversations: List<ConversationSummary>,
    archived: List<ConversationSummary>,
    activeId: String?,
    now: Long,
    onNew: () -> Unit,
    onSelect: (String) -> Unit,
    onDelete: (String) -> Unit,
    onArchive: (String) -> Unit,
    onUnarchive: (String) -> Unit,
    onOpenSettings: () -> Unit,
) {
    val colors = LocalNeoColors.current
    var archivedOpen by remember { mutableStateOf(false) }
    var pendingDelete by remember { mutableStateOf<ConversationSummary?>(null) }
    Column(modifier = Modifier.fillMaxSize().padding(horizontal = ListMetrics.panelPaddingH)) {
        Text(
            text = stringResource(R.string.app_name),
            style = neoStyle(TypeScale.titleLarge).copy(color = colors.ink),
            modifier = Modifier.padding(start = Space.sm, top = Space.xxl, bottom = Space.lg),
        )
        DrawerAction(
            icon = R.drawable.ic_new_chat,
            label = stringResource(R.string.chat_new),
            tone = colors.accent,
            onClick = onNew,
        )
        LazyColumn(
            modifier = Modifier.weight(1f),
            contentPadding = PaddingValues(vertical = Space.sm),
            verticalArrangement = Arrangement.spacedBy(ListMetrics.rowGap),
        ) {
            item {
                SectionLabel(stringResource(R.string.conversations_title))
            }
            if (conversations.isEmpty()) {
                item {
                    DrawerHint(stringResource(R.string.conversations_empty_title))
                }
            }
            items(items = conversations, key = { it.id }) { row ->
                DrawerConversationRow(
                    summary = row,
                    time = ConversationTime.of(row.lastActivityAt, now),
                    selected = row.id == activeId,
                    archived = false,
                    onClick = { onSelect(row.id) },
                    onDelete = { pendingDelete = row },
                    onArchive = onArchive,
                    onUnarchive = onUnarchive,
                )
            }
            item {
                ArchivedHeader(
                    count = archived.size,
                    expanded = archivedOpen,
                    onClick = { archivedOpen = !archivedOpen },
                )
            }
            if (archivedOpen) {
                if (archived.isEmpty()) {
                    item {
                        DrawerHint(stringResource(R.string.conversations_archived_empty_title))
                    }
                }
                items(items = archived, key = { "archived-${it.id}" }) { row ->
                    DrawerConversationRow(
                        summary = row,
                        time = ConversationTime.of(row.lastActivityAt, now),
                        selected = row.id == activeId,
                        archived = true,
                        onClick = { onSelect(row.id) },
                        onDelete = { pendingDelete = row },
                        onArchive = onArchive,
                        onUnarchive = onUnarchive,
                    )
                }
            }
        }
        HorizontalDivider(color = colors.rule, thickness = Stroke.hairline)
        DrawerAction(
            icon = R.drawable.ic_settings,
            label = stringResource(R.string.settings_title),
            tone = colors.inkMuted,
            onClick = onOpenSettings,
            modifier = Modifier.padding(vertical = Space.sm),
        )
    }
    pendingDelete?.let { row ->
        DeleteConfirm(
            onConfirm = {
                pendingDelete = null
                onDelete(row.id)
            },
            onCancel = { pendingDelete = null },
        )
    }
}

@Composable
private fun DrawerAction(
    icon: Int,
    label: String,
    tone: androidx.compose.ui.graphics.Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = Metrics.headerKey)
            .clip(RoundedCornerShape(ListMetrics.rowRadius))
            .clickable(onClick = onClick)
            .padding(horizontal = Space.sm, vertical = Space.sm),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Space.md),
    ) {
        Icon(
            painter = painterResource(icon),
            contentDescription = null,
            modifier = Modifier.size(Metrics.headerIcon),
            tint = tone,
        )
        Text(text = label, style = neoStyle(TypeScale.titleMedium).copy(color = tone))
    }
}

@Composable
private fun SectionLabel(text: String) {
    val colors = LocalNeoColors.current
    Text(
        text = text,
        style = neoStyle(TypeScale.labelMedium).copy(color = colors.inkFaint),
        modifier = Modifier.padding(start = Space.sm, top = Space.sm, bottom = Space.xs),
    )
}

@Composable
private fun DrawerHint(text: String) {
    val colors = LocalNeoColors.current
    Text(
        text = text,
        style = neoStyle(TypeScale.bodySmall).copy(color = colors.inkFaint),
        modifier = Modifier.padding(start = Space.sm, top = Space.xs, bottom = Space.xs),
    )
}

@Composable
private fun ArchivedHeader(count: Int, expanded: Boolean, onClick: () -> Unit) {
    val colors = LocalNeoColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = Metrics.headerKey)
            .clip(RoundedCornerShape(ListMetrics.rowRadius))
            .clickable(onClick = onClick)
            .padding(horizontal = Space.sm, vertical = Space.sm),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Space.md),
    ) {
        Icon(
            painter = painterResource(R.drawable.ic_archive),
            contentDescription = null,
            modifier = Modifier.size(Metrics.headerIcon),
            tint = colors.inkMuted,
        )
        Text(
            text = stringResource(R.string.conversations_archived_title) + " $count",
            style = neoStyle(TypeScale.titleMedium).copy(color = colors.inkMuted),
            modifier = Modifier.weight(1f),
        )
        Icon(
            painter = painterResource(
                if (expanded) R.drawable.ic_chevron_down else R.drawable.ic_chevron_right,
            ),
            contentDescription = null,
            modifier = Modifier.size(Metrics.modelChipChevron),
            tint = colors.inkFaint,
        )
    }
}

@Composable
private fun DrawerConversationRow(
    summary: ConversationSummary,
    time: ConversationTime,
    selected: Boolean,
    archived: Boolean,
    onClick: () -> Unit,
    onDelete: () -> Unit,
    onArchive: (String) -> Unit,
    onUnarchive: (String) -> Unit,
) {
    val colors = LocalNeoColors.current
    val deleteLabel = stringResource(R.string.conversations_delete)
    val archiveLabel = stringResource(R.string.conversations_archive)
    val unarchiveLabel = stringResource(R.string.conversations_unarchive)
    var menuOpen by remember { mutableStateOf(false) }
    Box {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = ListMetrics.rowMinHeight)
                .clip(RoundedCornerShape(ListMetrics.rowRadius))
                .background(if (selected) colors.accentContainer else colors.raisedSurface)
                .combinedClickable(onClick = onClick, onLongClick = { menuOpen = true })
                .padding(horizontal = Space.md, vertical = ListMetrics.rowPaddingV),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Space.sm),
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = summary.title.ifBlank { stringResource(R.string.conversations_untitled) },
                    style = neoStyle(TypeScale.titleMedium).copy(
                        color = if (summary.title.isBlank()) colors.inkFaint else colors.ink,
                    ),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(ListMetrics.rowTitleGap))
                Text(
                    text = timeLabel(time),
                    style = neoStyle(TypeScale.bodySmall).copy(color = colors.inkFaint),
                    maxLines = 1,
                )
            }
            Box(
                modifier = Modifier
                    .size(ListMetrics.deleteKey)
                    .semantics { contentDescription = deleteLabel }
                    .clickable(onClick = onDelete),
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
        DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
            DropdownMenuItem(
                text = { Text(if (archived) unarchiveLabel else archiveLabel) },
                onClick = {
                    menuOpen = false
                    if (archived) onUnarchive(summary.id) else onArchive(summary.id)
                },
            )
        }
    }
}

@Composable
private fun timeLabel(time: ConversationTime): String = when (time) {
    is ConversationTime.Today -> stringResource(R.string.conversations_time_today, time.hour, time.minute)
    ConversationTime.Yesterday -> stringResource(R.string.conversations_time_yesterday)
    is ConversationTime.SameYear -> stringResource(R.string.conversations_time_date, time.month, time.day)
    is ConversationTime.Older -> stringResource(R.string.conversations_time_older, time.year, time.month, time.day)
}

@Composable
private fun DeleteConfirm(onConfirm: () -> Unit, onCancel: () -> Unit) {
    val colors = LocalNeoColors.current
    AlertDialog(
        onDismissRequest = onCancel,
        title = {
            Text(
                text = stringResource(R.string.conversations_delete),
                style = neoStyle(TypeScale.titleSmall).copy(color = colors.ink),
            )
        },
        text = {
            Text(
                text = stringResource(R.string.conversations_delete_confirm),
                style = neoStyle(TypeScale.bodyMedium).copy(color = colors.inkMuted),
            )
        },
        confirmButton = {
            TextButton(onClick = onConfirm) {
                Text(
                    text = stringResource(R.string.conversations_delete_action),
                    style = neoStyle(TypeScale.labelLarge).copy(color = colors.danger),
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
