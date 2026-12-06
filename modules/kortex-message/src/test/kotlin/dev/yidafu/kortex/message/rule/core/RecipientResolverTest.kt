package dev.yidafu.kortex.message.rule.core

import dev.yidafu.kortex.message.api.RecipientRuleDef
import dev.yidafu.kortex.workforce.api.OrgQueryApi
import dev.yidafu.kortex.workforce.api.OrgStatus
import dev.yidafu.kortex.workforce.api.OrgType
import dev.yidafu.kortex.workforce.api.OrgUnitView
import dev.yidafu.kortex.workforce.api.PersonProfileApi
import dev.yidafu.kortex.workforce.api.PersonStatus
import dev.yidafu.kortex.workforce.api.PersonSummaryView
import java.time.OffsetDateTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import org.springframework.beans.factory.ObjectProvider

/*
 * 接收人解析单测（§2.5.1 六类口径七分支 + 取数三序 + 空白剪枝 / group: 前缀跳过 / 契约缺位降级）；
 * 圈人端口以 fake provider 注入（缺位臂 = 空集降级，§3.1 排查口径）。
 */
class RecipientResolverTest {
    private class FixedProvider<T : Any>(
        private val value: T?,
    ) : ObjectProvider<T> {
        override fun getIfAvailable(): T? = value

        override fun getObject(): T = value ?: error("端口缺位")
    }

    private class FakeOrgQuery : OrgQueryApi {
        override fun getOrg(orgId: Long) = null

        override fun getOrgByKey(orgKey: String): OrgUnitView? = null

        override fun listChildren(
            parentId: Long?,
            includeDisabled: Boolean,
        ): List<OrgUnitView> = emptyList()

        /** orgKey=a → 子树 [1,2]；orgKey=empty → 空集（子树缺位臂）；orgKey=boom → 抛异常（契约异常降级臂） */
        override fun listSubtree(
            orgKey: String,
            includeDisabled: Boolean,
        ): List<OrgUnitView> =
            when (orgKey) {
                "org-a" -> {
                    listOf(
                        OrgUnitView(1L, "org-a", "A", OrgType.DEPT, null, "/1", OrgStatus.ENABLED),
                        OrgUnitView(2L, "org-b", "B", OrgType.DEPT, 1L, "/1/2", OrgStatus.ENABLED),
                    )
                }

                "boom" -> {
                    error("圈人契约异常注入")
                }

                else -> {
                    emptyList()
                }
            }

        override fun resolveCompany(orgId: Long): OrgUnitView? = null

        override fun listCrewMembers(crewOrgId: Long): List<PersonSummaryView> = emptyList()

        override fun listOrgMembers(orgId: Long): List<PersonSummaryView> = emptyList()

        override fun listOrgMembersByOrgIds(orgIds: Collection<Long>): List<PersonSummaryView> =
            listOf(
                PersonSummaryView(1L, "alice", "甲", PersonStatus.ACTIVE),
                PersonSummaryView(2L, "carol", "丙", PersonStatus.ACTIVE),
                PersonSummaryView(3L, "dave", "丁", PersonStatus.ACTIVE),
            )

        override fun listByCrewTree(
            treeKey: String,
            includeDisabled: Boolean,
        ): List<OrgUnitView> = emptyList()
    }

    private class FakePersonProfile : PersonProfileApi {
        override fun byUsername(username: String) = null

        override fun batchProfile(
            personIds: List<Long>,
            moment: kotlinx.datetime.Instant?,
        ) = emptyList<dev.yidafu.kortex.workforce.api.PersonProfileView>()

        /** roleKey=keeper → [alice, dave]；org-a 子树成员 [alice, carol, dave] ∩ = [alice, dave] */
        override fun listByRoleKey(roleKey: String): List<PersonSummaryView> =
            listOf(
                PersonSummaryView(1L, "alice", "甲", PersonStatus.ACTIVE),
                PersonSummaryView(3L, "dave", "丁", PersonStatus.ACTIVE),
            )

        override fun batchByUsername(usernames: Collection<String>): List<PersonSummaryView> =
            usernames.map { PersonSummaryView(0L, it, "名-$it", PersonStatus.ACTIVE) }
    }

    private class ThrowingEvaluator : ExpressionEvaluator {
        override fun evaluate(
            script: String,
            variables: Map<String, Any?>,
        ): Any? = error("表达式异常注入")
    }

    private class StubEvaluator(
        private val result: Any?,
    ) : ExpressionEvaluator {
        override fun evaluate(
            script: String,
            variables: Map<String, Any?>,
        ): Any? = result
    }

    private fun resolver(
        evaluator: ExpressionEvaluator = StubEvaluator(null),
        org: OrgQueryApi? = FakeOrgQuery(),
        profile: PersonProfileApi? = FakePersonProfile(),
    ): RecipientResolver =
        RecipientResolver(
            evaluator,
            FixedProvider<OrgQueryApi>(org),
            FixedProvider<PersonProfileApi>(profile),
        )

