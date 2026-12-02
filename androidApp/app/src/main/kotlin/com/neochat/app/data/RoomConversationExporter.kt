package com.neochat.app.data

import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import com.neochat.app.chat.ConversationExporter
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 把全部会话导出成一个 JSON 文件：Android 10 起落在系统"下载/NeoChat/"（MediaStore，不需要存储权限），
 * 更老的系统退回应用自己的外部目录。返回的是人可读位置，界面直接显示。
 */
internal class RoomConversationExporter(
    private val db: NeoChatDatabase,
    private val context: Context,
    private val now: () -> Long = System::currentTimeMillis,
) : ConversationExporter {

    override suspend fun export(): String = withContext(Dispatchers.IO) {
        val document = ExportDocument.build(collect())
        val name = "neochat-export-${stamp()}.json"
        write(name, document.toByteArray(Charsets.UTF_8))
    }

    private suspend fun collect(): List<ExportConversation> {
        val conversations = db.conversations().listAlive()
        return conversations.map { conversation ->
            val parts = db.parts().listForConversation(conversation.id)
            ExportConversation(
                id = conversation.id,
                title = conversation.title,
                archived = conversation.archived,
                createdAt = conversation.createdAt,
                updatedAt = conversation.updatedAt,
                messages = db.messages().listForConversation(conversation.id).map { message ->
                    val own = parts.filter { it.messageId == message.id }
                    ExportMessage(
                        id = message.id,
                        role = message.role,
                        status = message.status,
                        createdAt = message.createdAt,
                        text = own.filter { it.kind == KIND_TEXT }.joinToString("") { it.body.orEmpty() },
                        reasoning = own.filter { it.kind == KIND_REASONING }
                            .joinToString("") { it.body.orEmpty() },
                    )
                },
            )
        }
    }

    private fun write(name: String, bytes: ByteArray): String {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val resolver = context.contentResolver
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                put(MediaStore.MediaColumns.MIME_TYPE, MIME_JSON)
                put(MediaStore.MediaColumns.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/$FOLDER")
            }
            val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: error("MediaStore 拒绝创建导出文件")
            resolver.openOutputStream(uri)?.use { it.write(bytes) } ?: error("导出文件写入失败")
            return "${Environment.DIRECTORY_DOWNLOADS}/$FOLDER/$name"
        }
        val directory = File(context.getExternalFilesDir(null), FOLDER).apply { mkdirs() }
        val file = File(directory, name)
        file.writeBytes(bytes)
        return file.absolutePath
    }

    private fun stamp(): String =
        SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT).format(Date(now()))

    private companion object {
        const val FOLDER = "NeoChat"
        const val MIME_JSON = "application/json"
        const val KIND_TEXT = "text"
        const val KIND_REASONING = "reasoning"
    }
}
