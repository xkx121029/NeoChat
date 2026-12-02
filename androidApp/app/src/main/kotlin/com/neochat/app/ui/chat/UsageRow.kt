@file:Suppress("FunctionNaming")

package com.neochat.app.ui.chat

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import com.neochat.app.R
import com.neochat.app.chat.DisplayCurrency
import com.neochat.app.chat.ModelPrice
import com.neochat.app.chat.UsageFormat
import com.neochat.app.chat.UsagePricing
import com.neochat.app.chat.UsageQuote
import com.neochat.app.ui.theme.LocalNeoColors
import com.neochat.app.ui.theme.Space
import com.neochat.app.ui.theme.TypeScale
import com.neochat.app.ui.theme.UsageMetrics
import com.neochat.app.ui.theme.neoStyle
import com.neochat.protocol.UsageCounts

/**
 * 用量行的显示货币由界面层注入（默认 USD）。切换动作同理由界面层提供，
 * 这样 [UsageRow] 不需要把自己的状态一路透传到 ChatScreen。
 */
public val LocalDisplayCurrency: ProvidableCompositionLocal<DisplayCurrency> = staticCompositionLocalOf {
    DisplayCurrency.USD
}

/** 点金额时执行的切换动作；没人注入时保持只读，不假装可切。 */
public val LocalCurrencyToggle: ProvidableCompositionLocal<() -> Unit> = staticCompositionLocalOf { {} }

/**
 * 用量行（§2.1 Y28b 回合脚注的逐条消息版本）：`输入 42 · 输出 8 · 约 $0.000020 ±15%`。
 *
 * - token 数与 `usage` 事件的计数字节一致，只加千位分隔，不做换算。
 * - 金额：`model` 元数据有单价就用它，否则用内置表；没有 provider 回报时前缀"约"，
 *   `usage.estimated` 为真时再带误差上界（providers.md §4 / stream-events.md §3.4）。
 * - 点金额切 USD / CNY；切到 CNY 时同一行写明换算口径（固定参考汇率，非实时）。
 */
@Composable
internal fun UsageRow(
    usage: UsageCounts,
    model: String?,
    modifier: Modifier = Modifier,
    priceOverride: ModelPrice? = null,
) {
    val colors = LocalNeoColors.current
    val currency = LocalDisplayCurrency.current
    val onToggleCurrency = LocalCurrencyToggle.current
    val quote = remember(usage, model, currency, priceOverride) {
        UsagePricing.quote(usage, model, currency, priceOverride)
    }
    val separator = stringResource(R.string.usage_separator)
    val counters = tokenSummary(quote, separator)
    val cost = costSummary(quote, currency)
    val style = neoStyle(TypeScale.footnote).copy(
        color = colors.inkFaint,
        fontFamily = FontFamily.Monospace,
    )
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = UsageMetrics.rowMinHeight)
            .padding(
                start = UsageMetrics.paddingStart,
                end = UsageMetrics.paddingEnd,
                top = UsageMetrics.paddingV,
                bottom = UsageMetrics.paddingV,
            )
            .semantics { contentDescription = "$counters $separator $cost" },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Space.sm),
    ) {
        Text(text = counters, style = style)
        Text(
            text = cost,
            style = style.copy(color = colors.inkMuted),
            modifier = Modifier
                .clickable(onClick = onToggleCurrency)
                .padding(horizontal = Space.xxs, vertical = Space.xs),
        )
    }
}

/** 计数部分；缓存/思考 token 只在协议真的给了非零值时才出现（§3.2）。 */
@Composable
private fun tokenSummary(quote: UsageQuote, separator: String): String {
    val parts = mutableListOf<String>()
    parts.add(stringResource(R.string.usage_input, UsageFormat.tokens(quote.inputTokens)))
    parts.add(stringResource(R.string.usage_output, UsageFormat.tokens(quote.outputTokens)))
    quote.cachedTokens?.let { parts.add(stringResource(R.string.usage_cached, UsageFormat.tokens(it))) }
    quote.reasoningTokens?.let { parts.add(stringResource(R.string.usage_reasoning, UsageFormat.tokens(it))) }
    return parts.joinToString(separator = separator)
}

/** 金额部分：约 + 数值 + 误差上界；单价表未收录该模型时明确说"未知"，不补 0。 */
@Composable
private fun costSummary(quote: UsageQuote, currency: DisplayCurrency): String {
    val amount = quote.cost ?: return stringResource(R.string.usage_cost_unknown)
    val text = StringBuilder()
    if (quote.costEstimated) text.append(stringResource(R.string.usage_estimated)).append(' ')
    text.append(UsageFormat.cost(amount, currency))
    if (quote.estimated) {
        quote.errorBoundPct?.let { bound ->
            text.append(' ').append(stringResource(R.string.usage_bound, UsageFormat.boundPercent(bound)))
        }
    }
    if (currency == DisplayCurrency.CNY) {
        text.append(stringResource(R.string.usage_fx_note))
    }
    return text.toString()
}
