package com.neochat.protocol.gemini

import com.neochat.protocol.FinishReason
import com.neochat.protocol.Json
import com.neochat.protocol.JsonParseException
import com.neochat.protocol.JsonValue
import com.neochat.protocol.ProtocolTrace
import com.neochat.protocol.StreamConfig
import com.neochat.protocol.StreamEmitter
import com.neochat.protocol.StreamMapper
import com.neochat.protocol.UsageCounts
import com.neochat.protocol.asObjOrNull
import com.neochat.protocol.errors.ProviderErrorMapper
import com.neochat.protocol.field
import com.neochat.protocol.longOrNull
import com.neochat.protocol.stringOrNull

/**
 * Gemini generateContent 帧 → StreamEvent，见 stream-events.md §4.4。
 *
 * 数组模式与 `alt=sse` 模式下帧形状相同，差别只在 L1（见 [GeminiFrameDecoder]）。
 * 累积去重只在 `provider.cumulative_stream=1` 时启用（GEM-003）；默认增量流 MUST NOT 去重（GEM-001）。
 */
internal class GeminiStreamMapper(
    private val config: StreamConfig,
    private val emitter: StreamEmitter,
    private val trace: ProtocolTrace,
) : StreamMapper {

    private var finishReason: FinishReason? = null
    private var sawFinishReason: Boolean = false
    private var toolIndex: Int = 0
    private var sawToolCall: Boolean = false

    private var usageSeen: Boolean = false
    private var inputTokens: Long = 0L
    private var outputTokens: Long = 0L
    private var cachedTokens: Long = 0L
    private var reasoningTokens: Long? = null
    private var totalTokens: Long? = null

    private val emittedText: StringBuilder = StringBuilder()
    private val emittedReasoning: StringBuilder = StringBuilder()

    override fun onFrame(event: String?, data: String) {
        if (emitter.isTerminated()) return
        val root = Json.parse(data).asObjOrNull()
            ?: throw JsonParseException("gemini payload is not a JSON object")
        if (root.field("error") != null) {
            emitter.failed(ProviderErrorMapper.geminiStreamError(data, config.facts()))
            return
        }
        val candidates = (root.field("candidates") as? JsonValue.Arr)?.items.orEmpty()
            .mapNotNull { it.asObjOrNull() }
        val feedback = root.field("promptFeedback")?.asObjOrNull()
        val blocked = feedback?.field("blockReason")?.stringOrNull()
        if (candidates.isEmpty() && blocked != null) {
            trace.count("gemini_prompt_blocked_$blocked")
            emitter.failed(ProviderErrorMapper.contentFiltered(config.facts()))
            return
        }
        candidates.firstOrNull()?.let { onCandidate(it) }
        if (candidates.size > 1) trace.count("gemini_extra_candidates_ignored")
        root.field("usageMetadata")?.asObjOrNull()?.let { onUsage(it) }
    }

    override fun onEndOfStream() {
        if (emitter.isTerminated()) return
        if (sawFinishReason) {
            trace.count("done_on_eof")
            finish()
        } else {
            emitter.failed(
                ProviderErrorMapper.parseIncomplete(config.facts(), emitter.emittedTextLength()),
            )
        }
    }

    private fun onCandidate(candidate: JsonValue.Obj) {
        val parts = (candidate.field("content")?.field("parts") as? JsonValue.Arr)?.items.orEmpty()
        parts.mapNotNull { it.asObjOrNull() }.forEach { onPart(it) }
        candidate.field("finishReason")?.stringOrNull()?.let { raw -> recordFinish(raw) }
    }

    private fun onPart(part: JsonValue.Obj) {
        part.field("functionCall")?.asObjOrNull()?.let { onFunctionCall(it) }
        val text = part.field("text")?.stringOrNull() ?: return
        if (text.isEmpty()) return
        if (part.field("thought")?.let { it is JsonValue.Bool && it.value } == true) {
            emitReasoning(text)
        } else {
            emitText(text)
        }
    }

    private fun onFunctionCall(call: JsonValue.Obj) {
        val index = toolIndex++
        sawToolCall = true
        val args = call.field("args")?.let { Json.write(it) } ?: "{}"
        emitter.toolCallDelta(
            index = index,
            id = "call_$index",
            name = call.field("name")?.stringOrNull(),
            args = args,
        )
        emitter.toolCallEnd(index)
    }

    private fun emitText(text: String) {
        emitter.delta(if (config.cumulativeStream) dedupe(emittedText, text, "gemini_rewrite_ignored") else text)
    }

    private fun emitReasoning(text: String) {
        val emitted = if (config.cumulativeStream) {
            dedupe(emittedReasoning, text, "gemini_reasoning_rewrite_ignored")
        } else {
            text
        }
        emitter.reasoning(emitted)
    }

    /** I11：累积端点只发未发过的后缀；新文本不以已发前缀开头 → 丢弃该帧（不重置、不回退）。 */
    private fun dedupe(prefix: StringBuilder, text: String, rewriteCounter: String): String {
        val emitted = prefix.toString()
        if (text.startsWith(emitted)) {
            val suffix = text.substring(emitted.length)
            if (suffix.isEmpty()) {
                trace.count("gemini_duplicate_chunk_ignored")
            } else {
                prefix.append(suffix)
            }
            return suffix
        }
        trace.count(rewriteCounter)
        return ""
    }

    private fun recordFinish(raw: String) {
        sawFinishReason = true
        finishReason = mapFinishReason(raw)
        trace.count("gemini_finish_reason_$raw")
    }

    private fun mapFinishReason(raw: String): FinishReason = when {
        sawToolCall -> FinishReason.TOOL_CALLS
        raw == "STOP" -> FinishReason.STOP
        raw == "MAX_TOKENS" -> FinishReason.LENGTH
        raw == "SAFETY" || raw == "RECITATION" || raw == "BLOCKLIST" || raw == "PROHIBITED_CONTENT" ->
            FinishReason.CONTENT_FILTER
        raw == "OTHER" -> FinishReason.STOP
        else -> {
            trace.count("gemini_finish_reason_unmapped")
            FinishReason.STOP
        }
    }

    private fun onUsage(usage: JsonValue.Obj) {
        usageSeen = true
        usage.field("promptTokenCount")?.longOrNull()?.let { inputTokens = it }
        usage.field("candidatesTokenCount")?.longOrNull()?.let { outputTokens = it }
        usage.field("cachedContentTokenCount")?.longOrNull()?.let { cachedTokens = it }
        usage.field("thoughtsTokenCount")?.longOrNull()?.let { reasoningTokens = it }
        usage.field("totalTokenCount")?.longOrNull()?.let { totalTokens = it }
    }

    private fun finish() {
        if (usageSeen) {
            emitter.usage(
                UsageCounts(
                    input = inputTokens,
                    output = outputTokens,
                    cached = cachedTokens,
                    reasoning = reasoningTokens,
                    total = totalTokens ?: (inputTokens + outputTokens),
                    estimated = false,
                ),
            )
        }
        emitter.done(finishReason ?: FinishReason.STOP)
    }
}
