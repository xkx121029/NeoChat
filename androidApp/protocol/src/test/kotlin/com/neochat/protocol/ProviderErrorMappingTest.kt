package com.neochat.protocol

import com.neochat.protocol.errors.ErrorCode
import com.neochat.protocol.errors.ErrorMapper
import com.neochat.protocol.errors.ProviderErrorMapper
import com.neochat.protocol.errors.ProviderFacts
import com.neochat.protocol.support.ChunkPattern
import com.neochat.protocol.support.runSession
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** spec/errors.md §5.3 / §5.4 的 Anthropic 与 Gemini 映射，外加"SAFETY 有内容时走 done"。 */
class ProviderErrorMappingTest {

    private val facts = ProviderFacts(provider = "anthropic", model = "claude-sonnet-4")

    @Test
    fun `anthropic overloaded_error 走 SERVER_OVERLOADED 且可重试`() {
        val body = "{\"type\":\"error\",\"error\":{\"type\":\"overloaded_error\",\"message\":\"Overloaded\"}}"
        val error = ProviderErrorMapper.anthropicHttp(529, emptyMap(), body, facts)
        println("ANT overloaded http=529 -> ${error.toJson().let { Json.write(it) }}")
        assertEquals(ErrorCode.SERVER_OVERLOADED, error.code)
        assertEquals("provider", error.stage.wire)
        assertEquals(true, error.retryable)
        assertEquals(529, error.httpStatus)
        assertEquals("overloaded_error", error.providerCode)
        assertTrue(error.actions.any { it.a == "retry_after" })
    }

    @Test
    fun `anthropic 流内 overloaded_error 不带 http_status`() {
        val payload = "{\"type\":\"error\",\"error\":{\"type\":\"overloaded_error\",\"message\":\"Overloaded\"}}"
        val error = ProviderErrorMapper.anthropicStreamError(payload, facts)
        println("ANT overloaded stream -> ${Json.write(error.toJson())}")
        assertEquals(ErrorCode.SERVER_OVERLOADED, error.code)
        assertNull(error.httpStatus)
        assertEquals("overloaded_error", error.providerCode)
    }

    @Test
    fun `anthropic 其余 type 的映射`() {
        val cases = mapOf(
            "authentication_error" to ErrorCode.AUTH_INVALID_KEY,
            "permission_error" to ErrorCode.AUTH_INVALID_KEY,
            "rate_limit_error" to ErrorCode.RATE_LIMITED,
            "request_too_large" to ErrorCode.CONTEXT_OVERFLOW,
            "not_found_error" to ErrorCode.MODEL_NOT_FOUND,
            "api_error" to ErrorCode.SERVER_ERROR,
            "something_new" to ErrorCode.UNKNOWN_PROVIDER_ERROR,
        )
        for ((type, expected) in cases) {
            val body = "{\"type\":\"error\",\"error\":{\"type\":\"$type\",\"message\":\"m\"}}"
            val error = ProviderErrorMapper.anthropicHttp(400, emptyMap(), body, facts)
            println("ANT http=400 type=$type -> ${error.code.wire}")
            assertEquals(expected, error.code, "type=$type")
        }
        val tooLong = "{\"type\":\"error\",\"error\":{\"type\":\"invalid_request_error\"," +
            "\"message\":\"prompt is too long: 210000 tokens\"}}"
        val mapped = ProviderErrorMapper.anthropicHttp(400, emptyMap(), tooLong, facts)
        assertEquals(ErrorCode.CONTEXT_OVERFLOW, mapped.code)
        val param = "{\"type\":\"error\",\"error\":{\"type\":\"invalid_request_error\",\"message\":\"bad param\"}}"
        assertEquals(ErrorCode.PARAM_INVALID, ProviderErrorMapper.anthropicHttp(400, emptyMap(), param, facts).code)
    }

    @Test
    fun `gemini RESOURCE_EXHAUSTED 走 RATE_LIMITED 并带上 Retry-After`() {
        val body = "{\"error\":{\"code\":429,\"message\":\"Quota exceeded\",\"status\":\"RESOURCE_EXHAUSTED\"}}"
        val error = ProviderErrorMapper.geminiHttp(429, mapOf("Retry-After" to "3"), body,
            ProviderFacts(provider = "gemini", model = "gemini-2.0-flash"))
        println("GEM 429 RESOURCE_EXHAUSTED -> ${Json.write(error.toJson())}")
        assertEquals(ErrorCode.RATE_LIMITED, error.code)
        assertEquals(true, error.retryable)
        assertEquals(3000L, error.retryAfterMs)
        assertEquals("RESOURCE_EXHAUSTED", error.providerCode)
        val retryAction = error.actions.first { it.a == "retry_after" }
        assertEquals("3000", (retryAction.params["ms"] as JsonValue.Num).raw)
    }

