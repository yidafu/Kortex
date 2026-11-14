package dev.yidafu.kortex.dispatch.dispatcher.core

import dev.yidafu.kortex.dispatch.api.DispatchRole
import dev.yidafu.kortex.dispatch.api.DispatchStepContext
import dev.yidafu.kortex.dispatch.api.GeoPoint
import dev.yidafu.kortex.dispatch.api.OrgQueryApi
import dev.yidafu.kortex.dispatch.api.OrgStatus
import dev.yidafu.kortex.dispatch.api.OrgType
import dev.yidafu.kortex.dispatch.api.OrgUnitView
import dev.yidafu.kortex.dispatch.api.PersonProfileApi
import dev.yidafu.kortex.dispatch.api.PersonProfileView
import dev.yidafu.kortex.dispatch.api.PersonStatus
import dev.yidafu.kortex.dispatch.api.PersonSummaryView
import dev.yidafu.kortex.dispatch.api.ScoredTarget
import dev.yidafu.kortex.dispatch.api.StepOp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

/*
 * 12 类分派器纯 JVM 单测（§5.1 D2——行为卡边界语义逐条：未声明原样/空结果进组合/收窄
 * 白名单/班表缺位跳过/表达式异常空结果/自批防御上溯）。workforce 端口 fake 注入。
 */

/** 内存 fake 组织世界（三组织树 + 成员/画像/角色） */
class FakeWorkforce :
    PersonProfileApi,
    OrgQueryApi {
    /** 无画像成员（画像缺位臂注入面——域展开命中但画像过滤滤除） */
    val ghostMembers = mutableSetOf<String>()

    /** 班表树内停用班组可见开关（主代码停用滤除臂注入面；缺省与生产同口径仅回启用） */
    var crewTreeDisabledVisible = false

    val profiles =
        mutableMapOf(
            "alice" to
                PersonProfileView(
                    "alice",
                    status = PersonStatus.ACTIVE,
                    primaryOrgKey = "dept-1",
                    roleKeys = listOf("eng"),
                    skills = listOf("weld"),
                    serviceRegionKeys = listOf("r-district"),
                ),
            "bob" to PersonProfileView("bob", status = PersonStatus.ACTIVE, primaryOrgKey = "dept-1", roleKeys = listOf("lead")),
            "carol" to PersonProfileView("carol", status = PersonStatus.LEAVE, primaryOrgKey = "crew-1"),
            "dave" to PersonProfileView("dave", status = PersonStatus.RESIGNED),
        )
    val orgs =
        mutableMapOf(
            "dept-1" to
                OrgUnitView("dept-1", "一部", OrgType.DEPT, parentKey = "company", status = OrgStatus.ENABLED, leaderUsername = "alice"),
            "dept-2" to
                OrgUnitView("dept-2", "二部", OrgType.DEPT, parentKey = "company", status = OrgStatus.ENABLED, leaderUsername = "carol"),
            "company" to
                OrgUnitView(
                    "company",
                    "公司",
                    OrgType.COMPANY,
                    parentKey = null,
                    status = OrgStatus.ENABLED,
                    leaderUsername = "boss",
                    dispatchCenterActor = "center-actor",
                ),
            "crew-1" to
                OrgUnitView(
                    "crew-1",
                    "抢修班",
                    OrgType.CREW,
                    parentKey = "dept-1",
                    status = OrgStatus.ENABLED,
                    leaderUsername = "bob",
                    crewTreeKey = "tree-a",
                ),
            "crew-off" to
                OrgUnitView(
                    "crew-off",
                    "停用班",
                    OrgType.CREW,
                    parentKey = "dept-1",
                    status = OrgStatus.DISABLED,
                    leaderUsername = "bob",
                    crewTreeKey = "tree-a",
                ),
        )

    override fun byUsername(username: String): PersonProfileView? = profiles[username]

    override fun batchByUsername(usernames: Collection<String>): List<PersonProfileView> = usernames.mapNotNull { profiles[it] }

    override fun listByRoleKey(roleKey: String): List<PersonSummaryView> =
        profiles.values.filter { roleKey in it.roleKeys }.map { PersonSummaryView(it.username, status = it.status) }

    override fun getOrgByKey(orgKey: String): OrgUnitView? = orgs[orgKey]

    override fun listOrgMembers(orgKey: String): List<PersonSummaryView> =
        profiles.values.filter { it.primaryOrgKey == orgKey }.map { PersonSummaryView(it.username, status = it.status) } +
            ghostMembers.map { PersonSummaryView(it, status = PersonStatus.ACTIVE) }

    override fun listSubtreeOrgKeys(orgKey: String): List<String> {
        if (orgs[orgKey] == null) return emptyList() // 组织不存在 → 空子树（限定面原样）
        val result = mutableSetOf(orgKey)
        var grew = true
        while (grew) {
            grew = orgs.values.any { org -> org.parentKey in result && result.add(org.orgKey) }
        }
        return result.toList()
    }

    override fun resolveCompany(orgKey: String): OrgUnitView? {
        var current = orgs[orgKey] ?: return null
        while (true) {
            if (current.orgType == OrgType.COMPANY) return current
            current = orgs[current.parentKey ?: return null] ?: return null
        }
    }

    override fun listByCrewTree(treeKey: String): List<OrgUnitView> =
        orgs.values.filter { it.crewTreeKey == treeKey && (crewTreeDisabledVisible || it.status == OrgStatus.ENABLED) }
}

private fun <T : Any> emptyProvider(): org.springframework.beans.factory.ObjectProvider<T> =
    object : org.springframework.beans.factory.ObjectProvider<T> {
        override fun getObject(): T =
            throw org.springframework.beans.factory
                .NoSuchBeanDefinitionException("empty provider")
    }

private fun ctxOf(
    role: DispatchRole = DispatchRole.HANDLER,
    ruleInputs: Map<String, kotlinx.serialization.json.JsonElement> = emptyMap(),
    coordinate: GeoPoint? = null,
    kx: Map<String, kotlinx.serialization.json.JsonElement> = emptyMap(),
): DispatchStepContext = DispatchStepContext(role = role, ruleInputs = ruleInputs, coordinate = coordinate, kx = kx)

class DispatchersTest {
    private val workforce = FakeWorkforce()
    private val superior = OrgSuperiorResolver(workforce, workforce)
    private val expander = TargetExpander(workforce, workforce)

    @Test
    fun `OrgSuperiorResolver 上溯一级与自批防御`() {
        assertEquals("alice", superior.resolveSuperior("bob")) // bob 主属 dept-1 → 负责人 alice
        assertEquals("boss", superior.resolveSuperior("alice")) // alice 即负责人 → 上溯公司 boss（自批防御）
        assertEquals(null, superior.resolveSuperior("ghost")) // 画像缺失
        assertEquals(null, superior.resolveSuperior("dave")) // 离职
    }

    @Test
    fun `TargetExpander 角色分工展开`() {
        assertEquals(listOf("alice", "bob"), expander.expand("ORG", "dept-1", DispatchRole.HANDLER)) // 成员 = 处置人
        assertEquals(listOf("alice"), expander.expand("ORG", "dept-1", DispatchRole.REVIEWER)) // 负责人 = 主管
        assertEquals(listOf("carol"), expander.expand("ORG", "dept-2", DispatchRole.REVIEWER)) // 未离职负责人
        assertEquals(listOf("alice"), expander.expand("PERSON", "alice", DispatchRole.HANDLER))
        assertEquals(listOf("alice"), expander.expand("ROLE", "eng", DispatchRole.HANDLER))
        assertTrue(expander.expand("ROLE", "eng", DispatchRole.REVIEWER).isEmpty()) // 角色目标主管面未承载
        assertTrue(expander.expand("UNKNOWN", "x", DispatchRole.HANDLER).isEmpty()) // 未知类型
    }

    @Test
    fun `ORG 生成展开与子树收窄与未声明原样`() {
        val dispatcher = OrgDispatcher(workforce, expander, workforce)
        val config = buildJsonObject { putJsonArray("orgKeys") { add(kotlinx.serialization.json.JsonPrimitive("dept-1")) } }
        // 生成：主属 dept-1 的成员（carol 主属 dept-2 不在；dave 无主属不在）
        assertEquals(
            listOf("alice", "bob"),
            dispatcher.resolve(ctxOf(), config, emptyList(), StepOp.REPLACE).map { it.username },
        )
        // 收窄：主属在子树内者保留
        val narrowed =
            dispatcher.resolve(
                ctxOf(),
                config,
                listOf(ScoredTarget("alice"), ScoredTarget("dave")),
                StepOp.INTERSECT,
            )
        assertEquals(listOf("alice"), narrowed.map { it.username })
        // 未声明 = 原样
        val passthrough = dispatcher.resolve(ctxOf(), null, listOf(ScoredTarget("x")), StepOp.REPLACE)
        assertEquals(listOf("x"), passthrough.map { it.username })
    }

    @Test
    fun `ROLE 生成与收窄`() {
        val dispatcher = RoleDispatcher(workforce)
        val config = buildJsonObject { putJsonArray("roleKeys") { add(kotlinx.serialization.json.JsonPrimitive("eng")) } }
        assertEquals(listOf("alice"), dispatcher.resolve(ctxOf(), config, emptyList(), StepOp.REPLACE).map { it.username })
        val narrowed =
            dispatcher.resolve(
                ctxOf(),
                config,
                listOf(ScoredTarget("alice"), ScoredTarget("bob")),
                StepOp.INTERSECT,
            )
        assertEquals(listOf("alice"), narrowed.map { it.username })
        assertEquals(listOf("bob"), dispatcher.resolve(ctxOf(), null, listOf(ScoredTarget("bob")), StepOp.REPLACE).map { it.username })
    }

