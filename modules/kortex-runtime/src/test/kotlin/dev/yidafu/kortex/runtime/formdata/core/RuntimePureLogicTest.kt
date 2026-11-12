package dev.yidafu.kortex.runtime.formdata.core

import dev.yidafu.kortex.common.spi.PluginStateSource
import dev.yidafu.kortex.common.spi.SpiRegistry
import dev.yidafu.kortex.runtime.api.BindingView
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
import dev.yidafu.kortex.runtime.formdata.core.event.RuntimeEvents
import dev.yidafu.kortex.runtime.formdata.core.takeover.ScriptContextProjector
import dev.yidafu.kortex.runtime.formdata.core.validation.GreenFieldPermissionProvider
import dev.yidafu.kortex.runtime.formdata.core.validation.RuntimeScriptKeys
import dev.yidafu.kortex.runtime.formdata.core.validation.SubmitState
import dev.yidafu.kortex.runtime.formdata.core.validation.SubmitValidator
import dev.yidafu.kortex.runtime.formdata.core.validation.SubmitVerdict
import dev.yidafu.kortex.runtime.formdata.core.validation.SubmitView
import dev.yidafu.kortex.runtime.formdata.core.validation.SubmitViewRequest
import dev.yidafu.kortex.runtime.formdata.core.validation.TamperDetectRule
import dev.yidafu.kortex.runtime.formdata.core.workorder.WoAction
import dev.yidafu.kortex.runtime.formdata.core.workorder.WoState
import dev.yidafu.kortex.runtime.formdata.core.workorder.WorkOrderStateMachine
import dev.yidafu.kortex.script.BoundScriptEvaluator
import dev.yidafu.kortex.script.ScriptFunctionRegistry
import java.time.OffsetDateTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/*
 * 纯逻辑单测（A4）：状态机全矩阵 / 变更集 codec 全臂 / 九规则三态 / 篡改规范化 / ctx 投影 /
 * 事件词表。数据库面由 RuntimeFormdataIT 承载。
 */
class WorkOrderStateMachineTest {
    @Test
    fun `全迁移表解析与终态`() {
        // 11 条全部可解析
        assertEquals(WoState.PENDING_DISPATCH, WorkOrderStateMachine.resolve(WoState.PENDING_APPROVAL, WoAction.APPROVE)!!.to)
        assertEquals(WoState.CANCELLED, WorkOrderStateMachine.resolve(WoState.PENDING_APPROVAL, WoAction.REJECT)!!.to)
        assertEquals(WoState.CANCELLED, WorkOrderStateMachine.resolve(WoState.PENDING_APPROVAL, WoAction.WITHDRAW)!!.to)
        assertEquals(WoState.PENDING_ACCEPT, WorkOrderStateMachine.resolve(WoState.PENDING_DISPATCH, WoAction.DISPATCH)!!.to)
        assertEquals(WoState.PROCESSING, WorkOrderStateMachine.resolve(WoState.PENDING_ACCEPT, WoAction.ACCEPT)!!.to)
        assertEquals(WoState.PENDING_DISPATCH, WorkOrderStateMachine.resolve(WoState.PENDING_ACCEPT, WoAction.RETURN_TO_POOL)!!.to)
        assertEquals(WoState.PENDING_ACCEPT, WorkOrderStateMachine.resolve(WoState.PENDING_ACCEPT, WoAction.TRANSFER)!!.to)
        assertEquals(WoState.PENDING_ACCEPT, WorkOrderStateMachine.resolve(WoState.PROCESSING, WoAction.TRANSFER)!!.to)
        assertEquals(WoState.CLOSED, WorkOrderStateMachine.resolve(WoState.PROCESSING, WoAction.CLOSE)!!.to)
        assertEquals(WoState.CANCELLED, WorkOrderStateMachine.resolve(WoState.PENDING_DISPATCH, WoAction.CANCEL)!!.to)
        assertEquals(WoState.CANCELLED, WorkOrderStateMachine.resolve(WoState.PENDING_ACCEPT, WoAction.CANCEL)!!.to)
        assertEquals(WoState.CANCELLED, WorkOrderStateMachine.resolve(WoState.PROCESSING, WoAction.CANCEL)!!.to)
    }

