package com.neochat.protocol

import com.neochat.protocol.errors.ErrorCode
import com.neochat.protocol.support.ChunkPattern
import com.neochat.protocol.support.RunResult
import com.neochat.protocol.support.SampleFiles
import com.neochat.protocol.support.runSession
import com.neochat.protocol.support.sha256
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** spec/conformance/CASES.md §5：GEM-001 ~ GEM-006，样本取自 `spec/conformance/samples/GEM-*`。 */
class GeminiConformanceTest {

    private fun assertParity(case: String, result: RunResult) {
        val diff = SampleFiles.compare(result.events, SampleFiles.expectedLines(case))
        println("$case parity=${if (diff.isEmpty()) "identical" else "diff"} events=${result.lines}")
        assertEquals("", diff, "$case 与 expected.jsonl 不一致：\n$diff")
    }

    @Test
    fun `GEM-001 alt=sse 三帧加 usageMetadata`() {
        val result = SampleFiles.run("GEM-001")
        println("GEM-001 events=${result.lines}")
        assertEquals(listOf("delta", "delta", "delta", "usage", "done"), result.types)
        assertEquals("一二三", result.text)
        val usage = result.usage()!!
        assertEquals(12L, usage.counts.input)
        assertEquals(5L, usage.counts.output)
        assertEquals(4L, usage.counts.cached)
        assertEquals(17L, usage.counts.total)
        assertNull(usage.counts.reasoning, "没有 thoughtsTokenCount 时不写 reasoning 键")
        assertEquals(FinishReason.STOP, result.done()?.finishReason)
        assertParity("GEM-001", result)
    }

    @Test
    fun `GEM-002 数组模式按 17 字节切片逐个对象产出事件`() {
        val result = SampleFiles.run("GEM-002")
        println("GEM-002 events=${result.lines} trace=${result.trace}")
        assertEquals(listOf("delta", "delta", "done"), result.types)
        assertEquals("甲乙", result.text)
        assertEquals(FinishReason.STOP, result.done()?.finishReason)
        assertEquals(1L, result.trace["gemini_mode_array"])
        assertParity("GEM-002", result)
    }

    @Test
    fun `GEM-003 累积文本模式只发增量 I11`() {
        val result = SampleFiles.run("GEM-003")
        println("GEM-003 events=${result.lines}")
        assertEquals(listOf("程", "序", "员", "！"), result.deltas().map { it.text })
        assertEquals("程序员！", result.text)
        assertParity("GEM-003", result)
    }

    @Test
    fun `GEM-004 functionCall 一次性下发完整 args`() {
        val result = SampleFiles.run("GEM-004")
        println("GEM-004 events=${result.lines}")
        val deltas = result.events.filterIsInstance<StreamEvent.ToolCallDelta>()
        assertEquals(1, deltas.size)
        assertEquals("call_0", deltas[0].id)
        assertEquals("lookup", deltas[0].name)
        assertEquals("{\"city\":\"北京\",\"n\":2}", deltas[0].args)
        assertEquals(listOf(0), result.toolEnds().map { it.index })
        // stream-events.md §4.4：本流已发出过 tool_call_* 时 finishReason 一律映射为 tool_calls。
        // 样本 expected.jsonl 写的是 stop，与 §4.4 冲突（见交付"待决问题"），这里按契约文本断言。
        assertEquals(FinishReason.TOOL_CALLS, result.done()?.finishReason)
        println("GEM-004 expected.jsonl says stop, spec §4.4 says tool_calls; impl follows spec")
    }

    @Test
    fun `GEM-005 promptFeedback SAFETY 且无 candidates 时 failed CONTENT_FILTERED`() {
        val result = SampleFiles.run("GEM-005")
        println("GEM-005 events=${result.lines}")
        assertEquals(listOf("failed"), result.types)
        val error = result.failed()!!.error
        assertEquals(ErrorCode.CONTENT_FILTERED, error.code)
        assertEquals("provider", error.stage.wire)
        assertEquals(false, error.retryable)
        assertTrue(result.deltas().isEmpty())
        val diff = SampleFiles.compare(result.events, SampleFiles.expectedLines("GEM-005"), setOf("causes"))
        println("GEM-005 parity(drop causes)=${if (diff.isEmpty()) "identical" else diff}")
        assertEquals("", diff)
    }

    @Test
    fun `GEM-006 finishReason SAFETY 且有部分内容时 done content_filter`() {
        val result = SampleFiles.run("GEM-006")
        println("GEM-006 events=${result.lines}")
        assertEquals(listOf("delta", "delta", "done"), result.types)
        assertEquals("部分内容", result.text)
        assertEquals(FinishReason.CONTENT_FILTER, result.done()?.finishReason)
        assertNull(result.failed())
        assertParity("GEM-006", result)
    }

    /**
     * spec/stream-events.md §1 / §4.4：事件序列与切包方式无关。比对前按 CASES.md §0
     * 剔除 `trace_id`（每次运行不同）。
     */
    @Test
    fun `GEM 全部 6 条按 whole 与 bytes1 与 random7 三种切法结果不变`() {
        for (case in (1..6).map { "GEM-%03d".format(it) }) {
            val bytes = SampleFiles.stream(case)
            val config = SampleFiles.config(case)
            val whole = SampleFiles.canonicalLines(runSession(bytes, config, ChunkPattern.Whole).events)
            println("$case whole        sha256=${sha256(whole.joinToString("\n"))}")
            for (pattern in listOf(ChunkPattern.Bytes(1), ChunkPattern.RandomSlices(7))) {
                val sliced = SampleFiles.canonicalLines(runSession(bytes, config, pattern).events)
                println("$case ${pattern.toString().padEnd(12)} sha256=${sha256(sliced.joinToString("\n"))}")
                assertEquals(whole, sliced, "$case 结果依赖切包方式（$pattern）")
            }
        }
    }
}