    @Test
    fun `CREW 树限定与整树退出`() {
        val dispatcher = CrewDispatcher(workforce, expander)
        val inTree =
            buildJsonObject {
                putJsonArray("crewKeys") { add(kotlinx.serialization.json.JsonPrimitive("crew-1")) }
                putJsonArray("crewTreeKeys") { add(kotlinx.serialization.json.JsonPrimitive("tree-a")) }
            }
        assertEquals(listOf("carol"), dispatcher.resolve(ctxOf(), inTree, emptyList(), StepOp.REPLACE).map { it.username })
        val outTree =
            buildJsonObject {
                putJsonArray("crewKeys") { add(kotlinx.serialization.json.JsonPrimitive("dept-1")) } // 树外键
                putJsonArray("crewTreeKeys") { add(kotlinx.serialization.json.JsonPrimitive("tree-a")) }
            }
        assertTrue(dispatcher.resolve(ctxOf(), outTree, emptyList(), StepOp.REPLACE).isEmpty()) // 同配取交集 = 空
        // INTERSECT 白名单空 = 恒空
        assertTrue(dispatcher.resolve(ctxOf(), outTree, listOf(ScoredTarget("bob")), StepOp.INTERSECT).isEmpty())
    }

    @Test
    fun `PERSON 指定人与存在性过滤与别名回落`() {
        val dispatcher = PersonDispatcher(workforce)
        val config =
            buildJsonObject {
                putJsonArray("usernames") {
                    add(kotlinx.serialization.json.JsonPrimitive("alice"))
                    add(kotlinx.serialization.json.JsonPrimitive("ghost"))
                }
            }
        assertEquals(listOf("alice"), dispatcher.resolve(ctxOf(), config, emptyList(), StepOp.REPLACE).map { it.username })
        // target_username 别名（D34 seed 投影名）
        val aliased = ctxOf(ruleInputs = mapOf("target_username" to kotlinx.serialization.json.JsonPrimitive("bob")))
        assertEquals(listOf("bob"), dispatcher.resolve(aliased, null, emptyList(), StepOp.REPLACE).map { it.username })
        assertEquals(listOf("carol"), dispatcher.resolve(ctxOf(), null, listOf(ScoredTarget("carol")), StepOp.REPLACE).map { it.username })
    }

    @Test
    fun `SKILL 候选域展开与收窄与域空`() {
        val dispatcher = SkillDispatcher(workforce, workforce)
        val config =
            buildJsonObject {
                putJsonArray("skillKeys") { add(kotlinx.serialization.json.JsonPrimitive("weld")) }
                putJsonArray("orgKeys") { add(kotlinx.serialization.json.JsonPrimitive("dept-1")) }
            }
        assertEquals(listOf("alice"), dispatcher.resolve(ctxOf(), config, emptyList(), StepOp.REPLACE).map { it.username })
        val narrowed =
            dispatcher.resolve(
                ctxOf(),
                config,
                listOf(ScoredTarget("alice"), ScoredTarget("bob")),
                StepOp.INTERSECT,
            )
        assertEquals(listOf("alice"), narrowed.map { it.username })
        val noDomain = buildJsonObject { putJsonArray("skillKeys") { add(kotlinx.serialization.json.JsonPrimitive("weld")) } }
        assertTrue(dispatcher.resolve(ctxOf(), noDomain, emptyList(), StepOp.REPLACE).isEmpty()) // 候选域均空
        assertEquals(listOf("bob"), dispatcher.resolve(ctxOf(), null, listOf(ScoredTarget("bob")), StepOp.REPLACE).map { it.username })
    }

    @Test
    fun `INITIATOR_SUPERIOR 单人产出与缺位`() {
        val dispatcher = InitiatorSuperiorDispatcher(superior)
        val withInitiator = ctxOf(ruleInputs = emptyMap())
        withInitiator.kx // 触发 kx 面：直接构造（kx 只读构造参数）
        val ctxKx =
            DispatchStepContext(
                role = DispatchRole.HANDLER,
                kx = mapOf("kx:initiator" to kotlinx.serialization.json.JsonPrimitive("bob")),
            )
        assertEquals(listOf("alice"), dispatcher.resolve(ctxKx, null, emptyList(), StepOp.REPLACE).map { it.username })
        assertTrue(dispatcher.resolve(ctxOf(), null, emptyList(), StepOp.REPLACE).isEmpty()) // initiator 缺位
        assertEquals(listOf("x"), dispatcher.resolve(ctxOf(), null, listOf(ScoredTarget("x")), StepOp.INTERSECT).map { it.username })
    }

    @Test
    fun `ACTIVE 仅 INTERSECT 支持面声明`() {
        val safety =
            dev.yidafu.kortex.dispatch.pipeline.core
                .ActiveSafetyNet(workforce, emptyProvider())
        val dispatcher = ActiveDispatcher(safety)
        assertEquals(setOf(StepOp.INTERSECT), dispatcher.supportedOps)
        val kept = dispatcher.resolve(ctxOf(), null, listOf(ScoredTarget("alice"), ScoredTarget("dave")), StepOp.INTERSECT)
        assertEquals(listOf("alice"), kept.map { it.username })
        val ex = kotlin.runCatching { dispatcher.resolve(ctxOf(), null, emptyList(), StepOp.REPLACE) }
        assertTrue(ex.isFailure) // 运行期防御拒绝
    }

    @Test
    fun `双通道取参 camel 与 snake 与投影回落`() {
        val ctx =
            ctxOf(
                ruleInputs =
                    mapOf(
                        "regionCode" to kotlinx.serialization.json.JsonPrimitive("440307"),
                    ),
            )
        assertEquals("440307", dualString(null, ctx, "regionCode"))
        val camel = buildJsonObject { put("regionCode", "440300") }
        assertEquals("440300", dualString(camel, ctx, "regionCode")) // config 直配优先
        val snake = buildJsonObject { put("region_code", "440301") }
        assertEquals("440301", dualString(snake, ctx, "regionCode")) // snake 形态
        val listConfig =
            buildJsonObject {
                putJsonArray("orgKeys") {
                    add(kotlinx.serialization.json.JsonPrimitive("a"))
                    add(kotlinx.serialization.json.JsonPrimitive("b"))
                }
            }
        assertEquals(listOf("a", "b"), dualStrings(listConfig, ctxOf(), "orgKeys"))
        assertEquals(
            listOf("a", "b"),
            dualStrings(
                null,
                ctxOf(
                    ruleInputs =
                        mapOf(
                            "orgKeys" to
                                kotlinx.serialization.json.buildJsonArray {
                                    add(kotlinx.serialization.json.JsonPrimitive("a"))
                                    add(kotlinx.serialization.json.JsonPrimitive("b"))
                                },
                        ),
                ),
                "orgKeys",
            ),
        )
        assertEquals(listOf("x", "y"), dualStrings(buildJsonObject { put("usernames", "x, y") }, ctxOf(), "usernames")) // CSV
        assertTrue(dualBoolean(buildJsonObject { put("exempt", "true") }, ctxOf(), "exempt", false))
        assertTrue(!dualBoolean(null, ctxOf(), "exempt", false))
        assertEquals(5, dualInt(buildJsonObject { put("capacityLimit", "5") }, ctxOf(), "capacityLimit"))
        assertEquals(null, dualInt(null, ctxOf(), "capacityLimit"))
        assertEquals(1.5, dualDouble(buildJsonObject { put("ratio", "1.5") }, ctxOf(), "ratio"))
        assertEquals(null, dualDouble(null, ctxOf(), "ratio"))
    }

    private class NoopGeoMatcher : dev.yidafu.kortex.dispatch.geo.core.GeoMatcher {
        override fun match(
            adminCode: String?,
            coordinate: GeoPoint?,
            geoListKeys: List<String>?,
        ): dev.yidafu.kortex.dispatch.geo.core.RegionMatch? = null

        override fun matchByAdminCode(
            adminCode: String,
            geoListKeys: List<String>?,
        ): dev.yidafu.kortex.dispatch.geo.core.RegionMatch? = null

        override fun ancestorChain(regionKey: String): List<dev.yidafu.kortex.dispatch.geo.domain.table.GeoRegionRow> = emptyList()

        override fun nearestAncestorOfType(
            regionKey: String,
            regionType: String,
        ): dev.yidafu.kortex.dispatch.geo.domain.table.GeoRegionRow? = null
    }

