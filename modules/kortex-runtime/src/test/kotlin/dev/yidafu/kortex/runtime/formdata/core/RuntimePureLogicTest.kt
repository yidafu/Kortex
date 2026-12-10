package dev.yidafu.kortex.runtime.formdata.core

import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.common.spi.PluginStateSource
import dev.yidafu.kortex.common.spi.SpiRegistry
import dev.yidafu.kortex.runtime.api.BindingView
import dev.yidafu.kortex.runtime.api.ColumnWrite
import dev.yidafu.kortex.runtime.api.FormDataWriteChangesetCodec
import dev.yidafu.kortex.runtime.api.FormDataWriteRowChange
import dev.yidafu.kortex.runtime.api.FormDataWriteScriptContract
import dev.yidafu.kortex.runtime.api.FormDataWriteTrigger
import dev.yidafu.kortex.runtime.api.NormalizedSubmitSet
import dev.yidafu.kortex.runtime.api.OrderRowSnapshot
import dev.yidafu.kortex.runtime.api.PublishedSnapshot
import dev.yidafu.kortex.runtime.api.RowOpType
import dev.yidafu.kortex.runtime.api.RowOperationRequest
import dev.yidafu.kortex.runtime.api.SnapshotFieldView
import dev.yidafu.kortex.runtime.api.SubmitFields
import dev.yidafu.kortex.runtime.api.SubmitPackage
import dev.yidafu.kortex.runtime.api.SubtablePayload
import dev.yidafu.kortex.runtime.formdata.core.event.RuntimeEvents
import dev.yidafu.kortex.runtime.formdata.core.takeover.ScriptContextProjector
import dev.yidafu.kortex.runtime.formdata.core.validation.BusinessValidationRule
import dev.yidafu.kortex.runtime.formdata.core.validation.ComputeRecalcRule
import dev.yidafu.kortex.runtime.formdata.core.validation.DeadlineLockRule
import dev.yidafu.kortex.runtime.formdata.core.validation.DefaultValueFillRule
import dev.yidafu.kortex.runtime.formdata.core.validation.EditableScopeRule
import dev.yidafu.kortex.runtime.formdata.core.validation.FieldExistenceRule
import dev.yidafu.kortex.runtime.formdata.core.validation.GreenFieldPermissionProvider
import dev.yidafu.kortex.runtime.formdata.core.validation.MaskValueStripRule
import dev.yidafu.kortex.runtime.formdata.core.validation.RequiredFieldRule
import dev.yidafu.kortex.runtime.formdata.core.validation.RowOperationRule
import dev.yidafu.kortex.runtime.formdata.core.validation.RuntimeScriptKeys
import dev.yidafu.kortex.runtime.formdata.core.validation.SubmitRule
import dev.yidafu.kortex.runtime.formdata.core.validation.SubmitScriptSupport
import dev.yidafu.kortex.runtime.formdata.core.validation.SubmitState
import dev.yidafu.kortex.runtime.formdata.core.validation.SubmitValidator
import dev.yidafu.kortex.runtime.formdata.core.validation.SubmitVerdict
import dev.yidafu.kortex.runtime.formdata.core.validation.SubmitView
import dev.yidafu.kortex.runtime.formdata.core.validation.SubmitViewRequest
import dev.yidafu.kortex.runtime.formdata.core.validation.TamperDetectRule
import dev.yidafu.kortex.runtime.formdata.core.validation.ViewPermissionRule
import dev.yidafu.kortex.runtime.formdata.core.workorder.WoAction
import dev.yidafu.kortex.runtime.formdata.core.workorder.WoState
import dev.yidafu.kortex.runtime.formdata.core.workorder.WorkOrderStateMachine
import dev.yidafu.kortex.runtime.formdata.domain.repository.requireCas
import dev.yidafu.kortex.runtime.formdata.domain.table.WorkOrderRow
import dev.yidafu.kortex.script.BoundScriptEvaluator
import dev.yidafu.kortex.script.ScriptFunctionRegistry
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.withClue
import io.kotest.core.spec.IsolationMode
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.booleans.shouldBeFalse
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import java.math.BigDecimal
import java.time.OffsetDateTime
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/*
 * 纯逻辑单测（A4）：状态机全矩阵 / 变更集 codec 全臂 / 九规则三态 / 篡改规范化 / ctx 投影 /
 * 事件词表。数据库面由 RuntimeFormdataIT 承载。
 */
