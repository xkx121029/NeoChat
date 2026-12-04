package com.neochat.app.prompt

import com.neochat.protocol.Json
import com.neochat.protocol.JsonValue
import com.neochat.protocol.asObjOrNull
import com.neochat.protocol.field
import com.neochat.protocol.stringOrNull

/**
 * 内置提示词库的解析：`assets/prompts/library.json` 是随 APK 打包的只读资源，
 * 使用协议层同一个 JSON 解析器（不额外引依赖）。
 *
 * 一条模板缺 `id` / `title` / `body` / 可识别的 `category` / `locale` 就跳过，不让一条坏数据
 * 把整个库带崩；`variables` 缺省时按正文里的占位符推导，声明与正文不一致时以正文为准（解析时按正文扫描）。
 */
public object PromptLibrary {

    private const val KEY_TEMPLATES: String = "templates"

    public fun parse(json: String): List<PromptTemplate> {
        val root = Json.parse(json).asObjOrNull()
            ?: throw IllegalArgumentException("prompt library: 顶层不是 JSON 对象")
        val rows = (root.field(KEY_TEMPLATES) as? JsonValue.Arr)?.items
            ?: throw IllegalArgumentException("prompt library: 缺少 $KEY_TEMPLATES 数组")
        return rows.mapNotNull(::template)
    }

    // 六段必填校验按出现顺序早退，改单一出口会引入非空断言
    @Suppress("ReturnCount")
    private fun template(value: JsonValue): PromptTemplate? {
        val row = value.asObjOrNull() ?: return null
        val id = row.field("id")?.stringOrNull()?.takeIf { it.isNotBlank() } ?: return null
        val title = row.field("title")?.stringOrNull()?.takeIf { it.isNotBlank() } ?: return null
        val body = row.field("body")?.stringOrNull()?.takeIf { it.isNotBlank() } ?: return null
        val category = PromptCategory.of(row.field("category")?.stringOrNull()) ?: return null
        val locale = PromptLocale.of(row.field("locale")?.stringOrNull()) ?: return null
        val declared = (row.field("variables") as? JsonValue.Arr)?.items.orEmpty()
            .mapNotNull { PromptVariable.of(it.stringOrNull().orEmpty()) }
        val variables = declared.ifEmpty { PromptVariables.tokensIn(body) }
        return PromptTemplate(
            id = id,
            title = title,
            category = category,
            body = body,
            variables = variables,
            locale = locale,
            builtIn = true,
        )
    }
}
