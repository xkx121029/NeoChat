package com.neochat.protocol.request

import com.neochat.protocol.Json
import com.neochat.protocol.JsonValue
import com.neochat.protocol.ProtocolTrace
import com.neochat.protocol.asObjOrNull

/** Gemini 端点配置（providers.md §1 的 gemini 分支）。key 只走 `x-goog-api-key` 头（§3.5）。 */
public data class GeminiProvider(
    public val baseUrl: String,
    public val apiKey: String,
    public val extraHeaders: Map<String, String> = emptyMap(),
    public val extraQuery: Map<String, String> = emptyMap(),
    public val extraBodyJson: String? = null,
)

/** providers.md §3.5：Gemini generateContent 请求构造（角色合并、tool 结果形状、thinkingConfig）。 */
/**
 * 与 [AnthropicChatRequestBuilder] 同理：一个 provider 一个构造器，函数多是因为字段多，
 * 不是职责多。抑制范围仅此对象。
 */
@Suppress("TooManyFunctions")
public object GeminiChatRequestBuilder {

    private const val STREAM_SUFFIX: String = ":streamGenerateContent"
    private val AUTH_HEADER_NAMES: List<String> = listOf("x-goog-api-key", "authorization", "api-key")

    /** query 顺序固定：先 `alt=sse`，再按 key 字典序追加 `extra_query`；同名以 `extra_query` 为准。 */
    public fun endpoint(provider: GeminiProvider, model: String, trace: ProtocolTrace? = null): String {
        val trimmed = provider.baseUrl.trimEnd('/')
        val path = if (trimmed.contains(STREAM_SUFFIX)) trimmed else "$trimmed/models/$model$STREAM_SUFFIX"
        val params = LinkedHashMap<String, String>()
        params["alt"] = "sse"
        provider.extraQuery.entries.sortedBy { it.key }.forEach { (key, value) ->
            if (params.containsKey(key)) trace?.count("query_override")
            params[key] = value
        }
        val query = params.entries.joinToString("&") { (key, value) -> "$key=$value" }
        return "$path?$query"
    }

    public fun headers(provider: GeminiProvider): Map<String, String> {
        val headers = LinkedHashMap<String, String>()
        headers["Content-Type"] = "application/json"
        headers["Accept"] = "text/event-stream"
        val overridesAuth = provider.extraHeaders.keys.any { name -> AUTH_HEADER_NAMES.any { it.equals(name, true) } }
        if (!overridesAuth) headers["x-goog-api-key"] = provider.apiKey
        provider.extraHeaders.forEach { (key, value) -> headers[key] = value }
        return headers
    }

    public fun build(
        request: ChatRequest,
        provider: GeminiProvider,
        attachment: (String) -> AttachmentBytes = { error("unexpected image part") },
        trace: ProtocolTrace? = null,
    ): ProviderRequest = ProviderRequest(
        spec = HttpRequestSpec(
            url = endpoint(provider, request.model, trace),
            headers = headers(provider),
            body = Json.write(body(request, provider, attachment)).toByteArray(Charsets.UTF_8),
        ),
    )

    public fun body(
        request: ChatRequest,
        provider: GeminiProvider,
        attachment: (String) -> AttachmentBytes = { error("unexpected image part") },
    ): JsonValue.Obj {
        val fields = LinkedHashMap<String, JsonValue>()
        fields["contents"] = JsonValue.Arr(contents(request, attachment))
        systemText(request)?.let { text ->
            fields["systemInstruction"] = Json.obj(
                "parts" to JsonValue.Arr(listOf(Json.obj("text" to JsonValue.Str(text)))),
            )
        }
        if (request.tools.isNotEmpty()) {
            fields["tools"] = JsonValue.Arr(
                listOf(
                    Json.obj(
                        "functionDeclarations" to JsonValue.Arr(request.tools.map { declaration(it) }),
                    ),
                ),
            )
            toolConfigJson(request.toolChoice)?.let { fields["toolConfig"] = it }
        }
        generationConfig(request)?.let { fields["generationConfig"] = it }
        thinkingConfig(request.reasoning)?.let { fields["thinkingConfig"] = it }
        mergeExtraBody(fields, provider.extraBodyJson)
        return JsonValue.Obj(fields)
    }

