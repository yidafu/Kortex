package dev.yidafu.kortex.runtime.formdata.core

import dev.yidafu.kortex.common.api.ErrorCode
import dev.yidafu.kortex.runtime.api.FormDataWriteTrigger
import dev.yidafu.kortex.runtime.api.PublishedSnapshot
import dev.yidafu.kortex.runtime.api.RowOpType
import dev.yidafu.kortex.runtime.api.RowOperationRequest
import dev.yidafu.kortex.runtime.api.SnapshotFieldView
import dev.yidafu.kortex.runtime.api.SubmitFields
import dev.yidafu.kortex.runtime.api.SubmitPackage
import dev.yidafu.kortex.runtime.api.SubtablePayload
import dev.yidafu.kortex.runtime.formdata.core.validation.DeadlineLockRule
import dev.yidafu.kortex.runtime.formdata.core.validation.RequiredFieldRule
import dev.yidafu.kortex.runtime.formdata.core.validation.RowOperationRule
import dev.yidafu.kortex.runtime.formdata.core.validation.SubmitState
import dev.yidafu.kortex.runtime.formdata.core.validation.SubmitVerdict
import dev.yidafu.kortex.runtime.formdata.core.validation.SubmitView
import dev.yidafu.kortex.runtime.formdata.core.validation.TamperDetectRule
import io.kotest.core.spec.IsolationMode
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/*
 * 提交校验规则族的行为契约（2026-11-15 审查重写口径）：
 * DeadlineLock 截止锁（CREATE/UPDATE 未触碰/主值/清值）、RequiredField 必填、
 * TamperDetect 篡改、RowOperation 行操作、normalizedEquals 归一化相等。
 * 每条用例锚定具体业务错误码与副作用，不以「命中未覆盖分支」为目标；
 * 文件名曾按「覆盖率补测第 N 轮」编号，现按被测面命名。
 */