class WorkOrderStateMachineTest :
    FunSpec({
        isolationMode = IsolationMode.InstancePerTest

        test("全迁移表解析与终态") {
            // 11 条全部可解析
            WorkOrderStateMachine.resolve(WoState.PENDING_APPROVAL, WoAction.APPROVE)!!.to shouldBe WoState.PENDING_DISPATCH
            WorkOrderStateMachine.resolve(WoState.PENDING_APPROVAL, WoAction.REJECT)!!.to shouldBe WoState.CANCELLED
            WorkOrderStateMachine.resolve(WoState.PENDING_APPROVAL, WoAction.WITHDRAW)!!.to shouldBe WoState.CANCELLED
            WorkOrderStateMachine.resolve(WoState.PENDING_DISPATCH, WoAction.DISPATCH)!!.to shouldBe WoState.PENDING_ACCEPT
            WorkOrderStateMachine.resolve(WoState.PENDING_ACCEPT, WoAction.ACCEPT)!!.to shouldBe WoState.PROCESSING
            WorkOrderStateMachine
                .resolve(WoState.PENDING_ACCEPT, WoAction.RETURN_TO_POOL)!!
                .to shouldBe WoState.PENDING_DISPATCH
            WorkOrderStateMachine.resolve(WoState.PENDING_ACCEPT, WoAction.TRANSFER)!!.to shouldBe WoState.PENDING_ACCEPT
            WorkOrderStateMachine.resolve(WoState.PROCESSING, WoAction.TRANSFER)!!.to shouldBe WoState.PENDING_ACCEPT
            WorkOrderStateMachine.resolve(WoState.PROCESSING, WoAction.CLOSE)!!.to shouldBe WoState.CLOSED
            WorkOrderStateMachine.resolve(WoState.PENDING_DISPATCH, WoAction.CANCEL)!!.to shouldBe WoState.CANCELLED
            WorkOrderStateMachine.resolve(WoState.PENDING_ACCEPT, WoAction.CANCEL)!!.to shouldBe WoState.CANCELLED
            WorkOrderStateMachine.resolve(WoState.PROCESSING, WoAction.CANCEL)!!.to shouldBe WoState.CANCELLED
        }

        test("跳级与非法组合一律 null（不可跳级不变式）") {
            WorkOrderStateMachine.resolve(WoState.PENDING_DISPATCH, WoAction.ACCEPT).shouldBeNull() // 跳级
            WorkOrderStateMachine.resolve(WoState.PENDING_DISPATCH, WoAction.APPROVE).shouldBeNull()
            WorkOrderStateMachine.resolve(WoState.PENDING_APPROVAL, WoAction.DISPATCH).shouldBeNull() // 审批未过不派单
            WorkOrderStateMachine.resolve(WoState.PROCESSING, WoAction.ACCEPT).shouldBeNull() // 已处理再接单
            WorkOrderStateMachine.resolve(WoState.PENDING_ACCEPT, WoAction.CLOSE).shouldBeNull() // 待接单不可关闭
            WorkOrderStateMachine.resolve(WoState.PENDING_DISPATCH, WoAction.TRANSFER).shouldBeNull()
        }

        test("终态出边为零 + 可用动作集") {
            WoAction.entries.forEach { action ->
                WorkOrderStateMachine.resolve(WoState.CLOSED, action).shouldBeNull()
                WorkOrderStateMachine.resolve(WoState.CANCELLED, action).shouldBeNull()
            }
            WorkOrderStateMachine.isTerminal(WoState.CLOSED).shouldBeTrue()
            WorkOrderStateMachine.isTerminal(WoState.CANCELLED).shouldBeTrue()
            WorkOrderStateMachine.isTerminal(WoState.PROCESSING).shouldBeFalse()
            val pendingApprovalActions = WorkOrderStateMachine.availableActions(WoState.PENDING_APPROVAL)
            pendingApprovalActions shouldBe listOf(WoAction.APPROVE, WoAction.REJECT, WoAction.WITHDRAW)
            WorkOrderStateMachine.availableActions(WoState.CLOSED).isEmpty().shouldBeTrue()
        }
    })

