package com.neochat.protocol

import com.neochat.protocol.request.AnthropicChatRequestBuilder
import com.neochat.protocol.request.AnthropicProvider
import com.neochat.protocol.request.AttachmentBytes
import com.neochat.protocol.request.ChatMessage
import com.neochat.protocol.request.ChatRequest
import com.neochat.protocol.request.ChatRole
import com.neochat.protocol.request.MessagePart
import com.neochat.protocol.request.ModelCatalog
import com.neochat.protocol.request.Reasoning
import com.neochat.protocol.request.Sampling
import com.neochat.protocol.request.ToolChoice
import com.neochat.protocol.request.ToolSpec
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** providers.md §3.4 / §4：Anthropic 请求构造与模型列表。 */
class AnthropicRequestTest {

    private val provider = AnthropicProvider(baseUrl = "https://api.anthropic.com/v1/", apiKey = "sk-ant-test-0001")

    private val image = AttachmentBytes(mime = "image/png", base64 = "iVBORw0KGgo=")

    @Test
    fun `endpoint 与头：x-api-key、anthropic-version、beta`() {
        println("ANT endpoint=${AnthropicChatRequestBuilder.endpoint(provider)}")
        assertEquals("https://api.anthropic.com/v1/messages", AnthropicChatRequestBuilder.endpoint(provider))
        val withSuffix = provider.copy(
            baseUrl = "https://gw.example.com/v1/messages", extraQuery = mapOf("beta" to "1"),
        )
        assertEquals("https://gw.example.com/v1/messages?beta=1", AnthropicChatRequestBuilder.endpoint(withSuffix))
        val headers = AnthropicChatRequestBuilder.headers(provider.copy(betas = listOf("prompt-caching-2024-07-31")))
        println("ANT headers=$headers")
        assertEquals("sk-ant-test-0001", headers["x-api-key"])
        assertEquals("2023-06-01", headers["anthropic-version"])
        assertEquals("prompt-caching-2024-07-31", headers["anthropic-beta"])
        assertFalse(headers.containsKey("Authorization"))
    }

    @Test
    fun `system 走顶层字符串 max_tokens 缺失时取默认`() {
        val body = AnthropicChatRequestBuilder.body(
            ChatRequest(model = "claude-sonnet-4", system = "你是助手", messages = emptyList()),
            provider.copy(defaultMaxOutputTokens = 2048),
        ) { image }
        println("ANT body.system=${Json.write(body)}")
        assertEquals("\"你是助手\"", Json.write(body.field("system")!!))
        assertEquals("2048", (body.field("max_tokens") as JsonValue.Num).raw)
        assertEquals("true", Json.write(body.field("stream")!!))
    }

    @Test
    fun `连续 tool 消息合并为一条 user 消息的多个 tool_result 块`() {
        val request = ChatRequest(
            model = "claude-sonnet-4",
            messages = listOf(
                ChatMessage(ChatRole.USER, listOf(MessagePart.Text("查两件事"))),
                ChatMessage(
                    ChatRole.ASSISTANT,
                    listOf(
                        MessagePart.Text("好"),
                        MessagePart.ToolCall("call_a", "weather", "{\"city\":\"北京\"}"),
                        MessagePart.ToolCall("call_b", "time", "{}"),
                    ),
                ),
                ChatMessage(ChatRole.TOOL, listOf(MessagePart.ToolResult(true, "{\"t\":21}")), toolCallId = "call_a"),
                ChatMessage(ChatRole.TOOL, listOf(MessagePart.ToolResult(false, "boom")), toolCallId = "call_b"),
            ),
        )
        val body = AnthropicChatRequestBuilder.body(request, provider) { image }
        val messages = (body.field("messages") as JsonValue.Arr).items.map { it as JsonValue.Obj }
        println("ANT messages=${Json.write(body.field("messages")!!)}")
        assertEquals(3, messages.size)
        assertEquals("assistant", messages[1].field("role").toStringOf())
        val toolBlocks = (messages[2].field("content") as JsonValue.Arr).items.map { it as JsonValue.Obj }
        assertEquals("user", messages[2].field("role").toStringOf())
        assertEquals(2, toolBlocks.size)
        assertEquals("call_a", toolBlocks[0].field("tool_use_id").toStringOf())
        assertEquals("call_b", toolBlocks[1].field("tool_use_id").toStringOf())
        assertEquals("tool_result", toolBlocks[0].field("type").toStringOf())
        val toolUse = (messages[1].field("content") as JsonValue.Arr).items.map { it as JsonValue.Obj }
            .first { it.field("type").toStringOf() == "tool_use" }
        assertEquals("call_a", toolUse.field("id").toStringOf())
        assertEquals("{\"city\":\"北京\"}", Json.write(toolUse.field("input")!!))
    }