    @Test
    fun `EXPRESSION routes 有序路由与直配与异常`() {
        val evaluator =
            dev.yidafu.kortex.dispatch.infra.ScriptExpressionEvaluator(
                dev.yidafu.kortex.script.BoundScriptEvaluator(
                    dev.yidafu.kortex.script.ScriptFunctionRegistry(
                        dev.yidafu.kortex.common.spi.SpiRegistry(
                            dev.yidafu.kortex.common.spi
                                .PluginStateSource { true },
                        ),
                        emptyList(),
                    ),
                ),
            )
        val dispatcher = ExpressionDispatcher(evaluator, workforce, workforce)
        val routes =
            buildJsonObject {
                putJsonArray("routes") {
                    add(
                        buildJsonObject {
                            put("when", "function evaluate(ctx){ return ctx.wotype === 'repair'; }")
                            put("usernames", kotlinx.serialization.json.JsonPrimitive("bob"))
                        },
                    )
                    add(
                        buildJsonObject {
                            put("usernames", kotlinx.serialization.json.JsonPrimitive("alice"))
                        },
                    )
                }
            }
        val repair = ctxOf(ruleInputs = mapOf("wotype" to kotlinx.serialization.json.JsonPrimitive("repair")))
        val alarm = ctxOf(ruleInputs = mapOf("wotype" to kotlinx.serialization.json.JsonPrimitive("alarm")))
        assertEquals(listOf("bob"), dispatcher.resolve(repair, routes, emptyList(), StepOp.REPLACE).map { it.username }) // when 命中
        assertEquals(listOf("alice"), dispatcher.resolve(alarm, routes, emptyList(), StepOp.REPLACE).map { it.username }) // 常真条目
        val direct = buildJsonObject { put("expression", "usernames") }
        val withUsernames = ctxOf(ruleInputs = mapOf("usernames" to kotlinx.serialization.json.JsonPrimitive("alice")))
        assertEquals(listOf("alice"), dispatcher.resolve(withUsernames, direct, emptyList(), StepOp.REPLACE).map { it.username })
        assertTrue(
            dispatcher
                .resolve(
                    repair,
                    buildJsonObject { put("expression", "function evaluate(ctx){ throw new Error('x'); }") },
                    emptyList(),
                    StepOp.REPLACE,
                ).isEmpty(),
        )
        assertEquals(listOf("x"), dispatcher.resolve(repair, null, listOf(ScoredTarget("x")), StepOp.REPLACE).map { it.username }) // 未声明原样
    }

    @Test
    fun `ROSTER_DUTY 班表缺位能力探测跳过`() {
        val dispatcher =
            RosterDutyDispatcher(
                emptyProvider(),
                NoopGeoMatcher(),
            )
        val kept = dispatcher.resolve(ctxOf(), null, listOf(ScoredTarget("a")), StepOp.INTERSECT)
        assertEquals(listOf("a"), kept.map { it.username }) // 班表缺位收窄原样
        assertTrue(dispatcher.resolve(ctxOf(), null, emptyList(), StepOp.REPLACE).isEmpty()) // 生成空结果
        assertEquals(0, RosterDutyDispatcher.slotKindRank("LEADER"))
        assertEquals(1, RosterDutyDispatcher.slotKindRank("PRIMARY"))
        assertEquals(2, RosterDutyDispatcher.slotKindRank("BACKUP"))
        assertEquals(3, RosterDutyDispatcher.slotKindRank("OTHER"))
    }

    // ---------------------------------------------------------------- 覆盖批1：schema 面/容量/班表/表达式余臂/双通道/展开余臂

    private fun <T : Any> providerOf(value: T): org.springframework.beans.factory.ObjectProvider<T> =
        object : org.springframework.beans.factory.ObjectProvider<T> {
            override fun getObject(): T = value
        }

    private class FakeWorkload(
        val counts: Map<String, Int>,
    ) : dev.yidafu.kortex.dispatch.api.WorkloadApi {
        override fun inFlightCounts(usernames: Collection<String>): Map<String, Int> = counts
    }

    private class ToggleConfigSource(
        val enabled: Boolean,
        val maxInFlight: Int,
        val exempt: Boolean,
    ) : dev.yidafu.kortex.dispatch.api.DispatchConfigSource {
        override fun resolveStrategy(defKey: String?): String = "RULE"

        override fun ruleBudgetMs(): Long = 500L

        override fun capacityEnabled(): Boolean = enabled

        override fun capacityMetric(): String = "IN_FLIGHT"

        override fun capacityMaxInFlight(): Int = maxInFlight

        override fun capacityExempt(): Boolean = exempt

        override fun maskKeys(): List<String> = emptyList()
    }

    private fun capacityDispatcher(
        workload: FakeWorkload?,
        configSource: ToggleConfigSource,
    ): CapacityDispatcher =
        CapacityDispatcher(
            workforce,
            workforce,
            workload?.let { providerOf(it) } ?: emptyProvider(),
            configSource,
        )

    @Test
    fun `分派器 schema 面完备`() {
        val evaluator =
            dev.yidafu.kortex.dispatch.infra.ScriptExpressionEvaluator(
                dev.yidafu.kortex.script.BoundScriptEvaluator(
                    dev.yidafu.kortex.script.ScriptFunctionRegistry(
                        dev.yidafu.kortex.common.spi.SpiRegistry(
                            dev.yidafu.kortex.common.spi
                                .PluginStateSource { true },
                        ),
                        emptyList(),
                    ),
                ),
            )
        val safetyNet =
            dev.yidafu.kortex.dispatch.pipeline.core
                .ActiveSafetyNet(workforce, emptyProvider())
        val noopTx =
            dev.yidafu.kortex.dispatch.infra.DispatchTransactions(
                object : org.springframework.transaction.PlatformTransactionManager {
                    override fun getTransaction(definition: org.springframework.transaction.TransactionDefinition?) =
                        org.springframework.transaction.support
                            .SimpleTransactionStatus()

                    override fun commit(status: org.springframework.transaction.TransactionStatus) = Unit

                    override fun rollback(status: org.springframework.transaction.TransactionStatus) = Unit
                },
            )
        val geoMatcher = NoopGeoMatcher()
        val all: List<dev.yidafu.kortex.dispatch.api.AtomicDispatcher> =
            listOf(
                OrgDispatcher(workforce, expander, workforce),
                RoleDispatcher(workforce),
                CrewDispatcher(workforce, expander),
                PersonDispatcher(workforce),
                SkillDispatcher(workforce, workforce),
                InitiatorSuperiorDispatcher(superior),
                ExpressionDispatcher(evaluator, workforce, workforce),
                ActiveDispatcher(safetyNet),
                RosterDutyDispatcher(emptyProvider(), geoMatcher),
                capacityDispatcher(null, ToggleConfigSource(false, 20, true)),
                RegionMappingDispatcher(
                    geoMatcher,
                    dev.yidafu.kortex.dispatch.geo.domain.repository
                        .RegionOrgMappingRepository(),
                    expander,
                    workforce,
                    noopTx,
                ),
                GridDispatcher(
                    geoMatcher,
                    dev.yidafu.kortex.dispatch.geo.domain.repository
                        .RegionOrgMappingRepository(),
                    expander,
                    noopTx,
                ),
            )
        assertEquals(12, all.size)
        all.forEach { dispatcher ->
            assertTrue(dispatcher.inputSchema != null, "${dispatcher.typeKey} inputSchema")
            assertTrue(dispatcher.configSchema.containsKey("type"), "${dispatcher.typeKey} configSchema")
            assertTrue(dispatcher.supportedRoles.isNotEmpty(), "${dispatcher.typeKey} supportedRoles")
            assertTrue(dispatcher.supportedOps.isNotEmpty(), "${dispatcher.typeKey} supportedOps")
        }
    }

    @Test
    fun `CAPACITY 平台开关与快照缺位与全无快照`() {
        val off = capacityDispatcher(null, ToggleConfigSource(enabled = false, maxInFlight = 20, exempt = true))
        val pool = buildJsonObject { putJsonArray("usernames") { add(kotlinx.serialization.json.JsonPrimitive("alice")) } }
        // 无显式上限 + 平台关：生成 = 池原样 / 收窄 = candidates 原样
        assertEquals(listOf("alice"), off.resolve(ctxOf(), pool, emptyList(), StepOp.REPLACE).map { it.username })
        assertEquals(listOf("bob"), off.resolve(ctxOf(), pool, listOf(ScoredTarget("bob")), StepOp.INTERSECT).map { it.username })
        // 快照能力缺位：不淘汰（平台开 + 无显式上限 → 平台上限参比但无快照）
        val noSnapshot = capacityDispatcher(null, ToggleConfigSource(enabled = true, maxInFlight = 2, exempt = true))
        assertEquals(listOf("alice"), noSnapshot.resolve(ctxOf(), pool, emptyList(), StepOp.REPLACE).map { it.username })
        // 全无快照（workload 返回空 map）：全保留
        val emptyCounts = capacityDispatcher(FakeWorkload(emptyMap()), ToggleConfigSource(enabled = true, maxInFlight = 2, exempt = true))
        assertEquals(listOf("alice"), emptyCounts.resolve(ctxOf(), pool, emptyList(), StepOp.REPLACE).map { it.username })
    }

