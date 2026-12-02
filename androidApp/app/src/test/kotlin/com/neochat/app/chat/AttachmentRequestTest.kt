package com.neochat.app.chat

import com.neochat.app.attachment.AttachmentFiles
import com.neochat.app.attachment.AttachmentIntake
import com.neochat.protocol.StreamEvent
import com.neochat.protocol.request.ChatRequest
import com.neochat.protocol.request.MessagePart
import com.neochat.protocol.request.OpenAiChatProvider
import com.neochat.protocol.request.OpenAiChatRequestBuilder
import java.nio.file.Files
import java.nio.file.Path
import java.util.Base64
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

/**
 * 从"用户选了文件"到"请求体里出现 image part"的整条链路：
 * 真 ViewModel、真落盘、真协议层构造；只把网络与数据库换成假实现。
 */
class AttachmentRequestTest {

    @TempDir
    lateinit var root: Path

    private val provider = ProviderConfigStore(
        ProviderConfig(baseUrl = "https://api.example.com/v1", apiKey = "unit-test-key", model = "vision-model"),
    )

    private class RecordingEngine : ChatEngine {
        val requests: MutableList<ChatRequest> = mutableListOf()
        var reader: AttachmentReader? = null

        override fun start(
            request: ChatRequest,
            attachments: AttachmentReader,
            onEvent: (StreamEvent) -> Unit,
        ): ChatRun {
            requests += request
            reader = attachments
            return ChatRun { }
        }

        override fun close(): Unit = Unit
    }

    private fun viewModel(engine: ChatEngine, store: FakeChatStore): ChatViewModel = ChatViewModel(
        engine = engine,
        provider = provider,
        store = store,
        scope = CoroutineScope(Dispatchers.Unconfined),
        intake = AttachmentIntake(AttachmentFiles(root.toFile())),
        io = Dispatchers.Unconfined,
    )

    @Test
    fun `选了图片后 ChatRequest 里是 image part，body 的 data URL 前缀正确`() {
        val engine = RecordingEngine()
        val store = FakeChatStore()
        val model = viewModel(engine, store)
        val png = Base64.getDecoder().decode(ONE_PIXEL_PNG)

        model.attach("shot.png", "image/png", png)
        model.updateDraft("这是什么")
        model.submit()

        val request = engine.requests.single()
        val userParts = request.messages.last().parts
        assertTrue(userParts.any { it is MessagePart.Text && it.text == "这是什么" })
        val image = userParts.filterIsInstance<MessagePart.Image>().single()
        assertEquals("image/png", image.mime)
        assertEquals("auto", image.detail)
        val bound = model.state.value.messages.first { it.role == MessageRole.USER }.attachments.single().dbId
        assertEquals(bound, image.dataRef)

        val reader = requireNotNull(engine.reader)
        val encoded = requireNotNull(reader.read(image.dataRef))
        assertEquals("image/png", encoded.mime)
        assertEquals(Base64.getEncoder().encodeToString(png), encoded.base64)

        val spec = OpenAiChatRequestBuilder.build(
            request = request,
            provider = OpenAiChatProvider(baseUrl = "https://api.example.com/v1", apiKey = "unit-test-key"),
            attachment = { id -> requireNotNull(reader.read(id)) },
        )
        val body = String(spec.body, Charsets.UTF_8)
        assertTrue(body.contains("\"type\":\"image_url\""), body)
        assertTrue(body.contains("data:image/png;base64,"), body)
        assertTrue(body.contains(Base64.getEncoder().encodeToString(png)), body)
    }

    @Test
    fun `文本附件以 text part 附加，抬头带文件名，不发 image part`() {
        val engine = RecordingEngine()
        val model = viewModel(engine, FakeChatStore())
        val body = "# 周报\n本周三件事".toByteArray()

        model.attach("weekly.md", "text/plain", body)
        model.updateDraft("帮我摘要")
        model.submit()

        val parts = engine.requests.single().messages.last().parts
        assertTrue(parts.none { it is MessagePart.Image })
        val text = parts.filterIsInstance<MessagePart.Text>().joinToString("\n") { it.text }
        assertTrue(text.contains("附件：weekly.md"), text)
        assertTrue(text.contains("本周三件事"), text)
    }

    @Test
    fun `附件先落在输入栏 chip 上，发出后随用户消息进气泡`() {
        val model = viewModel(RecordingEngine(), FakeChatStore())
        model.attach("shot.png", "image/png", Base64.getDecoder().decode(ONE_PIXEL_PNG))

        val pending = model.state.value.pending.single()
        assertEquals(AttachmentStatus.READY, pending.status)
        assertTrue(pending.sha256.isNotEmpty())
        assertTrue(Files.isRegularFile(root.resolve(pending.localPath)))

        model.updateDraft("看图")
        model.submit()

        val state = model.state.value
        assertTrue(state.pending.isEmpty(), "发出后 chip 清空")
        val user = state.messages.first { it.role == MessageRole.USER }
        assertEquals(1, user.attachments.size)
        assertEquals("shot.png", user.attachments.single().name)
        assertTrue(user.attachments.single().dbId.orEmpty().isNotEmpty())
    }

    @Test
    fun `失败的文件留在 chip 上并给出原因，不进消息也不进请求`() {
        val engine = RecordingEngine()
        val model = viewModel(engine, FakeChatStore())
        model.attach("huge.txt", "text/plain", ByteArray(1_048_577) { 'a'.code.toByte() })

        val chip = model.state.value.pending.single()
        assertEquals(AttachmentStatus.FAILED, chip.status)
        assertFalse(model.state.value.canSend)

        model.removeAttachment(chip.id)
        assertTrue(model.state.value.pending.isEmpty())
        assertTrue(engine.requests.isEmpty())
    }

    private companion object {
        /** 1×1 红色 PNG。 */
        const val ONE_PIXEL_PNG: String =
            "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8BQDwAEhQGAhKmMIQAAAABJRU5ErkJggg=="
    }
}
