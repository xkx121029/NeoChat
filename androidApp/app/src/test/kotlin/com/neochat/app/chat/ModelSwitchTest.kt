package com.neochat.app.chat

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.neochat.app.data.KeyVault
import com.neochat.app.data.NeoChatDatabase
import com.neochat.app.data.RoomProviderCatalog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * 顶栏胶囊 → 模型弹层 → 选中：真的走 `model` 表与 `app_setting`（Robolectric + 内存 Room），
 * 断言的是"胶囊上的名字和下一轮请求的模型一起变了"。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ModelSwitchTest {

    private lateinit var db: NeoChatDatabase
    private lateinit var catalog: RoomProviderCatalog
    private lateinit var store: ProviderConfigStore
    private lateinit var controller: SettingsController

    @Before
    fun setUp() {
        db = NeoChatDatabase.openInMemory(ApplicationProvider.getApplicationContext<Context>())
        catalog = RoomProviderCatalog(db, MemoryVault())
        store = ProviderConfigStore()
        controller = SettingsController(
            catalog = catalog,
            config = store,
            exporter = NoExport,
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
        )
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun `弹层选中已配置的模型后当前模型与胶囊一起变化`() = runBlocking {
        val provider = catalog.addProvider(
            "本地",
            ProviderProtocol.OPENAI_COMPATIBLE,
            "http://127.0.0.1:11434/v1",
            "sk-local",
        )
        val deepseek = catalog.addModel(provider, "deepseek-chat", "DeepSeek")
        catalog.addModel(provider, "gpt-4o", "GPT-4o")
        catalog.selectModel(deepseek)
        controller.state.first { it.activeModelLabel() == "DeepSeek" }

        controller.selectModelKey("gpt-4o")

        withTimeout(5_000) { controller.state.first { it.activeModelLabel() == "GPT-4o" } }
        assertEquals("gpt-4o", store.config.model)
    }

    @Test
    fun `弹层选中库里没有的模型会先补进当前 provider 再选中`() = runBlocking {
        val provider = catalog.addProvider(
            "本地",
            ProviderProtocol.OPENAI_COMPATIBLE,
            "http://127.0.0.1:11434/v1",
            "sk-local",
        )
        catalog.selectModel(catalog.addModel(provider, "deepseek-chat", "DeepSeek"))
        controller.state.first { it.activeModelLabel() == "DeepSeek" }

        controller.selectModelKey("qwen-plus")

        withTimeout(5_000) { controller.state.first { it.activeModelLabel() == "qwen-plus" } }
        assertEquals("qwen-plus", store.config.model)
        val keys = catalog.providers().first().flatMap { it.models }.map { it.modelKey }
        assertTrue("补进 model 表：$keys", keys.contains("qwen-plus"))
    }

    private companion object {
        val NoExport: ConversationExporter = object : ConversationExporter {
            override suspend fun export(): String = ""
        }
    }
}

/** 密钥库的内存实现：测试不碰 Keystore。 */
private class MemoryVault : KeyVault {
    private val items: MutableMap<String, String> = mutableMapOf()

    override fun store(ref: String, apiKey: String): Boolean {
        items[ref] = apiKey
        return true
    }

    override fun open(ref: String): String? = items[ref]

    override fun forget(ref: String) {
        items.remove(ref)
    }
}
