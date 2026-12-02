package com.neochat.protocol.errors

import com.neochat.protocol.Json
import com.neochat.protocol.JsonValue
import com.neochat.protocol.asObjOrNull
import com.neochat.protocol.field
import com.neochat.protocol.stringOrNull

/**
 * Anthropic 与 Gemini 的错误映射（errors.md §5.3 / §5.4）。
 *
 * 与 OpenAI 的共同点只到 [ErrorMapper] 的构造为止；分类表是各家自己的闭集，
 * 因此单独一份，不放进通用 [ErrorMapper] 的条件链里。
 */
public object ProviderErrorMapper {

    private const val MAX_RETRY_AFTER_MS: Long = 30_000L

    /** Anthropic HTTP 非 2xx：看 `error.type`，缺失时退回状态码。 */
    public fun anthropicHttp(
        status: Int,
        headers: Map<String, String>,
        body: String,
        facts: ProviderFacts = ProviderFacts(),
    ): ErrorObject {
        val failure = failureOf(body)
        return ErrorMapper.build(
            code = anthropicCode(status, failure),
            facts = facts,
            httpStatus = status,
            providerCode = failure.type ?: failure.code,
            retryAfterMs = retryAfterMs(headers),
            raw = body,
            requestId = header(headers, "request-id") ?: header(headers, "x-request-id"),
        )
    }

    /** 流内 `event: error`：无 HTTP 状态（不能凭空写 200）。 */
    public fun anthropicStreamError(payload: String, facts: ProviderFacts): ErrorObject {
        val failure = failureOf(payload)
        return ErrorMapper.build(
            code = anthropicCode(null, failure),
            facts = facts,
            providerCode = failure.type ?: failure.code,
            raw = payload,
        )
    }

    /** Gemini HTTP 非 2xx：状态码优先，`API_KEY_INVALID` 与 token 超限靠 body 关键词细分。 */
    public fun geminiHttp(
        status: Int,
        headers: Map<String, String>,
        body: String,
        facts: ProviderFacts = ProviderFacts(),
    ): ErrorObject {
        val failure = failureOf(body)
        return ErrorMapper.build(
            code = geminiCode(status, failure),
            facts = facts,
            httpStatus = status,
            providerCode = failure.status,
            retryAfterMs = retryAfterMs(headers),
            raw = body,
            requestId = header(headers, "x-request-id"),
        )
    }

    /** 流内错误对象（`{"error":{...}}`）：按 `error.status` 这个 gRPC 状态名分类。 */
    public fun geminiStreamError(payload: String, facts: ProviderFacts): ErrorObject {
        val failure = failureOf(payload)
        return ErrorMapper.build(
            code = geminiStreamCode(failure),
            facts = facts,
            providerCode = failure.status,
            raw = payload,
        )
    }

    /** Gemini `promptFeedback.blockReason` 且无 candidates（GEM-005）。 */
    public fun contentFiltered(facts: ProviderFacts): ErrorObject =
        ErrorMapper.build(code = ErrorCode.CONTENT_FILTERED, facts = facts)

    public fun parseIncomplete(facts: ProviderFacts, partialTextLength: Int): ErrorObject =
        ErrorMapper.parseIncomplete(facts, partialTextLength)

    public fun parseInvalid(facts: ProviderFacts, raw: String? = null): ErrorObject =
        ErrorMapper.parseInvalid(facts, raw)

    private fun anthropicCode(status: Int?, failure: Failure): ErrorCode = when {
        failure.type == "authentication_error" || failure.type == "permission_error" -> ErrorCode.AUTH_INVALID_KEY
        failure.type == "rate_limit_error" -> ErrorCode.RATE_LIMITED
        failure.type == "insufficient_quota" || status == 402 -> ErrorCode.AUTH_INSUFFICIENT_QUOTA
        failure.type == "invalid_request_error" && failure.mentions("prompt is too long") -> ErrorCode.CONTEXT_OVERFLOW
        failure.type == "invalid_request_error" -> ErrorCode.PARAM_INVALID
        failure.type == "overloaded_error" -> ErrorCode.SERVER_OVERLOADED
        failure.type == "api_error" -> ErrorCode.SERVER_ERROR
        failure.type == "request_too_large" -> ErrorCode.CONTEXT_OVERFLOW
        failure.type == "not_found_error" -> ErrorCode.MODEL_NOT_FOUND
        status == 401 -> ErrorCode.AUTH_INVALID_KEY
        status == 403 -> ErrorCode.AUTH_INVALID_KEY
        status == 404 -> ErrorCode.MODEL_NOT_FOUND
        status == 402 -> ErrorCode.AUTH_INSUFFICIENT_QUOTA
        status == 429 -> ErrorCode.RATE_LIMITED
        status == 500 || status == 502 || status == 503 || status == 504 -> ErrorCode.SERVER_ERROR
        status == 529 -> ErrorCode.SERVER_OVERLOADED
        status == 400 || status == 413 -> ErrorCode.PARAM_INVALID
        else -> ErrorCode.UNKNOWN_PROVIDER_ERROR
    }

