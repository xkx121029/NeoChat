package com.neochat.app.attachment

import java.security.MessageDigest

/** DDL `attachment.kind` 的闭集（`spec/schema/v1.sql`）。 */
public enum class AttachmentKind(public val wire: String) {
    IMAGE("image"),
    PDF("pdf"),
    DOC("doc"),
    TEXT("text"),
    CODE("code"),
    OTHER("other"),
    ;

    public companion object {
        public fun of(wire: String?): AttachmentKind = entries.firstOrNull { it.wire == wire } ?: OTHER
    }
}

/** 拒绝原因。界面按键查文案，具体字节数由 [AttachmentLimits] 另给，理由不进消息正文。 */
public enum class AttachmentRejection {
    EMPTY,
    TOO_LARGE,
    UNSUPPORTED,
    NOT_UTF8,
    PDF_NO_TEXT,
    PDF_BROKEN,
    IO_FAILED,
}

/**
 * 各类附件的大小上限。文本类取任务单默认的 1 MiB：再大就不是"把文件塞进对话"，
 * 而是该走文档检索；图片按 OpenAI 侧常见的单图上限留余量，PDF 允许到 20 MiB。
 */
public object AttachmentLimits {

    public const val TEXT_BYTES: Long = 1_048_576L

    public const val IMAGE_BYTES: Long = 10_485_760L

    public const val PDF_BYTES: Long = 20_971_520L

    public fun of(kind: AttachmentKind): Long = when (kind) {
        AttachmentKind.IMAGE -> IMAGE_BYTES
        AttachmentKind.PDF -> PDF_BYTES
        AttachmentKind.TEXT, AttachmentKind.CODE, AttachmentKind.DOC, AttachmentKind.OTHER -> TEXT_BYTES
    }
}

/**
 * 选中的文件能不能当附件、当哪一类。判定顺序是"字节内容 → MIME → 扩展名"：
 * 系统文件选择器给的 MIME 常常是 `application/octet-stream`，而扩展名可以被改名骗过，
 * 所以图片一律以私有文件头为准（协议层发出去的是 `data:image/png;base64,…`，认错会直接失败）。
 */
public object AttachmentFormats {

    private const val MAX_STEM_POINTS: Int = 48

    private val PNG_MAGIC: ByteArray = byteArrayOf(
        0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte(),
    )

