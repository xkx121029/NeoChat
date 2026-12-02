package com.neochat.protocol

import com.neochat.protocol.sse.SseFramer

/**
 * L1 与 L2 之间的分派接口：每个协议一份实现，[StreamSession] 按 `StreamConfig.protocol` 选取。
 *
 * 两端的差异（Anthropic 依赖 `event:` 名、Gemini 有数组模式）都关在实现内部，
 * 上层只看到 `StreamEvent`。
 */
internal interface StreamMapper {

    /** 一个 provider 载荷（SSE 帧或数组模式下的单个 JSON 对象）。[event] 为 `event:` 字段，可缺失。 */
    fun onFrame(event: String?, data: String)

    /** 输入结束（SSE EOF、数组结束或传输层关闭）。 */
    fun onEndOfStream()
}

/** 字节 → 载荷分帧器（SSE 或 Gemini 数组）。 */
internal interface FrameDecoder {

    fun feed(bytes: ByteArray, offset: Int, length: Int)

    fun endOfInput()
}

internal class SseFrameDecoder(private val framer: SseFramer) : FrameDecoder {

    override fun feed(bytes: ByteArray, offset: Int, length: Int) {
        framer.feed(bytes, offset, length)
    }

    override fun endOfInput() {
        framer.endOfInput()
    }
}
