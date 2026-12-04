package com.neochat.protocol.request

import com.neochat.protocol.Json
import com.neochat.protocol.JsonValue
import com.neochat.protocol.NoticeCode
import com.neochat.protocol.asObjOrNull

/** Anthropic 端点配置（providers.md §1 的 anthropic 分支）。 */
public data class AnthropicProvider(
    public val baseUrl: String,
    public val apiKey: String,
    public val version: String = "2023-06-01",
    public val betas: List<String> = emptyList(),
    public val extraHeaders: Map<String, String> = emptyMap(),
    public val extraQuery: Map<String, String> = emptyMap(),
    public val extraBodyJson: String? = null,
    /** 用户没设 `max_output_tokens` 时的兜底：Anthropic 的 `max_tokens` 必填（providers.md §3.4）。 */
    public val defaultMaxOutputTokens: Int = 4096,
    /** 模型名窗口上限，用于把 thinking budget 压到 80%。 */
    public val modelMaxOutputTokens: Int? = null,
)

/** providers.md §3.4：Anthropic Messages 请求构造。 */
/**
 * 每个 provider 字段一个 setter（endpoint/headers/body/thinking/工具块…），构造器是它的唯一职责；
 * 拆成多个对象需要额外传递构建中间态，反而增加出错面。抑制范围仅此对象。
 */
@Suppress("TooManyFunctions")
public object AnthropicChatRequestBuilder {

    private const val MESSAGES_SUFFIX: String = "/messages"
    private val AUTH_HEADER_NAMES: List<String> = listOf("x-api-key", "authorization", "api-key")

    public fun endpoint(provider: AnthropicProvider): String {
        val trimmed = provider.baseUrl.trimEnd('/')
        val base = if (trimmed.endsWith(MESSAGES_SUFFIX)) trimmed else trimmed + MESSAGES_SUFFIX
        if (provider.extraQuery.isEmpty()) return base
        val query = provider.extraQuery.entries
            .sortedBy { it.key }
            .joinToString("&") { (key, value) -> "$key=$value" }
        return "$base?$query"
    }

    public fun headers(provider: AnthropicProvider): Map<String, String> {
        val headers = LinkedHashMap<String, String>()
        headers["Content-Type"] = "application/json"
        headers["Accept"] = "text/event-stream"
        headers["anthropic-version"] = provider.version
        if (provider.betas.isNotEmpty()) headers["anthropic-beta"] = provider.betas.joinToString(",")
        val overridesAuth = provider.extraHeaders.keys.any { name -> AUTH_HEADER_NAMES.any { it.equals(name, true) } }
        if (!overridesAuth) headers["x-api-key"] = provider.apiKey
        provider.extraHeaders.forEach { (key, value) -> headers[key] = value }
        return headers
    }

    public fun build(
        request: ChatRequest,
        provider: AnthropicProvider,
        attachment: (String) -> AttachmentBytes = { error("unexpected image part") },
    ): ProviderRequest = ProviderRequest(
        spec = HttpRequestSpec(
            url = endpoint(provider),
            headers = headers(provider),
            body = Json.write(body(request, provider, attachment)).toByteArray(Charsets.UTF_8),
        ),
        notices = notices(request, provider),
    )

    public fun body(
        request: ChatRequest,
        provider: AnthropicProvider,
        attachment: (String) -> AttachmentBytes = { error("unexpected image part") },
    ): JsonValue.Obj {
        val fields = LinkedHashMap<String, JsonValue>()
        val thinking = thinkingJson(request.reasoning, provider)
        fields["model"] = JsonValue.Str(request.model)
        fields["max_tokens"] = JsonValue.Num(maxTokens(request, provider).toString())
        systemText(request)?.let { fields["system"] = JsonValue.Str(it) }
        fields["messages"] = JsonValue.Arr(messages(request, attachment))
        fields["stream"] = JsonValue.Bool(true)
        if (request.tools.isNotEmpty()) {
            fields["tools"] = JsonValue.Arr(request.tools.map { toolJson(it) })
            toolChoiceJson(request.toolChoice)?.let { fields["tool_choice"] = it }
        }
        if (thinking != null) {
            fields["thinking"] = thinking
            fields["temperature"] = num(THINKING_TEMPERATURE)
        } else {
            samplingJson(request.sampling).forEach { (key, value) -> fields[key] = value }
        }
        mergeExtraBody(fields, provider.extraBodyJson)
        return JsonValue.Obj(fields)
    }

