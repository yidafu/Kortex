package dev.yidafu.kortex.flow.it

import dev.yidafu.kortex.flow.api.NodeRuleRef
import dev.yidafu.kortex.flow.core.definition.FlowDispatchBindingService
import dev.yidafu.kortex.flow.domain.repository.FlowFormReleaseRepository
import dev.yidafu.kortex.flow.domain.repository.FlowFormReleaseRow
import kotlin.test.AfterTest
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.junit.jupiter.api.Test

/*
 * 节点分派绑定查询 IT（真 PG——S1 候选直取接线的 flow 侧单点）：
 * 钉版臂（releaseId 直查）/ 存量回落臂（(formKey × defKey) 组合最新台账——R15 §9.2 同款解析）/
 * 缺失臂（无台账 null）/ 脏 jsonb 容忍（异形条目跳过不抛）。kortex-app FlowAssignmentSeamIT 承载
 * 全链接线（钉版臂经真发布管线），本类补回落臂与解析面——两处合围。
 */
class FlowDispatchBindingServiceIT {
    private val releaseRepo = FlowFormReleaseRepository()
    private val service = FlowDispatchBindingService(releaseRepo)

    private val form = "binding-it-form"
    private val proc = "binding-it-proc"

    @AfterTest
    fun cleanup() {
        FlowPgInfra.db()
        transaction {
            dev.yidafu.kortex.flow.domain.table.FlowFormReleaseTable.deleteWhere {
                formKey eq form
            }
        }
    }

    private fun insertRelease(
        releaseId: String,
        releaseVersion: Int,
        refs: kotlinx.serialization.json.JsonElement,
        woDispatchRef: NodeRuleRef? = null,
        processDefKey: String = proc,
        formVersion: Int = 1,
    ) {
        FlowPgInfra.db()
        transaction {
            releaseRepo.insertRelease(
                FlowFormReleaseRow(
                    releaseId = releaseId,
                    formKey = form,
                    processDefKey = processDefKey,
                    releaseVersion = releaseVersion,
                    formVersion = formVersion,
                    processVersion = 1,
                    tableVersions = emptyMap(),
                    tableGroup = JsonObject(emptyMap()),
                    blocks = JsonObject(emptyMap()),
                    nodeBindings = JsonObject(emptyMap()),
                    dispatchRefs = refs,
                    woDispatchRef = woDispatchRef,
                    irHash = "",
                    manifestHash = "",
                    idempotencyKey = null,
                    publishedBy = "it",
                    publishedAt = java.time.OffsetDateTime.now(java.time.ZoneOffset.UTC),
                ),
            )
        }
    }

    private fun refsOf(vararg entries: kotlinx.serialization.json.JsonElement): kotlinx.serialization.json.JsonElement =
        buildJsonArray {
            entries.forEach { add(it) }
        }

    private fun refJson(
        nodeKey: String,
        ruleKey: String,
        ruleVersion: Int,
    ): kotlinx.serialization.json.JsonElement =
        buildJsonObject {
            put("nodeKey", nodeKey)
            put("ruleKey", ruleKey)
            put("ruleVersion", ruleVersion)
        }

    @Test
    fun `钉版臂精确 ref 脏条目跳过 节点缺失 null`() {
        insertRelease(
            "rid-bind-1",
            1,
            refsOf(
                refJson("task_a", "ff:rule-a", 2),
                buildJsonObject { put("junk", true) }, // 异形条目跳过不抛（键缺位臂）
                buildJsonObject {
                    // 值非标量臂：nodeKey 对象值 / ruleKey 数值 / ruleVersion 非整数
                    put("nodeKey", buildJsonObject { put("x", 1) })
                    put("ruleKey", 5)
                    put("ruleVersion", "abc")
                },
                buildJsonObject { put("ruleVersion", buildJsonArray { }) }, // ruleVersion 非标量臂
                kotlinx.serialization.json.JsonPrimitive("bare"), // 非对象条目臂
                buildJsonObject { put("nodeKey", "task_missing_rule") }, // ruleKey 缺位臂
                buildJsonObject {
                    put("nodeKey", "task_null_version")
                    put("ruleKey", "ff:rule-x")
                    put("ruleVersion", kotlinx.serialization.json.JsonNull)
                }, // ruleVersion null 臂
                buildJsonObject {
                    put("nodeKey", "task_chain_not_array")
                    put("ruleKey", "ff:rule-y")
                    put("ruleVersion", 1)
                    put("fallbackChain", "SUPERIOR")
                }, // 链非数组臂
                buildJsonObject {
                    put("nodeKey", "task_chain_bool")
                    put("ruleKey", "ff:rule-bool")
                    put("ruleVersion", 1)
                    put(
                        "fallbackChain",
                        buildJsonArray {
                            add(JsonPrimitive("SUPERIOR"))
                            add(JsonPrimitive(true))
                        },
                    )
                }, // 链布尔项臂
                buildJsonObject {
                    put("nodeKey", "task_chain_missing_key")
                    put("ruleKey", "ff:rule-w")
                    put("ruleVersion", 1)
                }, // 链键缺位臂
                buildJsonObject {
                    put("nodeKey", "task_chain_absent")
                    put("ruleKey", "ff:rule-z")
                    put("ruleVersion", 1)
                    put("fallbackChain", kotlinx.serialization.json.JsonNull)
                }, // 链 null 臂
            ),
        )
        transaction {
            assertEquals(NodeRuleRef("ff:rule-a", 2), service.ref(proc, "rid-bind-1", null, "task_a"))
            assertNull(service.ref(proc, "rid-bind-1", null, "task_missing"))
            assertNull(service.ref(proc, "rid-absent", null, "task_a"))
            // 钉版行缺失不静默回落最新（即使能按 formKey×defKey 组合命中——钉版语义 = 精确快照）
            assertNull(service.ref(proc, "rid-absent", form, "task_a"))
        }
    }

