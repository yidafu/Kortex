package dev.yidafu.kortex.runtime.formdata

import dev.yidafu.kortex.intake.api.OpenIntakeCredential
import dev.yidafu.kortex.intake.api.model.OpenFormDataCreateRequest
import dev.yidafu.kortex.runtime.api.RowOpType
import dev.yidafu.kortex.runtime.formdata.core.OpenFormDataSubmitAdapter
import dev.yidafu.kortex.runtime.formdata.core.parseSubmitPayload
import io.kotest.core.spec.IsolationMode
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import kotlinx.datetime.Instant
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/*
 * 开放面建单适配器纯逻辑单测（kover 补强）：机器主体盖戳映射（channel=API 定值 + sys:* 主体 +
 * sourceSystem/displayName/idemKey 透传 + deadline 载体换算）+ payload 标准提交集线格式解析
 * （全段/缺段/形态不符段丢弃）。submit() 编排复用链行为由 OpenFaceIT 全链承载。
 */
class OpenFormDataSubmitAdapterTest :
    FunSpec({
        isolationMode = IsolationMode.InstancePerTest

        fun credential(
            systemKey: String = "it-notify-system",
            displayName: String = "告警接入系统",
            channel: String = "API",
        ) = OpenIntakeCredential(appKey = "ak-test", systemKey = systemKey, displayName = displayName, channel = channel)

        // ------------------------------------------------------------ 机器主体盖戳映射

        test("机器主体盖戳（channel=API 定值 + sys 主体 + 溯源与可选面透传）") {
            val deadline = Instant.parse("2026-11-20T08:00:00Z")
            val formData =
                OpenFormDataCreateRequest(
                    formKey = "it-form",
                    payload =
                        buildJsonObject {
                            put("main", buildJsonObject { put("note", "机器单") })
                        },
                    title = "开放建单",
                    description = "API 通道",
                    priority = "HIGH",
                    deadlineAt = deadline,
                    longitude = 121.47,
                    latitude = 31.23,
                    coordSystem = "WGS84",
                )
            val cmd = OpenFormDataSubmitAdapter.toCommand(formData, credential(channel = "IOT_ALARM"), "idem-open-1")
            // 盖戳四元组：渠道 = API 定值（凭证 channel 不改写盖戳）；主体 = sys:<system_key>
            cmd.sourceChannel shouldBe "API"
            cmd.sourceSystem shouldBe "it-notify-system"
            cmd.actor.username shouldBe "sys:it-notify-system"
            cmd.actor.displayName shouldBe "告警接入系统"
            // 幂等键透传（判定单点 = 创建步序内建）；创建时点 businessKey 恒空
            cmd.idemKey shouldBe "idem-open-1"
            cmd.businessKey.shouldBeNull()
            // 载荷与可选面透传
            cmd.formKey shouldBe "it-form"
            cmd.title shouldBe "开放建单"
            cmd.description shouldBe "API 通道"
            cmd.priority shouldBe "HIGH"
            cmd.payload.fields.main["note"]
                ?.let { (it as JsonPrimitive).content } shouldBe "机器单"
            cmd.longitude shouldBe 121.47
            cmd.latitude shouldBe 31.23
            cmd.coordSystem shouldBe "WGS84"
            // kotlinx Instant → OffsetDateTime 同瞬时（UTC 载体）
            cmd.deadlineAt?.toInstant()?.toEpochMilli() shouldBe deadline.toEpochMilliseconds()
        }

        test("deadline 缺省与显示名缺位（null 透传）") {
            val formData =
                OpenFormDataCreateRequest(
                    formKey = "it-form",
                    payload = buildJsonObject { },
                )
            val cmd = OpenFormDataSubmitAdapter.toCommand(formData, credential(displayName = ""), "k")
            cmd.deadlineAt.shouldBeNull()
            cmd.longitude.shouldBeNull()
            cmd.latitude.shouldBeNull()
            cmd.actor.displayName shouldBe ""
        }

        // ------------------------------------------------------------ payload 线格式解析

        test("payload 全段解析（main 子表 清值 行操作）") {
            val pkg =
                parseSubmitPayload(
                    buildJsonObject {
                        put(
                            "main",
                            buildJsonObject {
                                put("note", "全段")
                                put("amount", 10.5)
                            },
                        )
                        put(
                            "subtables",
                            JsonArray(
                                listOf(
                                    buildJsonObject {
                                        put("key", "items")
                                        put(
                                            "rows",
                                            JsonArray(
                                                listOf(
                                                    buildJsonObject {
                                                        put("qty", 3)
                                                        put("memo", "行一")
                                                    },
                                                ),
                                            ),
                                        )
                                    },
                                    // 形态不符段丢弃：无 key 条目
                                    buildJsonObject { put("rows", JsonArray(emptyList())) },
                                ),
                            ),
                        )
                        put("clearedKeys", JsonArray(listOf(JsonPrimitive("note2"), JsonPrimitive(42))))
                        put(
                            "rowOperations",
                            JsonArray(
                                listOf(
                                    buildJsonObject {
                                        put("subtableKey", "items")
                                        put("op", "DELETE")
                                        put(
                                            "rowIds",
                                            JsonArray(
                                                listOf(
                                                    JsonPrimitive(7L),
                                                    JsonPrimitive("x"),
                                                    JsonArray(listOf(JsonPrimitive(1))),
                                                ),
                                            ),
                                        )
                                    },
                                    // 缺 op → 丢弃
                                    buildJsonObject { put("subtableKey", "items") },
                                ),
                            ),
                        )
                    },
                )
            (pkg.fields.main["note"] as JsonPrimitive).content shouldBe "全段"
            pkg.fields.subtables.size shouldBe 1
            pkg.fields.subtables[0].key shouldBe "items"
            pkg.fields.subtables[0]
                .rows.size shouldBe 1
            // 清值段：JsonPrimitive content 统一取串（数值原语同段——与人工通道解析器逐键同构）
            pkg.fields.clearedKeys shouldBe listOf("note2", "42")
            pkg.rowOperations.size shouldBe 1
            pkg.rowOperations[0].subtableKey shouldBe "items"
            pkg.rowOperations[0].op shouldBe RowOpType.DELETE
            pkg.rowOperations[0].rowIds shouldBe listOf(7L)
            pkg.isEmptyPayload shouldBe false
        }

        test("非对象载荷与缺段（空包语义）") {
            // 非对象载荷 = 空包
            parseSubmitPayload(JsonArray(emptyList())).isEmptyPayload shouldBe true
            // 对象缺 main = 空 main；其余段缺省
            val sparse = parseSubmitPayload(buildJsonObject { put("other", JsonPrimitive("x")) })
            sparse.fields.main.isEmpty() shouldBe true
            sparse.fields.subtables.isEmpty() shouldBe true
            sparse.rowOperations.isEmpty() shouldBe true
            sparse.isEmptyPayload shouldBe true
            // 段载体形态不符（main 非对象 / 各段非数组）= 空值语义
            val mismatched =
                parseSubmitPayload(
                    buildJsonObject {
                        put("main", JsonPrimitive("不是对象"))
                        put("subtables", JsonPrimitive("不是数组"))
                        put("clearedKeys", JsonPrimitive("不是数组"))
                        put("rowOperations", JsonPrimitive("不是数组"))
                    },
                )
            mismatched.isEmptyPayload shouldBe true
        }

        test("形态不符段防御臂逐一丢弃（空包收口）") {
            val pkg =
                parseSubmitPayload(
                    buildJsonObject {
                        // 子表段：非对象条目 + 有 key 无 rows 条目 + rows 非数组条目 → 形态不符臂全走
                        put(
                            "subtables",
                            JsonArray(
                                listOf(
                                    JsonPrimitive("不是对象"),
                                    buildJsonObject { put("key", "items") },
                                    buildJsonObject {
                                        put("key", "items2")
                                        put("rows", JsonPrimitive("不是数组"))
                                    },
                                ),
                            ),
                        )
                        // 清值段：非数组形态 = 丢段；数组内非原语条目 = 丢项
                        put("clearedKeys", JsonArray(listOf(JsonArray(listOf(JsonPrimitive("嵌套不取"))))))
                        // 行操作段：非对象条目 + 缺 subtableKey 条目 + 有键有 op 无 rowIds 条目
                        put(
                            "rowOperations",
                            JsonArray(
                                listOf(
                                    JsonPrimitive(1),
                                    buildJsonObject { put("op", "ADD") },
                                    buildJsonObject {
                                        put("subtableKey", "items")
                                        put("op", "ADD")
                                    },
                                ),
                            ),
                        )
                    },
                )
            // 防御臂丢弃后：非对象子表条目 / 清值非原语项 / 三类畸形行操作条目全丢；
            // 「有 key 无 rows」与「有 key rows 非数组」两保留条目（空 rows 形态——与人工通道解析器同构）
            pkg.fields.subtables.size shouldBe 2
            pkg.fields.subtables[0].key shouldBe "items"
            pkg.fields.subtables[1].key shouldBe "items2"
            pkg.fields.subtables[1]
                .rows
                .isEmpty() shouldBe true
            pkg.fields.clearedKeys.isEmpty() shouldBe true
            // 「有键有 op 无 rowIds」行操作条目保留（空 rowIds 形态——同构语义）
            pkg.rowOperations.size shouldBe 1
            pkg.rowOperations[0].op shouldBe RowOpType.ADD
            pkg.rowOperations[0]
                .rowIds
                .isEmpty() shouldBe true
            pkg.isEmptyPayload shouldBe false
        }
    })