    private val JPEG_MAGIC: ByteArray = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte())

    private val GIF87A: ByteArray = "GIF87a".toByteArray(Charsets.US_ASCII)

    private val GIF89A: ByteArray = "GIF89a".toByteArray(Charsets.US_ASCII)

    private val RIFF_MAGIC: ByteArray = "RIFF".toByteArray(Charsets.US_ASCII)

    private val IMAGE_MIME_BY_EXTENSION: Map<String, String> = mapOf(
        "png" to "image/png",
        "jpg" to "image/jpeg",
        "jpeg" to "image/jpeg",
        "webp" to "image/webp",
        "gif" to "image/gif",
    )

    private val TEXT_EXTENSIONS: Set<String> = setOf(
        "txt", "md", "markdown", "csv", "tsv", "log", "yaml", "yml", "toml", "ini", "conf",
    )

    private val CODE_EXTENSIONS: Set<String> = setOf(
        "kt", "kts", "java", "json", "py", "js", "mjs", "ts", "tsx", "jsx", "c", "h",
        "cpp", "hpp", "cs", "go", "rs", "rb", "php", "swift", "sh", "ps1", "sql", "xml",
        "html", "css", "gradle", "properties",
    )

    /** 小写、不带点的扩展名；没有扩展名时是空串。 */
    public fun extensionOf(name: String): String =
        name.substringAfterLast('/').substringAfterLast('\\').substringAfterLast('.', "").lowercase()

    public fun kindOf(name: String, mime: String?, bytes: ByteArray): AttachmentKind? {
        val extension = extensionOf(name)
        return when {
            sniffImageMime(bytes) != null -> AttachmentKind.IMAGE
            mime.equals("application/pdf", ignoreCase = true) || extension == "pdf" -> AttachmentKind.PDF
            extension in CODE_EXTENSIONS -> AttachmentKind.CODE
            extension in TEXT_EXTENSIONS -> AttachmentKind.TEXT
            mime?.startsWith("text/", ignoreCase = true) == true -> AttachmentKind.TEXT
            else -> null
        }
    }

    /** 图片以文件头为准；PDF 固定 `application/pdf`；文本类统一按 UTF-8 纯文本落库。 */
    public fun mimeOf(kind: AttachmentKind, name: String, declared: String?, bytes: ByteArray): String =
        when (kind) {
            AttachmentKind.IMAGE -> sniffImageMime(bytes)
                ?: IMAGE_MIME_BY_EXTENSION[extensionOf(name)]
                ?: "image/png"
            AttachmentKind.PDF -> "application/pdf"
            else -> declared?.takeIf { it.startsWith("text/", ignoreCase = true) } ?: "text/plain"
        }

    /** PNG / JPEG / GIF / WebP 的文件头；不是这四种返回 null。 */
    public fun sniffImageMime(bytes: ByteArray): String? = when {
        bytes.startsWith(PNG_MAGIC) -> "image/png"
        bytes.startsWith(JPEG_MAGIC) -> "image/jpeg"
        bytes.startsWith(GIF87A) || bytes.startsWith(GIF89A) -> "image/gif"
        bytes.startsWith(RIFF_MAGIC) && textAt(bytes, 8, 4) == "WEBP" -> "image/webp"
        else -> null
    }

    /** 固定偏移处按 ASCII 读 [length] 个字符；越界回落到空串，让它匹配不上任何文件头。 */
    private fun textAt(bytes: ByteArray, offset: Int, length: Int): String =
        if (bytes.size >= offset + length) String(bytes, offset, length, Charsets.US_ASCII) else ""

    public fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { byte -> "%02x".format(byte) }

    /** 去重后的落盘路径：同一份字节只有一份文件，文件名保留原名（去重时先到的名字胜出）。 */
    public fun localPath(sha256: String, name: String): String = "attachments/$sha256/${safeFileName(name)}"

    /**
     * 只留安全字符：路径分隔符、控制字符、Windows 保留字符换下划线，主干截到 48 个码点，
     * 扩展名保留（重启后靠它判断类型）。空名回落到 `attachment`。
     */
    public fun safeFileName(name: String): String {
        val base = name.substringAfterLast('/').substringAfterLast('\\').trim()
        val extension = extensionOf(base)
        val stem = base.substringBeforeLast('.', base).trim()
        val points = stem.codePoints().toArray()
        val head = if (points.size <= MAX_STEM_POINTS) stem else String(points, 0, MAX_STEM_POINTS)
        val cleaned = head.map { char -> if (char.isISOControl() || char in ILLEGAL_NAME_CHARS) '_' else char }
            .joinToString("")
            .trim('.', '_', ' ')
            .ifBlank { "attachment" }
        return if (extension.isEmpty()) cleaned else "$cleaned.$extension"
    }

    private val ILLEGAL_NAME_CHARS: Set<Char> = setOf('\\', '/', ':', '*', '?', '"', '<', '>', '|', '\u0000')

    private fun ByteArray.startsWith(prefix: ByteArray): Boolean =
        size >= prefix.size && prefix.indices.all { this[it] == prefix[it] }
}

/**
 * 一个已落盘、可随消息发出的附件。`localPath` 是相对应用数据目录的路径（DDL 要求禁止绝对路径），
 * `extractedText` 只对 PDF / 文本类有值：协议层不支持原样发文件，只能把文本层放进 text part。
 */
public data class AttachmentDraft(
    val sha256: String,
    val name: String,
    val mime: String,
    val kind: AttachmentKind,
    val sizeBytes: Long,
    val localPath: String,
    val pageCount: Int? = null,
    val extractedText: String? = null,
)