    /**
     * thinking 与采样参数互斥：强制 `temperature=1`、不发 `top_p`，并把被改写的字段
     * 报成 `provider_downgraded`（providers.md §3.4）。没有用户值被改写时不发提示。
     */
    private fun notices(request: ChatRequest, provider: AnthropicProvider): List<RequestNotice> {
        if (thinkingJson(request.reasoning, provider) == null) return emptyList()
        val dropped = ArrayList<String>()
        request.sampling.temperature?.let { if (it != THINKING_TEMPERATURE) dropped.add("temperature") }
        if (request.sampling.topP != null) dropped.add("top_p")
        if (dropped.isEmpty()) return emptyList()
        return listOf(
            RequestNotice(
                code = NoticeCode.PROVIDER_DOWNGRADED,
                params = sortedMapOf("dropped" to dropped, "reason" to listOf("thinking")),
            ),
        )
    }

    private fun maxTokens(request: ChatRequest, provider: AnthropicProvider): Int =
        request.sampling.maxOutputTokens ?: provider.defaultMaxOutputTokens

    private fun systemText(request: ChatRequest): String? {
        val parts = ArrayList<String>()
        request.system?.takeIf { it.isNotBlank() }?.let { parts.add(it) }
        request.messages.filter { it.role == ChatRole.SYSTEM }
            .forEach { message -> textOf(message.parts).takeIf { it.isNotEmpty() }?.let { parts.add(it) } }
        return if (parts.isEmpty()) null else parts.joinToString("\n\n")
    }

    /**
     * 连续多个 `role:"tool"` MUST 合并成一条 user 消息的多个 tool_result 块（providers.md §3.4），
     * 否则 Anthropic 会把它当成交错对话而 400。
     */
    private fun messages(request: ChatRequest, attachment: (String) -> AttachmentBytes): List<JsonValue> {
        val out = ArrayList<JsonValue>()
        val pendingToolResults = ArrayList<JsonValue>()
        fun flushToolResults() {
            if (pendingToolResults.isEmpty()) return
            out.add(
                Json.obj("role" to JsonValue.Str("user"), "content" to JsonValue.Arr(ArrayList(pendingToolResults))),
            )
            pendingToolResults.clear()
        }
        for (message in request.messages) {
            if (message.role == ChatRole.TOOL) {
                pendingToolResults.addAll(toolResultBlocks(message))
                continue
            }
            flushToolResults()
            appendMessage(message, attachment, out)
        }
        flushToolResults()
        return out
    }

    /** 系统消息不进请求体；分块为空的消息也不产生空 content（providers.md §3.4）。 */
    private fun appendMessage(
        message: ChatMessage,
        attachment: (String) -> AttachmentBytes,
        out: ArrayList<JsonValue>,
    ) {
        if (message.role == ChatRole.SYSTEM) return
        val blocks = when (message.role) {
            ChatRole.ASSISTANT -> assistantBlocks(message)
            else -> contentBlocks(message.parts, attachment)
        }
        if (blocks.isEmpty()) return
        val role = if (message.role == ChatRole.ASSISTANT) "assistant" else "user"
        out.add(Json.obj("role" to JsonValue.Str(role), "content" to JsonValue.Arr(blocks)))
    }

    private fun assistantBlocks(message: ChatMessage): List<JsonValue> {
        val blocks = ArrayList<JsonValue>()
        for (part in message.parts) {
            when (part) {
                is MessagePart.Text -> if (part.text.isNotEmpty()) {
                    blocks.add(Json.obj("type" to JsonValue.Str("text"), "text" to JsonValue.Str(part.text)))
                }
                is MessagePart.ToolCall -> blocks.add(
                    Json.obj(
                        "type" to JsonValue.Str("tool_use"),
                        "id" to JsonValue.Str(part.id),
                        "name" to JsonValue.Str(part.name),
                        "input" to parseJson(part.argsJson),
                    ),
                )
                else -> Unit
            }
        }
        return blocks
    }

