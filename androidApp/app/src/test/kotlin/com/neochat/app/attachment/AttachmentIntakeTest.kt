package com.neochat.app.attachment

import java.nio.file.Files
import java.nio.file.Path
import java.util.Base64
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

/** 入口流水线：判类型 → 比上限 → 落盘 → （PDF）抽文本。用临时目录代替 `filesDir`。 */
class AttachmentIntakeTest {

    @TempDir
    lateinit var root: Path

    private fun intake(): AttachmentIntake = AttachmentIntake(AttachmentFiles(root.toFile()))

    @Test
    fun `1 MiB 边界的文本通过，多一个字节被拒并给出上限`(): Unit = runBlocking {
        val just = ByteArray(AttachmentLimits.TEXT_BYTES.toInt()) { 'a'.code.toByte() }
        val accepted = intake().ingest("exact.txt", "text/plain", just)
        assertInstanceOf(IntakeOutcome.Accepted::class.java, accepted)

        val over = ByteArray(AttachmentLimits.TEXT_BYTES.toInt() + 1) { 'a'.code.toByte() }
        val rejected = intake().ingest("over.txt", "text/plain", over)
        val failure = assertInstanceOf(IntakeOutcome.Rejected::class.java, rejected)
        assertEquals(AttachmentRejection.TOO_LARGE, failure.reason)
        assertEquals(AttachmentLimits.TEXT_BYTES, failure.limitBytes)
    }

    @Test
    fun `同一份字节两次入库只写一份文件，路径由 sha256 决定`(): Unit = runBlocking {
        val png = Base64.getDecoder().decode(ONE_PIXEL_PNG)
        val first = intake().ingest("shot.png", "image/png", png)
        val second = intake().ingest("shot.png", "image/png", png)
        val a = assertInstanceOf(IntakeOutcome.Accepted::class.java, first).draft
        val b = assertInstanceOf(IntakeOutcome.Accepted::class.java, second).draft

        assertEquals(a.sha256, b.sha256)
        assertEquals(a.localPath, b.localPath)
        assertEquals("attachments/${a.sha256}/shot.png", a.localPath)
        assertTrue(Files.isRegularFile(root.resolve(a.localPath)))
        assertEquals(1, Files.list(root.resolve("attachments")).use { it.count() }.toInt())
    }

    @Test
    fun `UTF-8 坏字节被拒，不拿替换字符冒充正文`(): Unit = runBlocking {
        val broken = byteArrayOf(0xC3.toByte(), 0x28, 0x0A)
        val outcome = intake().ingest("bad.txt", "text/plain", broken)
        val failure = assertInstanceOf(IntakeOutcome.Rejected::class.java, outcome)
        assertEquals(AttachmentRejection.NOT_UTF8, failure.reason)
    }

    @Test
    fun `文本附件把正文留在草稿里，供请求拼 text part`(): Unit = runBlocking {
        val body = "# 标题\n正文两行".toByteArray()
        val outcome = intake().ingest("notes.md", "text/plain", body)
        val draft = assertInstanceOf(IntakeOutcome.Accepted::class.java, outcome).draft
        assertEquals(AttachmentKind.TEXT, draft.kind)
        assertEquals("# 标题\n正文两行", draft.extractedText)
    }

    @Test
    fun `空文件被拒`(): Unit = runBlocking {
        val outcome = intake().ingest("empty.txt", "text/plain", ByteArray(0))
        assertEquals(AttachmentRejection.EMPTY, assertInstanceOf(IntakeOutcome.Rejected::class.java, outcome).reason)
    }

    private companion object {
        /** 1×1 红色 PNG（标准库 base64，不来自网络）。 */
        const val ONE_PIXEL_PNG: String =
            "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8BQDwAEhQGAhKmMIQAAAABJRU5ErkJggg=="
    }
}
