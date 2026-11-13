package dev.yidafu.kortex.design.modeling.form.core

import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.design.modeling.form.core.snapshot.SnapshotField
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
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
class FormExchangePureTest {
    private fun assertCode(
        code: Int,
        block: () -> Unit,
    ) {
        val ex = assertFailsWith<KortexException> { block() }
        assertEquals(code, ex.errorCode.code)
    }

    // ---- requireExchangeKey ----

    @Test
    fun `交换键校验——合法放行 trim 与非法抛 42201`() {
        assertEquals("it-form", requireExchangeKey(" it-form "))
        assertEquals("it-form", requireExchangeKey("it-form"))
        assertCode(42201) { requireExchangeKey("A") } // 非小写起始
        assertCode(42201) { requireExchangeKey("a") } // 长度下限
        assertCode(42201) { requireExchangeKey("a".repeat(65)) } // 长度上限
        assertCode(42201) { requireExchangeKey("it_form") } // 下划线非 kebab
        assertCode(42201) { requireExchangeKey("-lead") }
    }

    // ---- importNameOf ----

    @Test
    fun `导入名提取——原语非空生效 其余回落目标键`() {
        assertEquals("导入名", importNameOf(buildJsonObject { put("name", "导入名") }, "fallback"))
        assertEquals("fallback", importNameOf(buildJsonObject { put("name", "") }, "fallback"))
        assertEquals("fallback", importNameOf(buildJsonObject { put("name", "null") }, "fallback"))
        // name 非字符串原语形态（JsonPrimitive(1) content="1" 非空——放行语义）
        assertEquals("fallback", importNameOf(buildJsonObject { }, "fallback"))
        assertEquals("1", importNameOf(buildJsonObject { put("name", 1) }, "fallback"))
        // name 为对象 / 数组形态（非原语）→ 回落
        assertEquals("fallback", importNameOf(buildJsonObject { put("name", buildJsonObject { put("x", 1) }) }, "fallback"))
        assertEquals("fallback", importNameOf(buildJsonObject { put("name", buildJsonArray { add("n") }) }, "fallback"))
        // 载荷本体非对象（数组 / 原语）→ 回落
        assertEquals("fallback", importNameOf(buildJsonArray { add("n") }, "fallback"))
        assertEquals("fallback", importNameOf(JsonPrimitive("n"), "fallback"))
    }

    @Test
    fun `交换键模式——kebab 段形态匹配矩阵`() {
        assertTrue(FORM_EXCHANGE_KEY_PATTERN.matches("it-form-2"))
        assertTrue(FORM_EXCHANGE_KEY_PATTERN.matches("a1"))
        assertFalse(FORM_EXCHANGE_KEY_PATTERN.matches("it--form")) // 连续连字符
        assertFalse(FORM_EXCHANGE_KEY_PATTERN.matches("it-form-")) // 尾连字符
        assertFalse(FORM_EXCHANGE_KEY_PATTERN.matches("1form")) // 数字起始
    }

    // ---- decodeExchangePayload ----

    @Test
    fun `载荷解码——非法结构抛 42281`() {
        assertCode(42281) { decodeExchangePayload(buildJsonObject { put("fields", 1) }) }
        // 合法最小快照
        val ok =
            decodeExchangePayload(
                buildJsonObject {
                    put("formKey", "f")
                    put("version", 1)
                },
            )
        assertEquals("f", ok.formKey)
    }

    // ---- RefFilter ----

    @Test
    fun `RefFilter——全空判定与维度命中矩阵`() {
        assertTrue(RefFilter(null, null, null, null, null).isUnfiltered)
        assertFalse(RefFilter("d", null, null, null, null).isUnfiltered)
        val field =
            SnapshotField(fieldKey = "f", label = "f", dataType = "string", widget = "select", dictKey = "dd", sensitivityLevel = "HIGH")
        // 全命中
        assertTrue(RefFilter("dd", "string", "f", "select", "HIGH").matches(field))
        // 各维独立不命中
        assertFalse(RefFilter("other", null, null, null, null).matches(field))
        assertFalse(RefFilter(null, "number", null, null, null).matches(field))
        assertFalse(RefFilter(null, null, "x", null, null).matches(field))
        assertFalse(RefFilter(null, null, null, "input", null).matches(field))
        assertFalse(RefFilter(null, null, null, null, "LOW").matches(field))
        // dictKey 为空的字段对 dict 过滤不命中（null ≠ "dd"）
        val noDict = SnapshotField(fieldKey = "g", label = "g", dataType = "string", widget = "input")
        assertFalse(RefFilter("dd", null, null, null, null).matches(noDict))
        // 维度属性读取（getter 面——投影消费位）
        val full = RefFilter("dd", "string", "f", "select", "HIGH")
        assertEquals("dd", full.dictKey)
        assertEquals("string", full.dataType)
        assertEquals("f", full.fieldKey)
        assertEquals("select", full.widget)
        assertEquals("HIGH", full.sensitiveLevel)
    }

    // ---- scanAllPages ----

    @Test
    fun `分页扫描——页满推进与页半终止双臂`() {
        val visited = mutableListOf<Int>()
        // 单页（页 < pageSize）→ 终止臂
        scanAllPages(3, { listOf(1, 2) }, { visited.add(it) })
        assertEquals(listOf(1, 2), visited)
        // 多页（页满 → page+1；尾页半 → break）
        visited.clear()
        val pages = mapOf(1 to listOf(1, 2, 3), 2 to listOf(4))
        scanAllPages(3, { pages[it].orEmpty() }, { visited.add(it) })
        assertEquals(listOf(1, 2, 3, 4), visited)
        // 空首页 → 立即终止
        visited.clear()
        scanAllPages<Int>(3, { emptyList() }, { visited.add(it) })
        assertTrue(visited.isEmpty())
    }

    // ---- requireVersionNumber ----

    @Test
    fun `版本号解析——数值放行与非数抛 40426`() {
        assertEquals(3, requireVersionNumber("3"))
        assertCode(40426) { requireVersionNumber("abc") }
    }

    // ---- projectionOf / diffFieldMaps 投影臂（dictKey / semanticRole 成员进投影） ----

    @Test
    fun `diff 投影——dictKey 与 semanticRole 成员参与变更判定`() {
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
        assertEquals(1, entries.size)
        assertEquals("MODIFIED", entries.single().change)
        assertTrue(entries.single().after!!.contains("dict=dd"))
        assertTrue(entries.single().after!!.contains("semantic=computed"))
    }
}