    private fun event(payload: kotlinx.serialization.json.JsonObject) =
        MessageRoutingEvent(
            eventId = "e-1",
            eventType = "document.created",
            occurredAt = OffsetDateTime.parse("2026-11-17T00:00:00Z"),
            actorUsername = "actor-root",
            traceId = null,
            businessKey = "BK-1",
            formKey = null,
            taskId = null,
            payload = payload,
        )

    @Test
    fun `INITIATOR——payload 键优先 actor 快照兜底`() {
        val r = resolver()
        val withKey = r.resolve(listOf(RecipientRuleDef.Initiator), event(buildJsonObject { put("initiator", JsonPrimitive("alice")) }))
        assertEquals(setOf("alice"), withKey)
        val fallback = r.resolve(listOf(RecipientRuleDef.Initiator), event(buildJsonObject { }))
        assertEquals(setOf("actor-root"), fallback, "payload 缺键 → actor 快照兜底（:675-689）")
    }

    @Test
    fun `FIXED_USERS 直取 + 空白剪枝去重`() {
        val r = resolver()
        val out = r.resolve(listOf(RecipientRuleDef.FixedUsers(listOf(" alice ", "", "alice", "  "))), event(buildJsonObject { }))
        assertEquals(setOf("alice"), out)
    }

    @Test
    fun `TASK_CANDIDATES——CSV 展开 group 前缀跳过`() {
        val r = resolver()
        val out =
            r.resolve(
                listOf(RecipientRuleDef.TaskCandidates),
                event(buildJsonObject { put("candidates", JsonPrimitive("alice, group:crew-1, bob,,carol")) }),
            )
        assertEquals(setOf("alice", "bob", "carol"), out)
    }

    @Test
    fun `DISPATCH_RESULT 取数三序——角色键优先 targets 次之 resolvedApprovers`() {
        val r = resolver()
        // ① dispatch.<roleKey>
        val first =
            r.resolve(
                listOf(RecipientRuleDef.DispatchResult("handler")),
                event(
                    buildJsonObject {
                        put("dispatch.handler", JsonPrimitive("alice,bob"))
                        put("targets", JsonPrimitive("carol"))
                        put("resolvedApprovers", JsonPrimitive("dave"))
                    },
                ),
            )
        assertEquals(setOf("alice", "bob"), first, "① 角色分桶优先")
        // ② targets
        val second =
            r.resolve(
                listOf(RecipientRuleDef.DispatchResult("handler")),
                event(
                    buildJsonObject {
                        put("targets", JsonPrimitive("carol"))
                    },
                ),
            )
        assertEquals(setOf("carol"), second)
        // ③ resolvedApprovers
        val third =
            r.resolve(
                listOf(RecipientRuleDef.DispatchResult("handler")),
                event(
                    buildJsonObject {
                        put("resolvedApprovers", JsonPrimitive("dave"))
                    },
                ),
            )
        assertEquals(setOf("dave"), third)
        // 数组形态 + 皆缺空集
        val arrayForm =
            r.resolve(
                listOf(RecipientRuleDef.DispatchResult("handler")),
                event(
                    buildJsonObject {
                        put(
                            "targets",
                            kotlinx.serialization.json.buildJsonArray {
                                add(JsonPrimitive("a"))
                                add(JsonPrimitive("b"))
                            },
                        )
                    },
                ),
            )
        assertEquals(setOf("a", "b"), arrayForm)
        val none = r.resolve(listOf(RecipientRuleDef.DispatchResult("handler")), event(buildJsonObject { }))
        assertTrue(none.isEmpty(), "三序皆缺即空集")
    }

    @Test
    fun `ORG_ROLE——子树成员与角色成员交集 契约缺位异常降级空集`() {
        val r = resolver()
        assertEquals(setOf("alice", "dave"), r.resolve(listOf(RecipientRuleDef.OrgRole("org-a", "keeper")), event(buildJsonObject { })))
        // 子树缺位空集
        assertTrue(r.resolve(listOf(RecipientRuleDef.OrgRole("org-none", "keeper")), event(buildJsonObject { })).isEmpty())
        // 契约异常降级
        assertTrue(r.resolve(listOf(RecipientRuleDef.OrgRole("boom", "keeper")), event(buildJsonObject { })).isEmpty())
        // 端口缺位降级
        val bare = resolver(org = null, profile = null)
        assertTrue(bare.resolve(listOf(RecipientRuleDef.OrgRole("org-a", "keeper")), event(buildJsonObject { })).isEmpty())
    }

