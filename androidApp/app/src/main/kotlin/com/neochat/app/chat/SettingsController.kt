package com.neochat.app.chat

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch

/** 设置页与顶栏模型胶囊共用的只读快照；密钥永远不在这里出现。 */
public data class SettingsUi(
    public val providers: List<ProviderEntry> = emptyList(),
    public val activeModelId: String? = null,
    public val theme: ThemeMode = ThemeMode.SYSTEM,
    public val loaded: Boolean = false,
) {
    /** 顶栏胶囊上的名字；没有可用模型时是空串。 */
    public fun activeModelLabel(): String =
        providers.flatMap { it.models }.firstOrNull { it.id == activeModelId }?.displayName.orEmpty()
}

/** 导出结果：成功给出文件在设备上的位置，失败给可读原因（文案在界面层映射）。 */
public sealed interface ExportOutcome {
    public data class Written(public val path: String) : ExportOutcome
    public data object Failed : ExportOutcome
}

/** 写一次导出文件，返回可展示的路径；失败抛异常。 */
public interface ConversationExporter {
    public suspend fun export(): String
}

/** 设置页要提示的失败种类。 */
public enum class SettingsFailure { STORAGE, EXPORT }

/**
 * 设置与选择的单向数据流：界面发意图，这里调 [ProviderCatalog] 落库并把结果拍成状态。
 *
 * 同时负责把"当前模型"灌进 [ProviderConfigStore]，让引擎下一轮请求就用新模型；
 * 选中项或密钥变化时重读一次 `activeConfig()`，冷启动也走这条路。
 */
public class SettingsController(
    private val catalog: ProviderCatalog,
    private val config: ProviderConfigStore,
    private val exporter: ConversationExporter,
    private val scope: CoroutineScope,
) {

    private val mutableState = MutableStateFlow(SettingsUi())
    public val state: StateFlow<SettingsUi> = mutableState.asStateFlow()

    private val mutableFailure = MutableStateFlow<SettingsFailure?>(null)
    public val failure: StateFlow<SettingsFailure?> = mutableFailure.asStateFlow()

    private val mutableExport = MutableStateFlow<ExportOutcome?>(null)
    public val exported: StateFlow<ExportOutcome?> = mutableExport.asStateFlow()

    init {
        scope.launch {
            catalog.providers().collect { entries ->
                mutableState.value = mutableState.value.copy(providers = entries, loaded = true)
            }
        }
        scope.launch {
            catalog.activeModelId().collect { id ->
                mutableState.value = mutableState.value.copy(activeModelId = id)
                config.adopt(catalog.activeConfig() ?: ProviderConfig())
            }
        }
        scope.launch {
            catalog.themeMode().collect { mode ->
                mutableState.value = mutableState.value.copy(theme = mode)
            }
        }
        scope.launch { runCatching { catalog.importLegacyIfEmpty() } }
    }

    public fun addProvider(name: String, protocol: ProviderProtocol, baseUrl: String, apiKey: String) {
        guard { catalog.addProvider(name, protocol, baseUrl, apiKey) }
    }

    public fun updateProvider(
        id: String,
        name: String,
        protocol: ProviderProtocol,
        baseUrl: String,
        apiKey: String?,
    ) {
        guard { catalog.updateProvider(id, name, protocol, baseUrl, apiKey) }
    }

    public fun deleteProvider(id: String) {
        guard { catalog.deleteProvider(id) }
    }

    public fun addModel(providerId: String, modelKey: String, displayName: String) {
        guard { catalog.addModel(providerId, modelKey, displayName) }
    }

    public fun updateModel(id: String, modelKey: String, displayName: String) {
        guard { catalog.updateModel(id, modelKey, displayName) }
    }

    public fun deleteModel(id: String) {
        guard { catalog.deleteModel(id) }
    }

    public fun selectModel(id: String) {
        guard { catalog.selectModel(id) }
    }

    /**
     * 模型弹层选中的是线上模型 id（可能来自端点清单或手输），不是 `model` 表的行 id。
     *
     * 库里已有这个 key 就选中那一行；没有就补进当前 provider 再选中——两条路都落库，
     * 顶栏胶囊与下一轮请求读的是同一份状态，重启后选中项仍在。
     */
    public fun selectModelKey(modelKey: String) {
        val key = modelKey.trim()
        if (key.isEmpty()) return
        val entries = mutableState.value.providers
        val existing = entries.flatMap { it.models }.firstOrNull { it.modelKey == key }
        if (existing != null) {
            selectModel(existing.id)
            return
        }
        val activeId = mutableState.value.activeModelId
        val provider = entries.firstOrNull { entry -> entry.models.any { it.id == activeId } }
            ?: entries.firstOrNull { it.hasKey }
            ?: entries.firstOrNull()
            ?: return
        guard {
            catalog.selectModel(catalog.addModel(provider.id, key, key))
        }
    }

    public fun setTheme(mode: ThemeMode) {
        guard { catalog.setThemeMode(mode) }
    }

    public fun export() {
        scope.launch {
            mutableExport.value = runCatching { ExportOutcome.Written(exporter.export()) }
                .getOrElse { ExportOutcome.Failed }
        }
    }

    public fun consumeExport() {
        mutableExport.value = null
    }

    public fun consumeFailure() {
        mutableFailure.value = null
    }

    private fun guard(block: suspend () -> Unit) {
        scope.launch {
            runCatching { block() }.onFailure { mutableFailure.value = SettingsFailure.STORAGE }
        }
    }
}
