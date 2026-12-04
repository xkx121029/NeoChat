package com.neochat.protocol.errors

import com.neochat.protocol.JsonValue
import java.security.SecureRandom

/** errors.md §1 阶段闭集。 */
public enum class ErrorStage(public val wire: String) {
    CONFIG("config"),
    RESOLVE("resolve"),
    CONNECT("connect"),
    SEND("send"),
    FIRST_BYTE("first_byte"),
    STREAM_READ("stream_read"),
    PARSE("parse"),
    PROVIDER("provider"),
    TOOL("tool"),
    PERSIST("persist"),
    CRYPTO("crypto"),
    LOCAL("local"),
}

/** errors.md §3 中本里程碑可达的错误码（Anthropic/Gemini 专属分支由 M2 补齐）。 */
public enum class ErrorCode(public val wire: String) {
    AUTH_INVALID_KEY("AUTH_INVALID_KEY"),
    AUTH_INSUFFICIENT_QUOTA("AUTH_INSUFFICIENT_QUOTA"),
    RATE_LIMITED("RATE_LIMITED"),
    MODEL_NOT_FOUND("MODEL_NOT_FOUND"),
    PARAM_INVALID("PARAM_INVALID"),
    CONTEXT_OVERFLOW("CONTEXT_OVERFLOW"),
    CONTENT_FILTERED("CONTENT_FILTERED"),
    SERVER_ERROR("SERVER_ERROR"),
    SERVER_OVERLOADED("SERVER_OVERLOADED"),
    ENDPOINT_NOT_FOUND("ENDPOINT_NOT_FOUND"),
    UNKNOWN_PROVIDER_ERROR("UNKNOWN_PROVIDER_ERROR"),
    NET_CONNECTION_RESET("NET_CONNECTION_RESET"),
    NET_READ_TIMEOUT("NET_READ_TIMEOUT"),
    FIRST_BYTE_TIMEOUT("FIRST_BYTE_TIMEOUT"),
    PARSE_SSE_INVALID("PARSE_SSE_INVALID"),
    PARSE_INCOMPLETE("PARSE_INCOMPLETE"),
    PARSE_EVENT_TOO_LARGE("PARSE_EVENT_TOO_LARGE"),
    INTERNAL("INTERNAL"),
}

/** errors.md §4 操作：`a` 加上该操作自己的参数。 */
public data class ErrorAction(public val a: String, public val params: Map<String, JsonValue> = emptyMap()) {

    public fun toJson(): JsonValue {
        val fields = LinkedHashMap<String, JsonValue>()
        fields["a"] = JsonValue.Str(a)
        params.forEach { (key, value) -> fields[key] = value }
        return JsonValue.Obj(fields)
    }
}

/** provider 侧事实，决定 `top_up` / `view_service_status` 这类依赖配置的 action 是否出现。 */
public data class ProviderFacts(
    public val provider: String? = null,
    public val model: String? = null,
    public val billingUrl: String? = null,
    public val statusUrl: String? = null,
)

/** 线格式即 StreamEvent.failed.error（errors.md §2）。 */
public data class ErrorObject(
    public val code: ErrorCode,
    public val stage: ErrorStage,
    public val retryable: Boolean,
    public val titleKey: String,
    public val causes: List<String>,
    public val actions: List<ErrorAction>,
    public val traceId: String,
    public val params: Map<String, JsonValue> = emptyMap(),
    public val provider: String? = null,
    public val model: String? = null,
    public val httpStatus: Int? = null,
    public val providerCode: String? = null,
    public val retryAfterMs: Long? = null,
    public val raw: String? = null,
    public val requestId: String? = null,
) {

    public fun toJson(): JsonValue.Obj {
        val fields = LinkedHashMap<String, JsonValue>()
        fields["code"] = JsonValue.Str(code.wire)
        fields["stage"] = JsonValue.Str(stage.wire)
        provider?.let { fields["provider"] = JsonValue.Str(it) }
        model?.let { fields["model"] = JsonValue.Str(it) }
        httpStatus?.let { fields["http_status"] = JsonValue.Num(it.toString()) }
        providerCode?.let { fields["provider_code"] = JsonValue.Str(it) }
        fields["retryable"] = JsonValue.Bool(retryable)
        retryAfterMs?.let { fields["retry_after_ms"] = JsonValue.Num(it.toString()) }
        fields["title_key"] = JsonValue.Str(titleKey)
        fields["params"] = JsonValue.Obj(params.toSortedMap())
        fields["causes"] = JsonValue.Arr(causes.map { JsonValue.Str(it) })
        fields["actions"] = JsonValue.Arr(actions.map { it.toJson() })
        raw?.let { fields["raw"] = JsonValue.Str(it) }
        requestId?.let { fields["request_id"] = JsonValue.Str(it) }
        fields["trace_id"] = JsonValue.Str(traceId)
        return JsonValue.Obj(fields)
    }
}