    @Test
    fun `EXPRESSION——CSV 归一 异常降级空集`() {
        val csv = resolver(StubEvaluator("alice, bob"))
        assertEquals(setOf("alice", "bob"), csv.resolve(listOf(RecipientRuleDef.Expression("s")), event(buildJsonObject { })))
        val array = resolver(StubEvaluator(listOf("alice", "bob")))
        assertEquals(setOf("alice", "bob"), array.resolve(listOf(RecipientRuleDef.Expression("s")), event(buildJsonObject { })))
        val failing = resolver(ThrowingEvaluator())
        assertTrue(failing.resolve(listOf(RecipientRuleDef.Expression("s")), event(buildJsonObject { })).isEmpty(), "异常 = 空集留痕")
    }

    @Test
    fun `姓名快照批反查——契约缺位与异常降级空映射`() {
        val r = resolver()
        assertEquals(mapOf("alice" to "名-alice", "ghost" to "名-ghost"), r.resolveNames(listOf("alice", "ghost")))
        val bare = resolver(profile = null)
        assertTrue(bare.resolveNames(listOf("alice")).isEmpty(), "端口缺位降级空映射")
        val failing =
            RecipientResolver(
                StubEvaluator(null),
                FixedProvider<OrgQueryApi>(null),
                FixedProvider<PersonProfileApi>(ThrowingPersonProfile()),
            )
        assertTrue(failing.resolveNames(listOf("alice")).isEmpty(), "批反查异常降级空映射")
    }

    /** 批反查异常注入（resolveNames runCatching 降级臂驱动） */
    private class ThrowingPersonProfile : PersonProfileApi {
        override fun byUsername(username: String) = null

        override fun batchProfile(
            personIds: List<Long>,
            moment: kotlinx.datetime.Instant?,
        ) = emptyList<dev.yidafu.kortex.workforce.api.PersonProfileView>()

        override fun listByRoleKey(roleKey: String) = emptyList<PersonSummaryView>()

        override fun batchByUsername(usernames: Collection<String>): List<PersonSummaryView> = error("批反查异常注入")
    }

    @Test
    fun `TASK_ASSIGNEE 与载荷取数原语边界——空白值缺键对象形态不取人`() {
        val r = resolver()
        // TASK_ASSIGNEE：payload.assignee 直取 + 空白剪枝
        assertEquals(
            setOf("dave"),
            r.resolve(listOf(RecipientRuleDef.TaskAssignee), event(buildJsonObject { put("assignee", JsonPrimitive(" dave ")) })),
        )
        assertTrue(
            r
                .resolve(
                    listOf(RecipientRuleDef.TaskAssignee),
                    event(
                        buildJsonObject {
                            put("assignee", JsonPrimitive(" "))
                        },
                    ),
                ).isEmpty(),
            "空白 assignee = 缺键",
        )
        assertTrue(r.resolve(listOf(RecipientRuleDef.TaskAssignee), event(buildJsonObject { })).isEmpty(), "assignee 键缺位")
        // 对象形态不取人（防误发）+ 数组内非字符串元素剔除
        assertTrue(
            r
                .resolve(
                    listOf(RecipientRuleDef.DispatchResult("handler")),
                    event(buildJsonObject { put("dispatch.handler", buildJsonObject { put("name", JsonPrimitive("alice")) }) }),
                ).isEmpty(),
            "对象形态不取人",
        )
        assertEquals(
            setOf("a", "b"),
            r.resolve(
                listOf(RecipientRuleDef.DispatchResult("handler")),
                event(
                    buildJsonObject {
                        put(
                            "dispatch.handler",
                            kotlinx.serialization.json.buildJsonArray {
                                add(JsonPrimitive("a"))
                                add(buildJsonObject { put("x", JsonPrimitive(1)) })
                                add(JsonPrimitive("b"))
                            },
                        )
                    },
                ),
            ),
            "数组内非字符串元素剔除",
        )
        // 键在但全空白 → 视同缺位顺延（targets 补位）
        assertEquals(
            setOf("carol"),
            r.resolve(
                listOf(RecipientRuleDef.DispatchResult("handler")),
                event(
                    buildJsonObject {
                        put("dispatch.handler", JsonPrimitive(" , "))
                        put("targets", JsonPrimitive("carol"))
                    },
                ),
            ),
            "前序键无人员值 = 顺延（M10 §4.5 取数三序）",
        )
    }

    @Test
    fun `TASK_CANDIDATES 键缺位与超深对象空串降级`() {
        val r = resolver()
        assertTrue(
            r.resolve(listOf(RecipientRuleDef.TaskCandidates), event(buildJsonObject { })).isEmpty(),
            "candidates 键缺位 = 空集",
        )
        // 数组内非字符串元素（对象）→ 空串 join（orEmpty 臂）
        val flat =
            flattenPayload(
                buildJsonObject {
                    put(
                        "targets",
                        kotlinx.serialization.json.buildJsonArray {
                            add(JsonPrimitive("a"))
                            add(buildJsonObject { put("x", JsonPrimitive(1)) })
                        },
                    )
                },
            )
        assertEquals("a,", flat["targets"], "对象元素 → 空串 join")
    }

