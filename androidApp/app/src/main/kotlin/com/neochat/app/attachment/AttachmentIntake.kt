package com.neochat.app.attachment

import java.nio.ByteBuffer
import kotlin.coroutines.cancellation.CancellationException

/** 选中一个文件之后的结果：能发就给出草稿，不能发就给出原因与上限（界面要显示具体数字）。 */
public sealed interface IntakeOutcome {

    public data class Accepted(public val draft: AttachmentDraft) : IntakeOutcome

    public data class Rejected(
        public val reason: AttachmentRejection,
        public val limitBytes: Long = 0L,
    ) : IntakeOutcome
}

/**
 * 附件入口：判类型 → 比上限 → 算 sha256 → 落私有目录 → （PDF）抽文本。
 *
 * 这一步只写文件、不写库：库里的 `attachment` / `message_attachment` 行随消息一起落
 * （`ChatStore.beginTurn`），所以用户删掉 chip 不会留下引用计数为 0 的孤儿行。
 */
public class AttachmentIntake(
    private val files: AttachmentFiles,
    private val pdf: PdfTextSource? = null,
) {

    public fun readBytes(localPath: String): ByteArray? = files.read(localPath)

    public fun readText(localPath: String): String? = files.readText(localPath)

    // 校验流水线：类型/大小/编码/PDF 各自早退，改单一出口要靠包裹类型或嵌套
    @Suppress("ReturnCount")
    public suspend fun ingest(
        name: String,
        declaredMime: String?,
        bytes: ByteArray,
        onProgress: (page: Int, total: Int) -> Unit = { _, _ -> },
    ): IntakeOutcome {
        if (bytes.isEmpty()) return IntakeOutcome.Rejected(AttachmentRejection.EMPTY)
        val kind = AttachmentFormats.kindOf(name, declaredMime, bytes)
            ?: return IntakeOutcome.Rejected(AttachmentRejection.UNSUPPORTED)
        val limit = AttachmentLimits.of(kind)
        if (bytes.size.toLong() > limit) return IntakeOutcome.Rejected(AttachmentRejection.TOO_LARGE, limit)
        val sha256 = AttachmentFormats.sha256Hex(bytes)
        val base = AttachmentDraft(
            sha256 = sha256,
            name = AttachmentFormats.safeFileName(name),
            mime = AttachmentFormats.mimeOf(kind, name, declaredMime, bytes),
            kind = kind,
            sizeBytes = bytes.size.toLong(),
            localPath = AttachmentFormats.localPath(sha256, name),
        )
        val draft = when (kind) {
            AttachmentKind.TEXT, AttachmentKind.CODE -> {
                val text = decodeUtf8(bytes) ?: return IntakeOutcome.Rejected(AttachmentRejection.NOT_UTF8)
                base.copy(extractedText = text)
            }
            AttachmentKind.PDF -> when (val attempt = extractPdf(bytes, onProgress)) {
                is PdfAttempt.Done -> base.copy(
                    extractedText = attempt.result.text,
                    pageCount = attempt.result.pageCount,
                )
                is PdfAttempt.Failed -> return IntakeOutcome.Rejected(attempt.reason)
            }
            else -> base
        }
        return try {
            files.write(draft, bytes)
            IntakeOutcome.Accepted(draft)
        } catch (_: Exception) {
            IntakeOutcome.Rejected(AttachmentRejection.IO_FAILED)
        }
    }

    private suspend fun extractPdf(bytes: ByteArray, onProgress: (Int, Int) -> Unit): PdfAttempt {
        val source = pdf ?: return PdfAttempt.Failed(AttachmentRejection.UNSUPPORTED)
        return try {
            val extracted = source.extract(bytes, onProgress)
            if (extracted == null || extracted.text.isBlank()) {
                PdfAttempt.Failed(AttachmentRejection.PDF_NO_TEXT)
            } else {
                PdfAttempt.Done(extracted)
            }
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) {
            PdfAttempt.Failed(AttachmentRejection.PDF_BROKEN)
        } catch (_: LinkageError) {
            // 剔除 bouncycastle 后，公钥加密类 PDF 会在类加载期失败；同样按"解析不了"处理，不冒泡到 UI。
            PdfAttempt.Failed(AttachmentRejection.PDF_BROKEN)
        }
    }

    /** 严格 UTF-8：坏字节直接拒绝，不拿 `�` 顶替——编码错的文件塞进上下文只会得到胡说。 */
    private fun decodeUtf8(bytes: ByteArray): String? {
        if (bytes.size >= 2 && (bytes[0] == 0xFF.toByte() || bytes[0] == 0xFE.toByte())) return null
        return runCatching {
            Charsets.UTF_8.newDecoder()
                .decode(ByteBuffer.wrap(bytes))
                .toString()
                .removePrefix("\uFEFF")
        }.getOrNull()
    }

    private sealed interface PdfAttempt {
        data class Done(val result: ExtractedPdf) : PdfAttempt

        data class Failed(val reason: AttachmentRejection) : PdfAttempt
    }
}
