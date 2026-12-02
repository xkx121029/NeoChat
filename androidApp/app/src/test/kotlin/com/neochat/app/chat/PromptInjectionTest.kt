package com.neochat.app.chat

import com.neochat.app.prompt.ClipboardText
import com.neochat.app.prompt.NoPromptCatalog
import com.neochat.app.prompt.PromptCatalog
import com.neochat.app.prompt.PromptCategory
import com.neochat.app.prompt.PromptEnvironment
import com.neochat.app.prompt.PromptLocale
import com.neochat.app.prompt.PromptSettings
import com.neochat.app.prompt.PromptTemplate
import com.neochat.app.prompt.PromptVariable
import com.neochat.protocol.FinishReason
import com.neochat.protocol.StreamEvent
import com.neochat.protocol.request.ChatRequest
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * 自动套用的两条证据都在这里断言：
 * 1. 新会话首条请求的 `system` 非空且变量已解析，第二条请求不再带；
 * 2. 面板选中一条模板后，草稿被填充、`{{user_input}}` 处留下光标、缺的变量原样保留并上报。
 */
class PromptInjectionTest {

    private class FakeEngine : ChatEngine {
        val requests: MutableList<ChatRequest> = mutableListOf()
        private val callbacks: MutableList<(StreamEvent) -> Unit> = mutableListOf()

        override fun start(
            request: ChatRequest,
            attachments: AttachmentReader,
            onEvent: (StreamEvent) -> Unit,
        ): ChatRun {
            requests += request
            callbacks += onEvent
            return ChatRun { }
        }

        override fun close() = Unit

        fun emit(index: Int, event: StreamEvent) {
            callbacks[index](event)
        }
    }

    private class FakePrompts(
        private val loaded: PromptSettings,
        private val templates: List<PromptTemplate> = emptyList(),
    ) : PromptCatalog {

        var saved: PromptSettings? = null

        override suspend fun settings(): PromptSettings = loaded

        override fun prompts(): Flow<List<PromptTemplate>> = MutableStateFlow(templates)

        override suspend fun saveSettings(settings: PromptSettings): Boolean {
            saved = settings
            return true
        }

        override suspend fun saveUserPrompt(title: String, category: PromptCategory, body: String): Boolean = true

        override suspend fun deleteUserPrompt(id: String) = Unit
    }

    private val provider = ProviderConfigStore(
        ProviderConfig(baseUrl = "https://api.example.com/v1", apiKey = "unit-test-key", model = "deepseek-chat"),
    )

    private val store = FakeChatStore()

    private val now = 1_800_000_000_000L

    private val zone = ZoneId.of("Asia/Shanghai")

    private fun environment(clipboard: String?): PromptEnvironment = PromptEnvironment(
        clipboard = ClipboardText { clipboard },
        now = { now },
        zone = { zone },
        locale = { Locale.SIMPLIFIED_CHINESE },
    )

    private fun viewModel(engine: FakeEngine, prompts: PromptCatalog, clipboard: String?): ChatViewModel =
        ChatViewModel(
            engine = engine,
            provider = provider,
            store = store,
            scope = CoroutineScope(Dispatchers.Unconfined),
            prompts = prompts,
            environment = environment(clipboard),
        )

    private val today: String
        get() = DateTimeFormatter.ISO_LOCAL_DATE.format(Instant.ofEpochMilli(now).atZone(zone))

    @Test
    fun `新会话首条请求带系统提示，第二条不带`() {
        val engine = FakeEngine()
        val body = "你是助手。今天 {{date}}，模型 {{model}}，语言 {{locale}}。"
        val vm = viewModel(engine, FakePrompts(PromptSettings(autoApply = true, defaultBody = body)), null)

        vm.startSession()
        vm.updateDraft("第一条")
        vm.submit()

        assertEquals(1, engine.requests.size)
        assertEquals(
            "你是助手。今天 $today，模型 deepseek-chat，语言 zh-CN。",
            engine.requests[0].system,
        )
        engine.emit(0, StreamEvent.Done(1, FinishReason.STOP))

        vm.updateDraft("第二条")
        vm.submit()

        assertEquals(2, engine.requests.size)
        assertNull(engine.requests[1].system)
        assertEquals(2, engine.requests[1].messages.size)
    }

    @Test
    fun `设置里关掉自动套用后首条请求也不带系统提示`() {
        val engine = FakeEngine()
        val prompts = FakePrompts(PromptSettings(autoApply = false, defaultBody = "默认提示词"))
        val vm = viewModel(engine, prompts, null)

        vm.startSession()
        vm.updateDraft("你好")
        vm.submit()

        assertEquals(1, engine.requests.size)
        assertNull(engine.requests[0].system)
    }

    @Test
    fun `默认提示词里的变量在请求体里解析完`() {
        val engine = FakeEngine()
        val body = "剪贴板：{{clipboard}}；模型：{{model}}"
        val vm = viewModel(engine, FakePrompts(PromptSettings(autoApply = true, defaultBody = body)), "一段文本")

        vm.startSession()
        vm.updateDraft("你好")
        vm.submit()

        val system = engine.requests.single().system
        assertNotNull(system)
        assertEquals("剪贴板：一段文本；模型：deepseek-chat", system)
        assertFalse(system!!.contains("{{"))
    }

    @Test
    fun `选中模板填充草稿并把光标放到 user_input 处`() {
        val engine = FakeEngine()
        val template = PromptTemplate(
            id = "user-1",
            title = "自建模板",
            category = PromptCategory.WRITING,
            body = "主题：{{user_input}}，参考：{{clipboard}}",
            variables = listOf(PromptVariable.USER_INPUT, PromptVariable.CLIPBOARD),
            locale = PromptLocale.ZH,
            builtIn = false,
        )
        val vm = viewModel(engine, NoPromptCatalog, "参考正文")

        val unresolved = vm.applyPrompt(template)

        assertEquals("主题：，参考：参考正文", vm.state.value.draft)
        assertEquals(3, vm.state.value.caret?.index)
        assertTrue(unresolved.isEmpty())
    }

    @Test
    fun `缺的变量原样保留并上报`() {
        val engine = FakeEngine()
        val template = PromptTemplate(
            id = "user-2",
            title = "缺剪贴板",
            category = PromptCategory.CODE,
            body = "代码：{{clipboard}}",
            variables = listOf(PromptVariable.CLIPBOARD),
            locale = PromptLocale.ZH,
            builtIn = false,
        )
        val vm = viewModel(engine, NoPromptCatalog, null)

        val unresolved = vm.applyPrompt(template)

        assertEquals("代码：{{clipboard}}", vm.state.value.draft)
        assertEquals(listOf(PromptVariable.CLIPBOARD), unresolved)
    }
}
