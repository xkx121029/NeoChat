package com.neochat.protocol.gemini

import com.neochat.protocol.sse.SseFrameTooLargeException
import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets

/**
 * Gemini 数组模式的增量切分器（stream-events.md §4.4）：跟踪 `{}`/`[]` 深度与字符串/转义状态，
 * 顶层元素闭合即交出完整对象。
 *
 * 为什么不用逗号切分：字符串内部的 `,`、`}`、`]`、`\"` 会让按字符切分错位（GEM-002 与
 * `GeminiArrayModeTest` 的 3 字节切片用例就是为此存在）。状态机只在**结构字符**上跳转，
 * 而 UTF-8 多字节序列的续字节恒 ≥ 0x80，不会与 ASCII 结构字符混淆，因此直接按字节工作在
 * 任意切包边界上都成立。
 */
internal class GeminiJsonArraySplitter(
    private val maxElementBytes: Long,
    private val onElement: (String) -> Unit,
    private val onComplete: () -> Unit,
) {

    private enum class Phase { BEFORE_ARRAY, IN_ARRAY, DONE }

    private var phase: Phase = Phase.BEFORE_ARRAY
    private var depth: Int = 0
    private var inString: Boolean = false
    private var escaped: Boolean = false
    private val element: ByteArrayOutputStream = ByteArrayOutputStream()

    fun feed(bytes: ByteArray, offset: Int, length: Int) {
        var index = offset
        val end = offset + length
        while (index < end && phase != Phase.DONE) {
            consume(bytes[index])
            index++
        }
    }

    private fun consume(byte: Byte) {
        when {
            phase == Phase.BEFORE_ARRAY -> beforeArray(byte)
            inString -> inQuotedString(byte)
            else -> inStructure(byte)
        }
    }

    private fun beforeArray(byte: Byte) {
        if (byte == OPEN_BRACKET) {
            phase = Phase.IN_ARRAY
            return
        }
        check(isWhitespace(byte)) { "gemini array mode expects a leading '['" }
    }

    /** 字符串内部：只跟踪转义与闭合引号，其余字节原样进缓冲。 */
    private fun inQuotedString(byte: Byte) {
        append(byte)
        when {
            escaped -> escaped = false
            byte == BACKSLASH -> escaped = true
            byte == QUOTE -> inString = false
        }
    }

    private fun inStructure(byte: Byte) {
        when (byte) {
            QUOTE -> {
                inString = true
                append(byte)
            }
            OPEN_BRACE, OPEN_BRACKET -> {
                depth++
                append(byte)
            }
            CLOSE_BRACE -> closeBrace()
            CLOSE_BRACKET -> closeBracket()
            COMMA -> if (depth == 0) emit() else append(byte)
            else -> if (depth > 0 || !isWhitespace(byte)) append(byte)
        }
    }

    private fun closeBrace() {
        if (depth > 0) depth--
        append(CLOSE_BRACE)
        if (depth == 0) emit()
    }

    /** 顶层 `]` 结束整个数组；嵌套 `]` 与 `}` 一样只减深度。 */
    private fun closeBracket() {
        if (depth > 0) {
            depth--
            append(CLOSE_BRACKET)
            if (depth == 0) emit()
            return
        }
        emit()
        phase = Phase.DONE
        onComplete()
    }

    private fun append(byte: Byte) {
        element.write(byte.toInt())
        if (element.size().toLong() > maxElementBytes) throw SseFrameTooLargeException(maxElementBytes)
    }

    private fun emit() {
        if (element.size() == 0) return
        val text = element.toString(StandardCharsets.UTF_8.name())
        element.reset()
        onElement(text)
    }

    private fun isWhitespace(byte: Byte): Boolean =
        byte == SPACE || byte == TAB || byte == LF || byte == CR

    private companion object {
        const val QUOTE: Byte = 0x22
        const val BACKSLASH: Byte = 0x5C
        const val COMMA: Byte = 0x2C
        const val OPEN_BRACE: Byte = 0x7B
        const val CLOSE_BRACE: Byte = 0x7D
        const val OPEN_BRACKET: Byte = 0x5B
        const val CLOSE_BRACKET: Byte = 0x5D
        const val SPACE: Byte = 0x20
        const val TAB: Byte = 0x09
        const val LF: Byte = 0x0A
        const val CR: Byte = 0x0D
    }
}
