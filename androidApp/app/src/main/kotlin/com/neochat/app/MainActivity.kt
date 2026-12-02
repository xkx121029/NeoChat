package com.neochat.app

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.view.WindowInsetsController
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.DrawerState
import androidx.compose.material3.DrawerValue
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.ComposeView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import com.neochat.app.attachment.AttachmentFiles
import com.neochat.app.attachment.AttachmentIntake
import com.neochat.app.attachment.PdfBoxTextSource
import com.neochat.app.chat.ChatViewModel
import com.neochat.app.chat.ProviderCatalog
import com.neochat.app.chat.ProviderConfigStore
import com.neochat.app.chat.ProtocolChatEngine
import com.neochat.app.chat.SettingsController
import com.neochat.app.chat.ThemeMode
import com.neochat.app.data.KeystoreSecretSealer
import com.neochat.app.data.NeoChatDatabase
import com.neochat.app.data.PrefsKeyVault
import com.neochat.app.data.RoomChatStore
import com.neochat.app.data.RoomConversationExporter
import com.neochat.app.data.RoomPromptCatalog
import com.neochat.app.data.RoomProviderCatalog
import com.neochat.app.data.SharedPreferencesProviderSettings
import com.neochat.app.prompt.ClipboardText
import com.neochat.app.prompt.PromptEnvironment
import com.neochat.app.ui.AppRoot
import com.neochat.app.ui.NavigationState
import com.neochat.app.ui.chat.AttachmentPicker
import com.neochat.app.ui.theme.NeoChatTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * 唯一的 Activity。没有引入 `androidx.activity`：直接用 `ComposeView` 装内容，
 * 因此也不需要 AppCompat 主题（主题见 `res/values/themes.xml`）。
 *
 * 裸 `Activity` 既不是 `LifecycleOwner` 也不是 `SavedStateRegistryOwner`，而 `ComposeView`
 * 挂到窗口时两个都要从视图树里取（`ViewTreeLifecycleOwner` 建 recomposer，
 * `ViewTreeSavedStateRegistryOwner` 供 `rememberSaveable`）。这里自己持有这两个 registry
 * 并挂到内容视图上，避免为此引入 `androidx.activity`（NEOC-18 模拟器首启依次暴露这两个缺失）。
 *
 * 设置页与左侧栏都在这个 Activity 里就地切换：`onBackPressed` 先关抽屉、再退设置页，
 * 两者都不成立才交回系统。
 */
@SuppressLint("GestureBackNavigation")
public class MainActivity : Activity(), LifecycleOwner, SavedStateRegistryOwner {

    private val registry: LifecycleRegistry = LifecycleRegistry(this)

    private val savedState: SavedStateRegistryController = SavedStateRegistryController.create(this)

    override val lifecycle: Lifecycle
        get() = registry

    override val savedStateRegistry: SavedStateRegistry
        get() = savedState.savedStateRegistry

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // performRestore 必须在生命周期离开 INITIALIZED 之前：它要按 owner 的初始状态建 Restarter。
        savedState.performRestore(savedInstanceState)
        registry.currentState = Lifecycle.State.CREATED
        ChatGraph.install(this)
        setContentView(
            ComposeView(this).apply {
                setViewTreeLifecycleOwner(this@MainActivity)
                setViewTreeSavedStateRegistryOwner(this@MainActivity)
                setContent {
                    val settingsState by ChatGraph.settings.state.collectAsState()
                    val systemDark = isSystemInDarkTheme()
                    val dark = when (settingsState.theme) {
                        ThemeMode.LIGHT -> false
                        ThemeMode.DARK -> true
                        ThemeMode.SYSTEM -> systemDark
                    }
                    SideEffect { applySystemBarAppearance(dark) }
                    NeoChatTheme(dark = dark) {
                        AppRoot(
                            viewModel = ChatGraph.viewModel,
                            store = ChatGraph.store,
                            settings = ChatGraph.settings,
                            navigation = ChatGraph.navigation,
                            drawer = ChatGraph.drawer,
                        )
                    }
                }
            },
        )
        applyEdgeToEdge()
    }

    override fun onStart() {
        super.onStart()
        registry.currentState = Lifecycle.State.STARTED
    }

    override fun onResume() {
        super.onResume()
        registry.currentState = Lifecycle.State.RESUMED
    }

    override fun onPause() {
        registry.currentState = Lifecycle.State.STARTED
        super.onPause()
    }

    override fun onStop() {
        registry.currentState = Lifecycle.State.CREATED
        super.onStop()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        savedState.performSave(outState)
    }

    override fun onDestroy() {
        registry.currentState = Lifecycle.State.DESTROYED
        super.onDestroy()
    }

    /**
     * 附件选择器的回执。这里不用 `registerForActivityResult`（它在 `androidx.activity` 里，
     * 本 App 只有一个裸 Activity），请求码与相册/文件两个入口在 [AttachmentPicker] 里统一管理。
     */
    @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode == RESULT_OK) AttachmentPicker.deliver(requestCode, data?.data)
    }

    /** 返回键顺序：关抽屉 → 退设置页 → 交回系统。 */
    @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
    override fun onBackPressed() {
        if (ChatGraph.drawer.isOpen) {
            ChatGraph.closeDrawer()
            return
        }
        if (ChatGraph.navigation.back()) return
        super.onBackPressed()
    }

    /**
     * Android 15 起强制 edge-to-edge；这里显式关掉系统栏占位，改用 Compose 的 inset padding。
     * `setDecorFitsSystemWindows` 在 API 35 标记废弃但手机上仍要用它覆盖 30–34，
     * 与之等价的 `enableEdgeToEdge()` 在 `androidx.activity` 里，本里程碑不新增依赖（见交付偏差）。
     *
     * 必须在 `setContentView` 之后调用：`window.insetsController` 要等 decorView 建好才有值，
     * 提前取会在 API 30–33 上抛 NPE（NEOC-18 模拟器首启暴露）。
     */
    @Suppress("DEPRECATION")
    private fun applyEdgeToEdge() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            window.setDecorFitsSystemWindows(false)
        }
    }

    /** 系统栏图标跟着主题走：亮色页面深色图标，暗色页面浅色图标（由设置页的外观模式决定）。 */
    private fun applySystemBarAppearance(dark: Boolean) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        val mask = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or
            WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
        window.insetsController?.setSystemBarsAppearance(if (dark) 0 else mask, mask)
    }
}

