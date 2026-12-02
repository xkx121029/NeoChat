package com.neochat.app.prompt

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * 随 APK 打包的提示词库本身要被测住：条数下限、中英各半、八个分类都在、id 唯一、
 * 声明的变量与正文里的占位符一致。读的是 `assets/prompts/library.json`，不是另抄一份。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PromptLibraryTest {

    private val templates: List<PromptTemplate> by lazy {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val json = context.assets.open("prompts/library.json").use { it.readBytes().toString(Charsets.UTF_8) }
        PromptLibrary.parse(json)
    }

    @Test
    fun `内置库不少于一百条且中英各半`() {
        assertTrue("条数不足：${templates.size}", templates.size >= 100)
        val zh = templates.count { it.locale == PromptLocale.ZH }
        val en = templates.count { it.locale == PromptLocale.EN }
        assertEquals(zh, en)
        assertEquals(templates.size, zh + en)
    }

    @Test
    fun `八个分类都有内置条目`() {
        val missing = PromptCategory.entries.filter { category ->
            templates.none { it.category == category }
        }
        assertTrue("缺分类：$missing", missing.isEmpty())
    }

    @Test
    fun `id 唯一且标题正文非空`() {
        assertEquals(templates.size, templates.map { it.id }.toSet().size)
        templates.forEach { template ->
            assertTrue(template.title.isNotBlank())
            assertTrue(template.body.isNotBlank())
            assertTrue(template.builtIn)
        }
    }

    @Test
    fun `声明的变量与正文占位符一致`() {
        templates.forEach { template ->
            assertEquals(template.id, template.variables.toSet(), PromptVariables.tokensIn(template.body).toSet())
        }
    }

    @Test
    fun `按标题与分类搜索`() {
        val byTitle = PromptSearch.filter(templates, "周报", null)
        assertTrue(byTitle.any { it.category == PromptCategory.OFFICE })

        val byEnglishCategory = PromptSearch.filter(templates, "Writing", null)
        assertTrue(byEnglishCategory.all { it.category == PromptCategory.WRITING })
        assertTrue(byEnglishCategory.isNotEmpty())

        val narrowed = PromptSearch.filter(templates, "", PromptCategory.CODE)
        assertTrue(narrowed.isNotEmpty())
        assertTrue(narrowed.all { it.category == PromptCategory.CODE })

        assertTrue(PromptSearch.filter(templates, "没有这条", null).isEmpty())
    }
}
