package com.neochat.app.ui.chat

import com.neochat.app.chat.ProviderEntry

/**
 * 聊天页三处入口的判定逻辑，抽成纯函数：Compose 里只做"读结果、发意图"，
 * 单测因此不需要 Robolectric 也能断言触发条件。
 */

/**
 * 输入框以 `/` 开头就是提示词面板的触发条件；返回 `/` 之后要带进搜索框的文字，
 * 不是以 `/` 开头时返回 null。`/翻译 这段` 打开面板并把 `翻译 这段` 填进搜索框。
 */
internal fun promptQuery(draft: String): String? {
    val text = draft.trimStart()
    if (!text.startsWith("/")) return null
    return text.removePrefix("/").trim()
}

/**
 * 模型弹层的候选清单：库里已配置的模型 key 在前（它们能用 NEOC-23 的落盘数据流选中），
 * 端点 `GET /models` 多出来的追加在后。同一 key 只留一份，顺序因此稳定。
 */
internal fun modelChoices(providers: List<ProviderEntry>, discovered: List<String>): List<String> {
    val configured = providers.flatMap { it.models }.map { it.modelKey }
    return (configured + discovered)
        .map { it.trim() }
        .filter { it.isNotEmpty() }
        .distinct()
}
