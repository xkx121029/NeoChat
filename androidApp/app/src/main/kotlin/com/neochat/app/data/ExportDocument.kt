package com.neochat.app.data

/** 导出文件里的一条消息：正文与思考各自拼好，字段名沿用 DDL 的 snake_case。 */
internal data class ExportMessage(
    val id: String,
    val role: String,
    val status: String,
    val createdAt: Long,
    val text: String,
    val reasoning: String,
)

/** 导出文件里的一个会话。 */
internal data class ExportConversation(
    val id: String,
    val title: String,
    val archived: Boolean,
    val createdAt: Long,
    val updatedAt: Long,
    val messages: List<ExportMessage>,
)

/**
 * 导出 JSON 的纯函数部分：不碰数据库、不碰文件，单测直接对字符串断言转义。
 * 格式自带 `format` 与 `version`，将来加字段不用猜是老文件还是新文件。
 */
internal object ExportDocument {

    fun build(conversations: List<ExportConversation>): String = buildString {
        append("{\n  \"format\": \"neochat-export\",\n  \"version\": 1,\n  \"conversations\": [")
        conversations.forEachIndexed { index, conversation ->
            if (index > 0) append(',')
            append("\n    {\n      \"id\": ").append(quote(conversation.id))
            append(",\n      \"title\": ").append(quote(conversation.title))
            append(",\n      \"archived\": ").append(conversation.archived)
            append(",\n      \"created_at\": ").append(conversation.createdAt)
            append(",\n      \"updated_at\": ").append(conversation.updatedAt)
            append(",\n      \"messages\": [")
            conversation.messages.forEachIndexed { messageIndex, message ->
                if (messageIndex > 0) append(',')
                append("\n        {\n          \"id\": ").append(quote(message.id))
                append(",\n          \"role\": ").append(quote(message.role))
                append(",\n          \"status\": ").append(quote(message.status))
                append(",\n          \"created_at\": ").append(message.createdAt)
                append(",\n          \"text\": ").append(quote(message.text))
                append(",\n          \"reasoning\": ").append(quote(message.reasoning))
                append("\n        }")
            }
            if (conversation.messages.isNotEmpty()) append("\n      ")
            append("]\n    }")
        }
        if (conversations.isNotEmpty()) append("\n  ")
        append("]\n}\n")
    }

    /** 最小 JSON 字符串转义：引号、反斜杠、换行/回车/制表符，其余控制字符走 `\u00xx`。 */
    private fun quote(value: String): String = buildString(value.length + 2) {
        append('"')
        value.forEach { char ->
            when (char) {
                '"' -> append("\\\"")
                '\\' -> append("\\\\")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> if (char < ' ') {
                    append("\\u")
                    append(char.code.toString(16).padStart(4, '0'))
                } else {
                    append(char)
                }
            }
        }
        append('"')
    }
}
