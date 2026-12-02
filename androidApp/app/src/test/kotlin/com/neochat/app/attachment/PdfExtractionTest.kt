package com.neochat.app.attachment

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * PDF 抽取的实数验证：夹具是 `tools/pdf-fixture.py` 生成的 2 页文本层 PDF（`src/test/resources/fixtures`），
 * 断言"抽出来的文本非空且包含夹具里的句子"，不是"调用了抽取器"。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PdfExtractionTest {

    @get:Rule
    public val temp: TemporaryFolder = TemporaryFolder()

    private val context: Context = ApplicationProvider.getApplicationContext()

    private fun fixture(): ByteArray =
        requireNotNull(javaClass.getResourceAsStream("/fixtures/minimal-text.pdf")).readBytes()

    @Test
    fun `文本层 PDF 抽出非空文本并带页数`(): Unit = runBlocking {
        val pages = mutableListOf<Int>()
        val extracted = PdfBoxTextSource(context).extract(fixture()) { page, total ->
            pages += page
            assertEquals(2, total)
        }
        assertNotNull(extracted)
        val text = requireNotNull(extracted).text
        assertTrue("抽出的文本为空", text.isNotBlank())
        assertTrue(text, text.contains("NeoChat attachment fixture"))
        assertTrue(text, text.contains("Page 2: text layer present"))
        assertEquals(2, extracted.pageCount)
        assertEquals(listOf(1, 2), pages)
    }

    @Test
    fun `入口流水线把 PDF 抽成文本附件`(): Unit = runBlocking {
        val intake = AttachmentIntake(AttachmentFiles(temp.newFolder("files")), PdfBoxTextSource(context))
        val outcome = intake.ingest("fixture.pdf", "application/pdf", fixture())
        val draft = (outcome as IntakeOutcome.Accepted).draft
        assertEquals(AttachmentKind.PDF, draft.kind)
        assertEquals(2, draft.pageCount)
        assertTrue(draft.extractedText.orEmpty().contains("NeoChat attachment fixture"))
        assertTrue(temp.root.walk().any { it.isFile && it.name.endsWith(".pdf") })
    }

    @Test
    fun `坏字节报解析失败而不是抛出去`(): Unit = runBlocking {
        val intake = AttachmentIntake(AttachmentFiles(temp.newFolder("broken")), PdfBoxTextSource(context))
        val outcome = intake.ingest("broken.pdf", "application/pdf", "not a pdf".toByteArray())
        assertEquals(
            AttachmentRejection.PDF_BROKEN,
            (outcome as IntakeOutcome.Rejected).reason,
        )
    }
}
