package dev.yidafu.kortex.runtime.formdata.core

// 行为域：运行态写管线分支族（三态环 / rowId / 子表定位 / 行操作）。
// 本文件含三个测试类，按被测面归并；原名按「覆盖率补测轮次」编号，已重命名。

import dev.yidafu.kortex.runtime.api.BindingView
import dev.yidafu.kortex.runtime.api.FormDataWriteTrigger
import dev.yidafu.kortex.runtime.api.PublishConfigView
import dev.yidafu.kortex.runtime.api.PublishedSnapshot
import dev.yidafu.kortex.runtime.api.RowOpType
import dev.yidafu.kortex.runtime.api.RowOperationRequest
import dev.yidafu.kortex.runtime.api.SnapshotFieldView
import dev.yidafu.kortex.runtime.api.SubmitFields
import dev.yidafu.kortex.runtime.api.SubmitPackage
import dev.yidafu.kortex.runtime.api.SubtablePayload
import dev.yidafu.kortex.runtime.formdata.core.validation.GreenFieldPermissionProvider
import dev.yidafu.kortex.runtime.formdata.core.validation.SubmitRule
import dev.yidafu.kortex.runtime.formdata.core.validation.SubmitState
import dev.yidafu.kortex.runtime.formdata.core.validation.SubmitValidator
import dev.yidafu.kortex.runtime.formdata.core.validation.SubmitVerdict
import dev.yidafu.kortex.runtime.formdata.core.validation.SubmitView
import dev.yidafu.kortex.runtime.formdata.core.validation.SubmitViewRequest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/*
 * 覆盖收口单测：校验器三态裁决环 / 归一化回退解析臂 / 三规则余臂（直调面）。
 */
class SubmitValidatorArmsTest {
    private object StripRule : SubmitRule {
        override val order = 1

        override fun validate(
            snapshot: PublishedSnapshot,
            pkg: SubmitPackage,
            state: SubmitState,
        ): SubmitVerdict = SubmitVerdict.Strip(listOf("note", "items.qty"))
    }

    private object RejectRule : SubmitRule {
        override val order = 2

        override fun validate(
            snapshot: PublishedSnapshot,
            pkg: SubmitPackage,
            state: SubmitState,
        ): SubmitVerdict = SubmitVerdict.Reject(RuntimeErrorCodes.FIELD_EXISTENCE, "拒绝环臂")
    }

    private fun snapshot(
        fields: List<SnapshotFieldView>,
        bindings: List<BindingView>,
    ) = PublishedSnapshot(
        formKey = "f",
        version = 1,
        woTypeCode = "030101",
        bizPrefix = "P",
        fields = fields,
        bindings = bindings,
        publishConfig = PublishConfigView(),
    )

    private val baseFields =
        listOf(
            SnapshotFieldView("amount", "金额", "decimal", "number-input"),
            SnapshotFieldView("note", "备注", "string", "text-input"),
            SnapshotFieldView("items", "子表", "subtable", "subtable"),
            SnapshotFieldView("qty", "数量", "integer", "number-input", parentFieldKey = "items"),
        )

    @Test
    fun `三态环（Pass 全过·Strip 渐进收窄·Reject 抛出）`() {
        val snap =
            snapshot(
                baseFields,
                listOf(BindingView("amount", "t1", "amount"), BindingView("note", "t1", "note"), BindingView("qty", "t2", "qty")),
            )
        // Strip 环：主字段与子表列均被摘除进 droppedFields
        val pkg =
            SubmitPackage(
                SubmitFields(
                    main = buildJsonObject { put("note", "x") },
                    subtables = listOf(SubtablePayload("items", listOf(buildJsonObject { put("qty", 1) }))),
                ),
            )
        val outcome =
            SubmitValidator(
                GreenFieldPermissionProvider,
                listOf(StripRule),
            ).validate(snap, pkg, SubmitViewRequest(FormDataWriteTrigger.CREATE, null, "u"))
        assertTrue("note" in outcome.normalized.droppedFields)
        assertTrue("items.qty" in outcome.normalized.droppedFields)
        assertEquals(0, outcome.normalized.mainWrites.size)
        assertEquals(
            0,
            outcome.normalized.subWrites[0]
                .upserts[0]
                .cells.size,
        )
        // Reject 环
        val ex =
            kotlin.test.assertFailsWith<dev.yidafu.kortex.common.api.KortexException> {
                SubmitValidator(
                    GreenFieldPermissionProvider,
                    listOf(RejectRule),
                ).validate(snap, SubmitPackage(), SubmitViewRequest(FormDataWriteTrigger.CREATE, null, "u"))
            }
        assertEquals(42291, ex.errorCode.code)
    }