    @Test
    fun `CAPACITY LEAST 选人并列组与豁免`() {
        val dispatcher =
            capacityDispatcher(
                FakeWorkload(mapOf("alice" to 1, "bob" to 0, "carol" to 3, "dave" to 0)),
                ToggleConfigSource(enabled = true, maxInFlight = 2, exempt = true),
            )
        val pool =
            buildJsonObject {
                putJsonArray("usernames") {
                    add(kotlinx.serialization.json.JsonPrimitive("alice"))
                    add(kotlinx.serialization.json.JsonPrimitive("bob"))
                    add(kotlinx.serialization.json.JsonPrimitive("carol"))
                    add(kotlinx.serialization.json.JsonPrimitive("dave"))
                }
            }
        val ctx = ctxOf()
        assertEquals(setOf("bob", "dave"), dispatcher.resolve(ctx, pool, emptyList(), StepOp.REPLACE).map { it.username }.toSet()) // 并列最少整组
        // 全候选超容（limit=0）收窄豁免放行并列最少者（豁免注记在收窄通道）
        val zero = capacityDispatcher(FakeWorkload(mapOf("alice" to 1, "bob" to 2)), ToggleConfigSource(true, 0, exempt = true))
        val zeroCtx = ctxOf()
        assertEquals(
            setOf("alice"),
            zero
                .resolve(
                    zeroCtx,
                    buildJsonObject {
                        putJsonArray("usernames") {
                            add(kotlinx.serialization.json.JsonPrimitive("alice"))
                            add(kotlinx.serialization.json.JsonPrimitive("bob"))
                        }
                    },
                    listOf(ScoredTarget("alice"), ScoredTarget("bob")),
                    StepOp.INTERSECT,
                ).map { it.username }
                .toSet(),
        )
        assertTrue(zeroCtx.notes.any { it.contains("豁免放行") })
        // 豁免关 → 空结果
        val noExempt = capacityDispatcher(FakeWorkload(mapOf("alice" to 1)), ToggleConfigSource(true, 0, exempt = false))
        assertTrue(
            noExempt
                .resolve(
                    ctxOf(),
                    buildJsonObject { put("usernames", "alice") },
                    listOf(ScoredTarget("alice")),
                    StepOp.INTERSECT,
                ).isEmpty(),
        )
    }

    @Test
    fun `CAPACITY 收窄淘汰与选人模式与候选池通道`() {
        val base = ToggleConfigSource(enabled = true, maxInFlight = 2, exempt = true)
        // 收窄：在办 ≥ 上限者淘汰
        val narrow = capacityDispatcher(FakeWorkload(mapOf("alice" to 2, "bob" to 1, "carol" to 5)), base)
        val kept =
            narrow.resolve(
                ctxOf(),
                buildJsonObject {
                    putJsonArray("usernames") {
                        add(kotlinx.serialization.json.JsonPrimitive("alice"))
                        add(kotlinx.serialization.json.JsonPrimitive("bob"))
                        add(kotlinx.serialization.json.JsonPrimitive("carol"))
                    }
                    put("capacityLimit", "2")
                },
                listOf(ScoredTarget("alice"), ScoredTarget("bob"), ScoredTarget("carol")),
                StepOp.INTERSECT,
            )
        assertEquals(listOf("bob"), kept.map { it.username })
        // RANDOM 模式：单产出（池内任一）
        val random = capacityDispatcher(FakeWorkload(mapOf("alice" to 1, "bob" to 2)), base)
        val randomConfig =
            buildJsonObject {
                putJsonArray("usernames") {
                    add(kotlinx.serialization.json.JsonPrimitive("alice"))
                    add(kotlinx.serialization.json.JsonPrimitive("bob"))
                }
                put("mode", "RANDOM")
            }
        assertEquals(1, random.resolve(ctxOf(), randomConfig, emptyList(), StepOp.REPLACE).size)
        // ROUND_ROBIN 形：并列最少组
        val rr = capacityDispatcher(FakeWorkload(mapOf("alice" to 0, "bob" to 0)), base)
        val rrConfig =
            buildJsonObject {
                putJsonArray("usernames") {
                    add(kotlinx.serialization.json.JsonPrimitive("alice"))
                    add(kotlinx.serialization.json.JsonPrimitive("bob"))
                }
                put("mode", "ROUND_ROBIN")
            }
        assertEquals(setOf("alice", "bob"), rr.resolve(ctxOf(), rrConfig, emptyList(), StepOp.REPLACE).map { it.username }.toSet())
        // 候选池组织/角色通道（池 = 子树成员 ∪ 角色成员；无快照者 MAX_VALUE 不参与比较 → alice 独最少）
        val channels = capacityDispatcher(FakeWorkload(mapOf("alice" to 0)), base)
        val viaOrg =
            buildJsonObject {
                putJsonArray("orgKeys") { add(kotlinx.serialization.json.JsonPrimitive("dept-1")) }
                putJsonArray("roleKeys") { add(kotlinx.serialization.json.JsonPrimitive("eng")) }
            }
        assertEquals(listOf("alice"), channels.resolve(ctxOf(), viaOrg, emptyList(), StepOp.REPLACE).map { it.username })
    }

    private class FakeRosterView(
        val byRosterKey: Map<String, dev.yidafu.kortex.dispatch.api.DutySequenceView?>,
        val byRegionChain: Map<String, dev.yidafu.kortex.dispatch.api.DutySequenceView?>,
        val onDutySet: Set<String>,
    ) : dev.yidafu.kortex.dispatch.api.RosterViewApi {
        override fun onDuty(
            moment: kotlinx.datetime.Instant,
            usernames: Collection<String>,
            slotCodes: Set<String>,
        ): Set<String> = usernames.filterTo(mutableSetOf()) { it in onDutySet }

        override fun dutySequence(
            moment: kotlinx.datetime.Instant,
            rosterKey: String?,
            orgKey: String?,
            regionChain: List<String>,
        ): dev.yidafu.kortex.dispatch.api.DutySequenceView? =
            rosterKey?.let { byRosterKey[it] }
                ?: regionChain.firstNotNullOfOrNull { byRegionChain[it] }

        override fun dateType(date: kotlinx.datetime.LocalDate): dev.yidafu.kortex.dispatch.api.DateType =
            dev.yidafu.kortex.dispatch.api.DateType.WORKDAY

        override fun slotType(moment: kotlinx.datetime.Instant): dev.yidafu.kortex.dispatch.api.SlotType =
            dev.yidafu.kortex.dispatch.api.SlotType.WORK_SLOT
    }

    private class RegionChainMatcher : dev.yidafu.kortex.dispatch.geo.core.GeoMatcher {
        override fun match(
            adminCode: String?,
            coordinate: GeoPoint?,
            geoListKeys: List<String>?,
        ): dev.yidafu.kortex.dispatch.geo.core.RegionMatch? =
            coordinate?.let {
                dev.yidafu.kortex.dispatch.geo.core
                    .RegionMatch("r-grid", "l", "GRID", "CUSTOM", null, 0)
            }

        override fun matchByAdminCode(
            adminCode: String,
            geoListKeys: List<String>?,
        ): dev.yidafu.kortex.dispatch.geo.core.RegionMatch? = null

        override fun ancestorChain(regionKey: String): List<dev.yidafu.kortex.dispatch.geo.domain.table.GeoRegionRow> =
            listOf(
                dev.yidafu.kortex.dispatch.geo.domain.table.GeoRegionRow(
                    id = 1,
                    regionKey = regionKey,
                    listKey = "l",
                    name = regionKey,
                    regionType = dev.yidafu.kortex.dispatch.geo.domain.table.RegionType.GRID,
                    level = dev.yidafu.kortex.dispatch.geo.domain.table.RegionLevel.CUSTOM,
                    adminCode = null,
                    parentKey = null,
                    geojson = null,
                    radiusMeter = null,
                    coordSystem = "GCJ02",
                    priority = 0,
                    effectiveFrom = null,
                    effectiveTo = null,
                    status = "ENABLED",
                    versionNo = 1,
                ),
            )

        override fun nearestAncestorOfType(
            regionKey: String,
            regionType: String,
        ): dev.yidafu.kortex.dispatch.geo.domain.table.GeoRegionRow? = null
    }

    private fun slot(
        kind: String,
        seq: Int,
        username: String,
    ): dev.yidafu.kortex.dispatch.api.DutySlot =
        dev.yidafu.kortex.dispatch.api
            .DutySlot(kind, seq, username)

    @Test
    fun `ROSTER_DUTY 直取有序与在班收窄与区域链上溯`() {
        val sequence =
            dev.yidafu.kortex.dispatch.api.DutySequenceView(
                rosterKey = "rk",
                slots =
                    listOf(
                        slot("BACKUP", 1, "bob"),
                        slot("LEADER", 2, "alice"),
                        slot("PRIMARY", 1, "carol"),
                        slot("PRIMARY", 1, "alice"),
                    ),
            )
        val rosterView =
            FakeRosterView(
                byRosterKey = mapOf("rk" to sequence),
                byRegionChain = mapOf("r-grid" to sequence),
                onDutySet = setOf("alice", "carol"),
            )
        val dispatcher = RosterDutyDispatcher(providerOf(rosterView), RegionChainMatcher())
        val withMoment = mapOf("kx:dispatchTime" to kotlinx.serialization.json.JsonPrimitive("2026-11-16T10:00:00Z"))
        val config = buildJsonObject { put("rosterKey", "rk") }
        // 生成：LEADER→PRIMARY(seq)→BACKUP + distinct
        assertEquals(
            listOf("alice", "carol", "bob"),
            dispatcher.resolve(ctxOf(kx = withMoment), config, emptyList(), StepOp.REPLACE).map { it.username },
        )
        // 收窄：在班者保序保留
        assertEquals(
            listOf("alice", "carol"),
            dispatcher.resolve(ctxOf(kx = withMoment), config, listOf(ScoredTarget("bob")), StepOp.INTERSECT).map { it.username },
        )
        // 区域链上溯（无 rosterKey，坐标命中）
        assertEquals(
            listOf("alice", "carol", "bob"),
            dispatcher
                .resolve(
                    DispatchStepContext(role = DispatchRole.HANDLER, kx = withMoment, coordinate = GeoPoint(1.0, 1.0)),
                    null,
                    emptyList(),
                    StepOp.REPLACE,
                ).map { it.username },
        )
        // 全不在班 → 空集；无安排（键缺）→ 空；坏时刻文本 → 当前时刻兜底
        val allOff = FakeRosterView(mapOf("rk" to sequence), emptyMap(), emptySet())
        assertTrue(
            RosterDutyDispatcher(providerOf(allOff), RegionChainMatcher())
                .resolve(ctxOf(kx = withMoment), config, listOf(ScoredTarget("bob")), StepOp.INTERSECT)
                .isEmpty(),
        )
        assertTrue(
            RosterDutyDispatcher(providerOf(FakeRosterView(emptyMap(), emptyMap(), emptySet())), RegionChainMatcher())
                .resolve(ctxOf(kx = withMoment), config, emptyList(), StepOp.REPLACE)
                .isEmpty(),
        )
        assertTrue(
            RosterDutyDispatcher(providerOf(rosterView), RegionChainMatcher())
                .resolve(
                    ctxOf(kx = mapOf("kx:dispatchTime" to kotlinx.serialization.json.JsonPrimitive("bad-instant"))),
                    config,
                    emptyList(),
                    StepOp.REPLACE,
                ).isNotEmpty(),
        )
    }

