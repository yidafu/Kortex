package dev.yidafu.kortex.runtime.formdata.core

// 行为域：运行态写管线分支族（三态环 / rowId / 子表定位 / 行操作）。
// 本文件含三个测试类，按被测面归并；原名按「覆盖率补测轮次」编号，已重命名。

import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.runtime.api.BindingView
import dev.yidafu.kortex.runtime.api.FormDataWriteScriptContract
import dev.yidafu.kortex.runtime.api.FormDataWriteTrigger
import dev.yidafu.kortex.runtime.api.NormalizedSubmitSet
import dev.yidafu.kortex.runtime.api.OrderRowSnapshot
import dev.yidafu.kortex.runtime.api.PublishConfigView
import dev.yidafu.kortex.runtime.api.PublishedSnapshot
import dev.yidafu.kortex.runtime.api.RowOpType
import dev.yidafu.kortex.runtime.api.RowOperationRequest
import dev.yidafu.kortex.runtime.api.SnapshotFieldView
import dev.yidafu.kortex.runtime.api.SubmitFields
import dev.yidafu.kortex.runtime.api.SubmitPackage
import dev.yidafu.kortex.runtime.api.SubtablePayload
import dev.yidafu.kortex.runtime.formdata.core.extension.parseApprovers
import dev.yidafu.kortex.runtime.formdata.core.takeover.ScriptContextProjector
import dev.yidafu.kortex.runtime.formdata.core.validation.EditableScopeRule
import dev.yidafu.kortex.runtime.formdata.core.validation.FieldExistenceRule
import dev.yidafu.kortex.runtime.formdata.core.validation.GreenFieldPermissionProvider
import dev.yidafu.kortex.runtime.formdata.core.validation.RequiredFieldRule
import dev.yidafu.kortex.runtime.formdata.core.validation.SubmitRule
import dev.yidafu.kortex.runtime.formdata.core.validation.SubmitState
import dev.yidafu.kortex.runtime.formdata.core.validation.SubmitValidator
import dev.yidafu.kortex.runtime.formdata.core.validation.SubmitVerdict
import dev.yidafu.kortex.runtime.formdata.core.validation.SubmitView
import dev.yidafu.kortex.runtime.formdata.core.validation.SubmitViewRequest
import dev.yidafu.kortex.runtime.formdata.core.validation.TamperDetectRule
import dev.yidafu.kortex.runtime.formdata.core.workorder.WoAction
import dev.yidafu.kortex.runtime.formdata.core.workorder.WorkOrderCommandResult
import dev.yidafu.kortex.runtime.formdata.core.workorder.conflictOf
import dev.yidafu.kortex.runtime.formdata.core.workorder.replayOf
import dev.yidafu.kortex.runtime.formdata.infra.gateway.DynamicTableGateway
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.withClue
import io.kotest.core.spec.IsolationMode
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import java.lang.reflect.Proxy
import java.math.BigDecimal
import java.sql.Timestamp
import java.time.Instant
import java.time.OffsetDateTime
import javax.sql.DataSource
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.postgresql.util.PGobject

/*
 * 覆盖收口单测：校验器三态裁决环 / 归一化回退解析臂 / 三规则余臂（直调面）。
 */
