package com.neochat.app.ui.chat

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.DrawerState
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import com.neochat.app.chat.ChatEngine
import com.neochat.app.chat.ChatMessageUi
import com.neochat.app.chat.ChatPhase
import com.neochat.app.chat.ChatRun
import com.neochat.app.chat.ChatViewModel
import com.neochat.app.chat.ConversationExporter
import com.neochat.app.chat.DisplayCurrency
import com.neochat.app.chat.FakeChatStore
import com.neochat.app.chat.MessageRole
import com.neochat.app.chat.ModelEntry
import com.neochat.app.chat.ProviderCatalog
import com.neochat.app.chat.ProviderConfig
import com.neochat.app.chat.ProviderConfigStore
import com.neochat.app.chat.ProviderEntry
import com.neochat.app.chat.ProviderProtocol
import com.neochat.app.chat.SettingsController
import com.neochat.app.chat.ThemeMode
import com.neochat.app.prompt.NoPromptCatalog
import com.neochat.app.ui.NavigationState
import com.neochat.app.ui.theme.NeoChatTheme
import com.neochat.protocol.StreamEvent
import com.neochat.protocol.UsageCounts
import com.neochat.app.chat.AttachmentReader
import com.neochat.protocol.request.ChatRequest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * 三处入口的可达性：真实 composable、真实 `ChatScreen` 接线，点下去能不能看到那个组件。
 *
 * 设备侧模拟器起不来（system_server 崩溃，见交付报告），这里用 Robolectric 承载 Compose，
 * 断言的是"点了有、文字在"，不是像素。
 */
@Suppress("DEPRECATION")
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp")
class ChatEntryPointsTest {

    @get:Rule
    public val compose: androidx.compose.ui.test.junit4.ComposeContentTestRule = createComposeRule()

    private val provider = ProviderConfigStore(ProviderConfig(baseUrl = "", apiKey = "k", model = "deepseek-chat"))
    private val chatStore = FakeChatStore()

    @Test
    fun `点顶栏模型胶囊发出打开模型弹层的意图`() {
        var opened by mutableStateOf(0)
        compose.setContent {
            NeoChatTheme(dark = false) {
                Column {
                    ChatTopBar(
                        phase = ChatPhase.IDLE,
                        modelName = "DeepSeek 对话",
                        onOpenList = {},
                        onOpenModelPicker = { opened += 1 },
                    )
                    Text(text = "打开次数 $opened")
                }
            }
        }

        compose.onNodeWithText("DeepSeek 对话").performClick()

        compose.onNodeWithText("打开次数 1").assertExists()
    }

    @Test
    fun `输入框里的斜杠打开 PromptPanel`() {
        chatScreen()

        compose.onNode(hasSetTextAction()).performTextInput("/")

        compose.onNodeWithText("提示词库").assertExists()
    }

    @Test
    fun `助手回复在 usage 非空时渲染用量行`() {
        compose.setContent {
            NeoChatTheme(dark = false) {
                Column {
                    AssistantWithUsage()
                }
            }
        }

        compose.onNodeWithText("42,000", substring = true).assertExists()
        compose.onNodeWithText("$0.0110", substring = true).assertExists()
    }

    @Test
    fun `用量行的货币跟着 CompositionLocal 走`() {
        compose.setContent {
            NeoChatTheme(dark = false) {
                CompositionLocalProvider(LocalDisplayCurrency provides DisplayCurrency.CNY) {
                    AssistantWithUsage()
                }
            }
        }

        compose.onNodeWithText("¥0.0780", substring = true).assertExists()
    }

    @androidx.compose.runtime.Composable
    private fun AssistantWithUsage() {
        AssistantMessage(
            message = ChatMessageUi(
                id = 1L,
                role = MessageRole.ASSISTANT,
                text = "hi",
                usage = UsageCounts(input = 42_000, output = 8, cached = 1_500),
                model = "deepseek-chat",
            ),
            onAction = { _, _ -> },
            onDismissError = {},
            onLongPress = {},
        )
    }

    private fun chatScreen() {
        val viewModel = ChatViewModel(
            engine = NoEngine,
            provider = provider,
            store = chatStore,
            scope = CoroutineScope(Dispatchers.Unconfined),
            prompts = NoPromptCatalog,
        )
        val settings = SettingsController(
            catalog = FakeProviderCatalog(),
            config = provider,
            exporter = NoExport,
            scope = CoroutineScope(Dispatchers.Unconfined),
        )
        compose.setContent {
            NeoChatTheme(dark = false) {
                ChatScreen(
                    viewModel = viewModel,
                    store = provider,
                    settings = settings,
                    navigation = NavigationState(),
                    drawer = DrawerState(DrawerValue.Closed),
                )
            }
        }
    }
}

/** 不发起任何请求的引擎：这组测试只看界面。 */
private object NoEngine : ChatEngine {
    override fun start(
        request: ChatRequest,
        attachments: AttachmentReader,
        onEvent: (StreamEvent) -> Unit,
    ): ChatRun = ChatRun {}

    override fun close(): Unit = Unit
}

private object NoExport : ConversationExporter {
    override suspend fun export(): String = ""
}

/** 内存里的 provider 目录：一个 provider、一个模型，选中项可写回。 */
private class FakeProviderCatalog : ProviderCatalog {

    private val entries = MutableStateFlow(
        listOf(
            ProviderEntry(
                id = "p1",
                name = "本地",
                protocol = ProviderProtocol.OPENAI_COMPATIBLE,
                baseUrl = "",
                hasKey = true,
                models = listOf(ModelEntry("m1", "p1", "deepseek-chat", "DeepSeek 对话")),
            ),
        ),
    )

    private val active = MutableStateFlow<String?>("m1")

    override fun providers(): Flow<List<ProviderEntry>> = entries

    override fun activeModelId(): Flow<String?> = active

    override fun themeMode(): Flow<ThemeMode> = MutableStateFlow(ThemeMode.SYSTEM)

    override suspend fun activeConfig(): ProviderConfig = ProviderConfig("", "k", "deepseek-chat")

    override suspend fun addProvider(
        name: String,
        protocol: ProviderProtocol,
        baseUrl: String,
        apiKey: String,
    ): String = "p1"

    override suspend fun updateProvider(
        id: String,
        name: String,
        protocol: ProviderProtocol,
        baseUrl: String,
        apiKey: String?,
    ): Unit = Unit

    override suspend fun deleteProvider(id: String): Unit = Unit

    override suspend fun addModel(providerId: String, modelKey: String, displayName: String): String = "m2"

    override suspend fun updateModel(id: String, modelKey: String, displayName: String): Unit = Unit

    override suspend fun deleteModel(id: String): Unit = Unit

    override suspend fun selectModel(id: String) {
        active.value = id
    }

    override suspend fun setThemeMode(mode: ThemeMode): Unit = Unit
}
