package com.neochat.app.attachment

import java.io.File

/**
 * 附件字节落在应用私有目录：`filesDir/attachments/<sha256>/<原文件名>`。
 *
 * 库里只存相对路径（DDL 明令禁止绝对路径），换设备/换安装目录后路径仍然成立；
 * 同一份字节只有一份文件，`sha256` 既做目录名也做去重键。
 */
public class AttachmentFiles(private val root: File) {

    public fun write(draft: AttachmentDraft, bytes: ByteArray): File {
        val target = file(draft.localPath) ?: error("bad local path: ${draft.localPath}")
        target.parentFile?.mkdirs()
        target.writeBytes(bytes)
        return target
    }

    public fun file(localPath: String): File? {
        if (localPath.isBlank() || localPath.contains("..")) return null
        return File(root, localPath)
    }

    public fun read(localPath: String): ByteArray? = file(localPath)?.takeIf { it.isFile }?.readBytes()

    public fun readText(localPath: String): String? =
        file(localPath)?.takeIf { it.isFile }?.readText(Charsets.UTF_8)?.removePrefix("\uFEFF")
}