/** errors.md §3 的 code → (stage, retryable, causes, actions) 映射表。 */
public object ErrorCatalog {

    public data class Definition(
        public val stage: ErrorStage,
        public val retryable: Boolean,
        public val causes: List<String>,
        public val actions: List<ErrorAction>,
    )

    /** 一个 code 的固定形状；只有 actions 会随 provider 事实增删，见 [adjustActions]。 */
    private class Shape(
        val stage: ErrorStage,
        val retryable: Boolean,
        val causes: List<String>,
        val actions: List<ErrorAction>,
    )

    private val SHAPES: Map<ErrorCode, Shape> = mapOf(
        ErrorCode.AUTH_INVALID_KEY to Shape(
            ErrorStage.PROVIDER, false, listOf("revoked", "wrong_endpoint", "truncated_paste"),
            listOf(
                ErrorAction("edit_provider", mapOf("focus" to JsonValue.Str("key"))),
                ErrorAction("check_base_url"),
                ErrorAction("copy_diagnostics"),
            ),
        ),
        ErrorCode.AUTH_INSUFFICIENT_QUOTA to Shape(
            ErrorStage.PROVIDER, false, listOf("balance", "free_tier", "org_quota"),
            listOf(ErrorAction("top_up"), ErrorAction("switch_model"), ErrorAction("manage_keys")),
        ),
        ErrorCode.RATE_LIMITED to Shape(
            ErrorStage.PROVIDER, true, listOf("rpm", "concurrency", "daily_quota"),
            listOf(
                ErrorAction("retry_after", mapOf("ms" to JsonValue.Num("0"))),
                ErrorAction("edit_provider"),
                ErrorAction("manage_keys"),
            ),
        ),
        ErrorCode.MODEL_NOT_FOUND to Shape(
            ErrorStage.PROVIDER, false, listOf("retired", "typo", "endpoint_lacks_model"),
            listOf(ErrorAction("refresh_models"), ErrorAction("edit_provider")),
        ),
        ErrorCode.PARAM_INVALID to Shape(
            ErrorStage.PROVIDER, false, listOf("unsupported", "out_of_range", "mixed"),
            listOf(ErrorAction("view_raw"), ErrorAction("edit_provider"), ErrorAction("switch_model")),
        ),
        ErrorCode.CONTEXT_OVERFLOW to Shape(
            ErrorStage.PROVIDER, false, listOf("history", "attachment", "window"),
            listOf(ErrorAction("reduce_context"), ErrorAction("switch_model"), ErrorAction("edit_provider")),
        ),
        ErrorCode.CONTENT_FILTERED to Shape(
            ErrorStage.PROVIDER, false, listOf("input", "output", "region"),
            listOf(ErrorAction("retry"), ErrorAction("switch_model")),
        ),
        ErrorCode.SERVER_ERROR to Shape(
            ErrorStage.PROVIDER, true, listOf("fault", "restart", "region"),
            listOf(ErrorAction("retry"), ErrorAction("switch_model"), ErrorAction("view_service_status")),
        ),
        ErrorCode.SERVER_OVERLOADED to Shape(
            ErrorStage.PROVIDER, true, listOf("queue", "degraded", "capacity"),
            listOf(
                ErrorAction("retry_after", mapOf("ms" to JsonValue.Num("0"))),
                ErrorAction("switch_model"),
            ),
        ),
        ErrorCode.ENDPOINT_NOT_FOUND to Shape(
            ErrorStage.PROVIDER, false, listOf("v1", "protocol", "path"),
            listOf(
                ErrorAction("check_base_url"),
                ErrorAction("edit_provider"),
                ErrorAction("open_docs", mapOf("topic" to JsonValue.Str("base_url"))),
            ),
        ),
        ErrorCode.UNKNOWN_PROVIDER_ERROR to Shape(
            ErrorStage.PROVIDER, false, listOf("format", "proxy", "relay"),
            listOf(ErrorAction("view_raw"), ErrorAction("copy_diagnostics"), ErrorAction("switch_model")),
        ),
        ErrorCode.NET_CONNECTION_RESET to Shape(
            ErrorStage.STREAM_READ, true, listOf("switch", "proxy", "server"),
            listOf(ErrorAction("retry"), ErrorAction("check_proxy")),
        ),
        ErrorCode.NET_READ_TIMEOUT to Shape(
            ErrorStage.STREAM_READ, true, listOf("queue", "buffer", "large"),
            listOf(ErrorAction("retry"), ErrorAction("switch_model"), ErrorAction("check_proxy")),
        ),
        ErrorCode.FIRST_BYTE_TIMEOUT to Shape(
            ErrorStage.FIRST_BYTE, true, listOf("queue", "buffer", "large"),
            listOf(ErrorAction("retry"), ErrorAction("switch_model"), ErrorAction("check_proxy")),
        ),
        ErrorCode.PARSE_SSE_INVALID to Shape(
            ErrorStage.PARSE, false, listOf("non_stream", "html_page", "json_error"),
            listOf(ErrorAction("check_base_url"), ErrorAction("check_proxy"), ErrorAction("view_raw")),
        ),
        ErrorCode.PARSE_INCOMPLETE to Shape(
            ErrorStage.PARSE, true, listOf("network", "server", "proxy"),
            listOf(ErrorAction("retry"), ErrorAction("check_proxy")),
        ),
        ErrorCode.PARSE_EVENT_TOO_LARGE to Shape(
            ErrorStage.PARSE, false, listOf("huge", "duplicated"),
            listOf(ErrorAction("check_base_url"), ErrorAction("view_raw")),
        ),
        ErrorCode.INTERNAL to Shape(
            ErrorStage.LOCAL, false, listOf("defect", "state"),
            listOf(ErrorAction("copy_diagnostics"), ErrorAction("retry")),
        ),
    )

