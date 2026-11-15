package dev.yidafu.kortex.runtime.formdata.core

import dev.yidafu.kortex.common.api.ErrorCode
import dev.yidafu.kortex.runtime.api.FormDataWriteTrigger
import dev.yidafu.kortex.runtime.api.PublishedSnapshot
import dev.yidafu.kortex.runtime.api.RowOpType
import dev.yidafu.kortex.runtime.api.RowOperationRequest
import dev.yidafu.kortex.runtime.api.SnapshotFieldView
import dev.yidafu.kortex.runtime.api.SubmitFields
import dev.yidafu.kortex.runtime.api.SubmitPackage
import dev.yidafu.kortex.runtime.formdata.core.validation.DeadlineLockRule
import dev.yidafu.kortex.runtime.formdata.core.validation.RequiredFieldRule
import dev.yidafu.kortex.runtime.formdata.core.validation.RowOperationRule
import dev.yidafu.kortex.runtime.formdata.core.validation.SubmitState
import dev.yidafu.kortex.runtime.formdata.core.validation.SubmitVerdict
import dev.yidafu.kortex.runtime.formdata.core.validation.SubmitView
import dev.yidafu.kortex.runtime.formdata.core.validation.TamperDetectRule
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/*
 * 提交校验规则族的行为契约（2026-11-15 审查重写口径）：
 * DeadlineLock 截止锁（CREATE/UPDATE 未触碰/主值/清值）、RequiredField 必填、
 * TamperDetect 篡改、RowOperation 行操作、normalizedEquals 归一化相等。
 * 每条用例锚定具体业务错误码与副作用，不以「命中未覆盖分支」为目标；
 * 文件名曾按「覆盖率补测第 N 轮」编号，现按被测面命名。
 */
class RuntimeSubmitValidationRulesTest {
    private val snapshot =
        PublishedSnapshot(
            formKey = "gap-form",
            version = 1,
            fields =
                listOf(
                    SnapshotFieldView("note", "备注", "string", "text-input"),
                    SnapshotFieldView("due", "截止", "datetime", "datetime-input", semanticRole = "deadline"),
                    SnapshotFieldView("qty", "数量", "integer", "number-input", required = true),
                ),
        )

    private fun state(
        trigger: FormDataWriteTrigger,
        main: Map<String, kotlinx.serialization.json.JsonElement> = emptyMap(),
        cleared: List<String> = emptyList(),
        rowOps: List<RowOperationRequest> = emptyList(),
        current: kotlinx.serialization.json.JsonObject = kotlinx.serialization.json.JsonObject(emptyMap()),
        view: SubmitView = SubmitView(),
    ) = SubmitState(
        view = view,
        trigger = trigger,
        mainValues = main.toMutableMap(),
        subtableRows = mutableMapOf(),
        clearedKeys = cleared.toMutableList(),
        rowOperations = rowOps,
        droppedFields = mutableListOf(),
        currentTree = current,
    )

    private fun code(verdict: SubmitVerdict): Int? = (verdict as? SubmitVerdict.Reject)?.code?.code()

    private fun ErrorCode.code(): Int = code

    // ------------------------------------------------------------ 30 截止锁

    @Test
    fun `截止锁——CREATE 恒过、UPDATE 未触碰过、触碰主值与清值双臂 42293`() {
        assertEquals(SubmitVerdict.Pass, DeadlineLockRule().validate(snapshot, SubmitPackage(), state(FormDataWriteTrigger.CREATE)))
        assertEquals(
            SubmitVerdict.Pass,
            DeadlineLockRule().validate(snapshot, SubmitPackage(), state(FormDataWriteTrigger.UPDATE)),
        )
        val touched =
            state(FormDataWriteTrigger.UPDATE, main = mapOf("due" to JsonPrimitive("2026-01-01")))
        assertEquals(42293, code(DeadlineLockRule().validate(snapshot, SubmitPackage(), touched)))
        val cleared = state(FormDataWriteTrigger.UPDATE, cleared = listOf("due"))
        assertEquals(42293, code(DeadlineLockRule().validate(snapshot, SubmitPackage(), cleared)))
    }

    // ------------------------------------------------------------ 70 必填

    @Test
    fun `必填——CREATE 缺 42294、UPDATE 缺 42294、掩码剥离伴生 42295、经当前树补位过`() {
        val missing = state(FormDataWriteTrigger.CREATE, main = mapOf("note" to JsonPrimitive("x")))
        assertEquals(42294, code(RequiredFieldRule().validate(snapshot, SubmitPackage(), missing)))
        val updateMissing = state(FormDataWriteTrigger.UPDATE, main = mapOf("note" to JsonPrimitive("x")))
        assertEquals(42294, code(RequiredFieldRule().validate(snapshot, SubmitPackage(), updateMissing)))
        val maskedMissing =
            state(
                FormDataWriteTrigger.UPDATE,
                main = mapOf("note" to JsonPrimitive("x")),
                view = SubmitView(maskPolicy = mapOf("qty" to "MASK_HIGH")),
            )
        assertEquals(42295, code(RequiredFieldRule().validate(snapshot, SubmitPackage(), maskedMissing)))
        val viaTree =
            state(
                FormDataWriteTrigger.UPDATE,
                main = mapOf("note" to JsonPrimitive("x")),
                current = buildJsonObject { put("qty", 3) },
            )
        assertEquals(SubmitVerdict.Pass, RequiredFieldRule().validate(snapshot, SubmitPackage(), viaTree))
    }

