package dev.yidafu.kortex.design.modeling.form.core

import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.design.modeling.form.core.snapshot.SnapshotField
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.IsolationMode
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/*
 * 交换面 / 引用分析纯函数直测（requireExchangeKey / importNameOf / decodeExchangePayload /
 * RefFilter / scanAllPages / requireVersionNumber——C6 交换批；Nothing 调用点与循环推进臂
 * 的残差收编位）。
 */

private fun assertCode(
    code: Int,
    block: () -> Unit,
) {
    shouldThrow<KortexException> { block() }.errorCode.code shouldBe code
}

class FormExchangePureTest :
    FunSpec({
        isolationMode = IsolationMode.InstancePerTest

        // ---- requireExchangeKey ----

        test("交换键校验——合法放行 trim 与非法抛 42201") {
            requireExchangeKey(" it-form ") shouldBe "it-form"
            requireExchangeKey("it-form") shouldBe "it-form"
            assertCode(42201) { requireExchangeKey("A") } // 非小写起始
            assertCode(42201) { requireExchangeKey("a") } // 长度下限
            assertCode(42201) { requireExchangeKey("a".repeat(65)) } // 长度上限
            assertCode(42201) { requireExchangeKey("it_form") } // 下划线非 kebab
            assertCode(42201) { requireExchangeKey("-lead") }
        }

        // ---- importNameOf ----

        test("导入名提取——原语非空生效 其余回落目标键") {
            importNameOf(buildJsonObject { put("name", "导入名") }, "fallback") shouldBe "导入名"
            importNameOf(buildJsonObject { put("name", "") }, "fallback") shouldBe "fallback"
            importNameOf(buildJsonObject { put("name", "null") }, "fallback") shouldBe "fallback"
            // name 非字符串原语形态（JsonPrimitive(1) content="1" 非空——放行语义）
            importNameOf(buildJsonObject { }, "fallback") shouldBe "fallback"
            importNameOf(buildJsonObject { put("name", 1) }, "fallback") shouldBe "1"
            // name 为对象 / 数组形态（非原语）→ 回落
            importNameOf(buildJsonObject { put("name", buildJsonObject { put("x", 1) }) }, "fallback") shouldBe "fallback"
            importNameOf(buildJsonObject { put("name", buildJsonArray { add("n") }) }, "fallback") shouldBe "fallback"
            // 载荷本体非对象（数组 / 原语）→ 回落
            importNameOf(buildJsonArray { add("n") }, "fallback") shouldBe "fallback"
            importNameOf(JsonPrimitive("n"), "fallback") shouldBe "fallback"
        }

        test("交换键模式——kebab 段形态匹配矩阵") {
            FORM_EXCHANGE_KEY_PATTERN.matches("it-form-2") shouldBe true
            FORM_EXCHANGE_KEY_PATTERN.matches("a1") shouldBe true
            FORM_EXCHANGE_KEY_PATTERN.matches("it--form") shouldBe false // 连续连字符
            FORM_EXCHANGE_KEY_PATTERN.matches("it-form-") shouldBe false // 尾连字符
            FORM_EXCHANGE_KEY_PATTERN.matches("1form") shouldBe false // 数字起始
        }

        // ---- decodeExchangePayload ----

        test("载荷解码——非法结构抛 42281") {
            assertCode(42281) { decodeExchangePayload(buildJsonObject { put("fields", 1) }) }
            // 合法最小快照
            val ok =
                decodeExchangePayload(
                    buildJsonObject {
                        put("formKey", "f")
                        put("version", 1)
                    },
                )
            ok.formKey shouldBe "f"
        }

        // ---- RefFilter ----

        test("RefFilter——全空判定与维度命中矩阵") {
            RefFilter(null, null, null, null, null).isUnfiltered shouldBe true
            RefFilter("d", null, null, null, null).isUnfiltered shouldBe false
            val field =
                SnapshotField(
                    fieldKey = "f",
                    label = "f",
                    dataType = "string",
                    widget = "select",
                    dictKey = "dd",
                    sensitivityLevel = "HIGH",
                )
            // 全命中
            RefFilter("dd", "string", "f", "select", "HIGH").matches(field) shouldBe true
            // 各维独立不命中
            RefFilter("other", null, null, null, null).matches(field) shouldBe false
            RefFilter(null, "number", null, null, null).matches(field) shouldBe false
            RefFilter(null, null, "x", null, null).matches(field) shouldBe false
            RefFilter(null, null, null, "input", null).matches(field) shouldBe false
            RefFilter(null, null, null, null, "LOW").matches(field) shouldBe false
            // dictKey 为空的字段对 dict 过滤不命中（null ≠ "dd"）
            val noDict = SnapshotField(fieldKey = "g", label = "g", dataType = "string", widget = "input")
            RefFilter("dd", null, null, null, null).matches(noDict) shouldBe false
            // 维度属性读取（getter 面——投影消费位）
            val full = RefFilter("dd", "string", "f", "select", "HIGH")
            full.dictKey shouldBe "dd"
            full.dataType shouldBe "string"
            full.fieldKey shouldBe "f"
            full.widget shouldBe "select"
            full.sensitiveLevel shouldBe "HIGH"
        }

        // ---- scanAllPages ----

        test("分页扫描——页满推进与页半终止双臂") {
            val visited = mutableListOf<Int>()
            // 单页（页 < pageSize）→ 终止臂
            scanAllPages(3, { listOf(1, 2) }, { visited.add(it) })
            visited shouldBe listOf(1, 2)
            // 多页（页满 → page+1；尾页半 → break）
            visited.clear()
            val pages = mapOf(1 to listOf(1, 2, 3), 2 to listOf(4))
            scanAllPages(3, { pages[it].orEmpty() }, { visited.add(it) })
            visited shouldBe listOf(1, 2, 3, 4)
            // 空首页 → 立即终止
            visited.clear()
            scanAllPages<Int>(3, { emptyList() }, { visited.add(it) })
            visited.shouldBeEmpty()
        }

        // ---- requireVersionNumber ----

        test("版本号解析——数值放行与非数抛 40426") {
            requireVersionNumber("3") shouldBe 3
            assertCode(40426) { requireVersionNumber("abc") }
        }

        // ---- projectionOf / diffFieldMaps 投影臂（dictKey / semanticRole 成员进投影） ----

        test("diff 投影——dictKey 与 semanticRole 成员参与变更判定") {
            val before = mapOf("a" to SnapshotField(fieldKey = "a", label = "a", dataType = "string", widget = "input"))
            val after =
                mapOf(
                    "a" to
                        SnapshotField(
                            fieldKey = "a",
                            label = "a",
                            dataType = "string",
                            widget = "input",
                            dictKey = "dd",
                            semanticRole = "computed",
                        ),
                )
            val entries = diffFieldMaps(before, after)
            entries.size shouldBe 1
            entries.single().change shouldBe "MODIFIED"
            entries.single().after!! shouldContain "dict=dd"
            entries.single().after!! shouldContain "semantic=computed"
        }
    })
