package com.neochat.protocol.gemini

import com.neochat.protocol.FrameDecoder
import com.neochat.protocol.ProtocolTrace
import com.neochat.protocol.sse.SseFrameTooLargeException
import com.neochat.protocol.sse.SseFramer
import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets

/**
 * Gemini 的 L1：`streamGenerateContent?alt=sse` 走 SSE；端点拒绝 `alt=sse` 时返回 JSON 数组，
 * 必须按**顶层 JSON 值边界**流式切分（stream-events.md §4.4 的数组模式）。
 *
 * 模式由响应体的首个有效字节决定（`[` 数组、`{` 单个 JSON 对象、其余当作 SSE），
 * 因此上层只需给字节，不需要额外开关。
 */
internal class GeminiFrameDecoder(
    maxFrameBytes: Long,
    private val trace: ProtocolTrace,
    private val onFrame: (event: String?, data: String) -> Unit,
    private val onComplete: () -> Unit,
) : FrameDecoder {

    private enum class Mode { UNDECIDED, SSE, ARRAY, BARE_JSON }

    private var mode: Mode = Mode.UNDECIDED
    private val sniff: ByteArrayOutputStream = ByteArrayOutputStream()
    private val bare: ByteArrayOutputStream = ByteArrayOutputStream()
    private val limit: Long = maxFrameBytes

    private val framer: SseFramer = SseFramer(maxFrameBytes, trace) { frame -> onFrame(frame.event, frame.data.trim()) }

    private val splitter: GeminiJsonArraySplitter = GeminiJsonArraySplitter(
        maxElementBytes = maxFrameBytes,
        onElement = { element -> onFrame(null, element) },
        onComplete = onComplete,
    )

    override fun feed(bytes: ByteArray, offset: Int, length: Int) {
        if (length <= 0) return
        if (mode != Mode.UNDECIDED) {
            route(bytes, offset, length)
            return
        }
        sniff.write(bytes, offset, length)
        val buffered = sniff.toByteArray()
        val start = firstSignificant(buffered)
        if (start < 0) return
        mode = when (buffered[start].toInt().toChar()) {
            '[' -> Mode.ARRAY
            '{' -> Mode.BARE_JSON
            else -> Mode.SSE
        }
        trace.count("gemini_mode_${mode.name.lowercase()}")
        sniff.reset()
        route(buffered, 0, buffered.size)
    }

    override fun endOfInput() {
        when (mode) {
            Mode.SSE -> framer.endOfInput()
            Mode.BARE_JSON -> {
                val text = bare.toString(StandardCharsets.UTF_8.name()).trim()
                if (text.isNotEmpty()) onFrame(null, text)
            }
            Mode.ARRAY, Mode.UNDECIDED -> Unit
        }
    }

    private fun route(bytes: ByteArray, offset: Int, length: Int) {
        when (mode) {
            Mode.SSE -> framer.feed(bytes, offset, length)
            Mode.ARRAY -> splitter.feed(bytes, offset, length)
            Mode.BARE_JSON -> {
                bare.write(bytes, offset, length)
                if (bare.size().toLong() > limit) throw SseFrameTooLargeException(limit)
            }
            Mode.UNDECIDED -> Unit
        }
    }

    private companion object {

        /** 跳过 JSON 前导空白与 UTF-8 BOM；返回首个有效字节下标，全为空白时返回 -1。 */
        fun firstSignificant(bytes: ByteArray): Int {
            var index = if (hasBom(bytes)) 3 else 0
            while (index < bytes.size) {
                if (bytes[index].toInt().toChar() !in WHITESPACE) return index
                index++
            }
            return -1
        }

        private fun hasBom(bytes: ByteArray): Boolean {
            if (bytes.size < BOM.size) return false
            return bytes[0] == BOM[0] && bytes[1] == BOM[1] && bytes[2] == BOM[2]
        }

        private val BOM: ByteArray = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte())
        private val WHITESPACE: Set<Char> = setOf(' ', '\t', '\r', '\n')
    }
}
