package com.neochat.app.attachment

import android.content.Context
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.text.PDFTextStripper
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** PDF 文本层的抽取结果：正文 + 页数（页数进 `attachment.page_count`）。 */
public data class ExtractedPdf(public val text: String, public val pageCount: Int)

/**
 * 协议层（OpenAI 兼容）不支持原样发 PDF，所以 PDF 必须先在本地抽文本（`providers.md` §3.1）。
 * 抽不出文本层时返回 null——扫描件是"没有文本"，不是"解析失败"，界面据此提示不支持。
 */
public fun interface PdfTextSource {
    public suspend fun extract(bytes: ByteArray, onProgress: (page: Int, total: Int) -> Unit): ExtractedPdf?
}

/**
 * PdfBox-Android 实现（Apache-2.0）。逐页抽取：每页之间是一次取消点，抽完一页回调一次进度，
 * 所以几百页的 PDF 也能停下来，进度条也有真实分母。
 */
public class PdfBoxTextSource(private val context: Context) : PdfTextSource {

    override suspend fun extract(bytes: ByteArray, onProgress: (page: Int, total: Int) -> Unit): ExtractedPdf? =
        withContext(Dispatchers.Default) {
            PDFBoxResourceLoader.init(context.applicationContext)
            PDDocument.load(bytes).use { document ->
                val total = document.numberOfPages
                if (total <= 0) return@withContext null
                val stripper = PDFTextStripper()
                stripper.sortByPosition = true
                val pages = ArrayList<String>(total)
                for (page in 1..total) {
                    coroutineContext.ensureActive()
                    stripper.startPage = page
                    stripper.endPage = page
                    pages += stripper.getText(document).trim()
                    onProgress(page, total)
                }
                val text = pages.filter { it.isNotEmpty() }.joinToString("\n\n")
                if (text.isBlank()) null else ExtractedPdf(text = text, pageCount = total)
            }
        }
}