    @Test
    fun `EXPRESSION 余臂 orgKeys roleKeys snake 与异常回落`() {
        val evaluator =
            dev.yidafu.kortex.dispatch.infra.ScriptExpressionEvaluator(
                dev.yidafu.kortex.script.BoundScriptEvaluator(
                    dev.yidafu.kortex.script.ScriptFunctionRegistry(
                        dev.yidafu.kortex.common.spi.SpiRegistry(
                            dev.yidafu.kortex.common.spi
                                .PluginStateSource { true },
                        ),
                        emptyList(),
                    ),
                ),
            )
        val dispatcher = ExpressionDispatcher(evaluator, workforce, workforce)
        // 组织路由展开（snake 键）+ 角色路由 + 非对象条目跳过 + when 异常/非布尔不命中
        val routes =
            buildJsonObject {
                putJsonArray("routes") {
                    add(kotlinx.serialization.json.JsonPrimitive("not-an-object")) // 非对象条目跳过
                    add(
                        buildJsonObject {
                            put("when", "function evaluate(ctx){ throw new Error('x'); }")
                            put("usernames", kotlinx.serialization.json.JsonPrimitive("carol"))
                        },
                    )
                    add(
                        buildJsonObject {
                            put("when", "function evaluate(ctx){ return 'truthy-string'; }") // 非 Boolean 不命中
                            put("usernames", kotlinx.serialization.json.JsonPrimitive("carol"))
                        },
                    )
                    add(
                        buildJsonObject {
                            put("org_keys", kotlinx.serialization.json.JsonPrimitive("dept-1"))
                            put("roleKeys", kotlinx.serialization.json.JsonPrimitive("eng"))
                        },
                    )
                }
            }
        assertEquals(
            setOf("alice", "bob"),
            dispatcher.resolve(ctxOf(), routes, emptyList(), StepOp.REPLACE).map { it.username }.toSet(),
        )
        // routes 空数组 + expression 未声明 → 原样；INTERSECT + 直配 → 原样；空串产出 → 空结果
        val emptyRoutes = buildJsonObject { putJsonArray("routes") { } }
        assertEquals(listOf("x"), dispatcher.resolve(ctxOf(), emptyRoutes, listOf(ScoredTarget("x")), StepOp.REPLACE).map { it.username })
        val direct = buildJsonObject { put("expression", "function evaluate(ctx){ return ''; }") }
        assertTrue(dispatcher.resolve(ctxOf(), direct, emptyList(), StepOp.REPLACE).isEmpty())
        assertEquals(listOf("y"), dispatcher.resolve(ctxOf(), direct, listOf(ScoredTarget("y")), StepOp.INTERSECT).map { it.username })
    }

    @Test
    fun `双通道取参投影与标量回落矩阵`() {
        // 投影布尔/整数/小数 + config 数值 content 兜底 + snake 键
        val ctxBool = ctxOf(ruleInputs = mapOf("flag" to kotlinx.serialization.json.JsonPrimitive(true)))
        assertTrue(dualBoolean(null, ctxBool, "flag", false))
        assertTrue(!dualBoolean(null, ctxOf(), "flag", false))
        val ctxInt = ctxOf(ruleInputs = mapOf("n" to kotlinx.serialization.json.JsonPrimitive(7)))
        assertEquals(7, dualInt(null, ctxInt, "n"))
        assertEquals(2, dualInt(buildJsonObject { put("snake_case_n", "2") }, ctxOf(), "snakeCaseN"))
        val ctxDouble = ctxOf(ruleInputs = mapOf("ratio" to kotlinx.serialization.json.JsonPrimitive(1.5)))
        assertEquals(1.5, dualDouble(null, ctxDouble, "ratio"))
        // 投影单值 CSV 切分
        assertEquals(
            listOf("a", "b"),
            dualStrings(null, ctxOf(ruleInputs = mapOf("keys" to kotlinx.serialization.json.JsonPrimitive("a, b"))), "keys"),
        )
        // config 数组（snake）+ 投影回落数组
        assertEquals(
            listOf("x", "y"),
            dualStrings(
                buildJsonObject {
                    putJsonArray("some_keys") {
                        add(kotlinx.serialization.json.JsonPrimitive("x"))
                        add(kotlinx.serialization.json.JsonPrimitive("y"))
                    }
                },
                ctxOf(),
                "someKeys",
            ),
        )
        // 非字符串标量 content 兜底（数值键取 content）；数组形态弃取
        assertEquals("3", configString(buildJsonObject { put("num", 3) }, "num"))
        assertEquals(null, configString(buildJsonObject { putJsonArray("arr") { } }, "arr"))
    }

    @Test
    fun `stringList 节点类型宽容矩阵与 CSV 清洗`() {
        // 缺键 / 数值原语 / 对象形态 → 空
        assertTrue(buildJsonObject { }.stringList("absent").isEmpty())
        assertTrue(buildJsonObject { put("n", 3) }.stringList("n").isEmpty())
        assertTrue(buildJsonObject { put("o", buildJsonObject { }) }.stringList("o").isEmpty())
        // 数组：空白元素滤除
        assertEquals(
            listOf("a"),
            buildJsonObject {
                putJsonArray("k") {
                    add(kotlinx.serialization.json.JsonPrimitive("a"))
                    add(kotlinx.serialization.json.JsonPrimitive(" "))
                }
            }.stringList("k"),
        )
        // 文本 CSV：尾空段清洗
        assertEquals(listOf("a", "b"), buildJsonObject { put("k", "a, b,") }.stringList("k"))
        // 投影回落数值数组元素取 content
        assertEquals(
            listOf("x"),
            dualStrings(
                buildJsonObject {
                    putJsonArray("keys") { add(kotlinx.serialization.json.JsonPrimitive("x")) }
                },
                ctxOf(),
                "keys",
            ),
        )
    }

    @Test
    fun `上溯环防发散与 variables 上下文取值`() {
        // 组织环 a↔b：32 层防环上限 → null（循环耗尽臂）
        workforce.orgs["cyc-a"] =
            OrgUnitView("cyc-a", "环A", OrgType.DEPT, parentKey = "cyc-b", status = OrgStatus.ENABLED, leaderUsername = null)
        workforce.orgs["cyc-b"] =
            OrgUnitView("cyc-b", "环B", OrgType.DEPT, parentKey = "cyc-a", status = OrgStatus.ENABLED, leaderUsername = null)
        workforce.profiles["cyc"] = PersonProfileView("cyc", status = PersonStatus.ACTIVE, primaryOrgKey = "cyc-a")
        assertEquals(null, superior.resolveSuperior("cyc"))
        // variables 通道 + 非原语投影（数组值 toString 进变量面）
        val evaluator =
            dev.yidafu.kortex.dispatch.infra.ScriptExpressionEvaluator(
                dev.yidafu.kortex.script.BoundScriptEvaluator(
                    dev.yidafu.kortex.script.ScriptFunctionRegistry(
                        dev.yidafu.kortex.common.spi.SpiRegistry(
                            dev.yidafu.kortex.common.spi
                                .PluginStateSource { true },
                        ),
                        emptyList(),
                    ),
                ),
            )
        val dispatcher = ExpressionDispatcher(evaluator, workforce, workforce)
        val ctx =
            DispatchStepContext(
                role = DispatchRole.HANDLER,
                ruleInputs = mapOf("arr" to kotlinx.serialization.json.buildJsonArray { add(kotlinx.serialization.json.JsonPrimitive(1)) }),
                variables = mapOf("who" to kotlinx.serialization.json.JsonPrimitive("bob")),
            )
        val viaVars = buildJsonObject { put("expression", "function evaluate(ctx){ return ctx.who; }") }
        assertEquals(listOf("bob"), dispatcher.resolve(ctx, viaVars, emptyList(), StepOp.REPLACE).map { it.username })
    }