    @Test
    fun `INITIATOR actor 快照空白不兜底 resolveNames 空集短路`() {
        val r = resolver()
        // actor 快照空白（非 null）同样不兜底——payload 缺键 + actor 空白 → 空集
        val blankActor =
            MessageRoutingEvent(
                eventId = "e-blank",
                eventType = "document.created",
                occurredAt = OffsetDateTime.parse("2026-11-17T00:00:00Z"),
                actorUsername = "  ",
                traceId = null,
                businessKey = "BK-1",
                formKey = null,
                taskId = null,
                payload = buildJsonObject { },
            )
        assertTrue(r.resolve(listOf(RecipientRuleDef.Initiator), blankActor).isEmpty(), "actor 快照空白 = 不兜底")
        assertTrue(r.resolveNames(emptyList()).isEmpty(), "空集短路——不触发批反查")
    }

    @Test
    fun `EXPRESSION 归一三形态——null 数组 JS 数组 CSV 串 ORG_ROLE 人员契约缺位降级`() {
        assertEquals(
            setOf(
                "a",
                "b",
            ),
            resolver(StubEvaluator(arrayOf("a", "b"))).resolve(
                listOf(RecipientRuleDef.Expression("s")),
                event(
                    buildJsonObject {
                    },
                ),
            ),
            "JS 数组形态",
        )
        // 人集宽容归一：集合/数组内 null 元素剪除（it?.toString().orEmpty() 双面）
        assertEquals(
            setOf("a"),
            resolver(StubEvaluator(listOf<Any?>("a", null))).resolve(
                listOf(RecipientRuleDef.Expression("s")),
                event(buildJsonObject { }),
            ),
            "集合内 null 元素剪除",
        )
        assertEquals(
            setOf("a"),
            resolver(StubEvaluator(arrayOf<Any?>("a", null))).resolve(
                listOf(RecipientRuleDef.Expression("s")),
                event(buildJsonObject { }),
            ),
            "数组内 null 元素剪除",
        )
        assertTrue(
            resolver(StubEvaluator(null))
                .resolve(
                    listOf(RecipientRuleDef.Expression("s")),
                    event(
                        buildJsonObject {
                        },
                    ),
                ).isEmpty(),
            "求值 null = 空集",
        )
        // ORG_ROLE：org 端口在而人员契约缺位 → 降级空集（warnPortMissing 臂）
        assertTrue(
            resolver(profile = null).resolve(listOf(RecipientRuleDef.OrgRole("org-a", "keeper")), event(buildJsonObject { })).isEmpty(),
        )
    }

    @Test
    fun `扁平面投影——JsonNull 键跳过与数组非字符串元素`() {
        val payload =
            buildJsonObject {
                put("gone", kotlinx.serialization.json.JsonNull)
                put(
                    "targets",
                    kotlinx.serialization.json.buildJsonArray {
                        add(JsonPrimitive("a"))
                        add(kotlinx.serialization.json.JsonNull)
                    },
                )
            }
        val flat = flattenPayload(payload)
        assertTrue("gone" !in flat, "JsonNull 键跳过")
        assertEquals("a", flat["targets"], "数组 JsonNull 元素跳过（与对象级同语义）")
    }

    @Test
    fun `扁平面投影——值节点 asText 数组逗号 join 对象展开 role 键 超深串化`() {
        val payload =
            buildJsonObject {
                put("title", JsonPrimitive("告警"))
                put(
                    "targets",
                    kotlinx.serialization.json.buildJsonArray {
                        add(JsonPrimitive("a"))
                        add(JsonPrimitive("b"))
                    },
                )
                put(
                    "dispatch",
                    buildJsonObject {
                        put("handler", JsonPrimitive("alice"))
                    },
                )
            }
        val flat = flattenPayload(payload)
        assertEquals("告警", flat["title"])
        assertEquals("a,b", flat["targets"])
        assertEquals("alice", flat["dispatch.handler"])
        // JsonNull 键跳过 + 超深对象整体串化（深度 3 = 递归下钻上限——第 4 层对象整体串化为键值）
        val deep =
            buildJsonObject {
                put(
                    "l1",
                    buildJsonObject {
                        put(
                            "l2",
                            buildJsonObject { put("l3", buildJsonObject { put("l4", buildJsonObject { put("l5", JsonPrimitive("v")) }) }) },
                        )
                    },
                )
            }
        val flatDeep = flattenPayload(deep)
        assertEquals("""{"l5":"v"}""", flatDeep["l1.l2.l3.l4"], "深度 3 截断——第 4 层对象整体串化")
    }
}
