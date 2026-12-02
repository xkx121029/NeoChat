package com.neochat.app.chat

import com.neochat.protocol.ProviderCost
import com.neochat.protocol.UsageCounts
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** 单价表与用量摘要：全部是纯函数，直接在 JVM 上断言。 */
class UsageQuoteTest {

    @Test
    fun `缓存命中部分按 cacheRead 计价，其余输入按全价`() {
        val price = ModelPrice(inputPerMTok = 1.0, outputPerMTok = 2.0, cacheReadPerMTok = 0.5)
        val counts = UsageCounts(input = 2_000, output = 1_000, cached = 1_000)
        val cost = ModelPrices.estimate(price, counts)
        assertEquals(0.0035, cost, 1e-9)
    }

    @Test
    fun `缓存数超过输入数时按输入数封顶，不产生负价`() {
        val price = ModelPrice(inputPerMTok = 1.0, outputPerMTok = 1.0, cacheReadPerMTok = 1.0)
        val counts = UsageCounts(input = 100, output = 0, cached = 5_000)
        assertEquals(0.0001, ModelPrices.estimate(price, counts), 1e-12)
    }

    @Test
    fun `内置表命中 deepseek-chat 的带版本后缀 id`() {
        val price = ModelPrices.of("deepseek-chat-1230")
        assertEquals(0.27, price?.inputPerMTok)
        assertNull(ModelPrices.of("not-a-known-model"))
        assertNull(ModelPrices.of(""))
    }

    @Test
    fun `provider 回报费用优先于本地估算并换到显示货币`() {
        val counts = UsageCounts(
            input = 42,
            output = 8,
            providerCost = ProviderCost(amount = "0.00231", currency = "USD"),
        )
        val usd = UsagePricing.quote(counts, "deepseek-chat", DisplayCurrency.USD)
        assertFalse(usd.costEstimated)
        assertEquals(0.00231, usd.cost!!, 1e-12)

        val cny = UsagePricing.quote(counts, "deepseek-chat", DisplayCurrency.CNY)
        assertEquals(0.00231 * ModelPrices.CNY_PER_USD, cny.cost!!, 1e-12)
    }

    @Test
    fun `没有 provider 回报时金额来自单价表并标成估算`() {
        val counts = UsageCounts(input = 1_000_000, output = 0)
        val quote = UsagePricing.quote(counts, "deepseek-chat", DisplayCurrency.USD)
        assertTrue(quote.costEstimated)
        assertEquals(0.27, quote.cost!!, 1e-9)
    }

    @Test
    fun `单价表未收录的模型不给金额`() {
        val quote = UsagePricing.quote(UsageCounts(input = 10, output = 5), "mock-chat", DisplayCurrency.USD)
        assertNull(quote.cost)
    }

    @Test
    fun `estimated 与误差上界原样传到摘要`() {
        val counts = UsageCounts(input = 1, output = 1, estimated = true, errorBoundPct = 15.0)
        val quote = UsagePricing.quote(counts, "deepseek-chat", DisplayCurrency.USD)
        assertTrue(quote.estimated)
        assertEquals(15.0, quote.errorBoundPct)
    }

    @Test
    fun `token 千位分隔，金额按量级取小数位`() {
        assertEquals("1,234", UsageFormat.tokens(1_234))
        assertEquals("42", UsageFormat.tokens(42))
        assertEquals("$0.000020", UsageFormat.cost(0.00002, DisplayCurrency.USD))
        assertEquals("¥1.50", UsageFormat.cost(1.5, DisplayCurrency.CNY))
        assertEquals("15", UsageFormat.boundPercent(15.0))
    }

    @Test
    fun `单价快照带复核日期与单位`() {
        val snapshot = ModelPrices.snapshotJson(ModelPrice(1.0, 2.0, 0.5))
        assertTrue(snapshot.contains("\"as_of\":\"${ModelPrices.SNAPSHOT_AS_OF}\""))
        assertTrue(snapshot.contains("\"currency\":\"USD\""))
        assertTrue(snapshot.contains("\"input_per_mtok\":1.0"))
    }
}
