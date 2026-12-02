package com.neochat.app.ui.chat

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.neochat.app.attachment.AttachmentKind
import com.neochat.app.chat.ChatAttachmentUi
import com.neochat.app.chat.ChatUiState
import com.neochat.app.ui.theme.NeoChatTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** 输入栏与气泡里附件的那几处入口：chip、删除叉、回形针菜单、气泡里的附件行。 */
@Suppress("DEPRECATION")
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp")
class AttachmentUiTest {

    @get:Rule
    public val compose: androidx.compose.ui.test.junit4.ComposeContentTestRule = createComposeRule()

    private fun pdf(id: Long = 7L): ChatAttachmentUi = ChatAttachmentUi(
        id = id,
        sha256 = "sha",
        name = "report.pdf",
        mime = "application/pdf",
        kind = AttachmentKind.PDF,
        sizeBytes = 2048,
        localPath = "attachments/sha/report.pdf",
        pageCount = 2,
    )

    @Test
    fun `输入栏 chip 显示文件名，点删除叉发出移除意图`() {
        var removed by mutableStateOf(0L)
        val state = ChatUiState(sessionStarted = true, pending = listOf(pdf()))
        compose.setContent {
            NeoChatTheme(dark = false) {
                Composer(
                    state = state,
                    onDraftChange = {},
                    onSend = {},
                    onStop = {},
                    onRemoveAttachment = { removed = it },
                )
            }
        }
        compose.onNodeWithText("report.pdf").assertExists()
        compose.onNodeWithContentDescription("移除附件").performClick()
        assertEquals(7L, removed)
    }

    @Test
    fun `点回形针弹出照片与文件两个入口`() {
        var imagePicks = 0
        var filePicks = 0
        compose.setContent {
            NeoChatTheme(dark = false) {
                Composer(
                    state = ChatUiState(sessionStarted = true),
                    onDraftChange = {},
                    onSend = {},
                    onStop = {},
                    onPickImage = { imagePicks += 1 },
                    onPickFile = { filePicks += 1 },
                )
            }
        }
        compose.onNodeWithContentDescription("添加附件").performClick()
        compose.onNodeWithText("照片").assertExists()
        compose.onNodeWithText("文件").performClick()
        assertTrue(filePicks == 1)
        assertEquals(0, imagePicks)
    }

    @Test
    fun `气泡里文件附件显示附件与文件名`() {
        compose.setContent {
            NeoChatTheme(dark = false) {
                MessageAttachments(
                    attachments = listOf(
                        pdf().copy(name = "notes.md", kind = AttachmentKind.TEXT, pageCount = null),
                    ),
                )
            }
        }
        compose.onNodeWithText("附件：notes.md").assertExists()
        compose.onNodeWithText("2.0 KB").assertExists()
    }
}
