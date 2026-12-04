package com.neochat.app.data

import androidx.room.Transactor
import androidx.room.useWriterConnection
import com.neochat.app.chat.ModelEntry
import com.neochat.app.chat.ProviderCatalog
import com.neochat.app.chat.ProviderConfig
import com.neochat.app.chat.ProviderEntry
import com.neochat.app.chat.ProviderProtocol
import com.neochat.app.chat.ProviderSettings
import com.neochat.app.chat.ThemeMode
import java.io.IOException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

/**
 * [ProviderCatalog] 的 Room 实现：provider / model / provider_key 三张表照着 `v1.sql` 写，
 * 密钥本体交给 [KeyVault]，表里只留 `key_ref` 与首尾提示。
 *
 * "当前模型"与"外观"存在 `app_setting`（`provider.active_model` / `ui.theme_mode`），
 * 前者存的是 `model.id`；指向的行被删掉时读侧自动回落到第一个可用模型。
 */
// 实现 ProviderCatalog 与密钥库的全部用例，方法数由接口决定
@Suppress("TooManyFunctions")
internal class RoomProviderCatalog(
    private val db: NeoChatDatabase,
    private val vault: KeyVault,
    private val legacy: ProviderSettings? = null,
    private val now: () -> Long = System::currentTimeMillis,
) : ProviderCatalog {

    private val dao: ProviderDao
        get() = db.providers()

    override fun providers(): Flow<List<ProviderEntry>> = combine(
        dao.observeAlive(),
        dao.observeModels(),
        dao.observeKeys(),
    ) { providers, models, keys ->
        val withKey = keys.map { it.providerId }.toSet()
        providers.map { provider ->
            ProviderEntry(
                id = provider.id,
                name = provider.name,
                protocol = ProviderProtocol.of(provider.protocol),
                baseUrl = provider.baseUrl,
                hasKey = provider.id in withKey,
                models = models.filter { it.providerId == provider.id }.map { model ->
                    ModelEntry(
                        id = model.id,
                        providerId = model.providerId,
                        modelKey = model.modelKey,
                        displayName = model.displayName,
                    )
                },
            )
        }
    }

    override fun activeModelId(): Flow<String?> = combine(
        providers(),
        db.settings().observe(KEY_ACTIVE_MODEL),
    ) { entries, stored -> resolve(entries, unquote(stored))?.model?.id }

    override fun themeMode(): Flow<ThemeMode> =
        db.settings().observe(KEY_THEME).map { ThemeMode.of(unquote(it)) }

    override suspend fun activeConfig(): ProviderConfig? {
        val entries = providers().first()
        val selection = resolve(entries, unquote(db.settings().value(KEY_ACTIVE_MODEL))) ?: return null
        val keyRef = dao.findKey(selection.provider.id)?.keyRef
        return ProviderConfig(
            baseUrl = selection.provider.baseUrl,
            apiKey = keyRef?.let(vault::open).orEmpty(),
            model = selection.model.modelKey,
        )
    }

    // catch→撤销已封装的 key→rethrow：必须覆盖任何失败，收窄类型会漏掉补偿
    @Suppress("TooGenericExceptionCaught")
    override suspend fun addProvider(
        name: String,
        protocol: ProviderProtocol,
        baseUrl: String,
        apiKey: String,
    ): String {
        val at = now()
        val id = Uuid7.next(at)
        val ref = newKeyRef(id)
        val sealed = apiKey.isNotBlank()
        if (sealed && !vault.store(ref, apiKey)) throw IOException("provider key seal failed")
        try {
            transaction {
                dao.insertProvider(providerEntity(id, name.trim(), protocol, baseUrl.trim(), at))
                if (sealed) dao.insertKey(keyEntity(id, ref, apiKey, at))
            }
        } catch (failure: Throwable) {
            vault.forget(ref)
            throw failure
        }
        normalizeActive()
        return id
    }

    // catch→撤销新 key→rethrow：必须覆盖任何失败，收窄类型会漏掉补偿
    @Suppress("TooGenericExceptionCaught")
    override suspend fun updateProvider(
        id: String,
        name: String,
        protocol: ProviderProtocol,
        baseUrl: String,
        apiKey: String?,
    ) {
        val at = now()
        val previous = dao.findKey(id)
        val replacement = apiKey?.takeIf { it.isNotBlank() }?.let { key ->
            newKeyRef(id).also { ref ->
                if (!vault.store(ref, key)) throw IOException("provider key seal failed")
            }
        }
        val clearKey = apiKey != null && apiKey.isBlank()
        try {
            transaction {
                dao.updateProvider(id, name.trim(), protocol.wire, baseUrl.trim(), at, Uuid7.revision())
                if (previous != null && (replacement != null || clearKey)) {
                    dao.softDeleteKeysOf(id, at)
                }
                if (replacement != null) dao.insertKey(keyEntity(id, replacement, apiKey.orEmpty(), at))
            }
        } catch (failure: Throwable) {
            replacement?.let(vault::forget)
            throw failure
        }
        if (previous != null && (replacement != null || clearKey)) vault.forget(previous.keyRef)
        normalizeActive()
    }

    override suspend fun deleteProvider(id: String) {
        val at = now()
        val refs = mutableListOf<String>()
        dao.findKey(id)?.let { refs.add(it.keyRef) }
        transaction {
            dao.softDeleteModelsOf(id, at, Uuid7.revision())
            dao.softDeleteKeysOf(id, at)
            dao.softDeleteProvider(id, at, Uuid7.revision())
        }
        refs.forEach(vault::forget)
        normalizeActive()
    }

    override suspend fun addModel(providerId: String, modelKey: String, displayName: String): String {
        val at = now()
        val id = Uuid7.next(at)
        transaction {
            dao.insertModel(modelEntity(id, providerId, modelKey.trim(), displayName.trim(), at))
        }
        normalizeActive()
        return id
    }

    override suspend fun updateModel(id: String, modelKey: String, displayName: String) {
        transaction {
            dao.updateModel(id, modelKey.trim(), displayName.trim(), now(), Uuid7.revision())
        }
    }

    override suspend fun deleteModel(id: String) {
        val at = now()
        transaction { dao.softDeleteModel(id, at, Uuid7.revision()) }
        normalizeActive()
    }

    override suspend fun selectModel(id: String) {
        putSetting(KEY_ACTIVE_MODEL, quote(id))
    }

    override suspend fun setThemeMode(mode: ThemeMode) {
        putSetting(KEY_THEME, quote(mode.wire))
    }

    override suspend fun importLegacyIfEmpty() {
        val settings = legacy ?: return
        if (dao.countAll() > 0L) return
        val config = settings.load()
        if (!config.isReady()) return
        val providerId = addProvider(
            name = LEGACY_PROVIDER_NAME,
            protocol = ProviderProtocol.OPENAI_COMPATIBLE,
            baseUrl = config.baseUrl,
            apiKey = config.apiKey,
        )
        val modelId = addModel(providerId, config.model, config.model)
        selectModel(modelId)
    }

    /** 让 `provider.active_model` 永远指向一个活着的模型；没有任何模型时保持原样。 */
    private suspend fun normalizeActive() {
        val entries = providers().first()
        if (entries.none { it.models.isNotEmpty() }) return
        val stored = unquote(db.settings().value(KEY_ACTIVE_MODEL))
        val resolved = resolve(entries, stored)?.model?.id ?: return
        if (resolved != stored) putSetting(KEY_ACTIVE_MODEL, quote(resolved))
    }

    private suspend fun putSetting(key: String, valueJson: String) {
        db.settings().put(AppSettingEntity(key = key, valueJson = valueJson, updatedAt = now()))
    }

    private suspend fun <T> transaction(block: suspend () -> T): T =
        db.useWriterConnection { connection ->
            connection.withTransaction(Transactor.SQLiteTransactionType.IMMEDIATE) { block() }
        }

    /** 先按上次选中的 model id 找，找不到退回到第一个 provider 的第一个 model。 */
    private fun resolve(entries: List<ProviderEntry>, stored: String?): Selection? {
        val byStored = stored?.let { wanted ->
            entries.firstNotNullOfOrNull { provider ->
                provider.models.firstOrNull { it.id == wanted }?.let { Selection(provider, it) }
            }
        }
        byStored?.let { return it }
        return entries.firstNotNullOfOrNull { provider ->
            provider.models.firstOrNull()?.let { Selection(provider, it) }
        }
    }

    private fun providerEntity(
        id: String,
        name: String,
        protocol: ProviderProtocol,
        baseUrl: String,
        at: Long,
    ): ProviderEntity = ProviderEntity(
        id = id,
        name = name,
        protocol = protocol.wire,
        baseUrl = baseUrl,
        orgId = null,
        proxyMode = "system",
        proxyUrl = null,
        connectTimeoutMs = 10_000,
        readIdleTimeoutMs = 180_000,
        firstByteTimeoutMs = 60_000,
        totalTimeoutMs = 0,
        maxRetries = 2,
        concurrencyLimit = 4,
        extraHeadersJson = null,
        extraQueryJson = null,
        extraBodyJson = null,
        passThrough = false,
        cumulativeStream = false,
        billingUrl = null,
        statusUrl = null,
        sortOrder = at,
        syncVersion = 1,
        rev = Uuid7.revision(),
        originDevice = null,
        createdAt = at,
        updatedAt = at,
        deletedAt = null,
    )

    private fun keyEntity(providerId: String, ref: String, apiKey: String, at: Long): ProviderKeyEntity =
        ProviderKeyEntity(
            id = Uuid7.next(at),
            providerId = providerId,
            label = "",
            keyRef = ref,
            hintHead = apiKey.take(HINT_CHARS),
            hintTail = apiKey.takeLast(HINT_CHARS),
            healthScore = 1.0,
            cooldownUntil = null,
            rpmLimit = null,
            tpmLimit = null,
            dailyRequestLimit = null,
            failureCount = 0,
            enabled = true,
            lastUsedAt = null,
            createdAt = at,
            updatedAt = at,
            deletedAt = null,
        )

    private fun modelEntity(
        id: String,
        providerId: String,
        modelKey: String,
        displayName: String,
        at: Long,
    ): ModelEntity = ModelEntity(
        id = id,
        providerId = providerId,
        modelKey = modelKey,
        displayName = displayName,
        contextWindow = null,
        maxOutput = null,
        supportsVision = false,
        supportsTools = false,
        supportsThinking = false,
        supportsCache = false,
        supportsJsonSchema = false,
        maxTokensParam = "max_tokens",
        priceInput = null,
        priceOutput = null,
        priceCacheRead = null,
        priceCacheWrite = null,
        currency = "USD",
        thinkingBudgetMax = null,
        isCustom = true,
        pinnedByUser = false,
        extraJson = null,
        syncVersion = 1,
        rev = Uuid7.revision(),
        originDevice = null,
        createdAt = at,
        updatedAt = at,
        deletedAt = null,
    )

    private fun newKeyRef(providerId: String): String = "provider_key_${providerId}_${Uuid7.revision()}"

    private fun quote(value: String): String = "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\""

    private fun unquote(value: String?): String? =
        value?.removeSurrounding("\"")?.takeIf { it.isNotEmpty() && it != "null" }

    private data class Selection(val provider: ProviderEntry, val model: ModelEntry)

    private companion object {
        const val KEY_ACTIVE_MODEL = "provider.active_model"
        const val KEY_THEME = "ui.theme_mode"
        const val LEGACY_PROVIDER_NAME = "OpenAI 兼容"
        const val HINT_CHARS = 4
    }
}