    @Test
    fun `rowId 解析臂（缺席·非数值）`() {
        val snap = snapshot(baseFields, listOf(BindingView("amount", "t1", "amount"), BindingView("qty", "t2", "qty")))
        val pkg =
            SubmitPackage(
                SubmitFields(
                    subtables =
                        listOf(
                            SubtablePayload(
                                "items",
                                listOf(
                                    buildJsonObject { put("qty", 1) }, // 无 rowId = 新增
                                    buildJsonObject {
                                        put("rowId", "abc")
                                        put("qty", 2)
                                    }, // 非数值 rowId = 新增
                                    buildJsonObject {
                                        put("rowId", 5)
                                        put("qty", 3)
                                    }, // 数值 = 更新
                                ),
                            ),
                        ),
                ),
            )
        val outcome =
            SubmitValidator(
                GreenFieldPermissionProvider,
                emptyList(),
            ).validate(snap, pkg, SubmitViewRequest(FormDataWriteTrigger.CREATE, null, "u"))
        assertEquals(
            3,
            outcome.normalized.subWrites[0]
                .upserts.size,
        )
        assertEquals(
            null,
            outcome.normalized.subWrites[0]
                .upserts[0]
                .rowId,
        )
        assertEquals(
            null,
            outcome.normalized.subWrites[0]
                .upserts[1]
                .rowId,
        )
        assertEquals(
            5L,
            outcome.normalized.subWrites[0]
                .upserts[2]
                .rowId,
        )
    }

    @Test
    fun `子表定位回退臂（容器未绑定·子字段绑定兜底）与未绑定跳过`() {
        // 容器 items 无绑定行——经子字段 qty 绑定兜底解析表名
        val snap =
            snapshot(
                baseFields,
                listOf(BindingView("amount", "t1", "amount"), BindingView("qty", "t2", "qty"), BindingView("note", "t1", "note")),
            )
        val pkg =
            SubmitPackage(
                SubmitFields(
                    main =
                        buildJsonObject {
                            put("amount", 1)
                            put("ghost", 2)
                        },
                    // ghost 未绑定不产写
                    subtables =
                        listOf(
                            SubtablePayload(
                                "items",
                                listOf(
                                    buildJsonObject {
                                        put("qty", 9)
                                        put("ghostcol", 1)
                                    },
                                ),
                            ),
                        ),
                ),
            )
        val outcome =
            SubmitValidator(
                GreenFieldPermissionProvider,
                emptyList(),
            ).validate(snap, pkg, SubmitViewRequest(FormDataWriteTrigger.CREATE, null, "u"))
        assertEquals(1, outcome.normalized.mainWrites.size) // amount only
        assertEquals("t2", outcome.normalized.subWrites[0].table) // 兜底解析
        assertEquals(
            1,
            outcome.normalized.subWrites[0]
                .upserts[0]
                .cells.size,
        ) // ghostcol 未绑定剔除
        // clearedKeys 未绑定键跳过
        val outcome2 =
            SubmitValidator(GreenFieldPermissionProvider, emptyList()).validate(
                snap,
                SubmitPackage(SubmitFields(clearedKeys = listOf("nope"))),
                SubmitViewRequest(FormDataWriteTrigger.CREATE, null, "u"),
            )
        assertEquals(0, outcome2.normalized.mainWrites.size)
        // 容器与子字段均未绑定 → 整组跳过
        val snap2 = snapshot(baseFields, listOf(BindingView("amount", "t1", "amount")))
        val outcome3 =
            SubmitValidator(GreenFieldPermissionProvider, emptyList()).validate(
                snap2,
                SubmitPackage(SubmitFields(subtables = listOf(SubtablePayload("items", listOf(buildJsonObject { put("qty", 1) }))))),
                SubmitViewRequest(FormDataWriteTrigger.CREATE, null, "u"),
            )
        assertEquals(0, outcome3.normalized.subWrites.size)
    }