class SubmitValidatorArmsTest :
    FunSpec({
        isolationMode = IsolationMode.InstancePerTest

        fun snapshot(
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

        val baseFields =
            listOf(
                SnapshotFieldView("amount", "金额", "decimal", "number-input"),
                SnapshotFieldView("note", "备注", "string", "text-input"),
                SnapshotFieldView("items", "子表", "subtable", "subtable"),
                SnapshotFieldView("qty", "数量", "integer", "number-input", parentFieldKey = "items"),
            )

        test("三态环（Pass 全过·Strip 渐进收窄·Reject 抛出）") {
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
            ("note" in outcome.normalized.droppedFields) shouldBe true
            ("items.qty" in outcome.normalized.droppedFields) shouldBe true
            outcome.normalized.mainWrites.size shouldBe 0
            outcome.normalized.subWrites[0]
                .upserts[0]
                .cells.size shouldBe 0
            // Reject 环
            val ex =
                shouldThrow<KortexException> {
                    SubmitValidator(
                        GreenFieldPermissionProvider,
                        listOf(RejectRule),
                    ).validate(snap, SubmitPackage(), SubmitViewRequest(FormDataWriteTrigger.CREATE, null, "u"))
                }
            ex.errorCode.code shouldBe 42291
        }

        test("rowId 解析臂（缺席·非数值）") {
            val snap = snapshot(baseFields, listOf(BindingView("amount", "t1", "amount"), BindingView("qty", "t2", "qty")))
            val pkg =
                SubmitPackage(
                    SubmitFields(
                        subtables =
                            listOf(
                                SubtablePayload(
                                    "items",
                                    listOf(
                                        // 无 rowId = 新增
                                        buildJsonObject { put("qty", 1) },
                                        // 非数值 rowId = 新增
                                        buildJsonObject {
                                            put("rowId", "abc")
                                            put("qty", 2)
                                        },
                                        // 数值 = 更新
                                        buildJsonObject {
                                            put("rowId", 5)
                                            put("qty", 3)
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
            outcome.normalized.subWrites[0]
                .upserts.size shouldBe 3
            outcome.normalized.subWrites[0]
                .upserts[0]
                .rowId
                .shouldBeNull()
            outcome.normalized.subWrites[0]
                .upserts[1]
                .rowId
                .shouldBeNull()
            outcome.normalized.subWrites[0]
                .upserts[2]
                .rowId shouldBe 5L
        }

        test("子表定位回退臂（容器未绑定·子字段绑定兜底）与未绑定跳过") {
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
            // amount only
            outcome.normalized.mainWrites.size shouldBe 1
            // 兜底解析
            outcome.normalized.subWrites[0].table shouldBe "t2"
            // ghostcol 未绑定剔除
            outcome.normalized.subWrites[0]
                .upserts[0]
                .cells.size shouldBe 1
            // clearedKeys 未绑定键跳过
            val outcome2 =
                SubmitValidator(GreenFieldPermissionProvider, emptyList()).validate(
                    snap,
                    SubmitPackage(SubmitFields(clearedKeys = listOf("nope"))),
                    SubmitViewRequest(FormDataWriteTrigger.CREATE, null, "u"),
                )
            outcome2.normalized.mainWrites.size shouldBe 0
            // 容器与子字段均未绑定 → 整组跳过
            val snap2 = snapshot(baseFields, listOf(BindingView("amount", "t1", "amount")))
            val outcome3 =
                SubmitValidator(GreenFieldPermissionProvider, emptyList()).validate(
                    snap2,
                    SubmitPackage(SubmitFields(subtables = listOf(SubtablePayload("items", listOf(buildJsonObject { put("qty", 1) }))))),
                    SubmitViewRequest(FormDataWriteTrigger.CREATE, null, "u"),
                )
            outcome3.normalized.subWrites.size shouldBe 0
        }

        test("行操作 DELETE 映射与仅删集") {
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
            outcome.normalized.subWrites[0].deletes shouldBe listOf(11L, 12L)
        }

        test("规则余臂直调（必填空容器·可编辑子表路径·字段存在未知容器）") {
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
                RequiredFieldRule()

            fun stateFor(main: Map<String, JsonElement>) =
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
            (
                rule.validate(
                    snapRequired,
                    SubmitPackage(),
                    stateFor(mapOf("m" to JsonObject(emptyMap()))),
                ) as SubmitVerdict.Reject
            ).code.code shouldBe 42294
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
            ).code.code shouldBe 42294

            // 可编辑域：子表列路径越界
            val scope =
                EditableScopeRule()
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
            ("items.memo" in strip.paths) shouldBe true
            ("items.qty" !in strip.paths) shouldBe true

            // 字段存在：未知子表容器
            val fe =
                FieldExistenceRule()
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
            (fe.validate(snapshot(baseFields, emptyList()), SubmitPackage(), stateUnknownSub) as SubmitVerdict.Reject).code.code shouldBe
                42291
        }
    })

private object StripRule :
    SubmitRule {
    override val order = 1

    override fun validate(
        snapshot: PublishedSnapshot,
        pkg: SubmitPackage,
        state: SubmitState,
    ): SubmitVerdict = SubmitVerdict.Strip(listOf("note", "items.qty"))
}

private object RejectRule :
    SubmitRule {
    override val order = 2

    override fun validate(
        snapshot: PublishedSnapshot,
        pkg: SubmitPackage,
        state: SubmitState,
    ): SubmitVerdict = SubmitVerdict.Reject(RuntimeErrorCodes.FIELD_EXISTENCE, "拒绝环臂")
}

class HoistedHelpersTest :
    FunSpec({
        test("replayOf 双臂（有效快照还原·缺失 INTERNAL_ERROR）") {
            val result = WorkOrderRowFixture.commandResult()
            val restored =
                replayOf(
                    // intake.api 契约快照载体 = String（快照原文 + httpStatus）
                    WorkOrderCommandResult
                        .json(result)
                        .toString(),
                )
            restored shouldBe result
            val ex =
                shouldThrow<KortexException> {
                    replayOf("not-json{")
                }
            ex.errorCode.code shouldBe 50001
        }

        test("conflictOf 三臂（返回异常值——由调用方 throw）") {
            val version =
                conflictOf(
                    "PENDING_DISPATCH",
                    WoAction.DISPATCH,
                    "PENDING_ACCEPT",
                )
            version.errorCode.code shouldBe 40902
            val state =
                conflictOf(
                    "CLOSED",
                    WoAction.CLOSE,
                    "CLOSED",
                )
            state.errorCode.code shouldBe 40901
        }

        test("parseApprovers 四形态") {
            parseApprovers(
                buildJsonObject {
                    put("approvers", JsonArray(listOf(JsonPrimitive("a"), JsonPrimitive("b"))))
                },
            ) shouldBe listOf("a", "b")
            parseApprovers(null) shouldBe emptyList<String>()
            parseApprovers(
                buildJsonObject {
                    put("approvers", JsonPrimitive("x"))
                },
            ) shouldBe emptyList<String>()
            parseApprovers(JsonArray(emptyList())) shouldBe emptyList<String>()
        }

        test("网关值转换器全臂") {
            val lazyDs =
                Proxy.newProxyInstance(
                    DataSource::class.java.classLoader,
                    arrayOf(DataSource::class.java),
                ) { _, _, _ -> null } as DataSource
            val gw =
                DynamicTableGateway(lazyDs)
            // jdbcValue 读臂（DynamicTableGateway.kt:321-351 逐臂钉值与字符串形态——D42 类型漂移事故族）
            (gw.jdbcValue(null) is JsonNull) shouldBe true
            // Number 臂：数值原语（isString = false，落 numeric 列不塌成串）
            val numberArm = gw.jdbcValue(3) as JsonPrimitive
            numberArm.content shouldBe "3"
            numberArm.isString shouldBe false
            // Boolean 臂：布尔原语（同上，不落成 "true" 串）
            val booleanArm = gw.jdbcValue(true) as JsonPrimitive
            booleanArm.content shouldBe "true"
            booleanArm.isString shouldBe false
            // Timestamp 臂：toInstant().toString() → UTC 串（不受宿主时区影响）
            val timestampArm = gw.jdbcValue(Timestamp.from(Instant.parse("2030-01-01T08:09:10Z"))) as JsonPrimitive
            timestampArm.content shouldBe "2030-01-01T08:09:10Z"
            timestampArm.isString shouldBe true
            // OffsetDateTime 臂：toString() 原样保偏移（不做 UTC 归一，与 Timestamp 臂输出可区分）
            val offsetArm = gw.jdbcValue(OffsetDateTime.parse("2030-01-01T08:09:10+08:00")) as JsonPrimitive
            offsetArm.content shouldBe "2030-01-01T08:09:10+08:00"
            offsetArm.isString shouldBe true
            val pgo = PGobject()
            pgo.type = "jsonb"
            pgo.value = "{\"k\":1}"
            gw.jdbcValue(pgo) shouldBe JsonObject(mapOf("k" to JsonPrimitive(1)))
            // BigDecimal 走 Number 臂：保精确串形态
            val decimalArm = gw.jdbcValue(BigDecimal("1.2")) as JsonPrimitive
            decimalArm.content shouldBe "1.2"
            decimalArm.isString shouldBe false
            // else 臂：toString 落字符串原语（varchar/text 列读形）
            val elseArm = gw.jdbcValue("兜底串") as JsonPrimitive
            elseArm.content shouldBe "兜底串"
            elseArm.isString shouldBe true
            // bindValue 写臂
            gw.bindValue(JsonNull).shouldBeNull()
            gw.bindValue(JsonPrimitive("s")) shouldBe "s"
            gw.bindValue(JsonPrimitive(true)) shouldBe true
            gw.bindValue(JsonPrimitive(3)) shouldBe 3L
            gw.bindValue(JsonPrimitive(1.5)) shouldBe 1.5
            gw.bindValue(JsonPrimitive("fallback")) shouldBe "fallback"
            val pg = gw.bindValue(buildJsonObject { put("k", 1) })
            (pg is PGobject && pg.type == "jsonb") shouldBe true
            val pga = gw.bindValue(JsonArray(emptyList()))
            (pga is PGobject) shouldBe true
        }

        test("投影器可选字段臂（orderRow 空坐标与全字段）") {
            // ScriptContextProjector.project（WriteTakeoverDispatcher.kt:195-206）对任意输入恒发四键，
            // 键存在不构成鉴别——本用例按 toJsonText 产物字段面断言：OrderRowJson 的坐标三段带缺省值，
            // 缺省 Json（encodeDefaults = false）下取缺省即不编码（WriteTakeoverDispatcher.kt:271-287）。
            fun project(withCoord: Boolean): Map<String, Any?> =
                ScriptContextProjector.project(
                    businessKey = "BK",
                    orderRow =
                        OrderRowSnapshot(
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
                            longitude = if (withCoord) 116.0 else null,
                            latitude = if (withCoord) 39.0 else null,
                            coordSystem = if (withCoord) "GCJ02" else null,
                        ),
                    actor = "u",
                    normalized = NormalizedSubmitSet(droppedFields = listOf("d1")),
                )

            fun segment(
                ctx: Map<String, Any?>,
                key: String,
            ): JsonObject = Json.parseToJsonElement(ctx[key] as String).jsonObject

            val full = project(withCoord = true)
            withClue("ctx 键集 = 契约四键") { full.keys shouldBe setOf("form", "orderRow", "businessKey", "actor") }
            full[FormDataWriteScriptContract.CTX_ACTOR] shouldBe "u"
            val fullRow = segment(full, FormDataWriteScriptContract.CTX_ORDER_ROW)
            fullRow["businessKey"] shouldBe JsonPrimitive("BK")
            fullRow["status"] shouldBe JsonPrimitive("S")
            fullRow["docVersion"] shouldBe JsonPrimitive(3)
            fullRow["longitude"] shouldBe JsonPrimitive(116.0)
            fullRow["latitude"] shouldBe JsonPrimitive(39.0)
            fullRow["coordSystem"] shouldBe JsonPrimitive("GCJ02")
            // form 段 = NormalizedSubmitSet.toJsonText：丢弃清单落串数组
            segment(full, FormDataWriteScriptContract.CTX_FORM)["droppedFields"] shouldBe
                JsonArray(listOf(JsonPrimitive("d1")))
            // 空坐标臂：三段取缺省 → 缺席不编码（脚本面 ctx.orderRow.longitude 读不到值）
            val bareRow = segment(project(withCoord = false), FormDataWriteScriptContract.CTX_ORDER_ROW)
            bareRow["businessKey"] shouldBe JsonPrimitive("BK")
            bareRow["longitude"].shouldBeNull()
            bareRow["latitude"].shouldBeNull()
            bareRow["coordSystem"].shouldBeNull()
        }
    })

/** 篡改检测规则 validate 面（触发臂 + 拒绝臂——normalizedEquals 已有专测） */
class TamperDetectValidateTest :
    FunSpec({
        val rule =
            TamperDetectRule()

        fun snap() =
            PublishedSnapshot(
                formKey = "f",
                version = 1,
                woTypeCode = "030101",
                bizPrefix = "P",
                fields = listOf(SnapshotFieldView("amount", "金额", "decimal", "number-input")),
                publishConfig = PublishConfigView(),
            )

        fun state(
            trigger: FormDataWriteTrigger,
            strict: Boolean,
            main: Map<String, JsonElement>,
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

        test("创建面与非严格面直过·更新严格不一致拒") {
            (
                rule.validate(
                    snap(),
                    SubmitPackage(),
                    state(FormDataWriteTrigger.CREATE, true, mapOf("amount" to JsonPrimitive(1)), JsonObject(emptyMap())),
                ) is SubmitVerdict.Pass
            ) shouldBe true
            (
                rule.validate(
                    snap(),
                    SubmitPackage(),
                    state(FormDataWriteTrigger.UPDATE, false, mapOf("amount" to JsonPrimitive(1)), JsonObject(emptyMap())),
                ) is SubmitVerdict.Pass
            ) shouldBe true
            val current = buildJsonObject { put("amount", 1) }
            (
                rule.validate(
                    snap(),
                    SubmitPackage(),
                    state(FormDataWriteTrigger.UPDATE, true, mapOf("amount" to JsonPrimitive(1)), current),
                ) is SubmitVerdict.Pass
            ) shouldBe true
            val reject =
                rule.validate(
                    snap(),
                    SubmitPackage(),
                    state(FormDataWriteTrigger.UPDATE, true, mapOf("amount" to JsonPrimitive(2)), current),
                )
            (reject as SubmitVerdict.Reject).code.code shouldBe 40311
            // 当前树缺席字段跳过
            (
                rule.validate(
                    snap(),
                    SubmitPackage(),
                    state(FormDataWriteTrigger.UPDATE, true, mapOf("ghost" to JsonPrimitive(2)), current),
                ) is SubmitVerdict.Pass
            ) shouldBe true
        }
    })

internal object WorkOrderRowFixture {
    fun commandResult(): WorkOrderCommandResult =
        WorkOrderCommandResult(
            businessKey = "BK",
            fromStatus = "PENDING_DISPATCH",
            toStatus = "PENDING_ACCEPT",
            eventId = "e1",
            decisionId = 1L,
            assigneeKey = "a",
            poolKey = "p",
        )
}
