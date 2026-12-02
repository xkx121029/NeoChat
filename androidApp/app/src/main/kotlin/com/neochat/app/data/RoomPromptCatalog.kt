package com.neochat.app.data

import android.content.res.AssetManager
import com.neochat.app.prompt.PromptCatalog
import com.neochat.app.prompt.PromptCategory
import com.neochat.app.prompt.PromptLibrary
import com.neochat.app.prompt.PromptLocale
import com.neochat.app.prompt.PromptSettings
import com.neochat.app.prompt.PromptTemplate
import com.neochat.app.prompt.PromptVariable
import com.neochat.app.prompt.PromptVariables
import com.neochat.protocol.Json
import com.neochat.protocol.JsonValue
import com.neochat.protocol.asObjOrNull
import com.neochat.protocol.boolOrNull
import com.neochat.protocol.field
import com.neochat.protocol.stringOrNull
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withContext

/**
 * 提示词库的真实实现：内置库来自 `assets/prompts/library.json`（随 APK 打包，只读），
 * 用户自建的行来自 Room 的 `prompt_template` 表，注入开关与默认提示词落在 `app_setting`。
 *
 * DDL 的 `prompt_template` 没有 locale 列，用户自建的 locale 按标题/正文的字符脚本推断
 * （含 CJK 记 `zh-CN`，否则 `en`）；内置库每条自带 locale，见 JSON。
 */
internal class RoomPromptCatalog(
    private val assets: AssetManager,
    private val templates: PromptTemplateDao,
    private val settingsDao: AppSettingDao,
    private val clock: () -> Long = System::currentTimeMillis,
) : PromptCatalog {

    private val builtIns: MutableStateFlow<List<PromptTemplate>> = MutableStateFlow(emptyList())

    @Volatile
    private var loaded: Boolean = false

    override suspend fun settings(): PromptSettings {
        val autoApply = readSetting(KEY_AUTO_APPLY)?.boolOrNull() ?: true
        val defaultBody = readSetting(KEY_DEFAULT_BODY)?.stringOrNull() ?: PromptSettings.DEFAULT_BODY
        return PromptSettings(autoApply = autoApply, defaultBody = defaultBody)
    }

    override fun prompts(): Flow<List<PromptTemplate>> = flow {
        ensureBuiltIns()
        emitAll(combine(templates.observeAlive(), builtIns, ::merge))
    }

    override suspend fun saveSettings(settings: PromptSettings): Boolean = runCatching {
        val at = clock()
        saveSetting(KEY_AUTO_APPLY, JsonValue.Bool(settings.autoApply), at)
        saveSetting(KEY_DEFAULT_BODY, JsonValue.Str(settings.defaultBody), at)
    }.isSuccess

    override suspend fun saveUserPrompt(
        title: String,
        category: PromptCategory,
        body: String,
    ): Boolean = runCatching {
        val at = clock()
        templates.upsert(
            PromptTemplateEntity(
                id = Uuid7.next(at),
                title = title.trim(),
                category = category.wire,
                body = body,
                variablesJson = variablesJson(body),
                sortOrder = 0,
                syncVersion = 1,
                rev = Uuid7.revision(),
                originDevice = null,
                createdAt = at,
                updatedAt = at,
                deletedAt = null,
            ),
        )
    }.isSuccess

    override suspend fun deleteUserPrompt(id: String) {
        runCatching { templates.softDelete(id, clock(), Uuid7.revision()) }
    }

    private suspend fun saveSetting(key: String, value: JsonValue, at: Long) {
        settingsDao.put(AppSettingEntity(key = key, valueJson = Json.write(value), updatedAt = at))
    }

    private suspend fun readSetting(key: String): JsonValue? =
        settingsDao.value(key)?.let { runCatching { Json.parse(it) }.getOrNull() }

    private suspend fun ensureBuiltIns() {
        if (loaded) return
        builtIns.value = withContext(Dispatchers.IO) { readBuiltIns() }
        loaded = true
    }

    private fun readBuiltIns(): List<PromptTemplate> = runCatching {
        assets.open(ASSET).use { stream -> PromptLibrary.parse(stream.readBytes().toString(Charsets.UTF_8)) }
    }.getOrDefault(emptyList())

    private fun merge(rows: List<PromptTemplateEntity>, builtIn: List<PromptTemplate>): List<PromptTemplate> =
        builtIn + rows.mapNotNull(::userTemplate)

    private fun userTemplate(row: PromptTemplateEntity): PromptTemplate? {
        val category = PromptCategory.of(row.category) ?: return null
        val variables = row.variablesJson?.let(::declaredVariables).orEmpty()
        return PromptTemplate(
            id = row.id,
            title = row.title,
            category = category,
            body = row.body,
            variables = variables.ifEmpty { PromptVariables.tokensIn(row.body) },
            locale = localeOf(row.title + row.body),
            builtIn = false,
        )
    }

    private fun declaredVariables(json: String): List<PromptVariable> {
        val items = (runCatching { Json.parse(json) }.getOrNull() as? JsonValue.Arr)?.items.orEmpty()
        return items.mapNotNull { item -> item.stringOrNull()?.let { token -> PromptVariable.of(token) } }
    }

    private fun variablesJson(body: String): String = Json.write(
        JsonValue.Arr(
            PromptVariables.tokensIn(body).map { JsonValue.Str(it.token) },
        ),
    )

    private fun localeOf(text: String): PromptLocale =
        if (text.any { it.code in CJK_START..CJK_END }) PromptLocale.ZH else PromptLocale.EN

    private companion object {
        const val ASSET: String = "prompts/library.json"
        const val KEY_AUTO_APPLY: String = "prompt.auto_apply"
        const val KEY_DEFAULT_BODY: String = "prompt.default_body"
        const val CJK_START: Int = 0x4E00
        const val CJK_END: Int = 0x9FFF
    }
}