    @Test
    fun `行操作 DELETE 映射与仅删集`() {
        val snap = snapshot(baseFields, listOf(BindingView("qty", "t2", "qty")))
        val pkg =
            SubmitPackage(
                SubmitFields(subtables = listOf(SubtablePayload("items", emptyList()))),
                rowOperations = listOf(RowOperationRequest("items", RowOpType.DELETE, listOf(11, 12))),
            )
        val outcome =
            SubmitValidator(
                GreenFieldPermissionProvider,
                emptyList(),
            ).validate(snap, pkg, SubmitViewRequest(FormDataWriteTrigger.CREATE, null, "u"))
        assertEquals(listOf(11L, 12L), outcome.normalized.subWrites[0].deletes)
    }

    @Test
    fun `规则余臂直调（必填空容器·可编辑子表路径·字段存在未知容器）`() {
        // 必填：空对象/空数组/子表容器空数组视同缺失
        val snapRequired =
            snapshot(
                listOf(
                    SnapshotFieldView("m", "M", "string", "t", required = true),
                    SnapshotFieldView("a", "A", "string", "t", required = true),
                ),
                emptyList(),
            )
        val rule =
            dev.yidafu.kortex.runtime.formdata.core.validation
                .RequiredFieldRule()

        fun stateFor(main: Map<String, kotlinx.serialization.json.JsonElement>) =
            SubmitState(
                view = SubmitView(),
                trigger = FormDataWriteTrigger.CREATE,
                mainValues = main.toMutableMap(),
                subtableRows = mutableMapOf(),
                clearedKeys = mutableListOf(),
                rowOperations = emptyList(),
                droppedFields = mutableListOf(),
                currentTree = JsonObject(emptyMap()),
            )
        assertEquals(
            42294,
            (
                rule.validate(
                    snapRequired,
                    SubmitPackage(),
                    stateFor(mapOf("m" to JsonObject(emptyMap()))),
                ) as SubmitVerdict.Reject
            ).code.code,
        )
        assertEquals(
            42294,
            (
                rule.validate(
                    snapRequired,
                    SubmitPackage(),
                    stateFor(
                        mapOf(
                            "m" to JsonPrimitive("v"),
                            "a" to JsonArray(emptyList()),
                        ),
                    ),
                ) as SubmitVerdict.Reject
            ).code.code,
        )

        // 可编辑域：子表列路径越界
        val scope =
            dev.yidafu.kortex.runtime.formdata.core.validation
                .EditableScopeRule()
        val view = SubmitView(editablePaths = setOf("items.qty"), strictScope = false)
        val stateSub =
            SubmitState(
                view = view,
                trigger = FormDataWriteTrigger.CREATE,
                mainValues = mutableMapOf(),
                subtableRows =
                    mutableMapOf(
                        "items" to
                            mutableListOf(
                                SubmitState.SubmitRow(null, mutableMapOf("qty" to JsonPrimitive(1), "memo" to JsonPrimitive("x"))),
                            ),
                    ),
                clearedKeys = mutableListOf(),
                rowOperations = emptyList(),
                droppedFields = mutableListOf(),
                currentTree = JsonObject(emptyMap()),
            )
        val strip = scope.validate(snapshot(baseFields, emptyList()), SubmitPackage(), stateSub) as SubmitVerdict.Strip
        assertTrue("items.memo" in strip.paths)
        assertTrue("items.qty" !in strip.paths)

        // 字段存在：未知子表容器
        val fe =
            dev.yidafu.kortex.runtime.formdata.core.validation
                .FieldExistenceRule()
        val stateUnknownSub =
            SubmitState(
                view = SubmitView(),
                trigger = FormDataWriteTrigger.CREATE,
                mainValues = mutableMapOf(),
                subtableRows = mutableMapOf("ghost-table" to mutableListOf()),
                clearedKeys = mutableListOf(),
                rowOperations = emptyList(),
                droppedFields = mutableListOf(),
                currentTree = JsonObject(emptyMap()),
            )
        assertEquals(
            42291,
            (fe.validate(snapshot(baseFields, emptyList()), SubmitPackage(), stateUnknownSub) as SubmitVerdict.Reject).code.code,
        )
    }
}

