package com.neochat.app.prompt

/**
 * 提示词分类的固定闭集：`wire` 落 `prompt_template.category`（`spec/schema/v1.sql`），
 * 两个名字给界面做本地化标签——搜索同时命中文名与英文名，切换语言后仍能按分类找到。
 */
public enum class PromptCategory(
    public val wire: String,
    public val zh: String,
    public val en: String,
) {
    WRITING("writing", "写作", "Writing"),
    CODE("code", "代码", "Code"),
    TRANSLATION("translation", "翻译", "Translation"),
    ANALYSIS("analysis", "分析", "Analysis"),
    LEARNING("learning", "学习", "Learning"),
    ROLEPLAY("roleplay", "角色扮演", "Roleplay"),
    OFFICE("office", "办公", "Office"),
    LIFE("life", "生活", "Life"),
    ;

    /** 界面标签：界面语言是中文时用中文名，其余用英文名。 */
    public fun label(chinese: Boolean): String = if (chinese) zh else en

    public companion object {
        public fun of(wire: String?): PromptCategory? = entries.firstOrNull { it.wire == wire }
    }
}

/** 提示词语言：内置库中英各半，`wire` 与 BCP-47 语言标签同形。 */
public enum class PromptLocale(public val wire: String, public val label: String) {
    ZH("zh-CN", "中文"),
    EN("en", "English"),
    ;

    public fun label(chinese: Boolean): String = if (chinese) label else wire

    public companion object {
        public fun of(wire: String?): PromptLocale? = entries.firstOrNull { it.wire == wire || it.name == wire }
    }
}

/**
 * 一条提示词模板。[variables] 是声明列表（与 `body` 里出现的占位符一致，解析时也按出现顺序重算），
 * [builtIn] 区分随 APK 打包的内置库与用户自建（后者落在 Room 的 `prompt_template` 表）。
 */
public data class PromptTemplate(
    public val id: String,
    public val title: String,
    public val category: PromptCategory,
    public val body: String,
    public val variables: List<PromptVariable>,
    public val locale: PromptLocale,
    public val builtIn: Boolean,
)

/**
 * 面板的检索：标题与分类名（中英都算）做不区分大小写的包含匹配，分类是精确筛选。
 * 两个条件是"与"：先按分类收窄，再在结果里按关键词过滤。
 */
public object PromptSearch {

    public fun filter(
        templates: List<PromptTemplate>,
        query: String,
        category: PromptCategory?,
    ): List<PromptTemplate> {
        val needle = query.trim()
        return templates.asSequence()
            .filter { category == null || it.category == category }
            .filter { needle.isEmpty() || matches(it, needle) }
            .toList()
    }

    private fun matches(template: PromptTemplate, needle: String): Boolean {
        if (template.title.contains(needle, ignoreCase = true)) return true
        return template.category.zh.contains(needle, ignoreCase = true) ||
            template.category.en.contains(needle, ignoreCase = true) ||
            template.category.wire.contains(needle, ignoreCase = true) ||
            template.locale.wire.contains(needle, ignoreCase = true)
    }
}
