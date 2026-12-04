package com.neochat.protocol.errors

import com.neochat.protocol.Json
import com.neochat.protocol.JsonValue
import com.neochat.protocol.asObjOrNull
import com.neochat.protocol.field
import com.neochat.protocol.stringOrNull

/** `error.type`（Anthropic）/ `error.status`（Gemini）与错误原文。 */
internal class Failure(
    val type: String?,
    val status: String?,
    val code: String?,
    val message: String?,
) {

    private val haystack: String = listOfNotNull(type, status, code, message).joinToString(" ").lowercase()

    fun mentions(needle: String): Boolean = haystack.contains(needle)

    companion object {

        /** 从响应体里读出 `{"error":{...}}`（Gemini 流内错误可能没有外层 error）。 */
        fun parse(body: String): Failure {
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
    }
}

/**
 * Anthropic / Gemini 各自错误码闭集的对照表（errors.md §5.3 / §5.4）。
 *
 * 与 [ProviderErrorMapper] 分开：那边只负责把 provider 响应的形状读出来，这里只做
 * 「(状态码, error.type/status) → ErrorCode」的对照，两件事的改动理由不同，放在一起会互相牵连。
 */
internal object ProviderErrorCodes {

    /**
     * Anthropic 先看 `error.type`（更具体）。errors.md §5.3 表末：type 存在但不认识时一律
     * `UNKNOWN_PROVIDER_ERROR`，不得回落到状态码（400 + 未知 type 不是「参数错误」）。
     * 只有响应体里没有 type 时才按 HTTP 状态码分类。
     */
    fun anthropic(status: Int?, failure: Failure): ErrorCode {
        if (failure.type == null) return anthropicStatus(status)
        return anthropicType(failure) ?: ErrorCode.UNKNOWN_PROVIDER_ERROR
    }

    fun gemini(status: Int, failure: Failure): ErrorCode = when {
        status == 400 -> geminiBad(failure)
        status == 403 -> ErrorCode.AUTH_INVALID_KEY
        status == 404 -> ErrorCode.MODEL_NOT_FOUND
        status == 429 -> ErrorCode.RATE_LIMITED
        status == 500 || status == 503 -> ErrorCode.SERVER_ERROR
        status == 402 || failure.mentions("billing") -> ErrorCode.AUTH_INSUFFICIENT_QUOTA
        else -> ErrorCode.UNKNOWN_PROVIDER_ERROR
    }

    fun geminiStream(failure: Failure): ErrorCode {
        val byStatus = geminiStreamStatus(failure)
        return when {
            isInvalidKey(failure) -> ErrorCode.AUTH_INVALID_KEY
            failure.status == "RESOURCE_EXHAUSTED" -> ErrorCode.RATE_LIMITED
            byStatus != null -> byStatus
            failure.mentions("billing") -> ErrorCode.AUTH_INSUFFICIENT_QUOTA
            else -> ErrorCode.UNKNOWN_PROVIDER_ERROR
        }
    }

    private fun anthropicType(failure: Failure): ErrorCode? = when {
        failure.type == "authentication_error" || failure.type == "permission_error" ->
            ErrorCode.AUTH_INVALID_KEY
        failure.type == "rate_limit_error" -> ErrorCode.RATE_LIMITED
        failure.type == "insufficient_quota" -> ErrorCode.AUTH_INSUFFICIENT_QUOTA
        failure.type == "invalid_request_error" && failure.mentions("prompt is too long") ->
            ErrorCode.CONTEXT_OVERFLOW
        failure.type == "invalid_request_error" -> ErrorCode.PARAM_INVALID
        failure.type == "overloaded_error" -> ErrorCode.SERVER_OVERLOADED
        failure.type == "api_error" -> ErrorCode.SERVER_ERROR
        failure.type == "request_too_large" -> ErrorCode.CONTEXT_OVERFLOW
        failure.type == "not_found_error" -> ErrorCode.MODEL_NOT_FOUND
        else -> null
    }

    private fun anthropicStatus(status: Int?): ErrorCode = when (status) {
        401, 403 -> ErrorCode.AUTH_INVALID_KEY
        402 -> ErrorCode.AUTH_INSUFFICIENT_QUOTA
        404 -> ErrorCode.MODEL_NOT_FOUND
        429 -> ErrorCode.RATE_LIMITED
        500, 502, 503, 504 -> ErrorCode.SERVER_ERROR
        529 -> ErrorCode.SERVER_OVERLOADED
        400, 413 -> ErrorCode.PARAM_INVALID
        else -> ErrorCode.UNKNOWN_PROVIDER_ERROR
    }

    private fun geminiBad(failure: Failure): ErrorCode = when {
        isInvalidKey(failure) -> ErrorCode.AUTH_INVALID_KEY
        failure.mentions("token count") || failure.mentions("too long") -> ErrorCode.CONTEXT_OVERFLOW
        else -> ErrorCode.PARAM_INVALID
    }

    private fun geminiStreamStatus(failure: Failure): ErrorCode? = when (failure.status) {
        "INVALID_ARGUMENT" ->
            if (failure.mentions("token count") || failure.mentions("too long")) {
                ErrorCode.CONTEXT_OVERFLOW
            } else {
                ErrorCode.PARAM_INVALID
            }
        "FAILED_PRECONDITION" -> ErrorCode.PARAM_INVALID
        "PERMISSION_DENIED", "UNAUTHENTICATED" -> ErrorCode.AUTH_INVALID_KEY
        "NOT_FOUND" -> ErrorCode.MODEL_NOT_FOUND
        "INTERNAL", "UNAVAILABLE", "DEADLINE_EXCEEDED" -> ErrorCode.SERVER_ERROR
        else -> null
    }

    private fun isInvalidKey(failure: Failure): Boolean =
        failure.mentions("api_key_invalid") || failure.mentions("api key not valid")
}