    private fun geminiCode(status: Int, failure: Failure): ErrorCode = when {
        status == 400 && (failure.mentions("api_key_invalid") || failure.mentions("api key not valid")) ->
            ErrorCode.AUTH_INVALID_KEY
        status == 400 && (failure.mentions("token count") || failure.mentions("too long")) ->
            ErrorCode.CONTEXT_OVERFLOW
        status == 400 -> ErrorCode.PARAM_INVALID
        status == 403 -> ErrorCode.AUTH_INVALID_KEY
        status == 404 -> ErrorCode.MODEL_NOT_FOUND
        status == 429 -> ErrorCode.RATE_LIMITED
        status == 500 || status == 503 -> ErrorCode.SERVER_ERROR
        status == 402 || failure.mentions("billing") -> ErrorCode.AUTH_INSUFFICIENT_QUOTA
        else -> ErrorCode.UNKNOWN_PROVIDER_ERROR
    }

    private fun geminiStreamCode(failure: Failure): ErrorCode = when {
        failure.mentions("api_key_invalid") || failure.mentions("api key not valid") -> ErrorCode.AUTH_INVALID_KEY
        failure.status == "RESOURCE_EXHAUSTED" -> ErrorCode.RATE_LIMITED
        failure.status == "INVALID_ARGUMENT" &&
            (failure.mentions("token count") || failure.mentions("too long")) -> ErrorCode.CONTEXT_OVERFLOW
        failure.status == "INVALID_ARGUMENT" || failure.status == "FAILED_PRECONDITION" -> ErrorCode.PARAM_INVALID
        failure.status == "PERMISSION_DENIED" || failure.status == "UNAUTHENTICATED" -> ErrorCode.AUTH_INVALID_KEY
        failure.status == "NOT_FOUND" -> ErrorCode.MODEL_NOT_FOUND
        failure.status == "INTERNAL" || failure.status == "UNAVAILABLE" || failure.status == "DEADLINE_EXCEEDED" ->
            ErrorCode.SERVER_ERROR
        failure.mentions("billing") -> ErrorCode.AUTH_INSUFFICIENT_QUOTA
        else -> ErrorCode.UNKNOWN_PROVIDER_ERROR
    }

    /** `error.type`（Anthropic）/ `error.status`（Gemini）与错误原文。 */
    private class Failure(
        val type: String?,
        val status: String?,
        val code: String?,
        val message: String?,
    ) {

        private val haystack: String = listOfNotNull(type, status, code, message).joinToString(" ").lowercase()

        fun mentions(needle: String): Boolean = haystack.contains(needle)
    }

    private fun failureOf(body: String): Failure {
        val root = runCatching { Json.parse(body) }.getOrNull()?.asObjOrNull()
        val node = root?.field("error")?.asObjOrNull() ?: root
        return Failure(
            type = node?.field("type")?.stringOrNull(),
            status = node?.field("status")?.stringOrNull(),
            code = node?.field("code")?.let { textOf(it) },
            message = node?.field("message")?.stringOrNull(),
        )
    }

    private fun textOf(value: JsonValue): String? = when (value) {
        is JsonValue.Str -> value.value
        is JsonValue.Num -> value.raw
        is JsonValue.Bool -> value.value.toString()
        else -> null
    }

    private fun header(headers: Map<String, String>, name: String): String? =
        headers.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value

    private fun retryAfterMs(headers: Map<String, String>): Long? {
        val raw = header(headers, "retry-after")?.trim() ?: return null
        val seconds = raw.toLongOrNull() ?: return null
        return (seconds * 1000L).coerceIn(0L, MAX_RETRY_AFTER_MS)
    }
}