class FormDataWriteChangesetCodecTest :
    FunSpec({
        isolationMode = IsolationMode.InstancePerTest

        fun parse(raw: String?) = FormDataWriteChangesetCodec.parse(raw)

        fun assertFailsMsg(
            fragment: String,
            block: () -> Unit,
        ) {
            val ex = shouldThrow<IllegalArgumentException> { block() }
            withClue("消息应含「$fragment」实为「${ex.message}」") { ex.message!!.contains(fragment).shouldBeTrue() }
        }

        test("空形态全放行（null 系）") {
            parse(null).shouldBeNull()
            parse("").shouldBeNull()
            parse("   ").shouldBeNull()
            parse("null").shouldBeNull()
            parse("undefined").shouldBeNull()
            parse("""{"tables": null}""").shouldBeNull()
            parse("""{"tables": []}""").shouldBeNull() // 空 tables → isEmpty → null
            parse("""{"tables": [{"table": "t", "ops": []}]}""").shouldBeNull() // 空 ops → null
        }

        test("非法 JSON 与形态拒绝") {
            assertFailsMsg("不是合法 JSON") { parse("{nope") }
            assertFailsMsg("须为对象") { parse("""[1,2]""") }
            assertFailsMsg("tables 须为数组") { parse("""{"tables": {}}""") }
            assertFailsMsg("须为对象") { parse("""{"tables": [1]}""") }
            assertFailsMsg("table 须为非空表名") { parse("""{"tables": [{"ops": []}]}""") }
            assertFailsMsg("ops 须为数组") { parse("""{"tables": [{"table": "t"}]}""") }
            assertFailsMsg("非法值") { parse("""{"tables": [{"table": "t", "ops": [{}]}]}""") }
            assertFailsMsg("非法值") { parse("""{"tables": [{"table": "t", "ops": [{"op": "upsert"}]}]}""") }
            assertFailsMsg("cells") { parse("""{"tables": [{"table": "t", "ops": [{"op": "insert"}]}]}""") }
            assertFailsMsg("rowId 须为正整数") { parse("""{"tables": [{"table": "t", "ops": [{"op": "delete"}]}]}""") }
            assertFailsMsg("rowId 须为正整数") {
                parse("""{"tables": [{"table": "t", "ops": [{"op": "update", "cells": {}}]}]}""")
            }
            assertFailsMsg("expectedVersionNo 须为整数") {
                parse("""{"tables": [{"table": "t", "ops": [{"op": "update", "rowId": 1, "cells": {}, "expectedVersionNo": "x"}]}]}""")
            }
        }

        test("合法三操作解析（ref·version·null 形态）") {
            val cs =
                parse(
                    """
                    {"tables": [{"table": "t1", "ops": [
                      {"op": "insert", "ref": "a", "cells": {"x": 1}},
                      {"op": "insert", "cells": {"y": "z"}},
                      {"op": "update", "rowId": 9, "cells": {"x": 2}, "expectedVersionNo": 4},
                      {"op": "update", "rowId": 8, "cells": {}, "expectedVersionNo": null},
                      {"op": "delete", "rowId": 7}
                    ]}]}
                    """.trimIndent(),
                )!!
            cs.tables.size shouldBe 1
            val ops = cs.tables[0].ops
            val ins = ops[0].shouldBeInstanceOf<FormDataWriteRowChange.Insert>()
            ins.ref shouldBe "a"
            ops[1].shouldBeInstanceOf<FormDataWriteRowChange.Insert>().ref.shouldBeNull()
            val upd = ops[2].shouldBeInstanceOf<FormDataWriteRowChange.Update>()
            upd.rowId shouldBe 9
            upd.expectedVersionNo shouldBe 4L
            ops[3].shouldBeInstanceOf<FormDataWriteRowChange.Update>().expectedVersionNo.shouldBeNull()
            ops[4].shouldBeInstanceOf<FormDataWriteRowChange.Delete>().rowId shouldBe 7
            cs.isEmpty.shouldBeFalse()
        }

        test("ref 静态校验三臂（保留键·重复·悬挂）") {
            assertFailsMsg("保留键 order") {
                parse("""{"tables": [{"table": "t", "ops": [{"op": "insert", "ref": "order", "cells": {}}]}]}""")
            }
            assertFailsMsg("重复定义") {
                parse(
                    """{"tables": [{"table": "t", "ops": [{"op": "insert", "ref": "a", "cells": {}}, {"op": "insert", "ref": "a", "cells": {}}]}]}""",
                )
            }
            assertFailsMsg("悬挂占位") {
                parse("""{"tables": [{"table": "t", "ops": [{"op": "update", "rowId": 1, "cells": {"f": "${'$'}ref:gone"}}]}]}""")
            }
        }

        test("scanRefs 与保留 order 引用合法") {
            FormDataWriteChangesetCodec.scanRefs("""{"x": "${'$'}ref:a", "n": {"y": ["${'$'}ref:b", "plain"]}}""") shouldBe
                listOf("a", "b")
            FormDataWriteChangesetCodec.scanRefs("""{"x": 1}""") shouldBe emptyList<String>()
            // $ref:order 引用合法（特指总表行）
            parse("""{"tables": [{"table": "t", "ops": [{"op": "update", "rowId": 1, "cells": {"f": "${'$'}ref:order"}}]}]}""")
            // 前缀后为空 = 普通字符串
            FormDataWriteChangesetCodec.scanRefs(""""${'$'}ref:"""") shouldBe emptyList<String>()
        }
    })

class SubmitValidatorTest :
    FunSpec({
        isolationMode = IsolationMode.InstancePerTest

        val evaluator =
            BoundScriptEvaluator(ScriptFunctionRegistry(SpiRegistry(PluginStateSource { true }), emptyList()))

        fun validator(rules: List<SubmitRule>) = SubmitValidator(GreenFieldPermissionProvider, rules)

        fun snapshot(
            fields: List<SnapshotFieldView> =
                listOf(
                    SnapshotFieldView("amount", "金额", "decimal", "number-input"),
                    SnapshotFieldView("note", "备注", "string", "text-input"),
                    SnapshotFieldView("deadline", "截止", "datetime", "date-input", semanticRole = "deadline"),
                    SnapshotFieldView("phone", "电话", "string", "text-input", sensitivityLevel = "HIGH"),
                    SnapshotFieldView("items", "子表", "subtable", "subtable"),
                    SnapshotFieldView("qty", "数量", "integer", "number-input", parentFieldKey = "items"),
                ),
            bindings: List<BindingView> =
                listOf(
                    BindingView("amount", "t1", "amount"),
                    BindingView("note", "t1", "note"),
                    BindingView("deadline", "t1", "deadline_at"),
                    BindingView("phone", "t1", "phone"),
                    BindingView("items", "t2", "id"),
                    BindingView("qty", "t2", "qty"),
                ),
        ) = PublishedSnapshot(formKey = "f", version = 1, fields = fields, bindings = bindings)

        fun state(
            main: Map<String, JsonElement> = emptyMap(),
            trigger: FormDataWriteTrigger = FormDataWriteTrigger.CREATE,
            view: SubmitView = SubmitView(),
            current: JsonObject = JsonObject(emptyMap()),
            rowOps: List<RowOperationRequest> = emptyList(),
        ): SubmitState =
            SubmitState(
                view = view,
                trigger = trigger,
                mainValues = main.toMutableMap(),
                subtableRows = mutableMapOf(),
                clearedKeys = mutableListOf(),
                rowOperations = rowOps,
                droppedFields = mutableListOf(),
                currentTree = current,
            )

        val allRules =
            listOf(
                ViewPermissionRule(),
                FieldExistenceRule(),
                DeadlineLockRule(),
                EditableScopeRule(),
                MaskValueStripRule(),
                RequiredFieldRule(),
                BusinessValidationRule(evaluator),
                TamperDetectRule(),
                RowOperationRule(),
            )

        test("全链归一化（主写 + 清值 + 子表 upsert 与 delete + 未绑定跳过）") {
            val outcome =
                validator(allRules).validate(
                    snapshot(),
                    SubmitPackage(
                        SubmitFields(
                            main = buildJsonObject { put("amount", 5) },
                            clearedKeys = listOf("note"),
                            subtables =
                                listOf(
                                    SubtablePayload(
                                        "items",
                                        listOf(
                                            buildJsonObject {
                                                put("qty", 2)
                                                put("rowId", 7)
                                            },
                                        ),
                                    ),
                                ),
                        ),
                        rowOperations = listOf(RowOperationRequest("items", RowOpType.DELETE, listOf(9))),
                    ),
                    SubmitViewRequest(FormDataWriteTrigger.CREATE, null, "u"),
                )
            val n = outcome.normalized
            n.mainWrites.size shouldBe 2 // amount + note(NULL)
            n.mainWrites[0].table shouldBe "t1"
            n.subWrites.size shouldBe 1
            n.subWrites[0].table shouldBe "t2"
            n.subWrites[0].upserts.size shouldBe 1
            n.subWrites[0].upserts[0].rowId shouldBe 7L
            n.subWrites[0].deletes shouldBe listOf(9L)
        }

        test("未知主字段与未知子表 42291") {
            val r =
                FieldExistenceRule()
            r
                .validate(snapshot(), SubmitPackage(), state(main = mapOf("ghost" to JsonPrimitive(1))))
                .shouldBeInstanceOf<SubmitVerdict.Reject>()
                .let { it.code.code shouldBe 42291 }
        }

        test("截止锁仅更新面拒 42293") {
            val r =
                DeadlineLockRule()
            r
                .validate(
                    snapshot(),
                    SubmitPackage(),
                    state(
                        trigger = FormDataWriteTrigger.CREATE,
                        main =
                            mapOf(
                                "deadline" to JsonPrimitive("x"),
                            ),
                    ),
                ).shouldBeInstanceOf<SubmitVerdict.Pass>()
            val rejected =
                r
                    .validate(
                        snapshot(),
                        SubmitPackage(),
                        state(
                            trigger = FormDataWriteTrigger.UPDATE,
                            main =
                                mapOf(
                                    "deadline" to JsonPrimitive("x"),
                                ),
                        ),
                    ).shouldBeInstanceOf<SubmitVerdict.Reject>()
            rejected.code.code shouldBe 42293
        }

        test("可编辑域严格拒与非严格 Strip") {
            val r =
                EditableScopeRule()
            val view = SubmitView(editablePaths = setOf("amount"), strictScope = true)
            val strictReject =
                r
                    .validate(
                        snapshot(),
                        SubmitPackage(),
                        state(
                            main =
                                mapOf(
                                    "amount" to JsonPrimitive(1),
                                    "note" to JsonPrimitive("x"),
                                ),
                            view = view,
                        ),
                    ).shouldBeInstanceOf<SubmitVerdict.Reject>()
            strictReject.code.code shouldBe 42292
            val strip =
                r
                    .validate(
                        snapshot(),
                        SubmitPackage(),
                        state(
                            main =
                                mapOf(
                                    "amount" to JsonPrimitive(1),
                                    "note" to JsonPrimitive("x"),
                                ),
                            view = view.copy(strictScope = false),
                        ),
                    ).shouldBeInstanceOf<SubmitVerdict.Strip>()
            strip.paths shouldBe listOf("note")
            // 全可编辑（空集）直过
            r
                .validate(snapshot(), SubmitPackage(), state(main = mapOf("note" to JsonPrimitive("x"))))
                .shouldBeInstanceOf<SubmitVerdict.Pass>()
        }

        test("掩码剥离视同未修改") {
            val r =
                MaskValueStripRule()
            val view = SubmitView(maskPolicy = mapOf("phone" to "m1"), sensitiveFields = setOf("note"))
            val strip =
                r
                    .validate(
                        snapshot(),
                        SubmitPackage(),
                        state(
                            main =
                                mapOf(
                                    "phone" to JsonPrimitive("****"),
                                    "note" to JsonPrimitive("x"),
                                ),
                            view = view,
                        ),
                    ).shouldBeInstanceOf<SubmitVerdict.Strip>()
            strip.paths.toSet() shouldBe setOf("phone", "note")
            r.validate(snapshot(), SubmitPackage(), state(view = view)).shouldBeInstanceOf<SubmitVerdict.Pass>() // 无提交键
        }

        test("必填三态（创建拒·更新合并过·权威值缺失批注）") {
            val snap = snapshot(fields = listOf(SnapshotFieldView("amount", "金额", "decimal", "number-input", required = true)))
            val bindings = listOf(BindingView("amount", "t1", "amount"))
            val snap2 = snap.copy(fields = snap.fields, bindings = bindings)
            val r =
                RequiredFieldRule()
            // 创建缺必填
            r
                .validate(snap2, SubmitPackage(), state())
                .shouldBeInstanceOf<SubmitVerdict.Reject>()
                .code.code shouldBe 42294
            // 空串同拒
            val blankReject =
                r
                    .validate(
                        snap2,
                        SubmitPackage(),
                        state(
                            main =
                                mapOf(
                                    "amount" to JsonPrimitive(" "),
                                ),
                        ),
                    ).shouldBeInstanceOf<SubmitVerdict.Reject>()
            blankReject.code.code shouldBe 42294
            // 更新面当前树有值 → 合并过
            r
                .validate(
                    snap2,
                    SubmitPackage(),
                    state(
                        trigger = FormDataWriteTrigger.UPDATE,
                        current =
                            buildJsonObject {
                                put("amount", 1)
                            },
                    ),
                ).shouldBeInstanceOf<SubmitVerdict.Pass>()
            // 更新面剥离后权威缺失 → 42295
            val masked = state(trigger = FormDataWriteTrigger.UPDATE, view = SubmitView(maskPolicy = mapOf("amount" to "m")))
            r
                .validate(snap2, SubmitPackage(), masked)
                .shouldBeInstanceOf<SubmitVerdict.Reject>()
                .code.code shouldBe 42295
            // 空集合形态（数组/对象空 = 缺失）
            val emptyArrayReject =
                r
                    .validate(
                        snap2,
                        SubmitPackage(),
                        state(
                            main =
                                mapOf(
                                    "amount" to JsonArray(emptyList()),
                                ),
                        ),
                    ).shouldBeInstanceOf<SubmitVerdict.Reject>()
            emptyArrayReject.code.code shouldBe 42294
        }

        test("业务校验脚本拒绝与失败两形态") {
            val snap =
                snapshot(
                    fields =
                        listOf(
                            SnapshotFieldView(
                                "amount",
                                "金额",
                                "decimal",
                                "number-input",
                                extJson =
                                    buildJsonObject {
                                        put(
                                            RuntimeScriptKeys.VALIDATE,
                                            "function evaluate(ctx){ if (ctx.amount > 100) throw new KxError('x.y', '超标'); return 1 }",
                                        )
                                    },
                            ),
                        ),
                    bindings = listOf(BindingView("amount", "t1", "amount")),
                )
            val r =
                BusinessValidationRule(evaluator)
            // 通过面（返回值丢弃）
            r
                .validate(snap, SubmitPackage(), state(main = mapOf("amount" to JsonPrimitive(1))))
                .shouldBeInstanceOf<SubmitVerdict.Pass>()
            // 结构化拒绝 42296
            val rejectVerdict =
                r
                    .validate(
                        snap,
                        SubmitPackage(),
                        state(
                            main =
                                mapOf(
                                    "amount" to JsonPrimitive(200),
                                ),
                        ),
                    ).shouldBeInstanceOf<SubmitVerdict.Reject>()
            rejectVerdict.code.code shouldBe 42296
            // 脚本失败（运行时异常）42296
            val bad =
                snapshot(
                    fields =
                        listOf(
                            SnapshotFieldView(
                                "amount",
                                "金额",
                                "decimal",
                                "number-input",
                                extJson = buildJsonObject { put(RuntimeScriptKeys.VALIDATE, "function evaluate(ctx){ while(true){} }") },
                            ),
                        ),
                    bindings = listOf(BindingView("amount", "t1", "amount")),
                )
            val scriptFail =
                r
                    .validate(bad, SubmitPackage(), state(main = mapOf("amount" to JsonPrimitive(1))))
                    .shouldBeInstanceOf<SubmitVerdict.Reject>()
            scriptFail.code.code shouldBe 42296
        }

        test("行操作开关与空行集") {
            val r =
                RowOperationRule()
            val view = SubmitView(rowOperationFlags = mapOf("items" to setOf(RowOpType.ADD)))
            val closedReject =
                r
                    .validate(
                        snapshot(),
                        SubmitPackage(),
                        state(view = view, rowOps = listOf(RowOperationRequest("items", RowOpType.DELETE, listOf(1)))),
                    ).shouldBeInstanceOf<SubmitVerdict.Reject>()
            closedReject.code.code shouldBe 40312
            // 空行集臂须先过开关臂：DELETE 已开放（SubmitRules.kt:349 不命中），:352 空行集守卫才真正执行
            val deleteOpen = SubmitView(rowOperationFlags = mapOf("items" to setOf(RowOpType.DELETE)))
            val emptyRowsReject =
                r
                    .validate(
                        snapshot(),
                        SubmitPackage(),
                        state(view = deleteOpen, rowOps = listOf(RowOperationRequest("items", RowOpType.DELETE, emptyList()))),
                    ).shouldBeInstanceOf<SubmitVerdict.Reject>()
            emptyRowsReject.code.code shouldBe 40312 // DELETE 空行集 = :352 守卫拒，非 :349 开关拒
            r
                .validate(
                    snapshot(),
                    SubmitPackage(),
                    state(view = view, rowOps = listOf(RowOperationRequest("other", RowOpType.DELETE, listOf(1)))),
                ).shouldBeInstanceOf<SubmitVerdict.Pass>() // 无声明 = 不限
        }

        test("视图权限拒面") {
            val r =
                ViewPermissionRule()
            val verdict =
                r
                    .validate(snapshot(), SubmitPackage(), state(view = SubmitView(canSubmit = false)))
                    .shouldBeInstanceOf<SubmitVerdict.Reject>()
            verdict.code.code shouldBe 40302
            r.validate(snapshot(), SubmitPackage(), state()).shouldBeInstanceOf<SubmitVerdict.Pass>()
        }
    })

/** P3.2 三键求值（60 默认值填充 / 65 计算重算——链序 defaultValue → compute → validateScript） */
class ThreeKeyScriptRulesTest :
    FunSpec({
        isolationMode = IsolationMode.InstancePerTest

        val evaluator =
            BoundScriptEvaluator(ScriptFunctionRegistry(SpiRegistry(PluginStateSource { true }), emptyList()))

        fun field(
            key: String,
            dataType: String = "string",
            ext: JsonObject = JsonObject(emptyMap()),
        ): SnapshotFieldView = SnapshotFieldView(key, key, dataType, "input", extJson = ext)

        fun snapshot(fields: List<SnapshotFieldView>): PublishedSnapshot = PublishedSnapshot(formKey = "f", version = 1, fields = fields)

        fun stateOf(
            main: Map<String, JsonElement> = emptyMap(),
            trigger: FormDataWriteTrigger = FormDataWriteTrigger.CREATE,
            current: JsonObject = JsonObject(emptyMap()),
        ): SubmitState =
            SubmitState(
                view = SubmitView(),
                trigger = trigger,
                mainValues = main.toMutableMap(),
                subtableRows = mutableMapOf(),
                clearedKeys = mutableListOf(),
                rowOperations = emptyList(),
                droppedFields = mutableListOf(),
                currentTree = current,
            )

        test("链序（默认值 60 → 计算 65 → 校验 80）") {
            DefaultValueFillRule(evaluator).order shouldBe 60
            ComputeRecalcRule(evaluator).order shouldBe 65
            BusinessValidationRule(evaluator).order shouldBe 80
        }

        test("默认值填充（空值填脚本值·显式值不覆盖·空串同填·更新面不填）") {
            val snap =
                snapshot(
                    listOf(
                        field(
                            "region",
                            ext = buildJsonObject { put(RuntimeScriptKeys.DEFAULT_VALUE, "function evaluate(ctx){ return '华东' }") },
                        ),
                        field(
                            "note",
                            ext = buildJsonObject { put(RuntimeScriptKeys.DEFAULT_VALUE, "function evaluate(ctx){ return '默认' }") },
                        ),
                        field("memo"),
                    ),
                )
            val r = DefaultValueFillRule(evaluator)
            // 未提交（region）与空串（note）填充；显式值（memo 有脚本但提交了值）不覆盖
            val st =
                stateOf(
                    main =
                        mapOf(
                            "note" to JsonPrimitive("  "),
                            "memo" to JsonPrimitive("手填"),
                        ),
                )
            r.validate(snap, SubmitPackage(), st).shouldBeInstanceOf<SubmitVerdict.Pass>()
            (st.mainValues["region"] as JsonPrimitive).content shouldBe "华东"
            (st.mainValues["note"] as JsonPrimitive).content shouldBe "默认"
            (st.mainValues["memo"] as JsonPrimitive).content shouldBe "手填"
            // 更新面不填充（渲染回填分派语义归读面）
            val upd = stateOf(trigger = FormDataWriteTrigger.UPDATE)
            r.validate(snap, SubmitPackage(), upd).shouldBeInstanceOf<SubmitVerdict.Pass>()
            upd.mainValues["region"].shouldBeNull()
        }

        test("默认值降级两臂（拒绝与失败均保持空值不阻塞）与计算字段不填充") {
            val rejectSnap =
                snapshot(
                    listOf(
                        field(
                            "a",
                            ext =
                                buildJsonObject {
                                    put(RuntimeScriptKeys.DEFAULT_VALUE, "function evaluate(ctx){ throw new KxError('x.y', '拒') }")
                                },
                        ),
                    ),
                )
            val failSnap =
                snapshot(
                    listOf(
                        field(
                            "b",
                            ext =
                                buildJsonObject {
                                    put(RuntimeScriptKeys.DEFAULT_VALUE, "function evaluate(ctx){ return nope() }")
                                },
                        ),
                    ),
                )
            val computedSnap =
                snapshot(
                    listOf(
                        field(
                            "c",
                            ext =
                                buildJsonObject {
                                    put(RuntimeScriptKeys.COMPUTE, "function evaluate(ctx){ return 1 }")
                                    put(RuntimeScriptKeys.DEFAULT_VALUE, "function evaluate(ctx){ return '不该填' }")
                                },
                        ),
                        field(
                            "d",
                            ext =
                                buildJsonObject {
                                    put(RuntimeScriptKeys.DEFAULT_VALUE, "function evaluate(ctx){ return '填' }")
                                },
                        ).copy(semanticRole = "computed"),
                    ),
                )
            val r = DefaultValueFillRule(evaluator)
            val st1 = stateOf()
            r.validate(rejectSnap, SubmitPackage(), st1).shouldBeInstanceOf<SubmitVerdict.Pass>()
            st1.mainValues["a"].shouldBeNull()
            val st2 = stateOf()
            r.validate(failSnap, SubmitPackage(), st2).shouldBeInstanceOf<SubmitVerdict.Pass>()
            st2.mainValues["b"].shouldBeNull()
            // 携 computeScript 与 semanticRole=computed 两形态计算字段均不填默认值（归步 65 重算）
            val st3 = stateOf()
            r.validate(computedSnap, SubmitPackage(), st3).shouldBeInstanceOf<SubmitVerdict.Pass>()
            st3.mainValues["c"].shouldBeNull()
            st3.mainValues["d"].shouldBeNull()
        }

        test("默认值级联与 dataType 归一（后序脚本引用先序填充值）") {
            val snap =
                snapshot(
                    listOf(
                        field(
                            "base",
                            "integer",
                            ext = buildJsonObject { put(RuntimeScriptKeys.DEFAULT_VALUE, "function evaluate(ctx){ return 6 }") },
                        ),
                        field(
                            "derived",
                            "integer",
                            ext = buildJsonObject { put(RuntimeScriptKeys.DEFAULT_VALUE, "function evaluate(ctx){ return ctx.base * 7 }") },
                        ),
                        field(
                            "flag",
                            "boolean",
                            ext = buildJsonObject { put(RuntimeScriptKeys.DEFAULT_VALUE, "function evaluate(ctx){ return true }") },
                        ),
                    ),
                )
            val st = stateOf()
            DefaultValueFillRule(evaluator).validate(snap, SubmitPackage(), st).shouldBeInstanceOf<SubmitVerdict.Pass>()
            (st.mainValues["base"] as JsonPrimitive).longOrNull shouldBe 6L
            (st.mainValues["derived"] as JsonPrimitive).longOrNull shouldBe 42L
            (st.mainValues["flag"] as JsonPrimitive).booleanOrNull shouldBe true
        }

        test("计算重算覆写（客户端值丢弃·合并上下文·两触发面均重算·级联）") {
            val snap =
                snapshot(
                    listOf(
                        field("qty", "integer"),
                        field(
                            "total",
                            "integer",
                            ext = buildJsonObject { put(RuntimeScriptKeys.COMPUTE, "function evaluate(ctx){ return ctx.qty * 2 }") },
                        ),
                        field(
                            "total_text",
                            "string",
                            ext =
                                buildJsonObject { put(RuntimeScriptKeys.COMPUTE, "function evaluate(ctx){ return '合计' + ctx.total }") },
                        ),
                    ),
                )
            val r = ComputeRecalcRule(evaluator)
            // 创建面：total=999 被覆写为 14；后序计算字段级联引用前序结果
            val st = stateOf(main = mapOf("qty" to JsonPrimitive(7), "total" to JsonPrimitive(999)))
            r.validate(snap, SubmitPackage(), st).shouldBeInstanceOf<SubmitVerdict.Pass>()
            (st.mainValues["total"] as JsonPrimitive).longOrNull shouldBe 14L
            (st.mainValues["total_text"] as JsonPrimitive).content shouldBe "合计14"
            // 更新面：当前树合并上下文（未提交 qty 时取当前值 5 → total=10）
            val upd = stateOf(trigger = FormDataWriteTrigger.UPDATE, current = buildJsonObject { put("qty", 5) })
            r.validate(snap, SubmitPackage(), upd).shouldBeInstanceOf<SubmitVerdict.Pass>()
            (upd.mainValues["total"] as JsonPrimitive).longOrNull shouldBe 10L
        }

        test("计算降级两臂（无前缀异常与结构化拒绝均字段 null 不炸管线）") {
            val failSnap =
                snapshot(
                    listOf(
                        field(
                            "broken",
                            "integer",
                            ext = buildJsonObject { put(RuntimeScriptKeys.COMPUTE, "function evaluate(ctx){ throw new Error('boom') }") },
                        ),
                    ),
                )
            val rejectSnap =
                snapshot(
                    listOf(
                        field(
                            "rejected",
                            "integer",
                            ext =
                                buildJsonObject {
                                    put(RuntimeScriptKeys.COMPUTE, "function evaluate(ctx){ throw new KxError('x.y', '拒') }")
                                },
                        ),
                    ),
                )
            val r = ComputeRecalcRule(evaluator)
            val st1 = stateOf(main = mapOf("broken" to JsonPrimitive(999)))
            r.validate(failSnap, SubmitPackage(), st1).shouldBeInstanceOf<SubmitVerdict.Pass>()
            st1.mainValues["broken"] shouldBe JsonNull
            val st2 = stateOf()
            r.validate(rejectSnap, SubmitPackage(), st2).shouldBeInstanceOf<SubmitVerdict.Pass>()
            st2.mainValues["rejected"] shouldBe JsonNull
        }

        test("脚本返回空值不填充（undefined 与 null 同语义）") {
            val snap =
                snapshot(
                    listOf(
                        field(
                            "a",
                            ext = buildJsonObject { put(RuntimeScriptKeys.DEFAULT_VALUE, "function evaluate(ctx){ return undefined }") },
                        ),
                        field(
                            "b",
                            ext = buildJsonObject { put(RuntimeScriptKeys.COMPUTE, "function evaluate(ctx){ return null }") },
                        ),
                    ),
                )
            val st = stateOf()
            DefaultValueFillRule(evaluator).validate(snap, SubmitPackage(), st).shouldBeInstanceOf<SubmitVerdict.Pass>()
            st.mainValues["a"].shouldBeNull() // 空返回 = 保持空值
            ComputeRecalcRule(evaluator).validate(snap, SubmitPackage(), st).shouldBeInstanceOf<SubmitVerdict.Pass>()
            st.mainValues["b"] shouldBe JsonNull // 计算面空返回 = 权威值缺席（null 非「不写」）
        }

        test("结果归一全臂（integer·decimal·money·boolean·非法文本原样出串）") {
            (SubmitScriptSupport.resultNode(42L, "integer") as JsonPrimitive).longOrNull shouldBe 42L
            (SubmitScriptSupport.resultNode("42", "integer") as JsonPrimitive).content shouldBe "42" // 文本数值可归一
            (SubmitScriptSupport.resultNode("4x", "integer") as JsonPrimitive).content shouldBe "4x" // 非法文本原样出串
            (SubmitScriptSupport.resultNode(BigDecimal("0.30"), "decimal") as JsonPrimitive).content shouldBe "0.30"
            (SubmitScriptSupport.resultNode(1.5, "money") as JsonPrimitive).content shouldBe "1.5"
            (SubmitScriptSupport.resultNode("x", "decimal") as JsonPrimitive).content shouldBe "x"
            (SubmitScriptSupport.resultNode(true, "boolean") as JsonPrimitive).booleanOrNull shouldBe true
            (SubmitScriptSupport.resultNode("false", "boolean") as JsonPrimitive).booleanOrNull shouldBe false
            (SubmitScriptSupport.resultNode("yes", "boolean") as JsonPrimitive).content shouldBe "yes"
            (SubmitScriptSupport.resultNode("文本", "string") as JsonPrimitive).content shouldBe "文本"
        }

        test("全链（填充与重算进归一化写集·校验脚本见终值）") {
            val snap =
                snapshot(
                    listOf(
                        field(
                            "region",
                            ext = buildJsonObject { put(RuntimeScriptKeys.DEFAULT_VALUE, "function evaluate(ctx){ return '华东' }") },
                        ),
                        field("qty", "integer"),
                        field(
                            "total",
                            "integer",
                            ext = buildJsonObject { put(RuntimeScriptKeys.COMPUTE, "function evaluate(ctx){ return ctx.qty * 2 }") },
                        ),
                        field(
                            "amount",
                            "decimal",
                            ext =
                                buildJsonObject {
                                    put(
                                        RuntimeScriptKeys.VALIDATE,
                                        "function evaluate(ctx){ if (ctx.amount > 100) throw new KxError('f.a', '超标'); return true }",
                                    )
                                },
                        ),
                    ),
                ).copy(
                    bindings =
                        listOf(
                            BindingView("region", "t1", "region"),
                            BindingView("qty", "t1", "qty"),
                            BindingView("total", "t1", "total"),
                            BindingView("amount", "t1", "amount"),
                        ),
                )
            val validator =
                SubmitValidator(
                    GreenFieldPermissionProvider,
                    listOf(
                        DefaultValueFillRule(evaluator),
                        ComputeRecalcRule(evaluator),
                        RequiredFieldRule(),
                        BusinessValidationRule(evaluator),
                    ),
                )
            // 通过路：默认值 + 计算覆写进写集；校验脚本读到覆写后终值
            val outcome =
                validator.validate(
                    snap,
                    SubmitPackage(
                        SubmitFields(
                            main =
                                buildJsonObject {
                                    put("qty", 7)
                                    put("total", 999)
                                    put("amount", 50)
                                },
                        ),
                    ),
                    SubmitViewRequest(FormDataWriteTrigger.CREATE, null, "u"),
                )
            val writes = outcome.normalized.mainWrites.associate { it.column to it.value }
            (writes["region"] as JsonPrimitive).content shouldBe "华东"
            (writes["total"] as JsonPrimitive).longOrNull shouldBe 14L
            (writes["qty"] as JsonPrimitive).longOrNull shouldBe 7L
            // 拒绝路：校验脚本见合并终值（amount=200）
            val ex =
                shouldThrow<KortexException> {
                    validator.validate(
                        snap,
                        SubmitPackage(
                            SubmitFields(
                                main =
                                    buildJsonObject {
                                        put("qty", 1)
                                        put("amount", 200.0)
                                    },
                            ),
                        ),
                        SubmitViewRequest(FormDataWriteTrigger.CREATE, null, "u"),
                    )
                }
            ex.errorCode.code shouldBe 42296
            ex.message!!.contains("f.a").shouldBeTrue()
        }
    })

class TamperNormalizedTest :
    FunSpec({
        isolationMode = IsolationMode.InstancePerTest

        val rule = TamperDetectRule()

        test("规范化比对全形态") {
            rule.normalizedEquals("string", JsonPrimitive("a"), JsonPrimitive("a")).shouldBeTrue()
            rule.normalizedEquals("string", JsonPrimitive("a"), JsonPrimitive("b")).shouldBeFalse()
            rule
                .normalizedEquals("date", JsonPrimitive("2026-01-01T00:00:00Z "), JsonPrimitive(" 2026-01-01T00:00:00Z"))
                .shouldBeTrue()
            rule.normalizedEquals("decimal", JsonPrimitive("1.50"), JsonPrimitive("1.5")).shouldBeTrue()
            rule.normalizedEquals("decimal", JsonPrimitive("1.5"), JsonPrimitive("1.6")).shouldBeFalse()
            rule.normalizedEquals("decimal", JsonPrimitive("x"), JsonPrimitive("y")).shouldBeTrue() // 非数值双空 → null==null true
            rule.normalizedEquals("any", JsonNull, JsonNull).shouldBeTrue()
            rule
                .normalizedEquals(
                    "array",
                    JsonArray(listOf(JsonPrimitive(1), JsonPrimitive(2))),
                    JsonArray(listOf(JsonPrimitive(2), JsonPrimitive(1))),
                ).shouldBeTrue()
            rule
                .normalizedEquals("array", JsonArray(listOf(JsonPrimitive(1))), JsonPrimitive(1))
                .shouldBeFalse() // 提交非数组
        }
    })

class ScriptContextProjectorTest :
    FunSpec({
        isolationMode = IsolationMode.InstancePerTest

        test("ctx 四键投影（form 与 orderRow JSON 文本可解析）") {
            val projected =
                ScriptContextProjector.project(
                    businessKey = "BK1",
                    orderRow = OrderRowSnapshot(1, "BK1", "f", 1, "030101", null, "D1", "一部", "S", "t", "u", null, "NORMAL", 1, 1),
                    actor = "alice",
                    normalized =
                        NormalizedSubmitSet(
                            mainWrites =
                                listOf(
                                    ColumnWrite("t1", "c1", JsonPrimitive(9)),
                                ),
                        ),
                )
            projected[FormDataWriteScriptContract.CTX_BUSINESS_KEY] shouldBe "BK1"
            projected[FormDataWriteScriptContract.CTX_ACTOR] shouldBe "alice"
            val evaluator = BoundScriptEvaluator(ScriptFunctionRegistry(SpiRegistry(PluginStateSource { true }), emptyList()))
            val out =
                evaluator.evaluate(
                    "function buildWriteData(ctx){ const f = JSON.parse(ctx.form); const o = JSON.parse(ctx.orderRow); return o.businessKey + ':' + f.mainWrites[0].column + ':' + ctx.businessKey }",
                    entryFunction = "buildWriteData",
                    variables = projected,
                )
            out shouldBe "BK1:c1:BK1"
        }
    })

class RequireCasTest :
    FunSpec({
        isolationMode = IsolationMode.InstancePerTest

        test("双臂（null 抛 40902·非空透传）") {
            val ex =
                shouldThrow<KortexException> {
                    requireCas(null, "更新单据")
                }
            ex.errorCode.code shouldBe 40902
            val row =
                WorkOrderRow(
                    id = 1,
                    businessKey = "BK",
                    formKey = "f",
                    formVersion = 1,
                    woTypeCode = "030101",
                    woTypeSubCode = null,
                    deptCode = "D",
                    deptName = "部门",
                    title = null,
                    description = null,
                    priority = "NORMAL",
                    startedBy = "u",
                    startedByName = null,
                    startedAt = OffsetDateTime.now(),
                    handlerActor = null,
                    handlerName = null,
                    poolKey = null,
                    poolName = null,
                    sourceChannel = "APP",
                    sourceSystem = null,
                    deadlineAt = null,
                    longitude = null,
                    latitude = null,
                    coordSystem = "GCJ02",
                    processingStartedAt = null,
                    completedAt = null,
                    assignedAt = null,
                    closeReason = null,
                    status = "PENDING_DISPATCH",
                    docVersion = 1,
                    versionNo = 0,
                    createBy = "u",
                    createTime = OffsetDateTime.now(),
                    updateBy = "u",
                    updateTime = OffsetDateTime.now(),
                )
            requireCas(row, "更新单据") shouldBe row
        }
    })

class RuntimeEventsTest :
    FunSpec({
        isolationMode = IsolationMode.InstancePerTest

        test("动作到事件映射全臂（冻结字面向量）") {
            // 期望值 = 字面量冻结向量（2026-12-06 审查修复：原断言常量对常量属同义反复——
            // 词表改值若双方向同步改则恒绿；字面量钉死后词表漂移即红）
            RuntimeEvents.ofAction("CREATE") shouldBe "wo.created"
            RuntimeEvents.ofAction("APPROVE") shouldBe "wo.approved"
            RuntimeEvents.ofAction("DISPATCH") shouldBe "wo.dispatched"
            RuntimeEvents.ofAction("ACCEPT") shouldBe "wo.accepted"
            RuntimeEvents.ofAction("RETURN_TO_POOL") shouldBe "wo.returned"
            RuntimeEvents.ofAction("TRANSFER") shouldBe "wo.transferred"
            RuntimeEvents.ofAction("CLOSE") shouldBe "wo.closed"
            RuntimeEvents.ofAction("REJECT") shouldBe "wo.cancelled"
            RuntimeEvents.ofAction("WITHDRAW") shouldBe "wo.cancelled"
            RuntimeEvents.ofAction("CANCEL") shouldBe "wo.cancelled"
        }
    })
