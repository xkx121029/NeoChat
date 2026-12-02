package com.neochat.app.data

import org.junit.Assert.assertTrue
import org.junit.Test

/** 导出 JSON 的转义与结构：纯字符串函数，不碰数据库与文件系统。 */
class ExportDocumentTest {

    @Test
    fun `引号换行反斜杠制表符都转义`(): Unit {
        val document = ExportDocument.build(
            listOf(
                ExportConversation(
                    id = "conv-1",
                    title = "标题\"带引号\"",
                    archived = false,
                    createdAt = 10,
                    updatedAt = 20,
                    messages = listOf(
                        ExportMessage(
                            id = "msg-1",
                            role = "user",
                            status = "complete",
                            createdAt = 30,
                            text = "第一行\n第二行\\尾",
                            reasoning = "思考\t片段",
                        ),
                    ),
                ),
            ),
        )
        assertTrue(document.contains("\"title\": \"标题\\\"带引号\\\"\""))
        assertTrue(document.contains("\"text\": \"第一行\\n第二行\\\\尾\""))
        assertTrue(document.contains("\"reasoning\": \"思考\\t片段\""))
        assertTrue(document.contains("\"created_at\": 30"))
        assertTrue(document.contains("\"archived\": false"))
    }

    @Test
    fun `没有会话时仍是合法空数组`(): Unit {
        val document = ExportDocument.build(emptyList())
        assertTrue(document.contains("\"conversations\": []"))
        assertTrue(document.trimEnd().endsWith("}"))
    }
}
