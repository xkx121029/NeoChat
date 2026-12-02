package com.neochat.app.chat

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * 一次请求真正要用的连接参数：当前 provider 的 base_url、解封后的密钥、当前模型的线上 id。
 *
 * 事实源是 `provider` / `provider_key` / `model` 三张表（[ProviderCatalog]）；这个类只是把
 * 选中项拍平成请求层要的三个字段，界面与引擎都读它，所以切换模型后下一轮请求立即生效。
 */
public data class ProviderConfig(
    public val baseUrl: String = "",
    public val apiKey: String = "",
    public val model: String = "",
) {
    public fun isReady(): Boolean = baseUrl.isNotBlank() && apiKey.isNotBlank() && model.isNotBlank()
}

/** 当前生效配置的可观察外壳；由 [SettingsController] 在选中项变化时灌入。 */
public class ProviderConfigStore(initial: ProviderConfig = ProviderConfig()) {

    public var config: ProviderConfig by mutableStateOf(initial)
        private set

    public val isReady: Boolean
        get() = config.isReady()

    /** 选中项变化后同步进来（含冷启动恢复）；不落盘，库才是唯一事实源。 */
    public fun adopt(next: ProviderConfig) {
        config = ProviderConfig(
            baseUrl = next.baseUrl.trim(),
            apiKey = next.apiKey.trim(),
            model = next.model.trim(),
        )
    }

    public companion object {
        /** providers.md §1 的协议 id。 */
        public const val PROVIDER_ID: String = "openai_compatible"
    }
}
