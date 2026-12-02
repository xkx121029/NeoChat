package com.neochat.app.data

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.neochat.app.attachment.AttachmentDraft
import com.neochat.app.attachment.AttachmentFormats
import com.neochat.app.attachment.AttachmentKind
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** 真 SQLite + 真表：`attachment` 的 sha256 去重、`message_attachment` 的引用计数与读回。 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AttachmentStoreTest {

    private lateinit var db: NeoChatDatabase
    private lateinit var store: RoomChatStore
    private var clock: Long = 1_800_000_000_000L

    @Before
    fun setUp() {
        db = NeoChatDatabase.openInMemory(ApplicationProvider.getApplicationContext<Context>())
        store = RoomChatStore(db, now = { clock })
    }

    @After
    fun tearDown() {
        store.close()
        db.close()
    }

    @Test
    fun `同一张图发两次只落一行 attachment，引用计数为 2`(): Unit = runBlocking {
        store.open()
        val conversation = store.createConversation()
        val draft = imageDraft()

        val first = store.beginTurn(conversation, "第一张", MODEL, listOf(draft))
        store.finish(first, StoredStatus.COMPLETE, "stop", null)
        store.quiesce()
        clock += 1_000
        val second = store.beginTurn(conversation, "第二张", MODEL, listOf(draft))
        store.quiesce()

        assertEquals("attachment 行数", 1L, db.attachments().countAll())
        assertEquals("message_attachment 行数", 2L, db.attachments().countLinks())
        val row = db.attachments().findBySha256(draft.sha256)
        assertNotNull(row)
        assertEquals(2L, row?.refCount)
        assertEquals(draft.sha256, row?.sha256)
        assertEquals(listOf(first.attachmentIds.first()), second.attachmentIds)
    }

    @Test
    fun `读回会话时附件挂在它那条消息上`(): Unit = runBlocking {
        store.open()
        val conversation = store.createConversation()
        val draft = imageDraft()
        val turn = store.beginTurn(conversation, "看这张", MODEL, listOf(draft))
        store.finish(turn, StoredStatus.COMPLETE, "stop", null)
        store.quiesce()

        val messages = store.loadMessages(conversation)
        val user = messages.first { it.role == StoredRole.USER }
        assertEquals(1, user.attachments.size)
        val attachment = user.attachments.first()
        assertEquals(draft.sha256, attachment.sha256)
        assertEquals(draft.name, attachment.name)
        assertEquals(AttachmentKind.IMAGE, attachment.kind)
        assertEquals(draft.sizeBytes, attachment.sizeBytes)
        assertEquals(draft.localPath, attachment.localPath)
        assertEquals(0, messages.first { it.role == StoredRole.ASSISTANT }.attachments.size)
    }

    @Test
    fun `文本附件的抽取正文随行落库，重启后还在`(): Unit = runBlocking {
        store.open()
        val conversation = store.createConversation()
        val body = "# 报告\n第一段"
        val draft = AttachmentDraft(
            sha256 = AttachmentFormats.sha256Hex(body.toByteArray()),
            name = "report.md",
            mime = "text/plain",
            kind = AttachmentKind.TEXT,
            sizeBytes = body.toByteArray().size.toLong(),
            localPath = AttachmentFormats.localPath(AttachmentFormats.sha256Hex(body.toByteArray()), "report.md"),
            extractedText = body,
        )
        val turn = store.beginTurn(conversation, "读一下", MODEL, listOf(draft))
        store.finish(turn, StoredStatus.COMPLETE, "stop", null)
        store.quiesce()

        val restored = store.loadMessages(conversation).first { it.role == StoredRole.USER }
        assertEquals(body, restored.attachments.single().extractedText)
        assertEquals(1L, db.attachments().countAll())
    }

    private fun imageDraft(): AttachmentDraft {
        val bytes = "fake-png-bytes".toByteArray()
        val sha = AttachmentFormats.sha256Hex(bytes)
        return AttachmentDraft(
            sha256 = sha,
            name = "shot.png",
            mime = "image/png",
            kind = AttachmentKind.IMAGE,
            sizeBytes = bytes.size.toLong(),
            localPath = AttachmentFormats.localPath(sha, "shot.png"),
        )
    }

    private companion object {
        const val MODEL: String = "deepseek-chat"
    }
}
