package com.neochat.app.chat

import com.neochat.protocol.Json
import com.neochat.protocol.JsonValue
import com.neochat.protocol.UsageCounts
import java.util.Locale

/**
 * 显示货币。单价表以 USD 计价；切到 `CNY` 时按 [ModelPrices.CNY_PER_USD] 的固定参考汇率折算，
 * 不是实时行情（本机没有汇率接口，见交付报告的待决问题）。
 */
public enum class DisplayCurrency(public val symbol: String, public val code: String) {
    USD("$", "USD"),
    CNY("¥", "CNY"),
}

/** 一条回复的用量与费用摘要：界面只画这个，不直接碰协议计数。 */
public data class UsageQuote(
    public val inputTokens: Long,
    public val outputTokens: Long,
    public val cachedTokens: Long?,
    public val reasoningTokens: Long?,
    public val cost: Double?,
    public val currency: DisplayCurrency,
    /** 协议给的 `estimated`：计数本身是估算的。 */
    public val estimated: Boolean,
    /** 金额来自内置单价表（不是 provider 回报），界面按"约"呈现。 */
    public val costEstimated: Boolean,
    public val errorBoundPct: Double?,
)

/** 单个模型的三档单价，单位是「每百万 token」。 */
public data class ModelPrice(
    public val inputPerMTok: Double,
    public val outputPerMTok: Double,
    public val cacheReadPerMTok: Double,
)

/**
 * 内置单价表。价格是公开牌价的参考值（USD / 1M token），不是服务商实时报价；
 * 表里没有的模型不给费用（界面只显示 token，不编造金额）。
 */
public object ModelPrices {

    /** 单价表的复核日期，写进 `usage_record.price_snapshot_json`。 */
    public const val SNAPSHOT_AS_OF: String = "2026-11-29"

    /** 固定参考汇率：报价与账单都在境外，人民币只做展示折算。 */
    public const val CNY_PER_USD: Double = 7.10

    /** 单价表的分母。 */
    public const val TOKENS_PER_MILLION: Double = 1_000_000.0

    private val table: Map<String, ModelPrice> = mapOf(
        "gpt-4o-mini" to ModelPrice(0.15, 0.60, 0.075),
        "gpt-4o" to ModelPrice(2.50, 10.00, 1.25),
        "deepseek-chat" to ModelPrice(0.27, 1.10, 0.027),
        "deepseek-reasoner" to ModelPrice(0.55, 2.19, 0.14),
        "claude-3-5-sonnet" to ModelPrice(3.00, 15.00, 0.30),
        "claude-3-5-haiku" to ModelPrice(0.80, 4.00, 0.08),
        "qwen-plus" to ModelPrice(0.40, 1.20, 0.40),
        "moonshot-v1-8k" to ModelPrice(0.17, 0.17, 0.17),
    )

    /** 精确命中优先；带日期/版本后缀的 id 走前缀命中（`deepseek-chat-1230` → `deepseek-chat`）。 */
    public fun of(model: String?): ModelPrice? {
        val id = model?.trim().orEmpty()
        if (id.isEmpty()) return null
        table[id]?.let { return it }
        return table.entries
            .filter { (known, _) -> id.startsWith(known) }
            .maxByOrNull { (known, _) -> known.length }
            ?.value
    }

    /**
     * spec/providers.md §4：模型元数据（`model.price_input/price_output/price_cache_read`）优先，
     * 用户改过的单价不被内置表覆盖；没有元数据才回落到内置表。
     */
    public fun of(model: String?, override: ModelPrice?): ModelPrice? = override ?: of(model)

    /** 本地估算：缓存命中部分按 `cacheRead` 计价，其余输入按全价。 */
    public fun estimate(price: ModelPrice, counts: UsageCounts): Double {
        val cached = (counts.cached ?: 0L).coerceIn(0L, counts.input)
        val billed = counts.input - cached
        return billed * price.inputPerMTok / TOKENS_PER_MILLION +
            cached * price.cacheReadPerMTok / TOKENS_PER_MILLION +
            counts.output * price.outputPerMTok / TOKENS_PER_MILLION
    }

    /** 落盘用的单价快照：将来改表也能解释一条历史记录是怎么算出来的。 */
    public fun snapshotJson(price: ModelPrice): String = Json.write(
        Json.obj(
            "as_of" to JsonValue.Str(SNAPSHOT_AS_OF),
            "currency" to JsonValue.Str("USD"),
            "input_per_mtok" to JsonValue.Num(price.inputPerMTok.toString()),
            "output_per_mtok" to JsonValue.Num(price.outputPerMTok.toString()),
            "cache_read_per_mtok" to JsonValue.Num(price.cacheReadPerMTok.toString()),
        ),
    )
}

/** 协议计数 + 模型 → 界面要的一行摘要。 */
public object UsagePricing {

    public fun quote(
        counts: UsageCounts,
        model: String?,
        display: DisplayCurrency,
        override: ModelPrice? = null,
    ): UsageQuote {
        val price = ModelPrices.of(model, override)
        val reported = counts.providerCost?.let { cost ->
            cost.amount.toDoubleOrNull()?.let { amount -> toDisplay(amount, cost.currency, display) }
        }
        val cost = reported ?: price?.let { p -> toDisplay(ModelPrices.estimate(p, counts), "USD", display) }
        return UsageQuote(
            inputTokens = counts.input,
            outputTokens = counts.output,
            cachedTokens = counts.cached?.takeIf { it > 0L },
            reasoningTokens = counts.reasoning?.takeIf { it > 0L },
            cost = cost,
            currency = display,
            estimated = counts.estimated == true,
            costEstimated = reported == null,
            errorBoundPct = counts.errorBoundPct,
        )
    }

    /** 金额换算；未知币种原样返回，不猜汇率。 */
    public fun toDisplay(amount: Double, from: String, display: DisplayCurrency): Double = when {
        from.equals(display.code, ignoreCase = true) -> amount
        from.equals("USD", ignoreCase = true) -> amount * ModelPrices.CNY_PER_USD
        from.equals("CNY", ignoreCase = true) -> amount / ModelPrices.CNY_PER_USD
        else -> amount
    }
}

/** 只做数字格式化，文案留在资源里（`strings.xml`）。 */
public object UsageFormat {

    public fun tokens(value: Long): String = String.format(Locale.US, "%,d", value)

    /** 小额费用保留 6 位小数，否则看起来永远是 0。 */
    public fun cost(value: Double, currency: DisplayCurrency): String {
        val abs = kotlin.math.abs(value)
        val digits = when {
            abs >= 1.0 -> "%.2f"
            abs >= 0.01 -> "%.4f"
            else -> "%.6f"
        }
        return currency.symbol + String.format(Locale.US, digits, abs)
    }

    /** 误差上界的整数百分比；15.0 → "15"。 */
    public fun boundPercent(value: Double): String = String.format(Locale.US, "%.0f", value)
}
