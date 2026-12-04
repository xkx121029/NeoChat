package com.neochat.protocol.errors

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
        val failure = Failure.parse(body)
        return ErrorMapper.build(
            code = ProviderErrorCodes.anthropic(status, failure),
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
        val failure = Failure.parse(payload)
        return ErrorMapper.build(
            code = ProviderErrorCodes.anthropic(null, failure),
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
        val failure = Failure.parse(body)
        return ErrorMapper.build(
            code = ProviderErrorCodes.gemini(status, failure),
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
        val failure = Failure.parse(payload)
        return ErrorMapper.build(
            code = ProviderErrorCodes.geminiStream(failure),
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

    private fun header(headers: Map<String, String>, name: String): String? =
        headers.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value

    private fun retryAfterMs(headers: Map<String, String>): Long? {
        val raw = header(headers, "retry-after")?.trim() ?: return null
        val seconds = raw.toLongOrNull() ?: return null
        return (seconds * 1000L).coerceIn(0L, MAX_RETRY_AFTER_MS)
    }
}
