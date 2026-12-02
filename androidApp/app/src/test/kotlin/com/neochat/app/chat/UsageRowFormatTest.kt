package com.neochat.app.chat

import com.neochat.protocol.UsageCounts
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * 用量行那三行文字的原料：计数带千位分隔，金额按币种与量级取小数位，未知模型不给金额。
 * 界面层只把这里的结果拼进资源文案，所以这组断言就是"一行用量显示成什么样"。
 */
class UsageRowFormatTest {

    @Test
    fun `计数带千位分隔，金额按量级保留到四位小数`() {
        val quote = UsagePricing.quote(
            UsageCounts(input = 42_000, output = 8, cached = 1_500),
            "deepseek-chat",
            DisplayCurrency.USD,
        )
        assertEquals("42,000", UsageFormat.tokens(quote.inputTokens))
        assertEquals("8", UsageFormat.tokens(quote.outputTokens))
        assertEquals("1,500", UsageFormat.tokens(quote.cachedTokens!!))
        assertNull(quote.reasoningTokens)
        assertTrue(quote.costEstimated)
        assertEquals("$0.0110", UsageFormat.cost(quote.cost!!, DisplayCurrency.USD))
    }

    @Test
    fun `切到人民币按固定参考汇率换算并换符号`() {
        val counts = UsageCounts(input = 42_000, output = 8, cached = 1_500)
        val usd = UsagePricing.quote(counts, "deepseek-chat", DisplayCurrency.USD)
        val cny = UsagePricing.quote(counts, "deepseek-chat", DisplayCurrency.CNY)
        val usdCost = requireNotNull(usd.cost)
        val cnyCost = requireNotNull(cny.cost)
        assertEquals(usdCost * ModelPrices.CNY_PER_USD, cnyCost, 1e-12)
        assertEquals("¥0.0780", UsageFormat.cost(cnyCost, DisplayCurrency.CNY))
    }

    @Test
    fun `单价表没收录的模型不给金额`() {
        val quote = UsagePricing.quote(UsageCounts(input = 10, output = 2), "no-such-model", DisplayCurrency.USD)
        assertNull(quote.cost)
    }
}