class HoistedHelpersTest {
    @Test
    fun `replayOf 双臂（有效快照还原·缺失 INTERNAL_ERROR）`() {
        val result = WorkOrderRowFixture.commandResult()
        val restored =
            dev.yidafu.kortex.runtime.formdata.core.workorder.replayOf(
                // intake.api 契约快照载体 = String（快照原文 + httpStatus，§2-4-3）
                dev.yidafu.kortex.runtime.formdata.core.workorder.WorkOrderCommandResult
                    .json(result)
                    .toString(),
            )
        assertEquals(result, restored)
        val ex =
            kotlin.test.assertFailsWith<dev.yidafu.kortex.common.api.KortexException> {
                dev.yidafu.kortex.runtime.formdata.core.workorder
                    .replayOf("not-json{")
            }
        assertEquals(50001, ex.errorCode.code)
    }

    @Test
    fun `conflictOf 三臂（返回异常值——由调用方 throw）`() {
        val version =
            dev.yidafu.kortex.runtime.formdata.core.workorder.conflictOf(
                "PENDING_DISPATCH",
                dev.yidafu.kortex.runtime.formdata.core.workorder.WoAction.DISPATCH,
                "PENDING_ACCEPT",
            )
        assertEquals(40902, version.errorCode.code)
        val state =
            dev.yidafu.kortex.runtime.formdata.core.workorder.conflictOf(
                "CLOSED",
                dev.yidafu.kortex.runtime.formdata.core.workorder.WoAction.CLOSE,
                "CLOSED",
            )
        assertEquals(40901, state.errorCode.code)
    }

    @Test
    fun `parseApprovers 四形态`() {
        assertEquals(
            listOf("a", "b"),
            dev.yidafu.kortex.runtime.formdata.core.extension.parseApprovers(
                buildJsonObject {
                    put("approvers", JsonArray(listOf(JsonPrimitive("a"), JsonPrimitive("b"))))
                },
            ),
        )
        assertEquals(
            emptyList<String>(),
            dev.yidafu.kortex.runtime.formdata.core.extension
                .parseApprovers(null),
        )
        assertEquals(
            emptyList<String>(),
            dev.yidafu.kortex.runtime.formdata.core.extension.parseApprovers(
                buildJsonObject {
                    put("approvers", JsonPrimitive("x"))
                },
            ),
        )
        assertEquals(
            emptyList<String>(),
            dev.yidafu.kortex.runtime.formdata.core.extension
                .parseApprovers(JsonArray(emptyList())),
        )
    }

    @Test
    fun `网关值转换器全臂`() {
        val lazyDs =
            java.lang.reflect.Proxy.newProxyInstance(
                javax.sql.DataSource::class.java.classLoader,
                arrayOf(javax.sql.DataSource::class.java),
            ) { _, _, _ -> null } as javax.sql.DataSource
        val gw =
            dev.yidafu.kortex.runtime.formdata.infra.gateway
                .DynamicTableGateway(lazyDs)
        // jdbcValue 读臂
        assertTrue(gw.jdbcValue(null) is JsonNull)
        assertTrue(gw.jdbcValue(3) is JsonPrimitive)
        assertTrue(gw.jdbcValue(true) is JsonPrimitive)
        assertTrue(gw.jdbcValue(java.sql.Timestamp.from(java.time.Instant.parse("2030-01-01T00:00:00Z"))) is JsonPrimitive)
        assertTrue(gw.jdbcValue(java.time.OffsetDateTime.parse("2030-01-01T00:00:00Z")) is JsonPrimitive)
        val pgo = org.postgresql.util.PGobject()
        pgo.type = "jsonb"
        pgo.value = "{\"k\":1}"
        assertEquals(JsonObject(mapOf("k" to JsonPrimitive(1))), gw.jdbcValue(pgo))
        assertEquals("1.2", (gw.jdbcValue(java.math.BigDecimal("1.2")) as JsonPrimitive).content)
        assertTrue((gw.jdbcValue(Any()) as JsonPrimitive).content.isNotEmpty())
        // bindValue 写臂
        assertEquals(null, gw.bindValue(JsonNull))
        assertEquals("s", gw.bindValue(JsonPrimitive("s")))
        assertEquals(true, gw.bindValue(JsonPrimitive(true)))
        assertEquals(3L, gw.bindValue(JsonPrimitive(3)))
        assertEquals(1.5, gw.bindValue(JsonPrimitive(1.5)))
        assertEquals("fallback", gw.bindValue(JsonPrimitive("fallback")))
        val pg = gw.bindValue(buildJsonObject { put("k", 1) })
        assertTrue(pg is org.postgresql.util.PGobject && pg.type == "jsonb")
        val pga = gw.bindValue(JsonArray(emptyList()))
        assertTrue(pga is org.postgresql.util.PGobject)
    }