class RuntimeSubmitValidationRulesTest :
    FunSpec({
        isolationMode = IsolationMode.InstancePerTest

        val snapshot =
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

        fun state(
            trigger: FormDataWriteTrigger,
            main: Map<String, JsonElement> = emptyMap(),
            cleared: List<String> = emptyList(),
            rowOps: List<RowOperationRequest> = emptyList(),
            current: JsonObject = JsonObject(emptyMap()),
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

        // ------------------------------------------------------------ 30 截止锁

        test("截止锁——CREATE 恒过、UPDATE 未触碰过、触碰主值与清值双臂 42293") {
            DeadlineLockRule().validate(snapshot, SubmitPackage(), state(FormDataWriteTrigger.CREATE)) shouldBe SubmitVerdict.Pass
            DeadlineLockRule().validate(snapshot, SubmitPackage(), state(FormDataWriteTrigger.UPDATE)) shouldBe SubmitVerdict.Pass
            val touched =
                state(FormDataWriteTrigger.UPDATE, main = mapOf("due" to JsonPrimitive("2026-01-01")))
            code(DeadlineLockRule().validate(snapshot, SubmitPackage(), touched)) shouldBe 42293
            val cleared = state(FormDataWriteTrigger.UPDATE, cleared = listOf("due"))
            code(DeadlineLockRule().validate(snapshot, SubmitPackage(), cleared)) shouldBe 42293
        }

        // ------------------------------------------------------------ 70 必填

        test("必填——CREATE 缺 42294、UPDATE 缺 42294、掩码剥离伴生 42295、经当前树补位过") {
            val missing = state(FormDataWriteTrigger.CREATE, main = mapOf("note" to JsonPrimitive("x")))
            code(RequiredFieldRule().validate(snapshot, SubmitPackage(), missing)) shouldBe 42294
            val updateMissing = state(FormDataWriteTrigger.UPDATE, main = mapOf("note" to JsonPrimitive("x")))
            code(RequiredFieldRule().validate(snapshot, SubmitPackage(), updateMissing)) shouldBe 42294
            val maskedMissing =
                state(
                    FormDataWriteTrigger.UPDATE,
                    main = mapOf("note" to JsonPrimitive("x")),
                    view = SubmitView(maskPolicy = mapOf("qty" to "MASK_HIGH")),
                )
            code(RequiredFieldRule().validate(snapshot, SubmitPackage(), maskedMissing)) shouldBe 42295
            val viaTree =
                state(
                    FormDataWriteTrigger.UPDATE,
                    main = mapOf("note" to JsonPrimitive("x")),
                    current = buildJsonObject { put("qty", 3) },
                )
            RequiredFieldRule().validate(snapshot, SubmitPackage(), viaTree) shouldBe SubmitVerdict.Pass
        }

        // ------------------------------------------------------------ 90 篡改检测 + normalizedEquals 矩阵

        test("篡改——CREATE 恒过、UPDATE 非严格恒过、严格一致过、不一致 40311、未知键跳过") {
            val rule = TamperDetectRule()
            rule.validate(snapshot, SubmitPackage(), state(FormDataWriteTrigger.CREATE)) shouldBe SubmitVerdict.Pass
            rule.validate(snapshot, SubmitPackage(), state(FormDataWriteTrigger.UPDATE)) shouldBe SubmitVerdict.Pass
            val same =
                state(
                    FormDataWriteTrigger.UPDATE,
                    main = mapOf("qty" to JsonPrimitive("3")),
                    current = buildJsonObject { put("qty", 3) },
                    view = SubmitView(strictTamperCheck = true),
                )
            rule.validate(snapshot, SubmitPackage(), same) shouldBe SubmitVerdict.Pass
            val changed =
                state(
                    FormDataWriteTrigger.UPDATE,
                    main = mapOf("qty" to JsonPrimitive("999")),
                    current = buildJsonObject { put("qty", 3) },
                    view = SubmitView(strictTamperCheck = true),
                )
            code(rule.validate(snapshot, SubmitPackage(), changed)) shouldBe 40311
            val unknown =
                state(
                    FormDataWriteTrigger.UPDATE,
                    main = mapOf("ghost" to JsonPrimitive("x")),
                    view = SubmitView(strictTamperCheck = true),
                )
            rule.validate(snapshot, SubmitPackage(), unknown) shouldBe SubmitVerdict.Pass
        }

        test("normalizedEquals 矩阵——双 null、date 修剪、数值跨形、数组同形异序、异构 false、兜底相等") {
            val rule = TamperDetectRule()
            rule.normalizedEquals("string", JsonNull, JsonNull) shouldBe true
            rule.normalizedEquals("date", JsonPrimitive(" 2026-01-01 "), JsonPrimitive("2026-01-01")) shouldBe true
            rule.normalizedEquals("integer", JsonPrimitive(3), JsonPrimitive("3.0")) shouldBe true
            rule.normalizedEquals("money", JsonPrimitive("1.50"), JsonPrimitive(1.5)) shouldBe true
            rule.normalizedEquals(
                "enum_multi",
                JsonArray(listOf(JsonPrimitive("a"), JsonPrimitive("b"))),
                JsonArray(listOf(JsonPrimitive("b"), JsonPrimitive("a"))),
            ) shouldBe true
            rule.normalizedEquals("enum_multi", JsonArray(listOf(JsonPrimitive("a"))), JsonPrimitive("a")) shouldBe false
            rule.normalizedEquals("string", JsonPrimitive("同值"), JsonPrimitive("同值")) shouldBe true
            rule.normalizedEquals("string", JsonPrimitive("甲"), JsonPrimitive("乙")) shouldBe false
            rule.normalizedEquals("integer", JsonPrimitive("3"), JsonPrimitive("4")) shouldBe false
        }

        // ------------------------------------------------------------ 100 行操作

        test("行操作——未开放 40312、DELETE 空行集 40312、开放过、无声明过") {
            val rule = RowOperationRule()
            val disallowed =
                state(
                    FormDataWriteTrigger.UPDATE,
                    rowOps = listOf(RowOperationRequest("items", RowOpType.DELETE, listOf(1L))),
                    view = SubmitView(rowOperationFlags = mapOf("items" to setOf(RowOpType.ADD))),
                )
            code(rule.validate(snapshot, SubmitPackage(), disallowed)) shouldBe 40312
            val emptyDelete =
                state(
                    FormDataWriteTrigger.UPDATE,
                    rowOps = listOf(RowOperationRequest("items", RowOpType.DELETE, emptyList())),
                    view = SubmitView(rowOperationFlags = mapOf("items" to setOf(RowOpType.DELETE))),
                )
            code(rule.validate(snapshot, SubmitPackage(), emptyDelete)) shouldBe 40312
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
            rule.validate(snapshot, SubmitPackage(), allowed) shouldBe SubmitVerdict.Pass
            rule.validate(snapshot, SubmitPackage(), state(FormDataWriteTrigger.UPDATE)) shouldBe SubmitVerdict.Pass
        }

        // ------------------------------------------------------------ SubmitPackage 空载荷判定（纯意见包语义锚）

        test("空载荷判定——四段全空才算空包（主值·子表·清值·行操作各翻一次）") {
            // SubmitModels.kt:47-48：main / subtables / clearedKeys / rowOperations 四段全空 = 纯意见包
            SubmitPackage().isEmptyPayload shouldBe true
            // 主值段带值
            SubmitPackage(SubmitFields(main = buildJsonObject { put("note", "x") })).isEmptyPayload shouldBe false
            // 子表段带值（空 rows 的子表条目也算段带值——段非空即非空包）
            SubmitPackage(SubmitFields(subtables = listOf(SubtablePayload("items")))).isEmptyPayload shouldBe false
            // 清值段带值（只清值不写值同样是有效载荷）
            SubmitPackage(SubmitFields(clearedKeys = listOf("note"))).isEmptyPayload shouldBe false
            // 行操作段带值（rowIds 为空的声明同样是载荷——空行集由 100 规则另拦）
            SubmitPackage(rowOperations = listOf(RowOperationRequest("items", RowOpType.DELETE, listOf(1L)))).isEmptyPayload shouldBe false
        }
    })

// 拒绝裁决取错误码（断言辅助，文件级私有 = 承迁移前的顶层定式；移进 spec 作用域会让 ErrorCode.code
// 属性解析成本地扩展函数自身）
private fun code(verdict: SubmitVerdict): Int? = (verdict as? SubmitVerdict.Reject)?.code?.code()

private fun ErrorCode.code(): Int = code