    @Test
    fun `跳级与非法组合一律 null（不可跳级不变式）`() {
        assertNull(WorkOrderStateMachine.resolve(WoState.PENDING_DISPATCH, WoAction.ACCEPT)) // 跳级
        assertNull(WorkOrderStateMachine.resolve(WoState.PENDING_DISPATCH, WoAction.APPROVE))
        assertNull(WorkOrderStateMachine.resolve(WoState.PENDING_APPROVAL, WoAction.DISPATCH)) // 审批未过不派单
        assertNull(WorkOrderStateMachine.resolve(WoState.PROCESSING, WoAction.ACCEPT)) // 已处理再接单
        assertNull(WorkOrderStateMachine.resolve(WoState.PENDING_ACCEPT, WoAction.CLOSE)) // 待接单不可关闭
        assertNull(WorkOrderStateMachine.resolve(WoState.PENDING_DISPATCH, WoAction.TRANSFER))
    }

    @Test
    fun `终态出边为零 + 可用动作集`() {
        WoAction.entries.forEach { action ->
            assertNull(WorkOrderStateMachine.resolve(WoState.CLOSED, action))
            assertNull(WorkOrderStateMachine.resolve(WoState.CANCELLED, action))
        }
        assertTrue(WorkOrderStateMachine.isTerminal(WoState.CLOSED))
        assertTrue(WorkOrderStateMachine.isTerminal(WoState.CANCELLED))
        assertTrue(!WorkOrderStateMachine.isTerminal(WoState.PROCESSING))
        assertEquals(
            listOf(WoAction.APPROVE, WoAction.REJECT, WoAction.WITHDRAW),
            WorkOrderStateMachine.availableActions(WoState.PENDING_APPROVAL),
        )
        assertTrue(WorkOrderStateMachine.availableActions(WoState.CLOSED).isEmpty())
    }
}

class FormDataWriteChangesetCodecTest {
    private fun parse(raw: String?) = FormDataWriteChangesetCodec.parse(raw)

    @Test
    fun `空形态全放行（null 系）`() {
        assertNull(parse(null))
        assertNull(parse(""))
        assertNull(parse("   "))
        assertNull(parse("null"))
        assertNull(parse("undefined"))
        assertNull(parse("""{"tables": null}"""))
        assertNull(parse("""{"tables": []}""")) // 空 tables → isEmpty → null
        assertNull(parse("""{"tables": [{"table": "t", "ops": []}]}""")) // 空 ops → null
    }

    @Test
    fun `非法 JSON 与形态拒绝`() {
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
        assertFailsMsg("rowId 须为正整数") { parse("""{"tables": [{"table": "t", "ops": [{"op": "update", "cells": {}}]}]}""") }
        assertFailsMsg("expectedVersionNo 须为整数") {
            parse("""{"tables": [{"table": "t", "ops": [{"op": "update", "rowId": 1, "cells": {}, "expectedVersionNo": "x"}]}]}""")
        }
    }

    @Test
    fun `合法三操作解析（ref·version·null 形态）`() {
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
        assertEquals(1, cs.tables.size)
        val ops = cs.tables[0].ops
        val ins = assertIs<FormDataWriteRowChange.Insert>(ops[0])
        assertEquals("a", ins.ref)
        assertNull(assertIs<FormDataWriteRowChange.Insert>(ops[1]).ref)
        val upd = assertIs<FormDataWriteRowChange.Update>(ops[2])
        assertEquals(9, upd.rowId)
        assertEquals(4L, upd.expectedVersionNo)
        assertNull(assertIs<FormDataWriteRowChange.Update>(ops[3]).expectedVersionNo)
        assertEquals(7, assertIs<FormDataWriteRowChange.Delete>(ops[4]).rowId)
        assertTrue(!cs.isEmpty)
    }