/**
 * 进程级依赖图：配置目录、数据库与 ViewModel 都不随 Activity 重建而销毁（旋转屏幕不丢会话）。
 * 会话内容落在 `neochat.db`，进程结束只丢在飞的那次请求（下次启动扫成 `aborted`）。
 *
 * provider / model / 密钥的事实源是数据库三张表：冷启动由 [SettingsController] 读出当前模型
 * 灌进 [ProviderConfigStore]，密钥在 Keystore 里解封后只进内存。
 */
private object ChatGraph {

    private var application: Context? = null

    private val appScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    /** 旧版单 provider 的落盘，只作首次迁移的来源；新写入一律走 [ProviderCatalog]。 */
    private val legacySettings: SharedPreferencesProviderSettings by lazy {
        SharedPreferencesProviderSettings(
            context = requireContext(),
            sealer = KeystoreSecretSealer(KEY_ALIAS),
        )
    }

    private val keyVault: PrefsKeyVault by lazy { PrefsKeyVault(requireContext(), KeystoreSecretSealer(KEY_ALIAS)) }

    private val database: NeoChatDatabase by lazy { NeoChatDatabase.open(requireContext()) }

    private val catalog: ProviderCatalog by lazy {
        RoomProviderCatalog(db = database, vault = keyVault, legacy = legacySettings)
    }

    val store: ProviderConfigStore by lazy { ProviderConfigStore() }

    val navigation: NavigationState by lazy { NavigationState() }

    val drawer: DrawerState by lazy { DrawerState(DrawerValue.Closed) }

    val settings: SettingsController by lazy {
        SettingsController(
            catalog = catalog,
            config = store,
            exporter = RoomConversationExporter(db = database, context = requireContext()),
            scope = appScope,
        )
    }

    val viewModel: ChatViewModel by lazy {
        ChatViewModel(
            engine = ProtocolChatEngine(provider = { store.config }),
            provider = store,
            store = RoomChatStore(database),
            prompts = RoomPromptCatalog(
                assets = requireContext().assets,
                templates = database.promptTemplates(),
                settingsDao = database.settings(),
            ),
            environment = PromptEnvironment(clipboard = ClipboardText(::clipboardText)),
            intake = AttachmentIntake(
                files = AttachmentFiles(requireContext().filesDir),
                pdf = PdfBoxTextSource(requireContext()),
            ),
        )
    }

    /** 解析 `{{clipboard}}`：后台读取被系统拦下或剪贴板为空时返回 null，占位符原样留在正文里。 */
    private fun clipboardText(): String? {
        val manager = requireContext()
            .getSystemService(Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager
            ?: return null
        val clip = manager.primaryClip ?: return null
        if (clip.itemCount == 0) return null
        return clip.getItemAt(0).coerceToText(requireContext())?.toString()?.takeIf { it.isNotBlank() }
    }

    fun install(context: Context) {
        if (application == null) application = context.applicationContext
    }

    fun closeDrawer() {
        appScope.launch { drawer.close() }
    }

    private fun requireContext(): Context = requireNotNull(application) { "ChatGraph.install 未调用" }

    /** ADR-002 §3：`provider_key.key_ref` 指向的就是这个 Keystore 条目族。 */
    private const val KEY_ALIAS: String = "provider_key_default"
}