    @Test
    fun `上溯根与目标展开余臂`() {
        assertEquals(null, superior.resolveSuperior("boss")) // 公司根无上级 → 空（parent null 臂）
        workforce.orgs["bare"] =
            OrgUnitView("bare", "无负责人", OrgType.DEPT, parentKey = "company", status = OrgStatus.ENABLED, leaderUsername = null)
        workforce.orgs["resigned-lead"] =
            OrgUnitView("resigned-lead", "离职负责人", OrgType.DEPT, parentKey = "company", status = OrgStatus.ENABLED, leaderUsername = "dave")
        assertTrue(expander.expand("ORG", "bare", DispatchRole.REVIEWER).isEmpty()) // 负责人未配置
        assertTrue(expander.expand("ORG", "resigned-lead", DispatchRole.REVIEWER).isEmpty()) // 负责人离职
        assertTrue(expander.expand("ORG", "ghost-org", DispatchRole.HANDLER).isEmpty()) // 组织不存在
        assertEquals(listOf("carol"), expander.expand("CREW", "crew-1", DispatchRole.HANDLER)) // 班组成员
        assertEquals(listOf("bob"), expander.expand("CREW", "crew-1", DispatchRole.REVIEWER)) // 班组负责人
    }

    @Test
    fun `SKILL 角色通道域与 ORG 限定缺组织与 INITIATOR_SUPERIOR 无上级`() {
        // SKILL 候选域经 roleKeys 展开（orgKeys 空数组）
        val skill = SkillDispatcher(workforce, workforce)
        val roleOnly =
            buildJsonObject {
                putJsonArray("skillKeys") { add(kotlinx.serialization.json.JsonPrimitive("weld")) }
                putJsonArray("orgKeys") { }
                putJsonArray("roleKeys") { add(kotlinx.serialization.json.JsonPrimitive("eng")) }
            }
        assertEquals(listOf("alice"), skill.resolve(ctxOf(), roleOnly, emptyList(), StepOp.REPLACE).map { it.username })
        // ORG 收窄限定组织不存在 → 原样
        val org = OrgDispatcher(workforce, expander, workforce)
        val ghost = buildJsonObject { putJsonArray("orgKeys") { add(kotlinx.serialization.json.JsonPrimitive("ghost")) } }
        assertEquals(listOf("z"), org.resolve(ctxOf(), ghost, listOf(ScoredTarget("z")), StepOp.INTERSECT).map { it.username })
        // INITIATOR_SUPERIOR 上级缺位（initiator = 公司根 boss 自批无上级）→ 空
        val initSup = InitiatorSuperiorDispatcher(superior)
        val bossCtx =
            DispatchStepContext(
                role = DispatchRole.HANDLER,
                kx =
                    mapOf(
                        "kx:initiator" to kotlinx.serialization.json.JsonPrimitive("boss"),
                    ),
            )
        assertTrue(initSup.resolve(bossCtx, null, emptyList(), StepOp.REPLACE).isEmpty())
    }

    // ---------------------------------------------------------------- 覆盖批4：变量类型面/GeoJSON 余臂/双通道余臂/容量余臂

    @Test
    fun `EXPRESSION 变量全类型投影`() {
        val evaluator =
            dev.yidafu.kortex.dispatch.infra.ScriptExpressionEvaluator(
                dev.yidafu.kortex.script.BoundScriptEvaluator(
                    dev.yidafu.kortex.script.ScriptFunctionRegistry(
                        dev.yidafu.kortex.common.spi.SpiRegistry(
                            dev.yidafu.kortex.common.spi
                                .PluginStateSource { true },
                        ),
                        emptyList(),
                    ),
                ),
            )
        val dispatcher = ExpressionDispatcher(evaluator, workforce, workforce)
        val ctx =
            DispatchStepContext(
                role = DispatchRole.HANDLER,
                variables =
                    mapOf(
                        "s" to kotlinx.serialization.json.JsonPrimitive("bob"),
                        "bTrue" to kotlinx.serialization.json.JsonPrimitive(true),
                        "bFalse" to kotlinx.serialization.json.JsonPrimitive(false),
                        "num" to kotlinx.serialization.json.JsonPrimitive(1.5),
                        "raw" to kotlinx.serialization.json.JsonPrimitive("42"),
                        "arr" to kotlinx.serialization.json.buildJsonArray { add(kotlinx.serialization.json.JsonPrimitive(1)) },
                    ),
            )
        val direct = buildJsonObject { put("expression", "function evaluate(ctx){ return ctx.s; }") }
        assertEquals(listOf("bob"), dispatcher.resolve(ctx, direct, emptyList(), StepOp.REPLACE).map { it.username })
        // 全类型变量已在 variablesOf 构面期统一转储（primitiveValue 各臂）
    }

    @Test
    fun `CAPACITY 未知模式回落与空池并列组`() {
        val base = ToggleConfigSource(enabled = true, maxInFlight = 2, exempt = true)
        // 未知模式字符串 → LEAST 回落
        val ghostMode =
            buildJsonObject {
                putJsonArray("usernames") {
                    add(kotlinx.serialization.json.JsonPrimitive("alice"))
                    add(kotlinx.serialization.json.JsonPrimitive("bob"))
                }
                put("mode", "GHOST")
            }
        val ghost = capacityDispatcher(FakeWorkload(mapOf("alice" to 0, "bob" to 1)), base)
        assertEquals(listOf("alice"), ghost.resolve(ctxOf(), ghostMode, emptyList(), StepOp.REPLACE).map { it.username })
        // 空候选池 + 非空快照 → 空并列组（minGroup 空表臂）
        val emptyPool = capacityDispatcher(FakeWorkload(mapOf("alice" to 1)), base)
        assertTrue(emptyPool.resolve(ctxOf(), buildJsonObject { put("capacityLimit", "2") }, emptyList(), StepOp.REPLACE).isEmpty())
    }

    @Test
    fun `双通道与 stringList 零值面`() {
        // JsonNull：primitiveContent null / stringList 空 / dualStrings 投影空
        assertEquals(
            null,
            kotlinx.serialization.json.JsonNull
                .primitiveContent(),
        )
        assertTrue(buildJsonObject { put("k", kotlinx.serialization.json.JsonNull) }.stringList("k").isEmpty())
        assertTrue(dualStrings(null, ctxOf(ruleInputs = mapOf("k" to kotlinx.serialization.json.JsonNull)), "k").isEmpty())
        // 数组内非字符串元素跳过（数值/Null 元素）+ 内嵌对象元素（as? JsonPrimitive false 臂）
        assertEquals(
            listOf("a"),
            buildJsonObject {
                putJsonArray("k") {
                    add(kotlinx.serialization.json.JsonPrimitive("a"))
                    add(kotlinx.serialization.json.JsonPrimitive(3))
                    add(kotlinx.serialization.json.JsonNull)
                }
            }.stringList("k"),
        )
        assertEquals(
            listOf("a"),
            buildJsonObject {
                putJsonArray("k") {
                    add(kotlinx.serialization.json.JsonPrimitive("a"))
                    add(buildJsonObject { })
                }
            }.stringList("k"),
        )
        // 布尔原语 content 通道（booleanOrNull != null true 臂）
        assertEquals(
            "true",
            kotlinx.serialization.json
                .JsonPrimitive(true)
                .primitiveContent(),
        )
    }

    @Test
    fun `ROSTER_DUTY 非原语时刻与 SKILL CREW 收窄余臂`() {
        val roster =
            RosterDutyDispatcher(
                providerOf(
                    FakeRosterView(
                        mapOf(
                            "rk" to
                                dev.yidafu.kortex.dispatch.api
                                    .DutySequenceView("rk", listOf(slot("PRIMARY", 1, "alice"))),
                        ),
                        emptyMap(),
                        emptySet(),
                    ),
                ),
                RegionChainMatcher(),
            )
        // 非原语 kx:dispatchTime（JsonNull）→ parse 失败回落当前时刻
        val nullMoment = mapOf("kx:dispatchTime" to kotlinx.serialization.json.JsonNull)
        assertEquals(
            listOf("alice"),
            roster
                .resolve(
                    ctxOf(kx = nullMoment),
                    buildJsonObject {
                        put("rosterKey", "rk")
                    },
                    emptyList(),
                    StepOp.REPLACE,
                ).map { it.username },
        )
        // SKILL 收窄：画像缺位候选滤除
        val skill = SkillDispatcher(workforce, workforce)
        val skillKeys = buildJsonObject { putJsonArray("skillKeys") { add(kotlinx.serialization.json.JsonPrimitive("weld")) } }
        assertEquals(
            listOf(
                "alice",
            ),
            skill.resolve(ctxOf(), skillKeys, listOf(ScoredTarget("alice"), ScoredTarget("ghost")), StepOp.INTERSECT).map {
                it.username
            },
        )
        // CREW 收窄：无声明原样 + 树内收窄
        val crew = CrewDispatcher(workforce, expander)
        assertTrue(crew.resolve(ctxOf(), null, listOf(ScoredTarget("z")), StepOp.INTERSECT).isEmpty()) // INTERSECT 白名单空 = 恒空
        val inTree2 =
            buildJsonObject {
                putJsonArray("crewKeys") { add(kotlinx.serialization.json.JsonPrimitive("crew-1")) }
                putJsonArray("crewTreeKeys") { add(kotlinx.serialization.json.JsonPrimitive("tree-a")) }
            }
        assertEquals(
            listOf(
                "carol",
            ),
            crew.resolve(ctxOf(), inTree2, listOf(ScoredTarget("bob"), ScoredTarget("carol")), StepOp.INTERSECT).map {
                it.username
            },
        )
    }

