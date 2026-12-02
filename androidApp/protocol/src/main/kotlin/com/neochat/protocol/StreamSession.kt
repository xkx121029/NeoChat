package com.neochat.protocol

import com.neochat.protocol.anthropic.AnthropicStreamMapper
import com.neochat.protocol.errors.ErrorMapper
import com.neochat.protocol.errors.ErrorObject
import com.neochat.protocol.gemini.GeminiFrameDecoder
import com.neochat.protocol.gemini.GeminiStreamMapper
import com.neochat.protocol.openai.OpenAiChatMapper
import com.neochat.protocol.sse.SseFramer
import com.neochat.protocol.sse.SseFrameTooLargeException

/**
 * 一次流式应答的 L1+L2 管道：字节进，StreamEvent 出。
 *
 * 与网络无关，因此可以按任意切包方式驱动（conformance 的 `whole` / `bytes:1` / `random:7`）。
 * 协议差异由 [StreamConfig.protocol] 选定各自的 mapper 与分帧器，上层只看到 StreamEvent。
 * 终止事件发出时调用 terminate 监听器，传输层据此关闭 socket（I12）。
 */
public class StreamSession(
    private val config: StreamConfig = StreamConfig(),
    private val onEvent: (StreamEvent) -> Unit = {},
) {

    public val trace: ProtocolTrace = ProtocolTrace()

    private val collected: MutableList<StreamEvent> = ArrayList()
    private var terminateListener: () -> Unit = {}

    private val emitter: StreamEmitter = StreamEmitter(
        trace = trace,
        sink = { event ->
            collected.add(event)
            onEvent(event)
        },
        onTerminate = { terminateListener() },
    )

    private val mapper: StreamMapper = when (config.protocol) {
        StreamProtocol.OPENAI_CHAT -> OpenAiChatMapper(config, emitter, trace)
        StreamProtocol.ANTHROPIC -> AnthropicStreamMapper(config, emitter, trace)
        StreamProtocol.GEMINI -> GeminiStreamMapper(config, emitter, trace)
    }

    private val decoder: FrameDecoder = when (config.protocol) {
        StreamProtocol.GEMINI -> GeminiFrameDecoder(
            maxFrameBytes = config.maxFrameBytes,
            trace = trace,
            onFrame = { event, data -> dispatch(event, data) },
            onComplete = { if (!emitter.isTerminated()) mapper.onEndOfStream() },
        )
        else -> SseFrameDecoder(
            SseFramer(config.maxFrameBytes, trace) { frame -> dispatch(frame.event, frame.data.trim()) },
        )
    }

    internal fun setTerminateListener(listener: () -> Unit) {
        terminateListener = listener
    }

    public fun isTerminated(): Boolean = emitter.isTerminated()

    @Synchronized
    public fun events(): List<StreamEvent> = ArrayList(collected)

    @Synchronized
    public fun feed(bytes: ByteArray, offset: Int = 0, length: Int = bytes.size - offset) {
        if (emitter.isTerminated()) return
        try {
            decoder.feed(bytes, offset, length)
        } catch (e: SseFrameTooLargeException) {
            emitter.failed(ErrorMapper.parseTooLarge(config.facts(), e.limitBytes))
        }
    }

    /** EOF：有 finish_reason 走宽容路径补发 done，否则 PARSE_INCOMPLETE（stream-events.md §2.3）。 */
    @Synchronized
    public fun endOfStream() {
        if (emitter.isTerminated()) return
        decoder.endOfInput()
        mapper.onEndOfStream()
    }

    /** 用户取消：MUST 以 done{aborted_user} 结束，MUST NOT 为 failed（I10）。 */
    @Synchronized
    public fun abortByUser() {
        if (emitter.isTerminated()) return
        emitter.done(FinishReason.ABORTED_USER)
    }

    /** 传输层错误（RST、idle 超时等）。已终止则返回 false，不重复发射。 */
    @Synchronized
    public fun failWith(error: ErrorObject): Boolean {
        if (emitter.isTerminated()) return false
        emitter.failed(error)
        return true
    }

    private fun dispatch(event: String?, data: String) {
        if (emitter.isTerminated()) return
        val payload = data.trim()
        if (payload.isEmpty()) return
        try {
            mapper.onFrame(event, payload)
        } catch (e: JsonParseException) {
            trace.count("sse_payload_invalid")
            emitter.failed(ErrorMapper.parseInvalid(config.facts(), payload))
        }
    }
}
