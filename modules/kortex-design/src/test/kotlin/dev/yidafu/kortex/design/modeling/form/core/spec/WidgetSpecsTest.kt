package dev.yidafu.kortex.design.modeling.form.core.spec

import dev.yidafu.kortex.design.modeling.form.domain.table.FormWidgetRow
import dev.yidafu.kortex.design.modeling.form.domain.table.WidgetSource
import dev.yidafu.kortex.design.modeling.form.domain.table.WidgetStatus
import io.kotest.assertions.withClue
import io.kotest.core.spec.IsolationMode
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import java.time.OffsetDateTime
import java.time.ZoneOffset
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

/** 组件注册表规格谓词族：五规格逐臂——键形/封闭集/作用域/schema 形态/停用拒 */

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

class WidgetSpecsTest :
    FunSpec({
        isolationMode = IsolationMode.InstancePerTest

        test("WidgetKeySpec——合法键通过") {
            WidgetSpecs.keyIssues("my-widget") shouldBe emptyList()
            WidgetSpecs.keyIssues("a1") shouldBe emptyList()
            WidgetSpecs.keyIssues("w".repeat(64)) shouldBe emptyList()
        }

        test("WidgetKeySpec——形异常臂") {
            // 五臂同落单一拒臂（WidgetSpecs.kt:22-27）：族内不拆码，逐臂钉「恰 1 条 + field + 原键回显」，
            // 不用 isNotEmpty 宽松钉（宽松钉下任意无关 issue 也算过）。
            val cases = listOf("a" to "过短", "w".repeat(65) to "过长", "Bad-Key" to "大写开头", "bad--key" to "空段", "1bad" to "数字开头")
            cases.forEach { (key, reason) ->
                val issues = WidgetSpecs.keyIssues(key)
                withClue("$reason：$key") {
                    issues.size shouldBe 1
                    val issue = issues.single()
                    issue.field shouldBe "widgetKey"
                    issue.message shouldContain "widget_key 不合法（kebab-case，2-64 位）：$key"
                }
            }
        }

        test("DataTypeClosedSetSpec——空集与越集") {
            // 空集臂独立文案（WidgetSpecs.kt:34-35）
            val emptyIssues = WidgetSpecs.dataTypeIssues(emptyList(), "dataTypes")
            withClue("空集拒") {
                emptyIssues.size shouldBe 1
                emptyIssues.single().field shouldBe "dataTypes"
                emptyIssues.single().message shouldContain "兼容 dataType 集合不可为空"
            }
            WidgetSpecs.dataTypeIssues(listOf("string", "enum"), "dataTypes") shouldBe emptyList()
            val issues = WidgetSpecs.dataTypeIssues(listOf("ghost", "string", "phantom"), "dataTypes")
            withClue("越集值逐条出 issue") {
                issues.size shouldBe 2
            }
            issues[0].message shouldContain "dataType 不在封闭集：ghost"
            issues[1].message shouldContain "dataType 不在封闭集：phantom"
        }

        test("DefaultForScopeSpec——声明越兼容集") {
            val issues = WidgetSpecs.defaultForIssues(listOf("money"), listOf("string"), null, "w1", emptyList())
            issues.size shouldBe 1
            // field 位 = defaultFor（WidgetSpecs.kt:54），文案回显越集值
            issues.single().field shouldBe "defaultFor"
            issues.single().message shouldContain "默认组件声明须 ∈ 兼容集合：money"
        }

        test("DefaultForScopeSpec——同作用域冲突与自持放行") {
            val rows =
                listOf(
                    row("other", listOf("string"), null),
                    row("tree-holder", listOf("enum"), "TREE"),
                )
            // 同 dataType × 同字典形态冲突
            val conflict = WidgetSpecs.defaultForIssues(listOf("string"), listOf("string"), null, "self", rows)
            conflict.size shouldBe 1
            conflict[0].message shouldContain "other"
            // 自持声明（selfKey 排除）放行
            WidgetSpecs.defaultForIssues(listOf("string"), listOf("string"), null, "other", rows) shouldBe emptyList()
            // 不同作用域（dictStructure 相异）放行
            WidgetSpecs.defaultForIssues(listOf("string"), listOf("string"), "FLAT", "self", rows) shouldBe emptyList()
            // 无默认声明行不构成冲突（default_for NULL 行在 C 臂 orEmpty 空集——不命中 contains）
            WidgetSpecs.defaultForIssues(listOf("enum"), listOf("enum"), null, "self", listOf(row("bare", null, null))) shouldBe emptyList()
            // 空声明直接通过
            WidgetSpecs.defaultForIssues(emptyList(), listOf("string"), null, "self", rows) shouldBe emptyList()
        }

        test("ConfigSchemaSpec——非 object 拒 object 与 null 放行") {
            WidgetSpecs.configSchemaIssues(null) shouldBe emptyList()
            WidgetSpecs.configSchemaIssues(buildJsonObject { }) shouldBe emptyList()
            val issues = WidgetSpecs.configSchemaIssues(JsonPrimitive(1))
            issues.size shouldBe 1
            issues[0].message shouldContain "config_schema"
        }

        test("DefaultDisableSpec——default_for 非空拒") {
            WidgetSpecs.defaultDisableIssue(null).shouldBeNull()
            WidgetSpecs.defaultDisableIssue(emptyList()).shouldBeNull()
            // 「取到 issue」与「文案」分离断言：requireNotNull 坏在半路即报 issue 为 null，而非整式变假（WidgetSpecs.kt:87）
            val issue = requireNotNull(WidgetSpecs.defaultDisableIssue(listOf("string", "enum")))
            issue.field shouldBe "status"
            issue.message shouldContain "default_for = string,enum"
            issue.message shouldContain "不可停用"
        }
    })
