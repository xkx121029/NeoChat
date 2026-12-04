package com.neochat.app.data

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.neochat.app.chat.ProviderConfig
import com.neochat.app.chat.ProviderProtocol
import com.neochat.app.chat.ProviderSettings
import com.neochat.app.chat.ThemeMode
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * 多 provider / 多模型的落库行为：真 Room + 真 SQLite（Robolectric），密钥库用内存实现。
 * 表结构照 `v1.sql`，这里断言的是"界面看到的样子"——provider 带着自己的模型、选中项可回落。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ProviderCatalogTest {

    private lateinit var db: NeoChatDatabase
    private lateinit var catalog: RoomProviderCatalog
    private var clock: Long = 1_800_000_000_000L
    private val vault = MemoryVault()

    @Before
    fun setUp() {
        db = NeoChatDatabase.openInMemory(ApplicationProvider.getApplicationContext<Context>())
        catalog = RoomProviderCatalog(db, vault, now = { clock })
    }

    @After
    fun tearDown() {
        db.close()
    }

    private fun tick() {
        clock += 1
    }

    @Test
    fun `两个 provider 三个模型都落库并各挂在名下`(): Unit = runBlocking {
        tick()
        val local = catalog.addProvider(
            "本地 Ollama",
            ProviderProtocol.OPENAI_COMPATIBLE,
            "http://127.0.0.1:11434/v1",
            "sk-local",
        )
        tick()
        val remote = catalog.addProvider(
            "OpenRouter",
            ProviderProtocol.OPENROUTER,
            "https://openrouter.ai/api/v1",
            "sk-or",
        )
        tick()
        catalog.addModel(local, "llama3.1:8b", "Llama 3.1 8B")
        tick()
        catalog.addModel(local, "qwen2.5:14b", "Qwen 2.5 14B")
        tick()
        catalog.addModel(remote, "anthropic/claude-sonnet-5", "Claude Sonnet 5")

        val providers = catalog.providers().first()
        assertEquals(2, providers.size)
        assertEquals("本地 Ollama", providers[0].name)
        assertEquals(ProviderProtocol.OPENAI_COMPATIBLE, providers[0].protocol)
        assertEquals(listOf("llama3.1:8b", "qwen2.5:14b"), providers[0].models.map { it.modelKey })
        assertEquals(listOf("anthropic/claude-sonnet-5"), providers[1].models.map { it.modelKey })
        assertTrue(providers.all { it.hasKey })
    }

    @Test
    fun `切换模型改的是下一轮请求用的连接参数`(): Unit = runBlocking {
        tick()
        val openai = catalog.addProvider(
            "OpenAI", ProviderProtocol.OPENAI_CHAT, "https://api.openai.com/v1", "sk-openai",
        )
        tick()
        val local = catalog.addProvider(
            "Local", ProviderProtocol.OPENAI_COMPATIBLE, "http://127.0.0.1:8080/v1", "sk-local",
        )
        tick()
        catalog.addModel(openai, "gpt-small", "GPT Small")
        tick()
        catalog.addModel(local, "llama-local", "Llama Local")

        val localModel = catalog.providers().first()[1].models.first().id
        catalog.selectModel(localModel)

        assertEquals(localModel, catalog.activeModelId().first())
        val config = catalog.activeConfig()
        assertEquals("llama-local", config?.model)
        assertEquals("http://127.0.0.1:8080/v1", config?.baseUrl)
        assertEquals("sk-local", config?.apiKey)
    }

    @Test
    fun `删掉当前模型后自动回落到剩下的第一个`(): Unit = runBlocking {
        tick()
        val provider = catalog.addProvider("OpenAI", ProviderProtocol.OPENAI_CHAT, "https://api.openai.com/v1", "sk-a")
        tick()
        val small = catalog.addModel(provider, "gpt-small", "Small")
        tick()
        val large = catalog.addModel(provider, "gpt-large", "Large")
        catalog.selectModel(large)
        assertEquals("gpt-large", catalog.activeConfig()?.model)

        catalog.deleteModel(large)

        assertEquals(small, catalog.activeModelId().first())
        assertEquals("gpt-small", catalog.activeConfig()?.model)
    }

    @Test
    fun `删除 provider 连带模型与密钥`(): Unit = runBlocking {
        tick()
        val provider = catalog.addProvider("临时", ProviderProtocol.OPENAI_COMPATIBLE, "http://example.test", "sk-temp")
        tick()
        catalog.addModel(provider, "m1", "M1")

        catalog.deleteProvider(provider)

        assertTrue(catalog.providers().first().isEmpty())
        assertNull(catalog.activeConfig())
        assertTrue(vault.keys.isEmpty())
    }

    @Test
    fun `改 provider 时留空密钥表示不覆盖已存的那把`(): Unit = runBlocking {
        tick()
        val provider = catalog.addProvider(
            "OpenAI", ProviderProtocol.OPENAI_CHAT, "https://api.openai.com/v1", "sk-original",
        )
        tick()
        catalog.addModel(provider, "gpt-4o", "GPT-4o")

        catalog.updateProvider(provider, "OpenAI 改名", ProviderProtocol.OPENAI_CHAT, "https://api.openai.com/v2", null)
        assertEquals("sk-original", catalog.activeConfig()?.apiKey)
        assertEquals("https://api.openai.com/v2", catalog.activeConfig()?.baseUrl)

        catalog.updateProvider(
            provider, "OpenAI 改名", ProviderProtocol.OPENAI_CHAT, "https://api.openai.com/v2", "sk-rotated",
        )
        assertEquals("sk-rotated", catalog.activeConfig()?.apiKey)
        assertEquals(1, vault.keys.size)
    }

    @Test
    fun `外观模式落 app_setting 并能读回`(): Unit = runBlocking {
        assertEquals(ThemeMode.SYSTEM, catalog.themeMode().first())
        catalog.setThemeMode(ThemeMode.DARK)
        assertEquals(ThemeMode.DARK, catalog.themeMode().first())
        catalog.setThemeMode(ThemeMode.LIGHT)
        assertEquals(ThemeMode.LIGHT, catalog.themeMode().first())
    }

    @Test
    fun `旧版单 provider 配置只迁移一次`(): Unit = runBlocking {
        val legacy = object : ProviderSettings {
            override fun load(): ProviderConfig =
                ProviderConfig(baseUrl = "https://legacy.test/v1", apiKey = "sk-legacy", model = "legacy-model")

            override fun save(config: ProviderConfig): Boolean = true
        }
        val migrating = RoomProviderCatalog(db, vault, legacy = legacy, now = { clock })
        migrating.importLegacyIfEmpty()

        val providers = migrating.providers().first()
        assertEquals(1, providers.size)
        assertEquals("legacy-model", migrating.activeConfig()?.model)
        assertEquals("sk-legacy", migrating.activeConfig()?.apiKey)

        val again = RoomProviderCatalog(db, vault, legacy = legacy, now = { clock })
        again.importLegacyIfEmpty()
        assertEquals(1, again.providers().first().size)
        assertEquals(1, again.providers().first().first().models.size)
    }

    private class MemoryVault : KeyVault {
        val keys: MutableMap<String, String> = mutableMapOf()

        override fun store(ref: String, apiKey: String): Boolean {
            keys[ref] = apiKey
            return true
        }

        override fun open(ref: String): String? = keys[ref]

        override fun forget(ref: String) {
            keys.remove(ref)
        }
    }
}
