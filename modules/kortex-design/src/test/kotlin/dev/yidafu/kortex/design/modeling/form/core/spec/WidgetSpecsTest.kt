package dev.yidafu.kortex.design.modeling.form.core.spec

import dev.yidafu.kortex.design.modeling.form.domain.table.FormWidgetRow
import dev.yidafu.kortex.design.modeling.form.domain.table.WidgetSource
import dev.yidafu.kortex.design.modeling.form.domain.table.WidgetStatus
import java.time.OffsetDateTime
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

/** 组件注册表规格谓词族（表单域 §2.4-3）：五规格逐臂——键形/封闭集/作用域/schema 形态/停用拒 */
class WidgetSpecsTest {
    private fun row(
        key: String,
        defaultFor: List<String>?,
        dictStructure: String?,
    ): FormWidgetRow =
        FormWidgetRow(
            id = 0,
            widgetKey = key,
            name = key,
            description = null,
            icon = null,
            category = null,
            sortNo = 0,
            dataTypes = defaultFor.orEmpty(),
            defaultFor = defaultFor,
            dictStructure = dictStructure,
            configSchema = null,
            renderer = null,
            source = WidgetSource.CUSTOM,
            pluginId = null,
            status = WidgetStatus.ENABLED,
            versionNo = 0,
            createBy = "t",
            createTime = OffsetDateTime.now(ZoneOffset.UTC),
            updateBy = "t",
            updateTime = OffsetDateTime.now(ZoneOffset.UTC),
        )

    @Test
    fun `WidgetKeySpec——合法键通过`() {
        assertEquals(emptyList(), WidgetSpecs.keyIssues("my-widget"))
        assertEquals(emptyList(), WidgetSpecs.keyIssues("a1"))
        assertEquals(emptyList(), WidgetSpecs.keyIssues("w".repeat(64)))
    }

    @Test
    fun `WidgetKeySpec——形异常臂`() {
        assertTrue(WidgetSpecs.keyIssues("a").isNotEmpty(), "过短")
        assertTrue(WidgetSpecs.keyIssues("w".repeat(65)).isNotEmpty(), "过长")
        assertTrue(WidgetSpecs.keyIssues("Bad-Key").isNotEmpty(), "大写开头")
        assertTrue(WidgetSpecs.keyIssues("bad--key").isNotEmpty(), "空段")
        assertTrue(WidgetSpecs.keyIssues("1bad").isNotEmpty(), "数字开头")
    }

    @Test
    fun `DataTypeClosedSetSpec——空集与越集`() {
        assertTrue(WidgetSpecs.dataTypeIssues(emptyList(), "dataTypes").isNotEmpty(), "空集拒")
        assertEquals(emptyList(), WidgetSpecs.dataTypeIssues(listOf("string", "enum"), "dataTypes"))
        val issues = WidgetSpecs.dataTypeIssues(listOf("ghost", "string", "phantom"), "dataTypes")
        assertEquals(2, issues.size, "越集值逐条出 issue")
        assertTrue(issues[0].message.contains("ghost"))
        assertTrue(issues[1].message.contains("phantom"))
    }

    @Test
    fun `DefaultForScopeSpec——声明越兼容集`() {
        val issues = WidgetSpecs.defaultForIssues(listOf("money"), listOf("string"), null, "w1", emptyList())
        assertEquals(1, issues.size)
        assertTrue(issues[0].message.contains("money"))
    }

    @Test
    fun `DefaultForScopeSpec——同作用域冲突与自持放行`() {
        val rows =
            listOf(
                row("other", listOf("string"), null),
                row("tree-holder", listOf("enum"), "TREE"),
            )
        // 同 dataType × 同字典形态冲突
        val conflict = WidgetSpecs.defaultForIssues(listOf("string"), listOf("string"), null, "self", rows)
        assertEquals(1, conflict.size)
        assertTrue(conflict[0].message.contains("other"))
        // 自持声明（selfKey 排除）放行
        assertEquals(emptyList(), WidgetSpecs.defaultForIssues(listOf("string"), listOf("string"), null, "other", rows))
        // 不同作用域（dictStructure 相异）放行
        assertEquals(emptyList(), WidgetSpecs.defaultForIssues(listOf("string"), listOf("string"), "FLAT", "self", rows))
        // 无默认声明行不构成冲突（default_for NULL 行在 C 臂 orEmpty 空集——不命中 contains）
        assertEquals(
            emptyList(),
            WidgetSpecs.defaultForIssues(listOf("enum"), listOf("enum"), null, "self", listOf(row("bare", null, null))),
        )
        // 空声明直接通过
        assertEquals(emptyList(), WidgetSpecs.defaultForIssues(emptyList(), listOf("string"), null, "self", rows))
    }

    @Test
    fun `ConfigSchemaSpec——非 object 拒 object 与 null 放行`() {
        assertEquals(emptyList(), WidgetSpecs.configSchemaIssues(null))
        assertEquals(emptyList(), WidgetSpecs.configSchemaIssues(buildJsonObject { }))
        val issues = WidgetSpecs.configSchemaIssues(JsonPrimitive(1))
        assertEquals(1, issues.size)
        assertTrue(issues[0].message.contains("config_schema"))
    }

    @Test
    fun `DefaultDisableSpec——default_for 非空拒`() {
        assertEquals(null, WidgetSpecs.defaultDisableIssue(null))
        assertEquals(null, WidgetSpecs.defaultDisableIssue(emptyList()))
        val issue = WidgetSpecs.defaultDisableIssue(listOf("string", "enum"))
        assertTrue(issue != null && issue.message.contains("string,enum"))
    }
}
