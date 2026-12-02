package com.neochat.app.prompt

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * 六个变量的解析各一条，外加"没提供的变量原样保留"一条。
 * 解析是纯函数：值从 [PromptVariableValues] 直接给，不碰时钟、不碰剪贴板。
 */
class PromptVariablesTest {

    private val full = PromptVariableValues(
        date = "2026-11-30",
        time = "09:05",
        clipboard = "剪贴板内容",
        model = "deepseek-chat",
        userInput = null,
        locale = "zh-CN",
    )

    @Test
    fun `date 换成当天日期`() {
        val result = PromptVariables.resolve("今天是 {{date}}。", full)
        assertEquals("今天是 2026-11-30。", result.text)
        assertTrue(result.unresolved.isEmpty())
    }

    @Test
    fun `time 换成当前时刻`() {
        val result = PromptVariables.resolve("现在 {{time}}。", full)
        assertEquals("现在 09:05。", result.text)
        assertTrue(result.unresolved.isEmpty())
    }

    @Test
    fun `clipboard 换成剪贴板文本`() {
        val result = PromptVariables.resolve("原文：\n{{clipboard}}", full)
        assertEquals("原文：\n剪贴板内容", result.text)
        assertTrue(result.unresolved.isEmpty())
    }

    @Test
    fun `model 换成当前模型 id`() {
        val result = PromptVariables.resolve("以 {{model}} 的身份回答。", full)
        assertEquals("以 deepseek-chat 的身份回答。", result.text)
        assertTrue(result.unresolved.isEmpty())
    }

    @Test
    fun `user_input 换成传入文本并给出光标位置`() {
        val result = PromptVariables.resolve("主题：{{user_input}}", full.copy(userInput = "量子计算"))
        assertEquals("主题：量子计算", result.text)
        assertEquals(3, result.caret)
        assertTrue(result.unresolved.isEmpty())
    }

    @Test
    fun `locale 换成界面语言标签`() {
        val result = PromptVariables.resolve("输出语言：{{locale}}", full)
        assertEquals("输出语言：zh-CN", result.text)
        assertTrue(result.unresolved.isEmpty())
    }

    @Test
    fun `未提供的变量原样保留并进入 unresolved`() {
        val result = PromptVariables.resolve("原文：{{clipboard}}，日期：{{date}}", full.copy(clipboard = null))
        assertEquals("原文：{{clipboard}}，日期：2026-11-30", result.text)
        assertEquals(listOf(PromptVariable.CLIPBOARD), result.unresolved)
    }

    @Test
    fun `模板里没有 user_input 时不给光标位置`() {
        val result = PromptVariables.resolve("只替换日期：{{date}}", full)
        assertNull(result.caret)
    }

    @Test
    fun `tokensIn 按首次出现顺序去重`() {
        val tokens = PromptVariables.tokensIn("{{model}} 与 {{date}}，再来一次 {{model}}")
        assertEquals(listOf(PromptVariable.MODEL, PromptVariable.DATE), tokens)
    }
}