    public fun define(code: ErrorCode, facts: ProviderFacts): Definition {
        val shape = requireNotNull(SHAPES[code]) { "no error definition for ${code.wire}" }
        val prefix = "errors.${code.wire}"
        return Definition(
            stage = shape.stage,
            retryable = shape.retryable,
            causes = shape.causes.map { "$prefix.cause.$it" },
            actions = adjustActions(code, shape.actions, facts),
        )
    }

    /** 两个 action 只在 provider 报了对应 URL 时才出现（errors.md §3 的可见性规则）。 */
    private fun adjustActions(code: ErrorCode, actions: List<ErrorAction>, facts: ProviderFacts): List<ErrorAction> =
        when (code) {
            ErrorCode.AUTH_INSUFFICIENT_QUOTA ->
                if (facts.billingUrl != null) actions else actions.filter { it.a != "top_up" }
            ErrorCode.SERVER_ERROR ->
                if (facts.statusUrl != null) actions else actions.filter { it.a != "view_service_status" }
            else -> actions
        }
}

/** trace_id：UUIDv7（时间有序），非确定性字段，不参与 conformance 字节比对。 */
public object TraceIds {

    private val random = SecureRandom()

    /** 36 字符形态里插入连接符的下标（UUID 的 8-4-4-4-12 分节）。 */
    private val DASH_POSITIONS: Set<Int> = setOf(4, 6, 8, 10)

    public fun newId(nowMs: Long = System.currentTimeMillis()): String {
        val bytes = ByteArray(16)
        random.nextBytes(bytes)
        bytes[0] = ((nowMs ushr 40) and 0xFF).toByte()
        bytes[1] = ((nowMs ushr 32) and 0xFF).toByte()
        bytes[2] = ((nowMs ushr 24) and 0xFF).toByte()
        bytes[3] = ((nowMs ushr 16) and 0xFF).toByte()
        bytes[4] = ((nowMs ushr 8) and 0xFF).toByte()
        bytes[5] = (nowMs and 0xFF).toByte()
        bytes[6] = ((bytes[6].toInt() and 0x0F) or 0x70).toByte()
        bytes[8] = ((bytes[8].toInt() and 0x3F) or 0x80).toByte()
        val hex = StringBuilder(36)
        for (i in 0 until 16) {
            if (i in DASH_POSITIONS) hex.append('-')
            hex.append(((bytes[i].toInt() shr 4) and 0x0F).toString(16))
            hex.append((bytes[i].toInt() and 0x0F).toString(16))
        }
        return hex.toString()
    }
}
