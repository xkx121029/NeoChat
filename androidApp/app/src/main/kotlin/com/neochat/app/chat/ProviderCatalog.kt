package com.neochat.app.chat

import kotlinx.coroutines.flow.Flow

/** `providers.md` §1 的协议 id 闭集，与 DDL `provider.protocol` 的 CHECK 同集。 */
public enum class ProviderProtocol(public val wire: String) {
    OPENAI_CHAT("openai_chat"),
    OPENAI_RESPONSES("openai_responses"),
    ANTHROPIC("anthropic"),
    GEMINI("gemini"),
    OPENROUTER("openrouter"),
    OPENAI_COMPATIBLE("openai_compatible"),
    ;

    public companion object {
        /** 未知取值回落 `openai_compatible`：它是 DDL 里兼容面最广的一档。 */
        public fun of(wire: String?): ProviderProtocol =
            entries.firstOrNull { it.wire == wire } ?: OPENAI_COMPATIBLE
    }
}

/** `model` 表的一行（未删除）。`modelKey` 是线上模型 id，`displayName` 是界面上的名字。 */
public data class ModelEntry(
    public val id: String,
    public val providerId: String,
    public val modelKey: String,
    public val displayName: String,
)

/** `provider` 表的一行加上它的模型，以及"密钥存了没有"（密钥本体不进这一层）。 */
public data class ProviderEntry(
    public val id: String,
    public val name: String,
    public val protocol: ProviderProtocol,
    public val baseUrl: String,
    public val hasKey: Boolean,
    public val models: List<ModelEntry>,
)

/** 外观模式；`SYSTEM` 跟随系统深浅色。落库键 `ui.theme_mode`。 */
public enum class ThemeMode(public val wire: String) {
    LIGHT("light"),
    DARK("dark"),
    SYSTEM("system"),
    ;

    public companion object {
        public fun of(wire: String?): ThemeMode = entries.firstOrNull { it.wire == wire } ?: SYSTEM
    }
}

/**
 * provider / model / 密钥 / 当前模型 / 外观模式的落盘端口。
 *
 * 界面只认这个接口：读是 [Flow]，写是挂起函数。实现放在 `data` 层（Room + Keystore 密钥库），
 * 单测用内存实现，不碰 Android 存储。
 */
// 接口就是一个 provider 仓库的全部操作，方法数与领域动作一一对应，拆开只会让调用方再选一次实现
@Suppress("TooManyFunctions")
public interface ProviderCatalog {

    /** 未删除的 provider，按 `sort_order`（入库时间）排序，附带各自的模型。 */
    public fun providers(): Flow<List<ProviderEntry>>

    /** 当前生效的模型 id；存的那条被删掉时回落到第一个可用的模型。 */
    public fun activeModelId(): Flow<String?>

    public fun themeMode(): Flow<ThemeMode>

    /** 当前模型对应的连接参数（含解封后的密钥）；一个模型都没有时给 null。 */
    public suspend fun activeConfig(): ProviderConfig?

    /** 新增 provider（可同时存一把密钥），返回它的 id。 */
    public suspend fun addProvider(
        name: String,
        protocol: ProviderProtocol,
        baseUrl: String,
        apiKey: String,
    ): String

    /** 改连接信息；`apiKey == null` 表示不动已存密钥，空串表示清掉密钥。 */
    public suspend fun updateProvider(
        id: String,
        name: String,
        protocol: ProviderProtocol,
        baseUrl: String,
        apiKey: String?,
    )

    /** 软删 provider，连带它的模型与密钥；当前选中项会回落到别处或清空。 */
    public suspend fun deleteProvider(id: String)

    public suspend fun addModel(providerId: String, modelKey: String, displayName: String): String

    public suspend fun updateModel(id: String, modelKey: String, displayName: String)

    public suspend fun deleteModel(id: String)

    public suspend fun selectModel(id: String)

    public suspend fun setThemeMode(mode: ThemeMode)

    /** 首次启动把旧的单 provider 配置搬进表里；表里已有 provider 或没有旧配置时什么也不做。 */
    public suspend fun importLegacyIfEmpty(): Unit = Unit
}
