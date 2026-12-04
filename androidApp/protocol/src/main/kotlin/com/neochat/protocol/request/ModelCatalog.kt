package com.neochat.protocol.request

import com.neochat.protocol.Json
import com.neochat.protocol.JsonValue
import com.neochat.protocol.asObjOrNull
import com.neochat.protocol.field
import com.neochat.protocol.longOrNull
import com.neochat.protocol.stringOrNull

/** 模型列表的一条记录：只放 providers.md §4 表里声明过的字段。 */
public data class ModelInfo(
    public val id: String,
    public val displayName: String? = null,
    public val contextWindow: Long? = null,
    public val maxOutput: Long? = null,
    public val methods: List<String> = emptyList(),
    public val createdAt: String? = null,
)

/**
 * 模型列表接口（providers.md §4）：Anthropic `GET {base}/models?limit=1000`、
 * Gemini `GET {base}/models?pageSize=1000`。拉取失败时的内置清单回退由上层处理，
 * 本对象只负责 URL、头与解析。
 */
public object ModelCatalog {

    private const val ANTHROPIC_MODELS: String = "/models"


    private const val GEMINI_NAME_PREFIX: String = "models/"

    public fun anthropicEndpoint(provider: AnthropicProvider): String {
        val base = provider.baseUrl.trimEnd('/')
        val path = if (base.endsWith(ANTHROPIC_MODELS)) base else base + ANTHROPIC_MODELS
        return withQuery(path, provider.extraQuery + ("limit" to "1000"))
    }

    public fun geminiEndpoint(provider: GeminiProvider): String =
        withQuery(provider.baseUrl.trimEnd('/') + ANTHROPIC_MODELS, provider.extraQuery + ("pageSize" to "1000"))

    public fun anthropicHeaders(provider: AnthropicProvider): Map<String, String> =
        mapOf(
            "Accept" to "application/json",
            "x-api-key" to provider.apiKey,
            "anthropic-version" to provider.version,
        )

    public fun geminiHeaders(provider: GeminiProvider): Map<String, String> = mapOf(
        "Accept" to "application/json",
        "x-goog-api-key" to provider.apiKey,
    )

    public fun parseAnthropic(body: String): List<ModelInfo> {
        val root = Json.parse(body).asObjOrNull() ?: return emptyList()
        return (root.field("data") as? JsonValue.Arr)?.items.orEmpty().mapNotNull { item ->
            val node = item.asObjOrNull() ?: return@mapNotNull null
            val id = node.field("id")?.stringOrNull() ?: return@mapNotNull null
            ModelInfo(
                id = id,
                displayName = node.field("display_name")?.stringOrNull(),
                createdAt = node.field("created_at")?.stringOrNull(),
            )
        }
    }

    public fun parseGemini(body: String): List<ModelInfo> {
        val root = Json.parse(body).asObjOrNull() ?: return emptyList()
        return (root.field("models") as? JsonValue.Arr)?.items.orEmpty().mapNotNull { item ->
            val node = item.asObjOrNull() ?: return@mapNotNull null
            val name = node.field("name")?.stringOrNull() ?: return@mapNotNull null
            ModelInfo(
                id = name.removePrefix(GEMINI_NAME_PREFIX),
                displayName = node.field("displayName")?.stringOrNull(),
                contextWindow = node.field("inputTokenLimit")?.longOrNull(),
                maxOutput = node.field("outputTokenLimit")?.longOrNull(),
                methods = (node.field("supportedGenerationMethods") as? JsonValue.Arr)?.items.orEmpty()
                    .mapNotNull { it.stringOrNull() },
            )
        }
    }

    private fun withQuery(base: String, params: Map<String, String>): String {
        val query = params.entries.sortedBy { it.key }.joinToString("&") { (key, value) -> "$key=$value" }
        return if (query.isEmpty()) base else "$base?$query"
    }
}
