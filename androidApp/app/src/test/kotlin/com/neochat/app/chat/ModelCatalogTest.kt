package com.neochat.app.chat

import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** 模型清单的解析与回退：网络只有一条注入的 transport，测试不碰 socket。 */
class ModelCatalogTest {

    @Test
    fun `解析 data 数组里的 id 并去重`() {
        val body = """
            {"object":"list","data":[
              {"id":"deepseek-chat","object":"model"},
              {"id":" deepseek-reasoner "},
              {"id":"deepseek-chat"},
              {"id":""},
              {"object":"model"}
            ]}
        """.trimIndent()
        assertEquals(listOf("deepseek-chat", "deepseek-reasoner"), ModelCatalog.parseModelIds(body))
    }

    @Test
    fun `结构不对或不是 JSON 时返回空清单`() {
        assertTrue(ModelCatalog.parseModelIds("not json").isEmpty())
        assertTrue(ModelCatalog.parseModelIds("""{"object":"list"}""").isEmpty())
        assertTrue(ModelCatalog.parseModelIds("""{"data":"nope"}""").isEmpty())
    }

    @Test
    fun `远端成功时用端点清单并并入内置清单`() = runBlocking {
        val catalog = ModelCatalog(transport = { _, _ -> """{"data":[{"id":"qwen-plus"}]}""" })
        val state = catalog.load("https://example.com/v1", "k")
        assertEquals(ModelListSource.REMOTE, state.source)
        assertEquals("qwen-plus", state.models.first())
        assertTrue(state.models.containsAll(ModelCatalog.BUILTIN_MODELS))
        assertFalse(state.failed)
    }

    @Test
    fun `请求失败时回退内置清单并标记失败`() = runBlocking {
        val catalog = ModelCatalog(transport = { _, _ -> throw IllegalStateException("boom") })
        val state = catalog.load("https://example.com/v1", "k")
        assertEquals(ModelListSource.BUILTIN, state.source)
        assertEquals(ModelCatalog.BUILTIN_MODELS, state.models)
        assertTrue(state.failed)
    }

    @Test
    fun `端点返回空清单时也算失败`() = runBlocking {
        val catalog = ModelCatalog(transport = { _, _ -> """{"data":[]}""" })
        val state = catalog.load("https://example.com/v1", "k")
        assertEquals(ModelListSource.BUILTIN, state.source)
        assertTrue(state.failed)
    }

    @Test
    fun `没有 base_url 时不发请求`() = runBlocking {
        var calls = 0
        val catalog = ModelCatalog(transport = { _, _ -> calls += 1; """{"data":[]}""" })
        val state = catalog.load("", "")
        assertEquals(0, calls)
        assertEquals(ModelCatalog.BUILTIN_MODELS, state.models)
    }
}