    @Test
    fun `TargetExpander PERSON 主管形`() {
        assertEquals(listOf("carol"), expander.expand("PERSON", "carol", DispatchRole.REVIEWER)) // 人员目标主管面 = 本人
        assertEquals(listOf("x"), expander.expand("PERSON", "x", DispatchRole.CC)) // CC 形
    }

    // ---------------------------------------------------------------- 强开批：余臂补测（重构后行为锁定）

    private fun noopTx() =
        dev.yidafu.kortex.dispatch.infra.DispatchTransactions(
            object : org.springframework.transaction.PlatformTransactionManager {
                override fun getTransaction(definition: org.springframework.transaction.TransactionDefinition?) =
                    org.springframework.transaction.support
                        .SimpleTransactionStatus()

                override fun commit(status: org.springframework.transaction.TransactionStatus) = Unit

                override fun rollback(status: org.springframework.transaction.TransactionStatus) = Unit
            },
        )

    private fun expressionDispatcher(): ExpressionDispatcher =
        ExpressionDispatcher(
            dev.yidafu.kortex.dispatch.infra.ScriptExpressionEvaluator(
                dev.yidafu.kortex.script.BoundScriptEvaluator(
                    dev.yidafu.kortex.script.ScriptFunctionRegistry(
                        dev.yidafu.kortex.common.spi.SpiRegistry(
                            dev.yidafu.kortex.common.spi
                                .PluginStateSource { true },
                        ),
                        emptyList(),
                    ),
                ),
            ),
            workforce,
            workforce,
        )

    /** 可编程 geo fake：直配键链 + 区划码命中 + 坐标命中三通道注入 */
    private class KeyedGeoMatcher(
        private val chainByKey: Map<String, List<dev.yidafu.kortex.dispatch.geo.domain.table.GeoRegionRow>> =
            emptyMap(),
        private val adminCodeHit: dev.yidafu.kortex.dispatch.geo.core.RegionMatch? = null,
        private val coordinateHit: dev.yidafu.kortex.dispatch.geo.core.RegionMatch? = null,
    ) : dev.yidafu.kortex.dispatch.geo.core.GeoMatcher {
        override fun match(
            adminCode: String?,
            coordinate: GeoPoint?,
            geoListKeys: List<String>?,
        ): dev.yidafu.kortex.dispatch.geo.core.RegionMatch? =
            if (adminCode != null) adminCodeHit else coordinate?.let { coordinateHit } // 区划码优先、坐标回落（同生产序）

        override fun matchByAdminCode(
            adminCode: String,
            geoListKeys: List<String>?,
        ): dev.yidafu.kortex.dispatch.geo.core.RegionMatch? = adminCodeHit

        override fun ancestorChain(regionKey: String): List<dev.yidafu.kortex.dispatch.geo.domain.table.GeoRegionRow> =
            chainByKey[regionKey].orEmpty()

        override fun nearestAncestorOfType(
            regionKey: String,
            regionType: String,
        ): dev.yidafu.kortex.dispatch.geo.domain.table.GeoRegionRow? = null
    }

    private fun gridRow(
        key: String,
        type: dev.yidafu.kortex.dispatch.geo.domain.table.RegionType,
        code: String?,
    ): dev.yidafu.kortex.dispatch.geo.domain.table.GeoRegionRow =
        dev.yidafu.kortex.dispatch.geo.domain.table.GeoRegionRow(
            id = 1,
            regionKey = key,
            listKey = "l",
            name = key,
            regionType = type,
            level = dev.yidafu.kortex.dispatch.geo.domain.table.RegionLevel.CUSTOM,
            adminCode = code,
            parentKey = null,
            geojson = null,
            radiusMeter = null,
            coordSystem = "GCJ02",
            priority = 0,
            effectiveFrom = null,
            effectiveTo = null,
            status = "ENABLED",
            versionNo = 1,
        )

    @Test
    fun `SKILL 生成域画像缺位滤除与 ROLE ORG 收窄画像缺位`() {
        workforce.ghostMembers.add("sneak")
        // SKILL 生成：域展开命中 sneak 但画像缺位 → 滤除（profile null 短路臂）
        val skill = SkillDispatcher(workforce, workforce)
        val skillConfig =
            buildJsonObject {
                putJsonArray("skillKeys") { add(kotlinx.serialization.json.JsonPrimitive("weld")) }
                putJsonArray("orgKeys") { add(kotlinx.serialization.json.JsonPrimitive("dept-1")) }
            }
        assertEquals(listOf("alice"), skill.resolve(ctxOf(), skillConfig, emptyList(), StepOp.REPLACE).map { it.username })
        // ROLE 收窄：画像缺位候选滤除
        val role = RoleDispatcher(workforce)
        val roleConfig = buildJsonObject { putJsonArray("roleKeys") { add(kotlinx.serialization.json.JsonPrimitive("eng")) } }
        assertEquals(
            listOf("alice"),
            role.resolve(ctxOf(), roleConfig, listOf(ScoredTarget("alice"), ScoredTarget("ghost-x")), StepOp.INTERSECT).map { it.username },
        )
        // ORG 收窄：画像缺位候选滤除（primaryOrgKey 缺 → not in subtree）
        val org = OrgDispatcher(workforce, expander, workforce)
        val orgConfig = buildJsonObject { putJsonArray("orgKeys") { add(kotlinx.serialization.json.JsonPrimitive("dept-1")) } }
        assertEquals(
            listOf("alice"),
            org.resolve(ctxOf(), orgConfig, listOf(ScoredTarget("alice"), ScoredTarget("ghost-x")), StepOp.INTERSECT).map { it.username },
        )
    }

    @Test
    fun `CREW 树内停用班组滤除与 OrgSuperiorResolver 空串主属`() {
        // 树内停用班组：fake 回全量 → 主代码 ENABLED 滤除臂 → ∩ 后空
        workforce.crewTreeDisabledVisible = true
        val dispatcher = CrewDispatcher(workforce, expander)
        val offCrew =
            buildJsonObject {
                putJsonArray("crewKeys") { add(kotlinx.serialization.json.JsonPrimitive("crew-off")) }
                putJsonArray("crewTreeKeys") { add(kotlinx.serialization.json.JsonPrimitive("tree-a")) }
            }
        assertTrue(dispatcher.resolve(ctxOf(), offCrew, emptyList(), StepOp.REPLACE).isEmpty())
        workforce.crewTreeDisabledVisible = false
        // 主属组织空串 = 缺位（isNullOrEmpty true 臂）
        workforce.profiles["empty-org"] = PersonProfileView("empty-org", status = PersonStatus.ACTIVE, primaryOrgKey = "")
        assertEquals(null, superior.resolveSuperior("empty-org"))
        // 主管画像缺位（REVIEWER 展开负责人无画像 → 空）
        workforce.orgs["ghost-lead"] =
            OrgUnitView("ghost-lead", "幽灵负责人", OrgType.DEPT, parentKey = null, status = OrgStatus.ENABLED, leaderUsername = "ghost-x")
        assertTrue(expander.expand("ORG", "ghost-lead", DispatchRole.REVIEWER).isEmpty())
    }

    @Test
    fun `INITIATOR_SUPERIOR 非字符串主体缺位`() {
        val dispatcher = InitiatorSuperiorDispatcher(superior)
        val ctx =
            DispatchStepContext(
                role = DispatchRole.HANDLER,
                kx = mapOf("kx:initiator" to kotlinx.serialization.json.JsonPrimitive(7)),
            )
        assertTrue(dispatcher.resolve(ctx, null, emptyList(), StepOp.REPLACE).isEmpty()) // 非字符串原语 → 缺位
    }

    @Test
    fun `EXPRESSION when 非字符串常真与 camel org 路由与 JsonNull 变量`() {
        val dispatcher = expressionDispatcher()
        // 非字符串原语 when = 常真臂（首条命中即短路）
        val truthyWhen =
            buildJsonObject {
                putJsonArray("routes") {
                    add(
                        buildJsonObject {
                            put("when", true)
                            put("usernames", kotlinx.serialization.json.JsonPrimitive("bob"))
                        },
                    )
                }
            }
        assertEquals(listOf("bob"), dispatcher.resolve(ctxOf(), truthyWhen, emptyList(), StepOp.REPLACE).map { it.username })
        // camel orgKeys 路由展开（ifEmpty 非空臂——不回落 snake 键）
        val camelOrg =
            buildJsonObject {
                putJsonArray("routes") {
                    add(buildJsonObject { put("orgKeys", kotlinx.serialization.json.JsonPrimitive("dept-1")) })
                }
            }
        assertEquals(
            setOf("alice", "bob"),
            dispatcher.resolve(ctxOf(), camelOrg, emptyList(), StepOp.REPLACE).map { it.username }.toSet(),
        )
        // JsonNull 变量 → content "null" 字符串通道（非数值非布尔原语兜底臂）
        val ctxNull =
            DispatchStepContext(
                role = DispatchRole.HANDLER,
                ruleInputs = mapOf("ghost" to kotlinx.serialization.json.JsonNull),
            )
        assertEquals(
            listOf("null"),
            dispatcher.resolve(ctxNull, buildJsonObject { put("expression", "ghost") }, emptyList(), StepOp.REPLACE).map { it.username },
        )
    }

