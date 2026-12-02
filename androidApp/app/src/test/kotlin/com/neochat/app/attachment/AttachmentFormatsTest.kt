package com.neochat.app.attachment

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

/** 类型判定、上限、哈希与文件名：纯函数，不碰 Android，也不写盘。 */
class AttachmentFormatsTest {

    @Test
    fun `sha256 与标准实现一致`() {
        assertEquals(
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
            AttachmentFormats.sha256Hex("abc".toByteArray()),
        )
    }

    @Test
    fun `图片按文件头判定，扩展名骗人也不影响`() {
        val png = byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte(), 0, 0)
        assertEquals(AttachmentKind.IMAGE, AttachmentFormats.kindOf("photo.txt", "text/plain", png))
        assertEquals("image/png", AttachmentFormats.mimeOf(AttachmentKind.IMAGE, "photo.txt", "text/plain", png))
    }

    @Test
    fun `扩展名决定文本、代码与 PDF`() {
        val text = "hello".toByteArray()
        assertEquals(AttachmentKind.TEXT, AttachmentFormats.kindOf("notes.md", null, text))
        assertEquals(AttachmentKind.CODE, AttachmentFormats.kindOf("Main.kt", null, text))
        assertEquals(AttachmentKind.PDF, AttachmentFormats.kindOf("paper.pdf", null, text))
        assertNull(AttachmentFormats.kindOf("clip.mov", "video/quicktime", "....".toByteArray()))
    }

    @Test
    fun `文件名去掉路径与危险字符，扩展名保留`() {
        assertEquals("report.pdf", AttachmentFormats.safeFileName("/sdcard/Download/report.pdf"))
        assertEquals("a_b.kt", AttachmentFormats.safeFileName("a:b.kt"))
        assertEquals("attachment", AttachmentFormats.safeFileName("  "))
    }

    @Test
    fun `超过 1 MiB 的文本类上限由 kind 决定`() {
        assertEquals(1_048_576L, AttachmentLimits.of(AttachmentKind.TEXT))
        assertEquals(1_048_576L, AttachmentLimits.of(AttachmentKind.CODE))
        assertEquals(10_485_760L, AttachmentLimits.of(AttachmentKind.IMAGE))
        assertEquals(1_048_576L, AttachmentLimits.of(AttachmentKind.DOC))
    }

    @Test
    fun `字节数格式化成一位小数`() {
        assertEquals("820 B", formatByteSize(820))
        assertEquals("1.0 KB", formatByteSize(1024))
        assertEquals("1.5 MB", formatByteSize(1024L * 1024L * 3L / 2L))
    }
}