    @Test
    fun `存量回落臂组合最新台账行 null 组合缺位 null`() {
        insertRelease("rid-bind-2", 1, refsOf(refJson("task_a", "ff:rule-v1", 1)))
        insertRelease("rid-bind-3", 2, refsOf(refJson("task_a", "ff:rule-v2", 2)))
        // releaseId 缺席（存量实例）→ (formKey × defKey) 组合最新 release_version = v2
        // 组合缺位（换绑后他组合的台账不串道）→ null
        transaction {
            assertEquals(NodeRuleRef("ff:rule-v2", 2), service.ref(proc, null, form, "task_a"))
            assertNull(service.ref(proc, null, "binding-it-other-form", "task_a"))
            assertNull(service.ref(proc, null, null, "task_a"))
        }
    }

    @Test
    fun `条目声明面解析 多人策略与兜底链 异形链整链丢弃`() {
        insertRelease(
            "rid-bind-5",
            1,
            refsOf(
                buildJsonObject {
                    put("nodeKey", "task_a")
                    put("ruleKey", "ff:rule-a")
                    put("ruleVersion", 3)
                    put("multiPersonStrategy", "ALL")
                    put(
                        "fallbackChain",
                        buildJsonArray {
                            add(JsonPrimitive("SUPERIOR"))
                            add(JsonPrimitive("REGION"))
                        },
                    )
                },
                buildJsonObject {
                    put("nodeKey", "task_b")
                    put("ruleKey", "ff:rule-b")
                    put("ruleVersion", 1)
                    put(
                        "fallbackChain",
                        buildJsonArray {
                            add(JsonPrimitive("REGION"))
                            add(JsonPrimitive(5)) // 非字符串项 = 异形链
                        },
                    )
                },
            ),
        )
        transaction {
            assertEquals(
                NodeRuleRef("ff:rule-a", 3, multiPersonStrategy = "ALL", fallbackChain = listOf("SUPERIOR", "REGION")),
                service.ref(proc, "rid-bind-5", null, "task_a"),
            )
            // 异形链整链丢弃（宁走内置固定序，不半截执行作者声明）
            assertEquals(NodeRuleRef("ff:rule-b", 1), service.ref(proc, "rid-bind-5", null, "task_b"))
        }
    }

    @Test
    fun `工单只钉匹配版本的最新有配置发布并始终按原发布读取`() {
        val original = NodeRuleRef("ff-wo:pin", 1, "RR", listOf("SUPERIOR", "REGION"))
        val updated = original.copy(ruleVersion = 2)
        insertRelease("rid-wo-original", 1, refsOf(), original)
        insertRelease("rid-wo-updated", 2, refsOf(), updated)
        insertRelease("rid-wo-new-form-version", 3, refsOf(), updated, formVersion = 2)
        insertRelease("rid-wo-other-process", 4, refsOf(), updated, processDefKey = "other-process")
        transaction {
            assertEquals("rid-wo-updated", service.workOrderReleaseId(form, proc, 1))
            assertEquals("rid-wo-new-form-version", service.workOrderReleaseId(form, proc, 2))
            assertNull(service.workOrderReleaseId(form, proc, 3))
            assertNull(service.ref(proc, "rid-wo-original", null, "workOrder"))
        }

        insertRelease("rid-wo-cleared", 5, refsOf())
        transaction {
            assertNull(service.workOrderReleaseId(form, proc, 1))
            assertNull(service.workOrderRef("rid-wo-cleared"))
            assertNull(service.workOrderRef("rid-wo-absent"))
            assertEquals(original, service.workOrderRef("rid-wo-original"))
            assertEquals(updated, service.workOrderRef("rid-wo-updated"))
        }
    }

    @Test
    fun `缓存超限清空后仍可回源`() {
        insertRelease("rid-bind-6", 1, refsOf(refJson("task_a", "ff:r6a", 1)))
        insertRelease("rid-bind-7", 2, refsOf(refJson("task_a", "ff:r6b", 1)))
        val small = FlowDispatchBindingService(releaseRepo, maxEntries = 1)
        transaction {
            assertEquals(NodeRuleRef("ff:r6a", 1), small.ref(proc, "rid-bind-6", null, "task_a"))
            assertEquals(NodeRuleRef("ff:r6b", 1), small.ref(proc, "rid-bind-7", null, "task_a"))
            // 上限击穿后清空重建：旧行仍能从台账回源（缓存不是正确性依赖）
            assertEquals(NodeRuleRef("ff:r6a", 1), small.ref(proc, "rid-bind-6", null, "task_a"))
        }
    }

    @Test
    fun `脏 jsonb 形态容忍空映射不抛`() {
        insertRelease("rid-bind-4", 1, buildJsonObject { put("not", "array") })
        transaction {
            assertNull(service.ref(proc, "rid-bind-4", null, "task_a"))
        }
    }
}