    @Test
    fun `投影器可选字段臂（orderRow 空坐标与全字段）`() {
        val full =
            dev.yidafu.kortex.runtime.api.OrderRowSnapshot(
                1,
                "BK",
                "f",
                1,
                "030101",
                "06",
                "D1",
                "部门",
                "S",
                "t",
                "u",
                "名",
                "HIGH",
                3,
                9,
                longitude = 116.0,
                latitude = 39.0,
                coordSystem = "GCJ02",
            )
        val text =
            dev.yidafu.kortex.runtime.formdata.core.takeover.ScriptContextProjector.project(
                "BK",
                full,
                "u",
                dev.yidafu.kortex.runtime.api
                    .NormalizedSubmitSet(droppedFields = listOf("d1")),
            )
        assertTrue(text.containsKey("form") && text.containsKey("orderRow"))
    }
}

/** 篡改检测规则 validate 面（触发臂 + 拒绝臂——normalizedEquals 已有专测） */
class TamperDetectValidateTest {
    private val rule =
        dev.yidafu.kortex.runtime.formdata.core.validation
            .TamperDetectRule()

    private fun snap() =
        PublishedSnapshot(
            formKey = "f",
            version = 1,
            woTypeCode = "030101",
            bizPrefix = "P",
            fields = listOf(SnapshotFieldView("amount", "金额", "decimal", "number-input")),
            publishConfig = PublishConfigView(),
        )

    private fun state(
        trigger: FormDataWriteTrigger,
        strict: Boolean,
        main: Map<String, kotlinx.serialization.json.JsonElement>,
        current: JsonObject,
    ) = SubmitState(
        view = SubmitView(strictTamperCheck = strict),
        trigger = trigger,
        mainValues = main.toMutableMap(),
        subtableRows = mutableMapOf(),
        clearedKeys = mutableListOf(),
        rowOperations = emptyList(),
        droppedFields = mutableListOf(),
        currentTree = current,
    )

    @Test
    fun `创建面与非严格面直过·更新严格不一致拒`() {
        assertTrue(
            rule.validate(
                snap(),
                SubmitPackage(),
                state(FormDataWriteTrigger.CREATE, true, mapOf("amount" to JsonPrimitive(1)), JsonObject(emptyMap())),
            ) is SubmitVerdict.Pass,
        )
        assertTrue(
            rule.validate(
                snap(),
                SubmitPackage(),
                state(FormDataWriteTrigger.UPDATE, false, mapOf("amount" to JsonPrimitive(1)), JsonObject(emptyMap())),
            ) is SubmitVerdict.Pass,
        )
        val current = buildJsonObject { put("amount", 1) }
        assertTrue(
            rule.validate(
                snap(),
                SubmitPackage(),
                state(FormDataWriteTrigger.UPDATE, true, mapOf("amount" to JsonPrimitive(1)), current),
            ) is SubmitVerdict.Pass,
        )
        val reject =
            rule.validate(
                snap(),
                SubmitPackage(),
                state(FormDataWriteTrigger.UPDATE, true, mapOf("amount" to JsonPrimitive(2)), current),
            )
        assertEquals(40311, (reject as SubmitVerdict.Reject).code.code)
        // 当前树缺席字段跳过
        assertTrue(
            rule.validate(
                snap(),
                SubmitPackage(),
                state(FormDataWriteTrigger.UPDATE, true, mapOf("ghost" to JsonPrimitive(2)), current),
            ) is SubmitVerdict.Pass,
        )
    }
}

internal object WorkOrderRowFixture {
    fun commandResult(): dev.yidafu.kortex.runtime.formdata.core.workorder.WorkOrderCommandResult =
        dev.yidafu.kortex.runtime.formdata.core.workorder.WorkOrderCommandResult(
            businessKey = "BK",
            fromStatus = "PENDING_DISPATCH",
            toStatus = "PENDING_ACCEPT",
            eventId = "e1",
            decisionId = 1L,
            assigneeKey = "a",
            poolKey = "p",
        )
}
