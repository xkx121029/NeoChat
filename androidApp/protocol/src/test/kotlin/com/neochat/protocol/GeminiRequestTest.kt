package com.neochat.protocol

import com.neochat.protocol.request.AttachmentBytes
import com.neochat.protocol.request.ChatMessage
import com.neochat.protocol.request.ChatRequest
import com.neochat.protocol.request.ChatRole
import com.neochat.protocol.request.GeminiChatRequestBuilder
import com.neochat.protocol.request.GeminiProvider
import com.neochat.protocol.request.MessagePart
import com.neochat.protocol.request.ModelCatalog
import com.neochat.protocol.request.Reasoning
import com.neochat.protocol.request.ResponseFormat
import com.neochat.protocol.request.Sampling
import com.neochat.protocol.request.ToolChoice
import com.neochat.protocol.request.ToolSpec
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** providers.md §3.5 / §4：Gemini 请求构造与模型列表。 */
class GeminiRequestTest {

    private val provider = GeminiProvider(
        baseUrl = "https://generativelanguage.googleapis.com/v1beta/",
        apiKey = "AIza-test-key-0001",
    )

    private val image = AttachmentBytes(mime = "image/jpeg", base64 = "AAAA")

    @Test
    fun `endpoint 固定 alt=sse 且 extra_query 按字典序并覆盖同名参数`() {
        val trace = ProtocolTrace()
        println("GEM endpoint=${GeminiChatRequestBuilder.endpoint(provider, "gemini-2.0-flash")}")
        assertEquals(
            "https://generativelanguage.googleapis.com/v1beta/models/gemini-2.0-flash:streamGenerateContent?alt=sse",
            GeminiChatRequestBuilder.endpoint(provider, "gemini-2.0-flash"),
        )
        val withExtra = provider.copy(extraQuery = mapOf("zeta" to "1", "alt" to "json", "alpha" to "2"))
        // 诊断打印不带 trace：带 trace 的调用会再计一次 query_override，断言就变成数调用次数。
        println("GEM endpoint+extra=${GeminiChatRequestBuilder.endpoint(withExtra, "m")}")
        assertEquals(
            "https://generativelanguage.googleapis.com/v1beta/models/m:streamGenerateContent?alt=json&alpha=2&zeta=1",
            GeminiChatRequestBuilder.endpoint(withExtra, "m", trace),
        )
        assertEquals(1L, trace.value("query_override"))
    }

    @Test
    fun `key 只走 x-goog-api-key 头`() {
        val headers = GeminiChatRequestBuilder.headers(provider)
        println("GEM headers=$headers")
        assertEquals("AIza-test-key-0001", headers["x-goog-api-key"])
        assertFalse(headers.containsKey("Authorization"))
        val spec = GeminiChatRequestBuilder.build(ChatRequest(model = "m"), provider).spec
        assertFalse(spec.url.contains("key="), "key 不得进 query")
    }

    @Test
    fun `角色映射与连续同角色合并 system 走 systemInstruction`() {
        val request = ChatRequest(
            model = "gemini-2.0-flash",
            system = "你是助手",
            messages = listOf(
                ChatMessage(ChatRole.USER, listOf(MessagePart.Text("第一句"))),
                ChatMessage(ChatRole.USER, listOf(MessagePart.Text("第二句"))),
                ChatMessage(ChatRole.ASSISTANT, listOf(MessagePart.Text("回答"))),
                ChatMessage(ChatRole.USER, listOf(MessagePart.Image("image/jpeg", "att_1"))),
            ),
        )
        val body = GeminiChatRequestBuilder.body(request, provider) { image }
        println("GEM contents=${Json.write(body.field("contents")!!)}")
        val contents = (body.field("contents") as JsonValue.Arr).items.map { it as JsonValue.Obj }
        assertEquals(listOf("user", "model", "user"), contents.map { it.field("role").toStringOf() })
        val firstParts = (contents[0].field("parts") as JsonValue.Arr).items
        assertEquals(2, firstParts.size, "两条连续 user 合并为一条")
        assertEquals(
            "{\"parts\":[{\"text\":\"你是助手\"}]}",
            Json.write(body.field("systemInstruction")!!),
        )
        val imagePart = (contents[2].field("parts") as JsonValue.Arr).items[0] as JsonValue.Obj
        assertEquals("image/jpeg", imagePart.field("inlineData")?.field("mimeType").toStringOf())
        assertEquals("AAAA", imagePart.field("inlineData")?.field("data").toStringOf())
    }