    /**
     * 角色映射 `user`→`user`、`assistant`→`model`，并合并连续同角色消息（Gemini 要求交替）。
     * system 走 `systemInstruction`，不占 contents 的位置。
     */
    private fun contents(request: ChatRequest, attachment: (String) -> AttachmentBytes): List<JsonValue> {
        val merged = ArrayList<Pair<String, MutableList<JsonValue>>>()
        val callNames = HashMap<String, String>()
        request.messages.forEach { message ->
            message.parts.filterIsInstance<MessagePart.ToolCall>().forEach { callNames[it.id] = it.name }
        }
        fun push(role: String, parts: List<JsonValue>) {
            if (parts.isEmpty()) return
            val last = merged.lastOrNull()
            if (last != null && last.first == role) last.second.addAll(parts) else merged.add(role to ArrayList(parts))
        }
        for (message in request.messages) {
            when (message.role) {
                ChatRole.SYSTEM -> Unit
                ChatRole.ASSISTANT -> push("model", message.parts.flatMap { assistantParts(it) })
                ChatRole.TOOL -> push("user", toolResponseParts(message, callNames))
                ChatRole.USER -> push("user", message.parts.mapNotNull { contentPart(it, attachment) })
            }
        }
        return merged.map { (role, parts) ->
            Json.obj("role" to JsonValue.Str(role), "parts" to JsonValue.Arr(parts))
        }
    }

    private fun assistantParts(part: MessagePart): List<JsonValue> = when (part) {
        is MessagePart.Text -> if (part.text.isEmpty()) {
            emptyList()
        } else {
            listOf(Json.obj("text" to JsonValue.Str(part.text)))
        }
        is MessagePart.ToolCall -> listOf(
            Json.obj(
                "functionCall" to Json.obj(
                    "name" to JsonValue.Str(part.name),
                    "args" to parseJson(part.argsJson),
                ),
            ),
        )
        else -> emptyList()
    }

    private fun contentPart(part: MessagePart, attachment: (String) -> AttachmentBytes): JsonValue? = when (part) {
        is MessagePart.Text -> if (part.text.isEmpty()) null else Json.obj("text" to JsonValue.Str(part.text))
        is MessagePart.Image -> {
            val bytes = attachment(part.dataRef)
            Json.obj(
                "inlineData" to Json.obj(
                    "mimeType" to JsonValue.Str(bytes.mime),
                    "data" to JsonValue.Str(bytes.base64),
                ),
            )
        }
        else -> null
    }

    /** `functionResponse.response` 必须是对象：字符串结果要包成 `{"result": "..."}`（providers.md §3.5）。 */
    private fun toolResponseParts(message: ChatMessage, callNames: Map<String, String>): List<JsonValue> {
        val name = message.toolCallId?.let { callNames[it] } ?: ""
        return message.parts.filterIsInstance<MessagePart.ToolResult>().map { result ->
            val parsed = runCatching { Json.parse(result.resultJson) }.getOrNull()
            val response = if (parsed is JsonValue.Obj) {
                parsed
            } else {
                Json.obj("result" to (parsed ?: JsonValue.Str(result.resultJson)))
            }
            Json.obj(
                "functionResponse" to Json.obj(
                    "name" to JsonValue.Str(name),
                    "response" to response,
                ),
            )
        }
    }