    @Test
    fun `gemini 状态与状态名的其余映射`() {
        val gemini = ProviderFacts(provider = "gemini")
        fun http(status: Int, body: String) = ProviderErrorMapper.geminiHttp(status, emptyMap(), body, gemini).code
        println("GEM 400 API_KEY_INVALID -> ${http(400, "{\"error\":{\"message\":\"API key not valid\"}}").wire}")
        assertEquals(ErrorCode.AUTH_INVALID_KEY, http(400, "{\"error\":{\"message\":\"API key not valid\"}}"))
        assertEquals(
            ErrorCode.CONTEXT_OVERFLOW,
            http(400, "{\"error\":{\"status\":\"INVALID_ARGUMENT\",\"message\":\"token count exceeds limit\"}}"),
        )
        assertEquals(ErrorCode.PARAM_INVALID, http(400, "{\"error\":{\"status\":\"INVALID_ARGUMENT\"}}"))
        assertEquals(ErrorCode.AUTH_INVALID_KEY, http(403, "{\"error\":{\"status\":\"PERMISSION_DENIED\"}}"))
        assertEquals(ErrorCode.MODEL_NOT_FOUND, http(404, "{\"error\":{\"status\":\"NOT_FOUND\"}}"))
        assertEquals(ErrorCode.SERVER_ERROR, http(503, "{\"error\":{\"status\":\"UNAVAILABLE\"}}"))
        assertEquals(ErrorCode.AUTH_INSUFFICIENT_QUOTA, http(402, "{\"error\":{\"message\":\"billing disabled\"}}"))
        assertEquals(ErrorCode.UNKNOWN_PROVIDER_ERROR, http(418, "{}"))
        assertEquals(
            ErrorCode.RATE_LIMITED,
            ProviderErrorMapper.geminiStreamError(
                "{\"error\":{\"status\":\"RESOURCE_EXHAUSTED\",\"message\":\"slow down\"}}",
                gemini,
            ).code,
        )
    }

    @Test
    fun `gemini SAFETY 且已有部分内容时是 done content_filter 不是 failed`() {
        val frames = listOf(
            "data: {\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"前\"}]},\"index\":0}]}\n\n",
            "data: {\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"半\"}]},\"index\":0}]}\n\n",
            "data: {\"candidates\":[{\"content\":{\"parts\":[]},\"index\":0,\"finishReason\":\"SAFETY\"}]}\n\n",
        ).joinToString("")
        val result = runSession(
            frames.toByteArray(Charsets.UTF_8),
            StreamConfig(protocol = StreamProtocol.GEMINI, provider = "gemini"),
            ChunkPattern.Bytes(5),
        )
        println("GEM SAFETY partial events=${result.lines}")
        assertEquals(FinishReason.CONTENT_FILTER, result.done()?.finishReason)
        assertNull(result.failed())
        assertEquals("前半", result.text)
        assertEquals(listOf("delta", "delta", "done"), result.types)
    }

    @Test
    fun `gemini 200 的裸 JSON 错误对象走 failed 而不是静默 EOF`() {
        val body = "{\"error\":{\"status\":\"RESOURCE_EXHAUSTED\",\"message\":\"quota\"}}"
        val result = runSession(body.toByteArray(Charsets.UTF_8), StreamConfig(protocol = StreamProtocol.GEMINI))
        println("GEM bare json error events=${result.lines}")
        assertEquals(ErrorCode.RATE_LIMITED, result.failed()?.error?.code)
    }

    @Test
    fun `anthropic 与 gemini 的解析失败仍用统一的 PARSE_INCOMPLETE`() {
        for (protocol in listOf(StreamProtocol.ANTHROPIC, StreamProtocol.GEMINI)) {
            val error = ErrorMapper.parseIncomplete(ProviderFacts(provider = protocol.wire), 7)
            assertEquals(ErrorCode.PARSE_INCOMPLETE, error.code)
        }
    }
}
