package com.neochat.app.prompt

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** 六个内置变量；占位符写作 `{{token}}`，与 `prompt_template.variables_json` 的声明一致。 */
public enum class PromptVariable(public val token: String) {
    DATE("date"),
    TIME("time"),
    CLIPBOARD("clipboard"),
    MODEL("model"),
    USER_INPUT("user_input"),
    LOCALE("locale"),
    ;

    /** 插入时未提供的变量保持原样，就是这个串留在输入框里。 */
    public val placeholder: String
        get() = "{{$token}}"

    public companion object {
        public fun of(token: String): PromptVariable? = entries.firstOrNull { it.token == token }
    }
}

/** 解析一次模板所需的外部值；`null` 表示"没有提供"，该占位符原样保留。 */
public data class PromptVariableValues(
    public val date: String,
    public val time: String,
    public val clipboard: String?,
    public val model: String,
    public val userInput: String?,
    public val locale: String,
) {
    internal fun valueOf(variable: PromptVariable): String? = when (variable) {
        PromptVariable.DATE -> date
        PromptVariable.TIME -> time
        PromptVariable.CLIPBOARD -> clipboard
        PromptVariable.MODEL -> model
        PromptVariable.USER_INPUT -> userInput
        PromptVariable.LOCALE -> locale
    }
}

/**
 * 解析结果。[caret] 是 `{{user_input}}` 所在的位置：模板里写了这个占位符，用户要在这里继续输入，
 * 所以占位符被替换成空串、光标停在该处；其他变量缺值时 [unresolved] 交给界面提示。
 */
public data class PromptResolution(
    public val text: String,
    public val caret: Int?,
    public val unresolved: List<PromptVariable>,
)

/** 从一次采样构造六个变量值；时间与语言都取自采样点，便于测试断言。 */
public object PromptClock {

    private val dateFormat: DateTimeFormatter = DateTimeFormatter.ISO_LOCAL_DATE
    private val timeFormat: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm")

    public fun values(
        now: Long,
        zone: ZoneId,
        locale: Locale,
        model: String,
        clipboard: String?,
        userInput: String?,
    ): PromptVariableValues {
        val at = Instant.ofEpochMilli(now).atZone(zone)
        return PromptVariableValues(
            date = dateFormat.format(at),
            time = timeFormat.format(at),
            clipboard = clipboard?.takeIf { it.isNotBlank() },
            model = model,
            userInput = userInput,
            locale = locale.toLanguageTag(),
        )
    }
}

/** 变量替换：单遍扫描，`{{...}}` 之外的文字原样带走，未知名占位符也不动。 */
public object PromptVariables {

    private const val OPEN: String = "{{"
    private const val CLOSE: String = "}}"

    /** 模板里出现的变量，按第一次出现的顺序去重；给 `variables_json` 落盘用。 */
    public fun tokensIn(body: String): List<PromptVariable> {
        val found = LinkedHashSet<PromptVariable>()
        var cursor = 0
        while (cursor < body.length) {
            val start = body.indexOf(OPEN, cursor)
            if (start < 0) break
            val end = body.indexOf(CLOSE, start + OPEN.length)
            if (end < 0) break
            PromptVariable.of(body.substring(start + OPEN.length, end).trim())?.let { found += it }
            cursor = end + CLOSE.length
        }
        return found.toList()
    }

    public fun resolve(body: String, values: PromptVariableValues): PromptResolution {
        val out = StringBuilder(body.length)
        val unresolved = LinkedHashSet<PromptVariable>()
        var caret: Int = -1
        var cursor: Int = 0
        while (cursor < body.length) {
            val start = body.indexOf(OPEN, cursor)
            if (start < 0) {
                out.append(body, cursor, body.length)
                break
            }
            val end = body.indexOf(CLOSE, start + OPEN.length)
            if (end < 0) {
                out.append(body, cursor, body.length)
                break
            }
            out.append(body, cursor, start)
            val variable = PromptVariable.of(body.substring(start + OPEN.length, end).trim())
            when {
                variable == null -> out.append(body, start, end + CLOSE.length)
                variable == PromptVariable.USER_INPUT -> {
                    if (caret < 0) caret = out.length
                    values.userInput?.let { out.append(it) }
                }
                else -> {
                    val value = values.valueOf(variable)
                    if (value == null) {
                        unresolved += variable
                        out.append(body, start, end + CLOSE.length)
                    } else {
                        out.append(value)
                    }
                }
            }
            cursor = end + CLOSE.length
        }
        return PromptResolution(
            text = out.toString(),
            caret = caret.takeIf { it >= 0 },
            unresolved = unresolved.toList(),
        )
    }
}
