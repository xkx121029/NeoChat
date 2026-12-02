package com.neochat.app.ui.chat

import com.neochat.app.chat.ModelEntry
import com.neochat.app.chat.ProviderEntry
import com.neochat.app.chat.ProviderProtocol
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

/** 聊天页两处入口的判定逻辑：都不碰 Android，纯 JVM 断言。 */
class ChatWiringTest {

    @Test
    fun `只有斜杠开头才触发提示词面板，斜杠之后的文字进搜索框`() {
        assertEquals("", promptQuery("/"))
        assertEquals("翻译 这段", promptQuery("/翻译 这段"))
        assertEquals("", promptQuery("   /   "))
        assertNull(promptQuery(""))
        assertNull(promptQuery("你好 / 世界"))
    }

    @Test
    fun `模型清单把库里已配置的排在端点清单前面并去重`() {
        val providers = listOf(
            ProviderEntry(
                id = "p1",
                name = "本地",
                protocol = ProviderProtocol.OPENAI_COMPATIBLE,
                baseUrl = "http://127.0.0.1:11434/v1",
                hasKey = true,
                models = listOf(ModelEntry("m1", "p1", "deepseek-chat", "DeepSeek")),
            ),
        )
        assertEquals(
            listOf("deepseek-chat", "gpt-4o", "qwen-plus"),
            modelChoices(providers, listOf("gpt-4o", "deepseek-chat", "qwen-plus", " ")),
        )
        assertEquals(emptyList<String>(), modelChoices(emptyList(), emptyList()))
    }
}