    // ------------------------------------------------------------ 90 篡改检测 + normalizedEquals 矩阵

    @Test
    fun `篡改——CREATE 恒过、UPDATE 非严格恒过、严格一致过、不一致 40311、未知键跳过`() {
        val rule = TamperDetectRule()
        assertEquals(SubmitVerdict.Pass, rule.validate(snapshot, SubmitPackage(), state(FormDataWriteTrigger.CREATE)))
        assertEquals(
            SubmitVerdict.Pass,
            rule.validate(snapshot, SubmitPackage(), state(FormDataWriteTrigger.UPDATE)),
        )
        val same =
            state(
                FormDataWriteTrigger.UPDATE,
                main = mapOf("qty" to JsonPrimitive("3")),
                current = buildJsonObject { put("qty", 3) },
                view = SubmitView(strictTamperCheck = true),
            )
        assertEquals(SubmitVerdict.Pass, rule.validate(snapshot, SubmitPackage(), same))
        val changed =
            state(
                FormDataWriteTrigger.UPDATE,
                main = mapOf("qty" to JsonPrimitive("999")),
                current = buildJsonObject { put("qty", 3) },
                view = SubmitView(strictTamperCheck = true),
            )
        assertEquals(40311, code(rule.validate(snapshot, SubmitPackage(), changed)))
        val unknown =
            state(
                FormDataWriteTrigger.UPDATE,
                main = mapOf("ghost" to JsonPrimitive("x")),
                view = SubmitView(strictTamperCheck = true),
            )
        assertEquals(SubmitVerdict.Pass, rule.validate(snapshot, SubmitPackage(), unknown))
    }

    @Test
    fun `normalizedEquals 矩阵——双 null、date 修剪、数值跨形、数组同形异序、异构 false、兜底相等`() {
        val rule = TamperDetectRule()
        assertTrue(rule.normalizedEquals("string", JsonNull, JsonNull))
        assertTrue(rule.normalizedEquals("date", JsonPrimitive(" 2026-01-01 "), JsonPrimitive("2026-01-01")))
        assertTrue(rule.normalizedEquals("integer", JsonPrimitive(3), JsonPrimitive("3.0")))
        assertTrue(rule.normalizedEquals("money", JsonPrimitive("1.50"), JsonPrimitive(1.5)))
        assertTrue(
            rule.normalizedEquals(
                "enum_multi",
                JsonArray(listOf(JsonPrimitive("a"), JsonPrimitive("b"))),
                JsonArray(listOf(JsonPrimitive("b"), JsonPrimitive("a"))),
            ),
        )
        assertTrue(
            !rule.normalizedEquals("enum_multi", JsonArray(listOf(JsonPrimitive("a"))), JsonPrimitive("a")),
        )
        assertTrue(rule.normalizedEquals("string", JsonPrimitive("同值"), JsonPrimitive("同值")))
        assertTrue(!rule.normalizedEquals("string", JsonPrimitive("甲"), JsonPrimitive("乙")))
        assertTrue(!rule.normalizedEquals("integer", JsonPrimitive("3"), JsonPrimitive("4")))
    }

    // ------------------------------------------------------------ 100 行操作

    @Test
    fun `行操作——未开放 40312、DELETE 空行集 40312、开放过、无声明过`() {
        val rule = RowOperationRule()
        val disallowed =
            state(
                FormDataWriteTrigger.UPDATE,
                rowOps = listOf(RowOperationRequest("items", RowOpType.DELETE, listOf(1L))),
                view = SubmitView(rowOperationFlags = mapOf("items" to setOf(RowOpType.ADD))),
            )
        assertEquals(40312, code(rule.validate(snapshot, SubmitPackage(), disallowed)))
        val emptyDelete =
            state(
                FormDataWriteTrigger.UPDATE,
                rowOps = listOf(RowOperationRequest("items", RowOpType.DELETE, emptyList())),
                view = SubmitView(rowOperationFlags = mapOf("items" to setOf(RowOpType.DELETE))),
            )
        assertEquals(40312, code(rule.validate(snapshot, SubmitPackage(), emptyDelete)))
        val allowed =
            state(
                FormDataWriteTrigger.UPDATE,
                rowOps =
                    listOf(
                        RowOperationRequest("items", RowOpType.ADD, emptyList()),
                        RowOperationRequest("items", RowOpType.DELETE, listOf(1L)),
                    ),
                view = SubmitView(rowOperationFlags = mapOf("items" to setOf(RowOpType.ADD, RowOpType.DELETE))),
            )
        assertEquals(SubmitVerdict.Pass, rule.validate(snapshot, SubmitPackage(), allowed))
        assertEquals(SubmitVerdict.Pass, rule.validate(snapshot, SubmitPackage(), state(FormDataWriteTrigger.UPDATE)))
    }

    // ------------------------------------------------------------ SubmitFields 平移基线（包面形状锚）

    @Test
    fun `提交包空面——无字段无子表无行操作为形状基线`() {
        val pkg = SubmitPackage(SubmitFields(main = kotlinx.serialization.json.JsonObject(emptyMap())))
        assertEquals(0, pkg.fields.main.size)
        assertTrue(pkg.fields.subtables.isEmpty())
        assertTrue(pkg.rowOperations.isEmpty())
    }
}
