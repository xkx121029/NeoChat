@file:Suppress("FunctionNaming")

package com.neochat.app.ui

import androidx.compose.material3.DrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.neochat.app.chat.ChatViewModel
import com.neochat.app.chat.ProviderConfigStore
import com.neochat.app.chat.SettingsController
import com.neochat.app.ui.chat.ChatScreen
import com.neochat.app.ui.settings.SettingsScreen

/** 应用内的两个屏；两者在同一个 Activity 里就地切换。 */
public enum class AppScreen { CHAT, SETTINGS }

/**
 * 最小的屏切换状态：设置页不是新 Activity，侧栏换会话也不是——只为设置页留一个返回位。
 * `MainActivity.onBackPressed` 读它决定"回对话"还是交给系统。
 */
public class NavigationState {

    public var screen: AppScreen by mutableStateOf(AppScreen.CHAT)
        private set

    public fun show(screen: AppScreen) {
        this.screen = screen
    }

    /** 能回退时回退并返回 true。 */
    public fun back(): Boolean {
        if (screen == AppScreen.CHAT) return false
        screen = AppScreen.CHAT
        return true
    }
}

@Composable
public fun AppRoot(
    viewModel: ChatViewModel,
    store: ProviderConfigStore,
    settings: SettingsController,
    navigation: NavigationState,
    drawer: DrawerState,
) {
    val currency by viewModel.currency.collectAsState()
    when (navigation.screen) {
        AppScreen.CHAT -> ChatScreen(
            viewModel = viewModel,
            store = store,
            settings = settings,
            navigation = navigation,
            drawer = drawer,
        )
        AppScreen.SETTINGS -> SettingsScreen(
            controller = settings,
            currency = currency,
            onToggleCurrency = viewModel::toggleCurrency,
            onBack = { navigation.show(AppScreen.CHAT) },
            onClearConversations = viewModel::clearAllConversations,
        )
    }
}