    private fun contentBlocks(parts: List<MessagePart>, attachment: (String) -> AttachmentBytes): List<JsonValue> {
        val blocks = ArrayList<JsonValue>()
        for (part in parts) {
            when (part) {
                is MessagePart.Text -> if (part.text.isNotEmpty()) {
                    blocks.add(Json.obj("type" to JsonValue.Str("text"), "text" to JsonValue.Str(part.text)))
                }
                is MessagePart.Image -> {
                    val bytes = attachment(part.dataRef)
                    blocks.add(
                        Json.obj(
                            "type" to JsonValue.Str("image"),
                            "source" to Json.obj(
                                "type" to JsonValue.Str("base64"),
                                "media_type" to JsonValue.Str(bytes.mime),
                                "data" to JsonValue.Str(bytes.base64),
                            ),
                        ),
                    )
                }
                else -> Unit
            }
        }
        return blocks
    }

    private fun toolResultBlocks(message: ChatMessage): List<JsonValue> {
        val id = message.toolCallId ?: ""
        return message.parts.filterIsInstance<MessagePart.ToolResult>().map { result ->
            Json.obj(
                "type" to JsonValue.Str("tool_result"),
                "tool_use_id" to JsonValue.Str(id),
                "content" to JsonValue.Str(result.resultJson),
            )
        }
    }

    private fun samplingJson(sampling: Sampling): Map<String, JsonValue> {
        val fields = LinkedHashMap<String, JsonValue>()
        sampling.temperature?.let { fields["temperature"] = num(it) }
        if (sampling.temperature == null) sampling.topP?.let { fields["top_p"] = num(it) }
        sampling.stop?.let { stops ->
            if (stops.isNotEmpty()) fields["stop_sequences"] = JsonValue.Arr(stops.map { JsonValue.Str(it) })
        }
        return fields
    }

    private fun thinkingJson(reasoning: Reasoning?, provider: AnthropicProvider): JsonValue? {
        if (reasoning == null || reasoning.mode == "off") return null
        val requested = when (reasoning.mode) {
            "effort" -> EFFORT_BUDGETS[reasoning.effort]
            "budget" -> reasoning.budgetTokens?.toLong()
            else -> null
        } ?: return null
        val cap = provider.modelMaxOutputTokens?.let { (it * 0.8).toInt() }
        val budget = if (cap != null) minOf(requested, cap.toLong()) else requested
        return Json.obj(
            "type" to JsonValue.Str("enabled"),
            "budget_tokens" to JsonValue.Num(budget.toString()),
        )
    }

    private fun toolJson(tool: ToolSpec): JsonValue = Json.obj(
        "name" to JsonValue.Str(tool.name),
        "description" to JsonValue.Str(tool.description),
        "input_schema" to parseJson(tool.parametersJson),
    )

    private fun toolChoiceJson(choice: ToolChoice?): JsonValue? = when (choice) {
        null, ToolChoice.None -> null
        ToolChoice.Auto -> Json.obj("type" to JsonValue.Str("auto"))
        ToolChoice.Required -> Json.obj("type" to JsonValue.Str("any"))
        is ToolChoice.Named -> Json.obj("type" to JsonValue.Str("tool"), "name" to JsonValue.Str(choice.name))
    }

    private fun mergeExtraBody(fields: MutableMap<String, JsonValue>, extraBodyJson: String?) {
        val parsed = extraBodyJson?.let { runCatching { Json.parse(it) }.getOrNull() }?.asObjOrNull() ?: return
        parsed.fields.forEach { (key, value) -> fields[key] = value }
    }

    private fun textOf(parts: List<MessagePart>): String =
        parts.filterIsInstance<MessagePart.Text>().joinToString("") { it.text }

    private fun parseJson(text: String): JsonValue =
        runCatching { Json.parse(text) }.getOrElse { JsonValue.Str(text) }

    /** 数字字面量规范化：整数不写成 `1.0`，保证双端请求 SHA-256 一致。 */
    private fun num(value: Double): JsonValue {
        val integral = value == Math.floor(value) && !value.isInfinite()
        return JsonValue.Num(if (integral) value.toLong().toString() else value.toString())
    }

    private const val THINKING_TEMPERATURE: Double = 1.0

    /** providers.md §3.4：effort → budget_tokens。 */
    private val EFFORT_BUDGETS: Map<String?, Long> = mapOf("low" to 1024L, "medium" to 4096L, "high" to 16384L)
}