    @Test
    fun `工具结果包成 functionResponse 用调用名 字符串结果包成 result 对象`() {
        val request = ChatRequest(
            model = "m",
            messages = listOf(
                ChatMessage(
                    ChatRole.ASSISTANT,
                    listOf(MessagePart.ToolCall("call_0", "lookup", "{\"q\":\"x\"}")),
                ),
                ChatMessage(ChatRole.TOOL, listOf(MessagePart.ToolResult(true, "\"纯文本\"")), toolCallId = "call_0"),
                ChatMessage(ChatRole.TOOL, listOf(MessagePart.ToolResult(true, "{\"n\":1}")), toolCallId = "call_0"),
            ),
        )
        val body = GeminiChatRequestBuilder.body(request, provider) { image }
        println("GEM tool parts=${Json.write(body.field("contents")!!)}")
        val contents = (body.field("contents") as JsonValue.Arr).items.map { it as JsonValue.Obj }
        val callPart = (contents[0].field("parts") as JsonValue.Arr).items[0] as JsonValue.Obj
        assertEquals("lookup", callPart.field("functionCall")?.field("name").toStringOf())
        assertEquals("{\"q\":\"x\"}", Json.write(callPart.field("functionCall")!!.field("args")!!))
        val responses = (contents[1].field("parts") as JsonValue.Arr).items.map { it as JsonValue.Obj }
        assertEquals(2, responses.size)
        assertEquals("lookup", responses[0].field("functionResponse")?.field("name").toStringOf())
        assertEquals("{\"result\":\"纯文本\"}", Json.write(responses[0].field("functionResponse")!!.field("response")!!))
        assertEquals("{\"n\":1}", Json.write(responses[1].field("functionResponse")!!.field("response")!!))
    }

    @Test
    fun `thinkingConfig 由 effort 与 budget 两种模式给出`() {
        val byEffort = GeminiChatRequestBuilder.body(
            ChatRequest(model = "m", reasoning = Reasoning(mode = "effort", effort = "low")),
            provider,
        ) { image }
        val byBudget = GeminiChatRequestBuilder.body(
            ChatRequest(model = "m", reasoning = Reasoning(mode = "budget", budgetTokens = 2048)),
            provider,
        ) { image }
        val off = GeminiChatRequestBuilder.body(
            ChatRequest(model = "m", reasoning = Reasoning(mode = "off", effort = "high")),
            provider,
        ) { image }
        println("GEM thinkingConfig effort=${Json.write(byEffort.field("thinkingConfig")!!)}")
        assertEquals("{\"thinkingBudget\":1024}", Json.write(byEffort.field("thinkingConfig")!!))
        assertEquals("{\"thinkingBudget\":2048}", Json.write(byBudget.field("thinkingConfig")!!))
        assertNull(off.field("thinkingConfig"))
    }

    @Test
    fun `generationConfig 与 json_schema 响应格式`() {
        val body = GeminiChatRequestBuilder.body(
            ChatRequest(
                model = "m",
                sampling = Sampling(
                    temperature = 0.2, topP = 0.9, maxOutputTokens = 256, stop = listOf("END"), seed = 7,
                ),
                responseFormat = ResponseFormat.JsonSchema("reply", "{\"type\":\"object\"}"),
            ),
            provider,
        ) { image }
        val config = Json.write(body.field("generationConfig")!!)
        println("GEM generationConfig=$config")
        assertTrue(config.contains("\"temperature\":0.2"))
        assertTrue(config.contains("\"topP\":0.9"))
        assertTrue(config.contains("\"maxOutputTokens\":256"))
        assertTrue(config.contains("\"stopSequences\":[\"END\"]"))
        assertTrue(config.contains("\"seed\":7"))
        assertTrue(config.contains("\"responseMimeType\":\"application/json\""))
        assertTrue(config.contains("\"responseSchema\":{\"type\":\"object\"}"))
    }

    @Test
    fun `toolConfig 三种模式与 allowedFunctionNames`() {
        val tools = listOf(ToolSpec("search", "d", "{\"type\":\"object\"}"))
        fun configOf(choice: ToolChoice): String {
            val body = GeminiChatRequestBuilder.body(
                ChatRequest(model = "m", tools = tools, toolChoice = choice),
                provider,
            ) { image }
            return Json.write(body.field("toolConfig")!!)
        }
        println("GEM toolConfig auto=${configOf(ToolChoice.Auto)}")
        assertEquals("{\"functionCallingConfig\":{\"mode\":\"AUTO\"}}", configOf(ToolChoice.Auto))
        assertEquals("{\"functionCallingConfig\":{\"mode\":\"NONE\"}}", configOf(ToolChoice.None))
        assertEquals(
            "{\"functionCallingConfig\":{\"allowedFunctionNames\":[\"search\"],\"mode\":\"ANY\"}}",
            configOf(ToolChoice.Named("search")),
        )
    }

    @Test
    fun `模型列表 URL 与解析`() {
        println("GEM models endpoint=${ModelCatalog.geminiEndpoint(provider)}")
        assertEquals(
            "https://generativelanguage.googleapis.com/v1beta/models?pageSize=1000",
            ModelCatalog.geminiEndpoint(provider),
        )
        val payload = "{\"models\":[{\"name\":\"models/gemini-2.0-flash\",\"displayName\":\"Gemini 2.0 Flash\"," +
            "\"inputTokenLimit\":1048576,\"outputTokenLimit\":8192," +
            "\"supportedGenerationMethods\":[\"generateContent\",\"countTokens\"]}]}"
        val models = ModelCatalog.parseGemini(payload)
        println("GEM models=$models")
        assertEquals("gemini-2.0-flash", models[0].id)
        assertEquals("Gemini 2.0 Flash", models[0].displayName)
        assertEquals(1_048_576L, models[0].contextWindow)
        assertEquals(8192L, models[0].maxOutput)
        assertEquals(listOf("generateContent", "countTokens"), models[0].methods)
        assertEquals("AIza-test-key-0001", ModelCatalog.geminiHeaders(provider)["x-goog-api-key"])
    }

    private fun JsonValue?.toStringOf(): String? = (this as? JsonValue.Str)?.value
}