    @Test
    fun `CAPACITY 快照缺位与全无快照收窄原样`() {
        val pool = buildJsonObject { putJsonArray("usernames") { add(kotlinx.serialization.json.JsonPrimitive("alice")) } }
        val noSnapshot = capacityDispatcher(null, ToggleConfigSource(enabled = true, maxInFlight = 2, exempt = true))
        assertEquals(
            listOf("bob"),
            noSnapshot.resolve(ctxOf(), pool, listOf(ScoredTarget("bob")), StepOp.INTERSECT).map { it.username },
        )
        val emptyCounts = capacityDispatcher(FakeWorkload(emptyMap()), ToggleConfigSource(enabled = true, maxInFlight = 2, exempt = true))
        assertEquals(
            listOf("bob"),
            emptyCounts.resolve(ctxOf(), pool, listOf(ScoredTarget("bob")), StepOp.INTERSECT).map { it.username },
        )
    }

    @Test
    fun `GRID 直配缺行键回落与空匹配域原样`() {
        val dispatcher =
            GridDispatcher(
                KeyedGeoMatcher(),
                dev.yidafu.kortex.dispatch.geo.domain.repository
                    .RegionOrgMappingRepository(),
                expander,
                noopTx(),
            )
        // 直配键链空（未知键）→ 回落后续通道（无码无坐标 → 原样）
        val ghostKey = buildJsonObject { put("regionKey", "ghost-key") }
        assertEquals(listOf("x"), dispatcher.resolve(ctxOf(), ghostKey, listOf(ScoredTarget("x")), StepOp.REPLACE).map { it.username })
        // 匹配域两通道皆空 → ifEmpty null 臂 + 无码无坐标原样
        assertEquals(listOf("y"), dispatcher.resolve(ctxOf(), null, listOf(ScoredTarget("y")), StepOp.REPLACE).map { it.username })
    }

    @Test
    fun `ROSTER_DUTY 匹配域透传与链上无班与空槽位序`() {
        // kx:dispatchTime 非原语形态（JsonObject）→ as? false → 当前时刻兜底（slots 正常解析）
        val nonPrimitiveMoment =
            RosterDutyDispatcher(
                providerOf(
                    FakeRosterView(
                        mapOf(
                            "rk" to
                                dev.yidafu.kortex.dispatch.api
                                    .DutySequenceView("rk", listOf(slot("PRIMARY", 1, "alice"))),
                        ),
                        emptyMap(),
                        emptySet(),
                    ),
                ),
                RegionChainMatcher(),
            )
        assertEquals(
            listOf("alice"),
            nonPrimitiveMoment
                .resolve(
                    ctxOf(kx = mapOf("kx:dispatchTime" to buildJsonObject { })),
                    buildJsonObject { put("rosterKey", "rk") },
                    emptyList(),
                    StepOp.REPLACE,
                ).map { it.username },
        )
        // geoListKeys 非空透传臂（坐标命中链 → byRegionChain 缺行 → 空结果）
        val missChain =
            RosterDutyDispatcher(
                providerOf(FakeRosterView(emptyMap(), emptyMap(), emptySet())),
                RegionChainMatcher(),
            )
        assertTrue(
            missChain
                .resolve(
                    DispatchStepContext(
                        role = DispatchRole.HANDLER,
                        kx = mapOf("kx:dispatchTime" to kotlinx.serialization.json.JsonPrimitive("2026-11-16T10:00:00Z")),
                        coordinate = GeoPoint(1.0, 1.0),
                        geoListKeys = listOf("l"),
                    ),
                    null,
                    emptyList(),
                    StepOp.REPLACE,
                ).isEmpty(),
        )
        // 空槽位序 → 空结果（slots isEmpty 臂）
        val emptySlots =
            RosterDutyDispatcher(
                providerOf(
                    FakeRosterView(
                        mapOf(
                            "rk" to
                                dev.yidafu.kortex.dispatch.api
                                    .DutySequenceView("rk", emptyList()),
                        ),
                        emptyMap(),
                        emptySet(),
                    ),
                ),
                RegionChainMatcher(),
            )
        assertTrue(
            emptySlots
                .resolve(
                    ctxOf(kx = mapOf("kx:dispatchTime" to kotlinx.serialization.json.JsonPrimitive("2026-11-16T10:00:00Z"))),
                    buildJsonObject { put("rosterKey", "rk") },
                    emptyList(),
                    StepOp.REPLACE,
                ).isEmpty(),
        )
    }

    @Test
    fun `REGION_MAPPING 投影区划码通道与 covers 双向前缀与链上无码`() {
        val hitRow = gridRow("r-hit", dev.yidafu.kortex.dispatch.geo.domain.table.RegionType.GRID, "440300")
        val nocodeRow = gridRow("r-nocode", dev.yidafu.kortex.dispatch.geo.domain.table.RegionType.GRID, null)
        val coarseRow = gridRow("r-coarse", dev.yidafu.kortex.dispatch.geo.domain.table.RegionType.GRID, "44")
        val fineRow = gridRow("r-fine", dev.yidafu.kortex.dispatch.geo.domain.table.RegionType.GRID, "44030099")
        val matcher =
            KeyedGeoMatcher(
                chainByKey =
                    mapOf(
                        "r-hit" to listOf(hitRow),
                        "r-nocode" to listOf(nocodeRow),
                        "r-coarse" to listOf(coarseRow),
                        "r-fine" to listOf(fineRow),
                    ),
                adminCodeHit =
                    dev.yidafu.kortex.dispatch.geo.core
                        .RegionMatch("r-hit", "l", "GRID", "CUSTOM", "440300", 0),
            )
        val dispatcher =
            RegionMappingDispatcher(
                matcher,
                dev.yidafu.kortex.dispatch.geo.domain.repository
                    .RegionOrgMappingRepository(),
                expander,
                workforce,
                noopTx(),
            )
        workforce.profiles["svc-nocode"] =
            PersonProfileView("svc-nocode", status = PersonStatus.ACTIVE, primaryOrgKey = "dept-1", serviceRegionKeys = listOf("r-nocode"))
        workforce.profiles["svc-coarse"] =
            PersonProfileView("svc-coarse", status = PersonStatus.ACTIVE, primaryOrgKey = "dept-1", serviceRegionKeys = listOf("r-coarse"))
        workforce.profiles["svc-fine"] =
            PersonProfileView("svc-fine", status = PersonStatus.ACTIVE, primaryOrgKey = "dept-1", serviceRegionKeys = listOf("r-fine"))
        workforce.profiles["svc-unknown"] =
            PersonProfileView(
                "svc-unknown",
                status = PersonStatus.ACTIVE,
                primaryOrgKey = "dept-1",
                serviceRegionKeys = listOf("r-unknown"),
            )
        workforce.profiles["svc-unrelated"] =
            PersonProfileView(
                "svc-unrelated",
                status = PersonStatus.ACTIVE,
                primaryOrgKey = "dept-1",
                serviceRegionKeys = listOf("r-other"),
            )
        val otherRow = gridRow("r-other", dev.yidafu.kortex.dispatch.geo.domain.table.RegionType.GRID, "999")
        val hitMatcher =
            KeyedGeoMatcher(
                chainByKey =
                    mapOf(
                        "r-hit" to listOf(hitRow),
                        "r-nocode" to listOf(nocodeRow),
                        "r-coarse" to listOf(coarseRow),
                        "r-fine" to listOf(fineRow),
                        "r-other" to listOf(otherRow),
                        // r-unknown 链空（firstOrNull null 臂）
                    ),
                adminCodeHit =
                    dev.yidafu.kortex.dispatch.geo.core
                        .RegionMatch("r-hit", "l", "GRID", "CUSTOM", "440300", 0),
            )
        val narrowedDispatcher =
            RegionMappingDispatcher(
                hitMatcher,
                dev.yidafu.kortex.dispatch.geo.domain.repository
                    .RegionOrgMappingRepository(),
                expander,
                workforce,
                noopTx(),
            )
        // 投影通道：ruleInputs regionCode（config 缺位）→ 命中 → INTERSECT covers 收窄
        val ctx =
            DispatchStepContext(
                role = DispatchRole.HANDLER,
                ruleInputs = mapOf("regionCode" to kotlinx.serialization.json.JsonPrimitive("440300")),
            )
        val narrowed =
            narrowedDispatcher.resolve(
                ctx,
                null,
                listOf(
                    ScoredTarget("svc-nocode"),
                    ScoredTarget("svc-coarse"),
                    ScoredTarget("svc-fine"),
                    ScoredTarget("svc-unknown"),
                    ScoredTarget("svc-unrelated"),
                    ScoredTarget("ghost-x"),
                ),
                StepOp.INTERSECT,
            )
        // 链上无码滤除 + 粗粒度前缀包含保留 + 细粒度反向前缀保留 + 链空滤除 + 无关码滤除 + 画像缺位滤除
        assertEquals(setOf("svc-coarse", "svc-fine"), narrowed.map { it.username }.toSet())
        // 投影通道 JsonNull（非标量内容）→ adminCode null → 无码无坐标原样
        val nullCode =
            DispatchStepContext(
                role = DispatchRole.HANDLER,
                ruleInputs = mapOf("regionCode" to kotlinx.serialization.json.JsonNull),
            )
        assertEquals(listOf("z"), dispatcher.resolve(nullCode, null, listOf(ScoredTarget("z")), StepOp.REPLACE).map { it.username })
    }
}