    private fun generationConfig(request: ChatRequest): JsonValue? {
        val fields = LinkedHashMap<String, JsonValue>()
        val sampling = request.sampling
        sampling.temperature?.let { fields["temperature"] = num(it) }
        sampling.topP?.let { fields["topP"] = num(it) }
        sampling.maxOutputTokens?.let { fields["maxOutputTokens"] = JsonValue.Num(it.toString()) }
        sampling.stop?.takeIf { it.isNotEmpty() }?.let { stop ->
            fields["stopSequences"] = JsonValue.Arr(stop.map { value -> JsonValue.Str(value) })
        }
        sampling.seed?.let { fields["seed"] = JsonValue.Num(it.toString()) }
        sampling.frequencyPenalty?.let { fields["frequencyPenalty"] = num(it) }
        sampling.presencePenalty?.let { fields["presencePenalty"] = num(it) }
        when (val format = request.responseFormat) {
            null, ResponseFormat.Text -> Unit
            ResponseFormat.JsonObject -> fields["responseMimeType"] = JsonValue.Str("application/json")
            is ResponseFormat.JsonSchema -> {
                fields["responseMimeType"] = JsonValue.Str("application/json")
                fields["responseSchema"] = parseJson(format.schemaJson)
            }
        }
        return if (fields.isEmpty()) null else JsonValue.Obj(fields)
    }

    private fun thinkingConfig(reasoning: Reasoning?): JsonValue? {
        if (reasoning == null || reasoning.mode == "off") return null
        val budget = when (reasoning.mode) {
            "effort" -> EFFORT_BUDGETS[reasoning.effort]
            "budget" -> reasoning.budgetTokens?.toLong()
            else -> null
        } ?: return null
        return Json.obj("thinkingBudget" to JsonValue.Num(budget.toString()))
    }

    private fun declaration(tool: ToolSpec): JsonValue = Json.obj(
        "name" to JsonValue.Str(tool.name),
        "description" to JsonValue.Str(tool.description),
        "parameters" to parseJson(tool.parametersJson),
    )

    private fun toolConfigJson(choice: ToolChoice?): JsonValue? {
        val config = when (choice) {
            null, ToolChoice.Auto -> Json.obj("mode" to JsonValue.Str("AUTO"))
            ToolChoice.None -> Json.obj("mode" to JsonValue.Str("NONE"))
            ToolChoice.Required -> Json.obj("mode" to JsonValue.Str("ANY"))
            is ToolChoice.Named -> Json.obj(
                "mode" to JsonValue.Str("ANY"),
                "allowedFunctionNames" to JsonValue.Arr(listOf(JsonValue.Str(choice.name))),
            )
        }
        return Json.obj("functionCallingConfig" to config)
    }

    private fun systemText(request: ChatRequest): String? {
        val parts = ArrayList<String>()
        request.system?.takeIf { it.isNotBlank() }?.let { parts.add(it) }
        request.messages.filter { it.role == ChatRole.SYSTEM }.forEach { message ->
            message.parts.filterIsInstance<MessagePart.Text>().joinToString("") { it.text }
                .takeIf { it.isNotEmpty() }
                ?.let { parts.add(it) }
        }
        return if (parts.isEmpty()) null else parts.joinToString("\n\n")
    }

    private fun mergeExtraBody(fields: MutableMap<String, JsonValue>, extraBodyJson: String?) {
        val parsed = extraBodyJson?.let { runCatching { Json.parse(it) }.getOrNull() }?.asObjOrNull() ?: return
        parsed.fields.forEach { (key, value) -> fields[key] = value }
    }

    private fun parseJson(text: String): JsonValue =
        runCatching { Json.parse(text) }.getOrElse { JsonValue.Str(text) }

    private fun num(value: Double): JsonValue {
        val integral = value == Math.floor(value) && !value.isInfinite()
        return JsonValue.Num(if (integral) value.toLong().toString() else value.toString())
    }

    /** providers.md §3.1：effort → thinkingBudget（与 Anthropic 的 effort→budget 同表）。 */
    private val EFFORT_BUDGETS: Map<String?, Long> = mapOf("low" to 1024L, "medium" to 4096L, "high" to 16384L)
}
