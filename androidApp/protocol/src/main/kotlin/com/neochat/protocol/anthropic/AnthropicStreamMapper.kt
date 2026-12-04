package com.neochat.protocol.anthropic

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
 * Anthropic Messages 帧 → StreamEvent，见 stream-events.md §4.3。
 *
 * 两条关键规则：`event:` 缺失时按 `data.type` 兜底；`tool_use` 的对外 `index` 是本流中
 * tool_use 块的**出现顺序**（[eventIndex]），不是 provider 的 content block `index`。
 */
internal class AnthropicStreamMapper(
    private val config: StreamConfig,
    private val emitter: StreamEmitter,
    private val trace: ProtocolTrace,
) : StreamMapper {

    private var inputTokens: Long = 0L
    private var cacheReadTokens: Long = 0L
    private var outputTokens: Long = 0L
    private var sawUsage: Boolean = false
    private var stopReason: FinishReason? = null
    private var sawStopReason: Boolean = false

    /** provider content block index → 对外 eventIndex（只有 tool_use 块进这张表）。 */
    private val toolBlocks: MutableMap<Int, Int> = HashMap()
    private var nextToolIndex: Int = 0

    override fun onFrame(event: String?, data: String) {
        if (emitter.isTerminated()) return
        val root = Json.parse(data).asObjOrNull()
            ?: throw JsonParseException("anthropic payload is not a JSON object")
        val type = root.field("type")?.stringOrNull()
        val header = event?.takeIf { it.isNotEmpty() }
        reportTypeConflict(header, type)
        dispatchMessage(type ?: header, root, data)
    }

    /** `event:` 行与 payload 的 `type` 必须一致；不一致只计数，仍按 payload 处理。 */
    private fun reportTypeConflict(header: String?, type: String?) {
        if (header == null || type == null || header == type) return
        trace.count("anthropic_event_type_conflict")
    }

    private fun dispatchMessage(type: String?, root: JsonValue.Obj, data: String) {
        when (type) {
            "message_start" -> onMessageStart(root)
            "message_delta" -> onMessageDelta(root)
            "message_stop" -> finish()
            "ping" -> Unit
            "error" -> emitter.failed(ProviderErrorMapper.anthropicStreamError(data, config.facts()))
            null -> trace.count("anthropic_event_type_missing")
            else -> dispatchBlock(type, root)
        }
    }

    private fun dispatchBlock(type: String, root: JsonValue.Obj) {
        when (type) {
            "content_block_start" -> onBlockStart(root)
            "content_block_delta" -> onBlockDelta(root)
            "content_block_stop" -> onBlockStop(root)
            else -> {
                trace.count("anthropic_event_ignored")
                trace.count("anthropic_event_ignored_$type")
            }
        }
    }

    override fun onEndOfStream() {
        if (emitter.isTerminated()) return
        if (sawStopReason) {
            trace.count("done_on_eof")
            finish()
        } else {
            emitter.failed(
                ProviderErrorMapper.parseIncomplete(config.facts(), emitter.emittedTextLength()),
            )
        }
    }

    private fun onMessageStart(root: JsonValue.Obj) {
        val usage = root.field("message")?.field("usage")?.asObjOrNull() ?: return
        usage.field("input_tokens")?.longOrNull()?.let {
            inputTokens = it
            sawUsage = true
        }
        usage.field("cache_read_input_tokens")?.longOrNull()?.let {
            cacheReadTokens = it
            sawUsage = true
        }
        usage.field("cache_creation_input_tokens")?.longOrNull()?.let { created ->
            trace.count("anthropic_cache_creation_tokens", created)
        }
    }

    private fun onBlockStart(root: JsonValue.Obj) {
        val blockIndex = root.field("index")?.longOrNull()?.toInt() ?: 0
        val block = root.field("content_block")?.asObjOrNull() ?: return
        when (val type = block.field("type")?.stringOrNull()) {
            "tool_use" -> {
                val eventIndex = nextToolIndex++
                toolBlocks[blockIndex] = eventIndex
                emitter.toolCallDelta(
                    index = eventIndex,
                    id = block.field("id")?.stringOrNull(),
                    name = block.field("name")?.stringOrNull(),
                    args = "",
                )
            }
            "text", "thinking" -> Unit
            else -> {
                trace.count("anthropic_block_ignored")
                trace.count("anthropic_block_ignored_${type ?: "absent"}")
            }
        }
    }

    private fun onBlockDelta(root: JsonValue.Obj) {
        val blockIndex = root.field("index")?.longOrNull()?.toInt() ?: 0
        val delta = root.field("delta")?.asObjOrNull() ?: return
        when (delta.field("type")?.stringOrNull()) {
            "text_delta" -> delta.field("text")?.stringOrNull()?.let { emitter.delta(it) }
            "thinking_delta" -> delta.field("thinking")?.stringOrNull()?.let { emitter.reasoning(it) }
            "input_json_delta" -> {
                val eventIndex = toolBlocks[blockIndex]
                if (eventIndex == null) {
                    trace.count("anthropic_json_delta_without_tool_block")
                    return
                }
                delta.field("partial_json")?.stringOrNull()?.let {
                    emitter.toolCallDelta(eventIndex, null, null, it)
                }
            }
            "signature_delta" -> trace.count("anthropic_signature_ignored")
            else -> trace.count("anthropic_delta_ignored")
        }
    }

    private fun onBlockStop(root: JsonValue.Obj) {
        val blockIndex = root.field("index")?.longOrNull()?.toInt() ?: 0
        val eventIndex = toolBlocks[blockIndex] ?: return
        emitter.toolCallEnd(eventIndex)
    }

    private fun onMessageDelta(root: JsonValue.Obj) {
        root.field("delta")?.field("stop_reason")?.stringOrNull()?.let { raw ->
            sawStopReason = true
            stopReason = mapStopReason(raw)
            trace.count("anthropic_stop_reason_$raw")
        }
        val usage = root.field("usage")?.asObjOrNull() ?: return
        usage.field("output_tokens")?.longOrNull()?.let {
            outputTokens = it
            sawUsage = true
        }
        usage.field("input_tokens")?.longOrNull()?.let {
            inputTokens = it
            sawUsage = true
        }
    }

    private fun mapStopReason(raw: String): FinishReason? = when (raw) {
        "end_turn", "stop_sequence" -> FinishReason.STOP
        "max_tokens" -> FinishReason.LENGTH
        "tool_use" -> FinishReason.TOOL_CALLS
        "refusal" -> FinishReason.CONTENT_FILTER
        else -> {
            trace.count("anthropic_stop_reason_unmapped")
            null
        }
    }

    private fun finish() {
        if (stopReason == null) trace.count("done_without_finish_reason")
        if (sawUsage) {
            emitter.usage(
                UsageCounts(
                    input = inputTokens,
                    output = outputTokens,
                    cached = cacheReadTokens,
                    total = inputTokens + outputTokens,
                    estimated = false,
                ),
            )
        } else {
            trace.count("usage_absent")
        }
        emitter.done(stopReason ?: FinishReason.STOP)
    }
}
