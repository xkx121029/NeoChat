@file:Suppress("FunctionNaming")

package com.neochat.app.ui.chat

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.provider.OpenableColumns
import com.neochat.app.attachment.AttachmentLimits
import java.io.ByteArrayOutputStream
import java.io.InputStream

/** 选中的一份文件：显示名、系统给的 MIME、读到的字节（超过上限的部分不读进内存）。 */
internal data class PickedDocument(val name: String, val mime: String?, val bytes: ByteArray)

/**
 * 系统相册 / 文件选择器。结果经 `MainActivity.onActivityResult` 回到 [deliver]。
 *
 * 没有用 `ActivityResultContracts.PickVisualMedia`：那是 `androidx.activity` 的 API，
 * 而这个 App 只有一个裸 `Activity`（`MainActivity` 头部注释说明过为什么）。
 * 行为对齐：API 33+ 直接走 `ACTION_PICK_IMAGES`（PickVisualMedia 的同一个后端），
 * 低版本退到 `ACTION_OPEN_DOCUMENT` + image 类型过滤，与 PickVisualMedia 的回退路径一致。
 */
internal object AttachmentPicker {

    /** 相册。 */
    public const val IMAGE_REQUEST: Int = 0x4E01

    /** 文件（文本 / 代码 / PDF）。 */
    public const val FILE_REQUEST: Int = 0x4E02

    private var sink: ((Uri) -> Unit)? = null

    public fun register(receiver: (Uri) -> Unit) {
        sink = receiver
    }

    public fun unregister(receiver: (Uri) -> Unit) {
        if (sink === receiver) sink = null
    }

    public fun pickImage(activity: Activity) {
        launch(activity, IMAGE_REQUEST, imageIntent())
    }

    public fun pickFile(activity: Activity) {
        launch(activity, FILE_REQUEST, fileIntent())
    }

    /** `Activity.onActivityResult` 的转发点：请求码不是这两个就直接返回。 */
    public fun deliver(requestCode: Int, uri: Uri?) {
        if (requestCode != IMAGE_REQUEST && requestCode != FILE_REQUEST) return
        val receiver = sink ?: return
        uri?.let(receiver)
    }

    private fun launch(activity: Activity, request: Int, intent: Intent) {
        runCatching { activity.startActivityForResult(intent, request) }
    }

    private fun imageIntent(): Intent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        Intent(MediaStore.ACTION_PICK_IMAGES).setType("image/*")
    } else {
        Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "image/*"
        }
    }

    /** 文本、代码与 PDF：text 系 MIME + PDF，外加 octet-stream（不少文件管理器这样上报 .kt/.json）。 */
    private fun fileIntent(): Intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
        addCategory(Intent.CATEGORY_OPENABLE)
        type = "*/*"
        putExtra(
            Intent.EXTRA_MIME_TYPES,
            arrayOf("text/*", "application/pdf", "application/json", "application/octet-stream"),
        )
    }
}

/**
 * 读一个 content URI：显示名 → MIME → 字节。最多读到 PDF 上限 +1 字节：
 * 更长的文件在 [com.neochat.app.attachment.AttachmentIntake] 那边按类型上限拒绝，不会先撑爆内存。
 */
internal fun readDocument(context: Context, uri: Uri): PickedDocument? = runCatching {
    val resolver = context.contentResolver
    var display: String? = null
    resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
        if (cursor.moveToFirst() && !cursor.isNull(0)) display = cursor.getString(0)
    }
    val name = display?.takeIf { it.isNotBlank() }
        ?: uri.lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() }
        ?: "attachment"
    val bytes = resolver.openInputStream(uri)?.use { readCapped(it, AttachmentLimits.PDF_BYTES + 1) } ?: return null
    PickedDocument(name = name, mime = resolver.getType(uri), bytes = bytes)
}.getOrNull()

private fun readCapped(stream: InputStream, cap: Long): ByteArray {
    val out = ByteArrayOutputStream()
    val buffer = ByteArray(READ_CHUNK)
    var total = 0L
    while (total < cap) {
        val read = stream.read(buffer)
        if (read < 0) break
        val room = minOf(read.toLong(), cap - total).toInt()
        out.write(buffer, 0, room)
        total += room
    }
    return out.toByteArray()
}

private const val READ_CHUNK: Int = 64 * 1024