    @Test
    fun `空文本块被过滤以免 400`() {
        val request = ChatRequest(
            model = "m",
            messages = listOf(
                ChatMessage(ChatRole.USER, listOf(MessagePart.Text(""), MessagePart.Text("正文"))),
                ChatMessage(ChatRole.ASSISTANT, listOf(MessagePart.Text(""))),
            ),
        )
        val body = AnthropicChatRequestBuilder.body(request, provider) { image }
        val messages = (body.field("messages") as JsonValue.Arr).items
        println("ANT empty-text messages=${Json.write(body.field("messages")!!)}")
        assertEquals(1, messages.size)
    }

    @Test
    fun `thinking 开启时强制 temperature 为 1 且不发 top_p 并报降级`() {
        val request = ChatRequest(
            model = "claude-sonnet-4",
            sampling = Sampling(temperature = 0.7, topP = 0.9),
            reasoning = Reasoning(mode = "effort", effort = "high"),
        )
        val built = AnthropicChatRequestBuilder.build(request, provider) { image }
        val body = built.spec.body.toString(Charsets.UTF_8)
        println("ANT thinking body=$body")
        println("ANT thinking notices=${built.notices}")
        assertTrue(body.contains("\"temperature\":1"))
        assertFalse(body.contains("top_p"))
        assertTrue(body.contains("\"thinking\":{\"budget_tokens\":16384,\"type\":\"enabled\"}"))
        assertEquals(1, built.notices.size)
        assertEquals(NoticeCode.PROVIDER_DOWNGRADED, built.notices[0].code)
        assertEquals(listOf("temperature", "top_p"), built.notices[0].params["dropped"])
    }

    @Test
    fun `thinking 的 budget 被压到模型上限的 80%`() {
        val capped = provider.copy(modelMaxOutputTokens = 10_000)
        val body = AnthropicChatRequestBuilder.body(
            ChatRequest(model = "m", reasoning = Reasoning(mode = "effort", effort = "high")),
            capped,
        ) { image }
        println("ANT capped thinking=${Json.write(body.field("thinking")!!)}")
        assertEquals("8000", (body.field("thinking")?.field("budget_tokens") as JsonValue.Num).raw)
    }

    @Test
    fun `没有 temperature 时才发 top_p，tool_choice 三种形态`() {
        val topPOnly = AnthropicChatRequestBuilder.body(
            ChatRequest(model = "m", sampling = Sampling(topP = 0.5)),
            provider,
        ) { image }
        println("ANT top_p only=${Json.write(topPOnly)}")
        assertEquals("0.5", (topPOnly.field("top_p") as JsonValue.Num).raw)
        assertNull(topPOnly.field("temperature"))

        val tools = listOf(ToolSpec("search", "d", "{\"type\":\"object\",\"properties\":{}}"))
        val auto = AnthropicChatRequestBuilder.body(
            ChatRequest(model = "m", tools = tools, toolChoice = ToolChoice.Auto),
            provider,
        ) { image }
        val required = AnthropicChatRequestBuilder.body(
            ChatRequest(model = "m", tools = tools, toolChoice = ToolChoice.Required),
            provider,
        ) { image }
        val named = AnthropicChatRequestBuilder.body(
            ChatRequest(model = "m", tools = tools, toolChoice = ToolChoice.Named("search")),
            provider,
        ) { image }
        println("ANT tool_choice auto=${Json.write(auto.field("tool_choice")!!)}")
        assertEquals("{\"type\":\"auto\"}", Json.write(auto.field("tool_choice")!!))
        assertEquals("{\"type\":\"any\"}", Json.write(required.field("tool_choice")!!))
        // JSON 对象键序无语义（Json.write 统一按键名排序），结构化比对而不是比字符串。
        assertEquals(
            Json.obj("type" to JsonValue.Str("tool"), "name" to JsonValue.Str("search")),
            named.field("tool_choice"),
        )
        val toolName = ((auto.field("tools") as JsonValue.Arr).items[0] as JsonValue.Obj).field("name").toStringOf()
        assertEquals("search", toolName)
    }

    @Test
    fun `模型列表 URL 与解析`() {
        println("ANT models endpoint=${ModelCatalog.anthropicEndpoint(provider)}")
        assertEquals("https://api.anthropic.com/v1/models?limit=1000", ModelCatalog.anthropicEndpoint(provider))
        val payload = "{\"data\":[{\"id\":\"claude-sonnet-4\",\"display_name\":\"Claude Sonnet 4\"," +
            "\"created_at\":\"2025-05-14T00:00:00Z\"},{\"id\":\"claude-opus-4\"}],\"has_more\":false}"
        val models = ModelCatalog.parseAnthropic(payload)
        println("ANT models=$models")
        assertEquals(listOf("claude-sonnet-4", "claude-opus-4"), models.map { it.id })
        assertEquals("Claude Sonnet 4", models[0].displayName)
        assertEquals("2025-05-14T00:00:00Z", models[0].createdAt)
        assertEquals("sk-ant-test-0001", ModelCatalog.anthropicHeaders(provider)["x-api-key"])
    }

    private fun JsonValue?.toStringOf(): String? = (this as? JsonValue.Str)?.value
}
