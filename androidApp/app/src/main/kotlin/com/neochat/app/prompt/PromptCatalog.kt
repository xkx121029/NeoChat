package com.neochat.app.prompt

import java.time.ZoneId
import java.util.Locale
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf

/**
 * 新会话首条请求要注入的系统提示。`autoApply` 是设置里的总开关；`defaultBody` 是用户可改的默认提示词
 * （本期没有 Agent 选择入口，`agent_profile.system_prompt` 的接线留给 Agent 里程碑，见交付偏差）。
 */
public data class PromptSettings(
    public val autoApply: Boolean,
    public val defaultBody: String,
) {
    public companion object {
        /** 出厂默认：一行行为约束 + 两个随请求解析的变量，装上就能在请求体里看到效果。 */
        public const val DEFAULT_BODY: String =
            "你是 NeoChat 的 AI 助手。回答要具体、可执行：先给结论，再给依据；不确定的地方直接说明，不要编造。\n" +
                "当前日期：{{date}}，界面语言：{{locale}}。"

        public val Default: PromptSettings = PromptSettings(autoApply = true, defaultBody = DEFAULT_BODY)
    }
}

/**
 * 提示词库端口：内置库（assets，只读）+ 用户自建（Room `prompt_template`）+ 注入设置。
 * 界面层只认这个接口，因此 ViewModel 测试不需要 Room、也不读 assets。
 */
public interface PromptCatalog {

    /** 冷启动读设置；读不到时给出 [PromptSettings.Default]。 */
    public suspend fun settings(): PromptSettings

    /** 内置 + 用户自建的合并列表，随用户改动自动刷新（面板用）。 */
    public fun prompts(): Flow<List<PromptTemplate>>

    /** 落盘设置；失败返回 false（界面提示，不抛给用户）。 */
    public suspend fun saveSettings(settings: PromptSettings): Boolean

    /** 新建一条用户提示词；返回 false 表示写库失败。 */
    public suspend fun saveUserPrompt(
        title: String,
        category: PromptCategory,
        body: String,
    ): Boolean

    public suspend fun deleteUserPrompt(id: String)
}

/** 剪贴板读端口：解析 `{{clipboard}}` 用；没有剪贴板内容的机器返回 null，占位符原样保留。 */
public fun interface ClipboardText {

    public fun text(): String?

    public companion object {
        public val EMPTY: ClipboardText = ClipboardText { null }
    }
}

/** 解析变量要问外部世界的四件事：剪贴板、当前时刻、时区、界面语言。测试传固定值即可复现。 */
public class PromptEnvironment(
    public val clipboard: ClipboardText = ClipboardText.EMPTY,
    public val now: () -> Long = System::currentTimeMillis,
    public val zone: () -> ZoneId = ZoneId::systemDefault,
    public val locale: () -> Locale = Locale::getDefault,
)

/** 没有配置提示词库时的空实现：不注入、不列模板（单测与"库读不出来"的降级路径共用）。 */
public object NoPromptCatalog : PromptCatalog {

    private val empty: PromptSettings = PromptSettings(autoApply = false, defaultBody = "")

    override suspend fun settings(): PromptSettings = empty

    override fun prompts(): Flow<List<PromptTemplate>> = flowOf(emptyList())

    override suspend fun saveSettings(settings: PromptSettings): Boolean = false

    override suspend fun saveUserPrompt(
        title: String,
        category: PromptCategory,
        body: String,
    ): Boolean = false

    override suspend fun deleteUserPrompt(id: String): Unit = Unit
}
