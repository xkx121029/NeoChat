package com.neochat.protocol

import com.neochat.protocol.support.ChunkPattern
import com.neochat.protocol.support.RunResult
import com.neochat.protocol.support.slice
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

/**
 * stream-events.md §4.4 数组模式的专门用例：一段含逗号、转义引号、反斜杠以及 `}` `]` `{` `[`
 * 的 JSON 数组，按 3 字节切片喂入。
 *
 * 这组断言的目的是证明切分依据是**深度 + 字符串/转义状态机**而不是按逗号切割：
 * 字符串内部的结构字符被当成正文，事件序列与整块喂入完全相同。
 */
class GeminiArrayModeTest {

    private val json: String = """[
{"candidates":[{"content":{"parts":[{"text":"甲, 乙 \"引号\" \\ 反斜杠 ]} { 与 [ 全部在字符串里"}],"role":"model"},"index":0}]},
{"candidates":[{"content":{"parts":[{"functionCall":{"name":"pick","args":{"q":"a,b","k":"x\"y"}}}],"role":"model"},"index":0}]},
{"candidates":[{"content":{"parts":[{"text":"尾部, 含逗号}"}],"role":"model"},"index":0}],"usageMetadata":{"promptTokenCount":3,"candidatesTokenCount":4,"totalTokenCount":7,"cachedContentTokenCount":1,"thoughtsTokenCount":2}},
{"candidates":[{"content":{"parts":[]},"index":0,"finishReason":"STOP"}]}]"""

    private val expectedText: String = "甲, 乙 \"引号\" \\ 反斜杠 ]} { 与 [ 全部在字符串里尾部, 含逗号}"

    private fun run(pattern: ChunkPattern): RunResult {
        val session = StreamSession(StreamConfig(protocol = StreamProtocol.GEMINI, provider = "gemini"))
        slice(json.toByteArray(Charsets.UTF_8), pattern).forEach { session.feed(it) }
        session.endOfStream()
        return RunResult(session.events(), session.trace.snapshot())
    }

    @Test
    fun `数组模式 3 字节切片下字符串内的逗号与转义引号不切错`() {
        val result = run(ChunkPattern.Bytes(3))
        println("GEM-ARRAY-3B events=${result.lines}")
        assertEquals(listOf("delta", "tool_call_delta", "tool_call_end", "delta", "usage", "done"), result.types)
        assertEquals(2, result.deltas().size, "两个 text part 各一个 delta；被逗号切错会多出碎片")
        assertEquals(expectedText, result.text)
        assertEquals("{\"k\":\"x\\\"y\",\"q\":\"a,b\"}", result.toolArgs(0))
        assertEquals(listOf(0), result.toolEnds().map { it.index })
        val usage = result.usage()!!
        assertEquals(3L, usage.counts.input)
        assertEquals(4L, usage.counts.output)
        assertEquals(1L, usage.counts.cached)
        assertEquals(2L, usage.counts.reasoning)
        assertEquals(7L, usage.counts.total)
        // spec §4.4：本流已发出过 tool_call_*，finishReason 一律映射为 tool_calls。
        assertEquals(FinishReason.TOOL_CALLS, result.done()?.finishReason)
        assertNull(result.failed())
        assertEquals(1L, result.trace["gemini_mode_array"])
    }

    @Test
    fun `数组模式在 1 字节与随机切片下与整块喂入逐字节相同`() {
        val whole = run(ChunkPattern.Whole).lines
        val oneByte = run(ChunkPattern.Bytes(1)).lines
        val random = run(ChunkPattern.RandomSlices(11)).lines
        println("GEM-ARRAY whole-bytes=${whole.toByteArray().size}")
        println("GEM-ARRAY 1-byte-equals-whole=${whole == oneByte}")
        println("GEM-ARRAY random-equals-whole=${whole == random}")
        assertEquals(whole, oneByte)
        assertEquals(whole, random)
    }

    @Test
    fun `数组模式末尾缺少右括号时按 EOF 宽容路径收尾`() {
        // 只去掉数组自己的收尾 `]`，让最后一个元素保持完整（finishReason 才可能被看到）。
        // 原先的 substringBeforeLast("}]}]") 把元素的 `}]}` 也一起削掉，构造的是 PARSE_INCOMPLETE 场景。
        val truncated = json.dropLast(1)
        val session = StreamSession(StreamConfig(protocol = StreamProtocol.GEMINI))
        slice(truncated.toByteArray(Charsets.UTF_8), ChunkPattern.Bytes(5)).forEach { session.feed(it) }
        session.endOfStream()
        val result = RunResult(session.events(), session.trace.snapshot())
        println("GEM-ARRAY-truncated events=${result.lines}")
        assertEquals(listOf("delta", "tool_call_delta", "tool_call_end", "delta", "usage", "done"), result.types)
        assertEquals(expectedText, result.text)
        // 本流含 functionCall，spec §4.4 要求一律 tool_calls；EOF 宽容路径的判据是「补出了 done 而不是 failed」。
        assertEquals(FinishReason.TOOL_CALLS, result.done()?.finishReason)
        assertNull(result.failed())
    }
}