    @Test
    fun `ref 静态校验三臂（保留键·重复·悬挂）`() {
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

    @Test
    fun `scanRefs 与保留 order 引用合法`() {
        assertEquals(
            listOf("a", "b"),
            FormDataWriteChangesetCodec.scanRefs("""{"x": "${'$'}ref:a", "n": {"y": ["${'$'}ref:b", "plain"]}}"""),
        )
        assertEquals(emptyList<String>(), FormDataWriteChangesetCodec.scanRefs("""{"x": 1}"""))
        // $ref:order 引用合法（特指总表行）
        parse("""{"tables": [{"table": "t", "ops": [{"op": "update", "rowId": 1, "cells": {"f": "${'$'}ref:order"}}]}]}""")
        // 前缀后为空 = 普通字符串
        assertEquals(emptyList<String>(), FormDataWriteChangesetCodec.scanRefs(""""${'$'}ref:""""))
    }

    private fun assertFailsMsg(
        fragment: String,
        block: () -> Unit,
    ) {
        val ex = kotlin.test.assertFailsWith<IllegalArgumentException> { block() }
        assertTrue(ex.message!!.contains(fragment), "消息应含「$fragment」实为「${ex.message}」")
    }
}

class SubmitValidatorTest {
    private val evaluator =
        BoundScriptEvaluator(ScriptFunctionRegistry(SpiRegistry(PluginStateSource { true }), emptyList()))

    private fun validator(rules: List<dev.yidafu.kortex.runtime.formdata.core.validation.SubmitRule>) =
        SubmitValidator(GreenFieldPermissionProvider, rules)

    private fun snapshot(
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

    private fun state(
        main: Map<String, kotlinx.serialization.json.JsonElement> = emptyMap(),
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

    private val allRules =
        listOf(
            dev.yidafu.kortex.runtime.formdata.core.validation
                .ViewPermissionRule(),
            dev.yidafu.kortex.runtime.formdata.core.validation
                .FieldExistenceRule(),
            dev.yidafu.kortex.runtime.formdata.core.validation
                .DeadlineLockRule(),
            dev.yidafu.kortex.runtime.formdata.core.validation
                .EditableScopeRule(),
            dev.yidafu.kortex.runtime.formdata.core.validation
                .MaskValueStripRule(),
            dev.yidafu.kortex.runtime.formdata.core.validation
                .RequiredFieldRule(),
            dev.yidafu.kortex.runtime.formdata.core.validation
                .BusinessValidationRule(evaluator),
            dev.yidafu.kortex.runtime.formdata.core.validation
                .TamperDetectRule(),
            dev.yidafu.kortex.runtime.formdata.core.validation
                .RowOperationRule(),
        )

    @Test
    fun `全链归一化（主写 + 清值 + 子表 upsert 与 delete + 未绑定跳过）`() {
        val outcome =
            validator(allRules).validate(
                snapshot(),
                SubmitPackage(
                    SubmitFields(
                        main = buildJsonObject { put("amount", 5) },
                        clearedKeys = listOf("note"),
                        subtables =
                            listOf(
                                dev.yidafu.kortex.runtime.api.SubtablePayload(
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
        assertEquals(2, n.mainWrites.size) // amount + note(NULL)
        assertEquals("t1", n.mainWrites[0].table)
        assertEquals(1, n.subWrites.size)
        assertEquals("t2", n.subWrites[0].table)
        assertEquals(1, n.subWrites[0].upserts.size)
        assertEquals(7L, n.subWrites[0].upserts[0].rowId)
        assertEquals(listOf(9L), n.subWrites[0].deletes)
    }

    @Test
    fun `未知主字段与未知子表 42291`() {
        val r =
            dev.yidafu.kortex.runtime.formdata.core.validation
                .FieldExistenceRule()
        assertIs<SubmitVerdict.Reject>(
            r.validate(snapshot(), SubmitPackage(), state(main = mapOf("ghost" to JsonPrimitive(1)))),
        ).let { assertEquals(42291, it.code.code) }
    }

    @Test
    fun `截止锁仅更新面拒 42293`() {
        val r =
            dev.yidafu.kortex.runtime.formdata.core.validation
                .DeadlineLockRule()
        assertIs<SubmitVerdict.Pass>(
            r.validate(
                snapshot(),
                SubmitPackage(),
                state(
                    trigger = FormDataWriteTrigger.CREATE,
                    main =
                        mapOf(
                            "deadline" to JsonPrimitive("x"),
                        ),
                ),
            ),
        )
        val rejected =
            assertIs<SubmitVerdict.Reject>(
                r.validate(
                    snapshot(),
                    SubmitPackage(),
                    state(
                        trigger = FormDataWriteTrigger.UPDATE,
                        main =
                            mapOf(
                                "deadline" to JsonPrimitive("x"),
                            ),
                    ),
                ),
            )
        assertEquals(42293, rejected.code.code)
    }

    @Test
    fun `可编辑域严格拒与非严格 Strip`() {
        val r =
            dev.yidafu.kortex.runtime.formdata.core.validation
                .EditableScopeRule()
        val view = SubmitView(editablePaths = setOf("amount"), strictScope = true)
        assertEquals(
            42292,
            assertIs<SubmitVerdict.Reject>(
                r.validate(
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
                ),
            ).code.code,
        )
        val strip =
            assertIs<SubmitVerdict.Strip>(
                r.validate(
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
                ),
            )
        assertEquals(listOf("note"), strip.paths)
        // 全可编辑（空集）直过
        assertIs<SubmitVerdict.Pass>(r.validate(snapshot(), SubmitPackage(), state(main = mapOf("note" to JsonPrimitive("x")))))
    }

    @Test
    fun `掩码剥离视同未修改`() {
        val r =
            dev.yidafu.kortex.runtime.formdata.core.validation
                .MaskValueStripRule()
        val view = SubmitView(maskPolicy = mapOf("phone" to "m1"), sensitiveFields = setOf("note"))
        val strip =
            assertIs<SubmitVerdict.Strip>(
                r.validate(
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
                ),
            )
        assertEquals(setOf("phone", "note"), strip.paths.toSet())
        assertIs<SubmitVerdict.Pass>(r.validate(snapshot(), SubmitPackage(), state(view = view))) // 无提交键
    }

    @Test
    fun `必填三态（创建拒·更新合并过·权威值缺失批注）`() {
        val snap = snapshot(fields = listOf(SnapshotFieldView("amount", "金额", "decimal", "number-input", required = true)))
        val bindings = listOf(BindingView("amount", "t1", "amount"))
        val snap2 = snap.copy(fields = snap.fields, bindings = bindings)
        val r =
            dev.yidafu.kortex.runtime.formdata.core.validation
                .RequiredFieldRule()
        // 创建缺必填
        assertEquals(42294, assertIs<SubmitVerdict.Reject>(r.validate(snap2, SubmitPackage(), state())).code.code)
        // 空串同拒
        assertEquals(
            42294,
            assertIs<SubmitVerdict.Reject>(
                r.validate(
                    snap2,
                    SubmitPackage(),
                    state(
                        main =
                            mapOf(
                                "amount" to JsonPrimitive(" "),
                            ),
                    ),
                ),
            ).code.code,
        )
        // 更新面当前树有值 → 合并过
        assertIs<SubmitVerdict.Pass>(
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
                ),
        )
        // 更新面剥离后权威缺失 → 42295
        val masked = state(trigger = FormDataWriteTrigger.UPDATE, view = SubmitView(maskPolicy = mapOf("amount" to "m")))
        assertEquals(42295, assertIs<SubmitVerdict.Reject>(r.validate(snap2, SubmitPackage(), masked)).code.code)
        // 空集合形态（数组/对象空 = 缺失）
        assertEquals(
            42294,
            assertIs<SubmitVerdict.Reject>(
                r.validate(
                    snap2,
                    SubmitPackage(),
                    state(
                        main =
                            mapOf(
                                "amount" to JsonArray(emptyList()),
                            ),
                    ),
                ),
            ).code.code,
        )
    }

    @Test
    fun `业务校验脚本拒绝与失败两形态`() {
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
            dev.yidafu.kortex.runtime.formdata.core.validation
                .BusinessValidationRule(evaluator)
        // 通过面（返回值丢弃）
        assertIs<SubmitVerdict.Pass>(r.validate(snap, SubmitPackage(), state(main = mapOf("amount" to JsonPrimitive(1)))))
        // 结构化拒绝 42296
        assertEquals(
            42296,
            assertIs<SubmitVerdict.Reject>(
                r.validate(
                    snap,
                    SubmitPackage(),
                    state(
                        main =
                            mapOf(
                                "amount" to JsonPrimitive(200),
                            ),
                    ),
                ),
            ).code.code,
        )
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
        assertEquals(
            42296,
            assertIs<SubmitVerdict.Reject>(r.validate(bad, SubmitPackage(), state(main = mapOf("amount" to JsonPrimitive(1))))).code.code,
        )
    }

    @Test
    fun `行操作开关与空行集`() {
        val r =
            dev.yidafu.kortex.runtime.formdata.core.validation
                .RowOperationRule()
        val view = SubmitView(rowOperationFlags = mapOf("items" to setOf(RowOpType.ADD)))
        assertEquals(
            40312,
            assertIs<SubmitVerdict.Reject>(
                r.validate(
                    snapshot(),
                    SubmitPackage(),
                    state(view = view, rowOps = listOf(RowOperationRequest("items", RowOpType.DELETE, listOf(1)))),
                ),
            ).code.code,
        )
        assertEquals(
            40312,
            assertIs<SubmitVerdict.Reject>(
                r.validate(
                    snapshot(),
                    SubmitPackage(),
                    state(view = view, rowOps = listOf(RowOperationRequest("items", RowOpType.DELETE, emptyList()))),
                ),
            ).code.code,
        )
        assertIs<SubmitVerdict.Pass>(
            r.validate(
                snapshot(),
                SubmitPackage(),
                state(view = view, rowOps = listOf(RowOperationRequest("other", RowOpType.DELETE, listOf(1)))),
            ),
        ) // 无声明 = 不限
    }

    @Test
    fun `视图权限拒面`() {
        val r =
            dev.yidafu.kortex.runtime.formdata.core.validation
                .ViewPermissionRule()
        assertEquals(
            40302,
            assertIs<SubmitVerdict.Reject>(r.validate(snapshot(), SubmitPackage(), state(view = SubmitView(canSubmit = false)))).code.code,
        )
        assertIs<SubmitVerdict.Pass>(r.validate(snapshot(), SubmitPackage(), state()))
    }
}

class TamperNormalizedTest {
    private val rule = TamperDetectRule()

    @Test
    fun `规范化比对全形态`() {
        assertTrue(rule.normalizedEquals("string", JsonPrimitive("a"), JsonPrimitive("a")))
        assertTrue(!rule.normalizedEquals("string", JsonPrimitive("a"), JsonPrimitive("b")))
        assertTrue(rule.normalizedEquals("date", JsonPrimitive("2026-01-01T00:00:00Z "), JsonPrimitive(" 2026-01-01T00:00:00Z")))
        assertTrue(rule.normalizedEquals("decimal", JsonPrimitive("1.50"), JsonPrimitive("1.5")))
        assertTrue(!rule.normalizedEquals("decimal", JsonPrimitive("1.5"), JsonPrimitive("1.6")))
        assertTrue(rule.normalizedEquals("decimal", JsonPrimitive("x"), JsonPrimitive("y"))) // 非数值双空 → null==null true
        assertTrue(rule.normalizedEquals("any", JsonNull, JsonNull))
        assertTrue(
            rule.normalizedEquals(
                "array",
                JsonArray(listOf(JsonPrimitive(1), JsonPrimitive(2))),
                JsonArray(listOf(JsonPrimitive(2), JsonPrimitive(1))),
            ),
        )
        assertTrue(!rule.normalizedEquals("array", JsonArray(listOf(JsonPrimitive(1))), JsonPrimitive(1))) // 提交非数组
    }
}

class ScriptContextProjectorTest {
    @Test
    fun `ctx 四键投影（form 与 orderRow JSON 文本可解析）`() {
        val projected =
            ScriptContextProjector.project(
                businessKey = "BK1",
                orderRow = OrderRowSnapshot(1, "BK1", "f", 1, "030101", null, "D1", "一部", "S", "t", "u", null, "NORMAL", 1, 1),
                actor = "alice",
                normalized =
                    NormalizedSubmitSet(
                        mainWrites =
                            listOf(
                                dev.yidafu.kortex.runtime.api
                                    .ColumnWrite("t1", "c1", JsonPrimitive(9)),
                            ),
                    ),
            )
        assertEquals("BK1", projected[FormDataWriteScriptContract.CTX_BUSINESS_KEY])
        assertEquals("alice", projected[FormDataWriteScriptContract.CTX_ACTOR])
        val evaluator = BoundScriptEvaluator(ScriptFunctionRegistry(SpiRegistry(PluginStateSource { true }), emptyList()))
        val out =
            evaluator.evaluate(
                "function buildWriteData(ctx){ const f = JSON.parse(ctx.form); const o = JSON.parse(ctx.orderRow); return o.businessKey + ':' + f.mainWrites[0].column + ':' + ctx.businessKey }",
                entryFunction = "buildWriteData",
                variables = projected,
            )
        assertEquals("BK1:c1:BK1", out)
    }
}

class RequireCasTest {
    @Test
    fun `双臂（null 抛 40902·非空透传）`() {
        val ex =
            kotlin.test.assertFailsWith<dev.yidafu.kortex.common.api.KortexException> {
                dev.yidafu.kortex.runtime.formdata.domain.repository
                    .requireCas(null, "更新单据")
            }
        assertEquals(40902, ex.errorCode.code)
        val row =
            dev.yidafu.kortex.runtime.formdata.domain.table.WorkOrderRow(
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
        assertEquals(
            row,
            dev.yidafu.kortex.runtime.formdata.domain.repository
                .requireCas(row, "更新单据"),
        )
    }
}

class RuntimeEventsTest {
    @Test
    fun `动作到事件映射全臂`() {
        assertEquals(RuntimeEvents.WO_CREATED, RuntimeEvents.ofAction("CREATE"))
        assertEquals(RuntimeEvents.WO_APPROVED, RuntimeEvents.ofAction("APPROVE"))
        assertEquals(RuntimeEvents.WO_DISPATCHED, RuntimeEvents.ofAction("DISPATCH"))
        assertEquals(RuntimeEvents.WO_ACCEPTED, RuntimeEvents.ofAction("ACCEPT"))
        assertEquals(RuntimeEvents.WO_RETURNED, RuntimeEvents.ofAction("RETURN_TO_POOL"))
        assertEquals(RuntimeEvents.WO_TRANSFERRED, RuntimeEvents.ofAction("TRANSFER"))
        assertEquals(RuntimeEvents.WO_CLOSED, RuntimeEvents.ofAction("CLOSE"))
        assertEquals(RuntimeEvents.WO_CANCELLED, RuntimeEvents.ofAction("REJECT"))
        assertEquals(RuntimeEvents.WO_CANCELLED, RuntimeEvents.ofAction("WITHDRAW"))
        assertEquals(RuntimeEvents.WO_CANCELLED, RuntimeEvents.ofAction("CANCEL"))
    }
}
