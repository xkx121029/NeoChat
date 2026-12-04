@file:Suppress("FunctionNaming")

package com.neochat.app.ui.chat

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import com.neochat.app.R
import com.neochat.app.chat.ModelListSource
import com.neochat.app.chat.ModelListState
import com.neochat.app.ui.theme.LocalNeoColors
import com.neochat.app.ui.theme.ModelSheetMetrics
import com.neochat.app.ui.theme.Space
import com.neochat.app.ui.theme.TypeScale
import com.neochat.app.ui.theme.neoStyle

/**
 * 模型选择器：顶栏胶囊点开后列出已配置端点的模型（`GET /models`）。
 *
 * 取向按 §4「模型选择入口」的卡片规格：R04 圆角 20、B04 描边 1.5、P02 `lg` 内边距 16、
 * 卡间 12、选中标记 20。弹层形态用 `AlertDialog` 而不是底部弹层：ModalBottomSheet 的
 * 高度策略在本里程碑没有设计出处，对话框与现有 ProviderDialog 同一套触感（偏差已记）。
 */
// 对话框参数是屏幕层的状态提升契约，六个参数直接对应六个状态来源
@Suppress("LongParameterList")
@Composable
public fun ModelPickerDialog(
    state: ModelListState,
    currentModel: String,
    onSelect: (String) -> Unit,
    onRefresh: () -> Unit,
    onOpenProvider: () -> Unit,
    onDismiss: () -> Unit,
) {
    var manual by remember(state) { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.model_sheet_title)) },
        text = {
            Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                when {
                    state.loading -> LoadingBlock()
                    state.models.isEmpty() -> Text(
                        text = stringResource(R.string.model_sheet_empty),
                        style = neoStyle(TypeScale.bodyMedium).copy(color = LocalNeoColors.current.inkMuted),
                    )
                    else -> {
                        if (state.failed) {
                            Text(
                                text = stringResource(R.string.model_sheet_failed),
                                style = neoStyle(TypeScale.bodySmall).copy(color = LocalNeoColors.current.warning),
                                modifier = Modifier.padding(bottom = Space.sm),
                            )
                        }
                        state.models.forEach { model ->
                            ModelCard(
                                model = model,
                                selected = model == currentModel,
                                onClick = { onSelect(model) },
                            )
                            Spacer(Modifier.height(ModelSheetMetrics.cardGap))
                        }
                    }
                }
                ManualEntry(value = manual, onChange = { manual = it }, onSubmit = onSelect)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = stringResource(
                            if (state.source == ModelListSource.REMOTE) {
                                R.string.model_sheet_source_remote
                            } else {
                                R.string.model_sheet_source_builtin
                            },
                        ),
                        style = neoStyle(TypeScale.labelSmall).copy(color = LocalNeoColors.current.inkFaint),
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = onOpenProvider) {
                        Text(stringResource(R.string.model_sheet_connection))
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.provider_cancel)) }
        },
        dismissButton = {
            TextButton(onClick = onRefresh) { Text(stringResource(R.string.model_sheet_refresh)) }
        },
    )
}

/** ST15：模型弹层加载块高 120。 */
@Composable
private fun LoadingBlock() {
    Box(
        modifier = Modifier.fillMaxWidth().height(ModelSheetMetrics.loadingHeight),
        contentAlignment = Alignment.Center,
    ) {
        CircularProgressIndicator(modifier = Modifier.size(ModelSheetMetrics.selectedMark))
    }
}

/** 一张模型卡：名称 + 当前标记，整卡可点。 */
@Composable
private fun ModelCard(model: String, selected: Boolean, onClick: () -> Unit) {
    val colors = LocalNeoColors.current
    val shape = RoundedCornerShape(ModelSheetMetrics.cardRadius)
    Surface(
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick),
        shape = shape,
        color = colors.raisedSurface,
        border = BorderStroke(ModelSheetMetrics.cardBorder, if (selected) colors.accent else colors.rule),
    ) {
        Row(
            modifier = Modifier.padding(ModelSheetMetrics.cardPadding),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = model,
                style = neoStyle(TypeScale.titleSmall).copy(color = colors.ink),
                modifier = Modifier.weight(1f),
            )
            if (selected) {
                Spacer(Modifier.width(Space.sm))
                Icon(
                    painter = painterResource(R.drawable.ic_check),
                    contentDescription = stringResource(R.string.model_sheet_current),
                    modifier = Modifier.size(ModelSheetMetrics.selectedMark),
                    tint = colors.accent,
                )
            }
        }
    }
}

/** 列表拉不到时的退路：手动输入任意模型 id。 */
@Composable
private fun ManualEntry(value: String, onChange: (String) -> Unit, onSubmit: (String) -> Unit) {
    val colors = LocalNeoColors.current
    Row(
        modifier = Modifier.fillMaxWidth().padding(top = Space.md),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Space.sm),
    ) {
        OutlinedTextField(
            value = value,
            onValueChange = onChange,
            modifier = Modifier.weight(1f),
            label = { Text(stringResource(R.string.model_sheet_manual_label)) },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii),
        )
        TextButton(onClick = { onSubmit(value) }, enabled = value.isNotBlank()) {
            Text(stringResource(R.string.model_sheet_use))
        }
    }
    Spacer(Modifier.height(Space.xs))
    Text(
        text = stringResource(R.string.model_sheet_manual_hint),
        style = neoStyle(TypeScale.labelSmall).copy(color = colors.inkFaint),
    )
}
