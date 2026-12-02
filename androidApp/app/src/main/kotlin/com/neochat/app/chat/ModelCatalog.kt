package com.neochat.app.chat

import com.neochat.protocol.Json
import com.neochat.protocol.JsonValue
import com.neochat.protocol.field
import com.neochat.protocol.stringOrNull
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** 模型清单的来源：端点真实返回，还是内置回退表。 */
public enum class ModelListSource { BUILTIN, REMOTE }

/** 模型选择器要画的一份清单。`failed` 为真时界面要说明"已回退内置清单"。 */
public data class ModelListState(
    public val loading: Boolean = false,
    public val models: List<String> = emptyList(),
    public val source: ModelListSource = ModelListSource.BUILTIN,
    public val failed: Boolean = false,
)

/**
 * `GET {baseUrl}/models` 的取数口。失败、超时、返回空清单都回退到内置表，
 * 界面据此仍能选模型，并且可以手动输入任意 id。
 */
public class ModelCatalog(
    private val transport: (baseUrl: String, apiKey: String) -> String = { baseUrl, apiKey ->
        fetchModels(baseUrl, apiKey)
    },
) {

    public suspend fun load(baseUrl: String, apiKey: String): ModelListState = withContext(Dispatchers.IO) {
        if (baseUrl.isBlank()) return@withContext builtin(failed = false)
        val body = runCatching { transport(baseUrl, apiKey) }.getOrElse { return@withContext builtin(failed = true) }
        val ids = parseModelIds(body)
        if (ids.isEmpty()) return@withContext builtin(failed = true)
        ModelListState(models = merge(ids), source = ModelListSource.REMOTE)
    }

    /** spec/providers.md §4 的合并策略：远端列表 ∪ 内置清单，同名以远端为准（顺序也以远端为准）。 */
    private fun merge(remote: List<String>): List<String> = (remote + BUILTIN_MODELS).distinct()

    private fun builtin(failed: Boolean): ModelListState =
        ModelListState(models = BUILTIN_MODELS, source = ModelListSource.BUILTIN, failed = failed)

    public companion object {

        /** 端点不可用时的候选清单：覆盖 OpenAI 兼容端点最常见的几款模型。 */
        public val BUILTIN_MODELS: List<String> = listOf(
            "deepseek-chat",
            "deepseek-reasoner",
            "gpt-4o-mini",
            "gpt-4o",
            "qwen-plus",
            "moonshot-v1-8k",
            "claude-3-5-sonnet",
        )

        private const val MODELS_PATH: String = "/models"

        private const val TIMEOUT_MS: Int = 8_000

        /** `{"object":"list","data":[{"id":"..."}]}` → 去重后的 id 列表；结构不对就是空表。 */
        public fun parseModelIds(body: String): List<String> {
            val root = runCatching { Json.parse(body) }.getOrNull() ?: return emptyList()
            val data = root.field("data") as? JsonValue.Arr ?: return emptyList()
            return data.items
                .mapNotNull { item -> item.field("id")?.stringOrNull()?.trim()?.takeIf { id -> id.isNotEmpty() } }
                .distinct()
        }

        private fun fetchModels(baseUrl: String, apiKey: String): String {
            val endpoint = URL(baseUrl.trimEnd('/') + MODELS_PATH)
            val connection = endpoint.openConnection() as HttpURLConnection
            connection.requestMethod = "GET"
            connection.connectTimeout = TIMEOUT_MS
            connection.readTimeout = TIMEOUT_MS
            connection.setRequestProperty("Accept", "application/json")
            if (apiKey.isNotBlank()) connection.setRequestProperty("Authorization", "Bearer $apiKey")
            return try {
                val code = connection.responseCode
                if (code !in 200..299) throw IOException("HTTP $code")
                connection.inputStream.bufferedReader().use { it.readText() }
            } finally {
                connection.disconnect()
            }
        }
    }
}
