package dev.yidafu.kortex.dispatch.infra

import dev.yidafu.kortex.common.spi.PluginStateSource
import dev.yidafu.kortex.common.spi.SpiRegistry
import dev.yidafu.kortex.dispatch.api.ConditionNode
import dev.yidafu.kortex.dispatch.api.GeoPoint
import dev.yidafu.kortex.dispatch.config.domain.table.ConditionNodeCarrier
import dev.yidafu.kortex.dispatch.decision.domain.table.CandidateProfile
import dev.yidafu.kortex.dispatch.decision.domain.table.FilterRemovedTarget
import dev.yidafu.kortex.dispatch.decision.domain.table.FilterStepTrace
import dev.yidafu.kortex.dispatch.decision.domain.table.RuleHitTrace
import dev.yidafu.kortex.dispatch.decision.domain.table.StepHitTrace
import dev.yidafu.kortex.dispatch.decision.domain.table.WriteBackRecord
import dev.yidafu.kortex.dispatch.geo.domain.table.RegionLevel
import dev.yidafu.kortex.dispatch.geo.domain.table.RegionListType
import dev.yidafu.kortex.dispatch.geo.domain.table.RegionType
import dev.yidafu.kortex.script.ScriptFunctionRegistry
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive

/*
 * infra/geo 匹配器/载体/注册表归一纯 JVM 单测。DB 面（仓/服务）由 IT 承载。
 */

class InfraPureTest {
    // ------------------------------------------------------------------ JTS 线性扫

    private val matcher = JtsLinearScanMatcher()

    private fun polygonJson(vararg coords: Pair<Double, Double>): String {
        val points = (coords.toList() + coords.first()).joinToString(",") { (lon, lat) -> "[$lon,$lat]" }
        return """{"type":"Polygon","coordinates":[[$points]]}"""
    }

    @Test
    fun `JTS Polygon 命中与多命中 priority 裁决`() {
        val a =
            GeometryCandidate(
                regionKey = "ra",
                regionType = "GRID",
                level = "CUSTOM",
                adminCode = null,
                priority = 1,
                geoJsonText = polygonJson(0.0 to 0.0, 0.0 to 10.0, 10.0 to 10.0, 10.0 to 0.0),
            )
        val b =
            GeometryCandidate(
                regionKey = "rb",
                regionType = "GRID",
                level = "CUSTOM",
                adminCode = null,
                priority = 5,
                geoJsonText = polygonJson(2.0 to 2.0, 2.0 to 8.0, 8.0 to 8.0, 8.0 to 2.0),
            )
        assertEquals("rb", matcher.firstMatch(GeoPoint(5.0, 5.0), listOf(a, b))?.regionKey) // 双命中取 priority 高
        assertEquals("ra", matcher.firstMatch(GeoPoint(1.0, 1.0), listOf(a, b))?.regionKey)
        assertNull(matcher.firstMatch(GeoPoint(20.0, 20.0), listOf(a, b))) // 界外
    }

    @Test
    fun `JTS MultiPolygon 与 Point 与非法 GeoJSON`() {
        val multi =
            GeometryCandidate(
                regionKey = "rm",
                regionType = "POLYGON",
                level = "CUSTOM",
                adminCode = null,
                priority = 0,
                geoJsonText =
                    """{"type":"MultiPolygon","coordinates":[[[[0,0],[0,5],[5,5],[5,0],[0,0]]],[[[10,10],[10,15],[15,15],[15,10],[10,10]]]]}""",
            )
        assertEquals("rm", matcher.firstMatch(GeoPoint(12.0, 12.0), listOf(multi))?.regionKey)
        assertNull(matcher.parseGeometry("""{"type":"LineString","coordinates":[[0,0],[1,1]]}""")) // 不支持类型
        assertNull(matcher.parseGeometry("not-json"))
        assertEquals("Point", matcher.parseGeometry("""{"type":"Point","coordinates":[1,2]}""")?.geometryType)
        val prepared = matcher.prepare(matcher.parseGeometry(polygonJson(0.0 to 0.0, 0.0 to 2.0, 2.0 to 2.0, 2.0 to 0.0))!!)
        val factory =
            org.locationtech.jts.geom
                .GeometryFactory()
        assertTrue(
            prepared.intersects(
                factory.createPoint(
                    org.locationtech.jts.geom
                        .Coordinate(1.0, 1.0),
                ),
            ),
        )
    }

    @Test
    fun `圆缓冲判定`() {
        assertTrue(matcher.withinCircle(GeoPoint(0.001, 0.001), 0.0, 0.0, 200.0))
        assertFalse(matcher.withinCircle(GeoPoint(0.01, 0.01), 0.0, 0.0, 200.0))
    }

    @Test
    fun `GeoJSON 解析余臂 环洞修复与畸形面`() {
        // 带内环（洞）：壳内命中、洞内不命中
        val withHole =
            GeometryCandidate(
                regionKey = "rh",
                regionType = "GRID",
                level = "CUSTOM",
                adminCode = null,
                priority = 0,
                geoJsonText =
                    """{"type":"Polygon","coordinates":[
                        [[0,0],[0,10],[10,10],[10,0],[0,0]],
                        [[4,4],[4,6],[6,6],[6,4],[4,4]]]}""",
            )
        assertEquals("rh", matcher.firstMatch(GeoPoint(1.0, 1.0), listOf(withHole))?.regionKey)
        assertNull(matcher.firstMatch(GeoPoint(5.0, 5.0), listOf(withHole)))
        // 自交无效几何 → buffer(0) 修复面
        val bowtie =
            GeometryCandidate(
                regionKey = "rb",
                regionType = "GRID",
                level = "CUSTOM",
                adminCode = null,
                priority = 0,
                geoJsonText = """{"type":"Polygon","coordinates":[[[0,0],[0,4],[4,0],[4,4],[0,0]]]}""",
            )
        assertTrue(matcher.parseGeometry(bowtie.geoJsonText) != null) // 无效但可修复
        // 畸形面：缺 coordinates / 短点对 / 非数值点 / 短环 / 非数组坐标 / 空 MultiPolygon
        assertNull(matcher.parseGeometry("""{"type":"Polygon"}"""))
        assertNull(matcher.parseGeometry("""{"type":"Point","coordinates":[1]}"""))
        assertNull(matcher.parseGeometry("""{"type":"Point","coordinates":["a","b"]}"""))
        assertNull(matcher.parseGeometry("""{"type":"Polygon","coordinates":[[[0],[1]]]}""")) // 点对 < 2
        assertNull(matcher.parseGeometry("""{"type":"Polygon","coordinates":[[0,0]]}""")) // 坐标非环数组
        assertNull(matcher.parseGeometry("""{"type":"MultiPolygon","coordinates":[[[]]]}""")) // 全空片
        assertNull(matcher.parseGeometry("""{"type":"Polygon","coordinates":[[[0,0],[1,1],[0,0]]]}""")) // 环 < 4 点
        // 非对象根 / 缺 type
        assertNull(matcher.parseGeometry("""[1,2]"""))
        assertNull(matcher.parseGeometry("""{"coordinates":[0,0]}"""))
        // 坏候选被线性扫跳过
        val bad =
            GeometryCandidate(
                regionKey = "bad",
                regionType = "GRID",
                level = "CUSTOM",
                adminCode = null,
                priority = 9,
                geoJsonText = "not-json",
            )
        assertEquals("rh", matcher.firstMatch(GeoPoint(1.0, 1.0), listOf(bad, withHole))?.regionKey)
        // 载体 getter 面（adminCode 可空位）
        assertEquals("GRID", bad.regionType)
        assertEquals("CUSTOM", bad.level)
        assertNull(bad.adminCode)
        assertEquals("CODE-1", bad.copy(adminCode = "CODE-1").adminCode)
        // 显式 null coordinates / 非数值点 / 字符串坐标
        assertNull(matcher.parseGeometry("""{"type":"Polygon","coordinates":null}"""))
        assertNull(matcher.parseGeometry("""{"type":"MultiPolygon","coordinates":null}"""))
        assertNull(matcher.parseGeometry("""{"type":"Point","coordinates":null}"""))
        assertNull(matcher.parseGeometry("""{"type":"Point","coordinates":["a",2]}""")) // lon 非数值
        assertNull(matcher.parseGeometry("""{"type":"Point","coordinates":[2,"b"]}""")) // lat 非数值
        assertNull(matcher.parseGeometry("""{"type":"Polygon","coordinates":[[["a","b"],["c","d"],["e","f"],["a","b"]]]}""")) // 坐标非数值
        assertNull(matcher.parseGeometry("""{"type":123,"coordinates":[0,0]}""")) // type 非字符串
        // 合成形扫射（内联 lambda 分支面）
        val shapes =
            listOf(
                """{"type":"Polygon","coordinates":[[["a",0],[0,0],[0,1],[1,1],[0,0]]]}""",
                """{"type":"Polygon","coordinates":[[[0,"b"],[0,0],[0,1],[1,1],[0,0]]]}""",
                """{"type":"Polygon","coordinates":[[[true,0],[0,0],[0,1],[1,1],[0,0]]]}""",
                """{"type":"Polygon","coordinates":[[[0,0,0],[0,0,1],[0,1,0],[1,1,0],[0,0,0]]]}""",
                """{"type":"Polygon","coordinates":[[["0","0"],["0","1"],["1","1"],["1","0"],["0","0"]]]}""",
                """{"type":"MultiPolygon","coordinates":[[[[0,0],[0,1],[1,1],[1,0],[0,0]]],[bad]]}""",
                """{"type":"MultiPolygon","coordinates":[[bad],[[[0,0],[0,1],[1,1],[1,0],[0,0]]]]}""",
                """{"type":"Point","coordinates":[null,2]}""",
                """{"type":"Point","coordinates":[2,null]}""",
                """{"type":"Point","coordinates":["2",2]}""",
                """{"type":"Point","coordinates":[[2],2]}""",
                """{"type":"Polygon","coordinates":[[[null,0],[0,0],[0,1],[1,1],[0,0]]]}""",
                """{"type":"Polygon","coordinates":[[[0,null],[0,0],[0,1],[1,1],[0,0]]]}""",
                """{"type":"Polygon","coordinates":[null,[[0,0],[0,1],[1,1],[1,0],[0,0]]]}""",
            )
        shapes.forEach { matcher.parseGeometry(it) }
        // 深层非原语（对象坐标点）
        matcher.parseGeometry("""{"type":"Point","coordinates":[{"x":1},2]}""")
    }

    // ------------------------------------------------------------------ 载体往返

    @Test
    fun `决策载体编解码往返`() {
        val chain =
            listOf(
                RuleHitTrace("r1", 1, conditionMet = true, resultKeys = listOf("a"), steps = listOf(StepHitTrace("org", listOf("a")))),
            )
        assertEquals(
            chain,
            dev.yidafu.kortex.dispatch.decision.domain.table.HitChainCarrier.decode(
                dev.yidafu.kortex.dispatch.decision.domain.table.HitChainCarrier
                    .encode(chain),
            ),
        )

        val trace = listOf(FilterStepTrace("active", listOf(FilterRemovedTarget("x", "离职")), keptCount = 3, note = "n"))
        assertEquals(
            trace,
            dev.yidafu.kortex.dispatch.decision.domain.table.FilterTraceCarrier.decode(
                dev.yidafu.kortex.dispatch.decision.domain.table.FilterTraceCarrier
                    .encode(trace),
            ),
        )

        val candidates = listOf(CandidateProfile("a", name = "A", orgKey = "o", skills = listOf("s"), workload = 1, onDuty = true))
        assertEquals(
            candidates,
            dev.yidafu.kortex.dispatch.decision.domain.table.CandidatesCarrier.decode(
                dev.yidafu.kortex.dispatch.decision.domain.table.CandidatesCarrier
                    .encode(candidates),
            ),
        )

        assertEquals(
            WriteBackRecord(plan = listOf("VARIABLE"), failures = listOf("X"), claimedSkip = true),
            dev.yidafu.kortex.dispatch.decision.domain.table.WriteBackCarrier.decode(
                dev.yidafu.kortex.dispatch.decision.domain.table.WriteBackCarrier.encode(
                    WriteBackRecord(listOf("VARIABLE"), listOf("X"), true),
                ),
            ),
        )
        assertNull(
            dev.yidafu.kortex.dispatch.decision.domain.table.WriteBackCarrier
                .decode(null),
        )

        assertTrue(
            dev.yidafu.kortex.dispatch.decision.domain.table.HitChainCarrier
                .decode(null)
                .isEmpty(),
        )
        assertTrue(
            dev.yidafu.kortex.dispatch.decision.domain.table.FilterTraceCarrier
                .decode(" ")
                .isEmpty(),
        )
        assertTrue(
            dev.yidafu.kortex.dispatch.decision.domain.table.CandidatesCarrier
                .decode(null)
                .isEmpty(),
        )
    }

    @Test
    fun `规则载体宽容解析`() {
        val steps =
            listOf(
                dev.yidafu.kortex.dispatch.config.domain.table.DispatchStep(
                    dispatcher = "org",
                    config = null,
                    op = dev.yidafu.kortex.dispatch.api.StepOp.REPLACE,
                ),
            )
        val encoded =
            dev.yidafu.kortex.dispatch.config.domain.table.DispatchStepsCarrier
                .encode(steps)
        assertEquals(
            steps,
            dev.yidafu.kortex.dispatch.config.domain.table.DispatchStepsCarrier
                .decode(encoded),
        )
        assertTrue(
            dev.yidafu.kortex.dispatch.config.domain.table.DispatchStepsCarrier
                .decode(null)
                .isEmpty(),
        )
        // 宽容读：缺省 op/runIf（原仓存量行口径）
        assertEquals(
            steps,
            dev.yidafu.kortex.dispatch.config.domain.table.DispatchStepsCarrier
                .decode("""[{"dispatcher":"org"}]"""),
        )

        assertTrue(
            dev.yidafu.kortex.dispatch.config.domain.table.InputVarsCarrier
                .decode(null)
                .isEmpty(),
        )
        assertEquals(
            1,
            dev.yidafu.kortex.dispatch.config.domain.table.InputVarsCarrier
                .decode("""[{"varKey":"k","name":"n","dataType":"TEXT"}]""")
                .size,
        )

        assertNull(
            dev.yidafu.kortex.dispatch.config.domain.table.ConditionNodeCarrier
                .decode(null),
        )
        assertNull(
            dev.yidafu.kortex.dispatch.config.domain.table.ConditionNodeCarrier
                .encode(null),
        )

        assertEquals(
            listOf("a"),
            dev.yidafu.kortex.dispatch.config.domain.table.StringListCarrier
                .decode("""["a"]"""),
        )
        assertNull(
            dev.yidafu.kortex.dispatch.config.domain.table.StringListCarrier
                .decode(null),
        )
        assertNull(
            dev.yidafu.kortex.dispatch.config.domain.table.StringListCarrier
                .encode(null),
        )
    }

    @Test
    fun `条件树载体嵌套往返与未知 op 拒`() {
        val tree =
            ConditionNode.And(
                listOf(
                    ConditionNode.Or(
                        listOf(
                            ConditionNode.Eq("region", JsonPrimitive("440307")),
                            ConditionNode.Not(
                                ConditionNode.In("type", JsonArray(listOf(JsonPrimitive("repair")))),
                            ),
                        ),
                    ),
                    ConditionNode.Ge("count", JsonPrimitive(3)),
                ),
            )
        assertEquals(tree, ConditionNodeCarrier.decode(ConditionNodeCarrier.encode(tree))) // 嵌套树往返等价
        // 值型保真：数组、数值、null 同形贯穿
        val nullLeaf: ConditionNode = ConditionNode.Le("v", null)
        assertEquals(nullLeaf, ConditionNodeCarrier.decode(ConditionNodeCarrier.encode(nullLeaf)))
        // 未知 op 即拒（判别键封闭集——KJson strict）
        assertFailsWith<SerializationException> {
            ConditionNodeCarrier.decode("""{"op":"ghost","var":"a","value":1}""")
        }
    }

    // ------------------------------------------------------------------ 注册表归一

    @Test
    fun `DispatchRegistrar typeKey 归一形`() {
        assertEquals("region-mapping", DispatchRegistrar.normalizeKey("Region_Mapping"))
        assertEquals("grid", DispatchRegistrar.normalizeKey(" GRID "))
        // 注册/停用过滤面由 IT 承载（refresh 读库）
    }

    // ------------------------------------------------------------------ 端口缺省装配

    @Test
    fun `Workforce 缺省 assume-active 与空组织世界`() {
        val profile = DispatchWorkforceDefaults().devPersonProfileApi()
        assertEquals(dev.yidafu.kortex.dispatch.api.PersonStatus.ACTIVE, profile.byUsername("anyone")?.status)
        assertEquals(2, profile.batchByUsername(listOf("a", "a", "b")).size)
        assertTrue(profile.listByRoleKey("eng").isEmpty())

        val org = DispatchWorkforceDefaults().devOrgQueryApi()
        assertNull(org.getOrgByKey("x"))
        assertTrue(org.listOrgMembers("x").isEmpty())
        assertEquals(listOf("x"), org.listSubtreeOrgKeys("x"))
        assertNull(org.resolveCompany("x"))
        assertTrue(org.listByCrewTree("t").isEmpty())
    }

    @Test
    fun `端口缺省 NoOp 任务面与事件与配置源`() {
        val defaults = DispatchPortDefaults()
        val task = defaults.noOpTaskAssignmentPort()
        assertTrue(task.addCandidatesIfUnclaimed("t", listOf("a"), null))
        assertNull(task.getTask("t"))
        task.setVariables("i", emptyMap())
        task.addCandidateUser("t", "a")
        task.addCandidateGroup("t", "g")
        task.removeCandidateUser("t", "a")
        task.setAssignee("t", "a")

        defaults.springDispatchEventPublisher().publishAfterCommit(
            dev.yidafu.kortex.dispatch.api
                .DispatchEvent(type = "x"),
        ) // afterCommit 档无事务即时（零观测面——决策表聚合权威自愈）
        // 事务同步激活档：注册 afterCommit 回调不即时发（事务边界由 Spring 触发）
        org.springframework.transaction.support.TransactionSynchronizationManager
            .setActualTransactionActive(true)
        org.springframework.transaction.support.TransactionSynchronizationManager
            .initSynchronization()
        try {
            defaults.springDispatchEventPublisher().publishAfterCommit(
                dev.yidafu.kortex.dispatch.api
                    .DispatchEvent(type = "in-tx"),
            )
            // 同步器手动触发 afterCommit（尽力而为档空体）
            org.springframework.transaction.support.TransactionSynchronizationManager
                .getSynchronizations()
                .forEach { it.afterCommit() }
        } finally {
            org.springframework.transaction.support.TransactionSynchronizationManager
                .clearSynchronization()
            org.springframework.transaction.support.TransactionSynchronizationManager
                .setActualTransactionActive(false)
        }

        val config = defaults.defaultDispatchConfigSource()
        assertEquals("RULE", config.resolveStrategy("def"))
        assertEquals(500L, config.ruleBudgetMs())
        assertFalse(config.capacityEnabled())
        assertEquals("IN_FLIGHT", config.capacityMetric())
        assertEquals(20, config.capacityMaxInFlight())
        assertTrue(config.capacityExempt())
        assertTrue(config.maskKeys().isEmpty())
    }

    @Test
    fun `ScriptExpressionEvaluator 适配 QuickJS 底座`() {
        val evaluator =
            ScriptExpressionEvaluator(
                dev.yidafu.kortex.script.BoundScriptEvaluator(
                    ScriptFunctionRegistry(
                        SpiRegistry(
                            PluginStateSource {
                                true
                            },
                        ),
                        emptyList(),
                    ),
                ),
            )
        assertNull(
            evaluator.compile(
                """
                function evaluate(ctx) { return "a,b"; }
                """.trimIndent(),
                "evaluate",
            ),
        )
        assertEquals(
            "a,b",
            evaluator.evaluate(
                """
                function evaluate(ctx) { return "a,b"; }
                """.trimIndent(),
                "evaluate",
                emptyMap(),
            ),
        )
        assertTrue(evaluator.compile("function broken(", "evaluate") != null)
    }

    @Test
    fun `RegionMatch 载体 getter 与 copy 面`() {
        val match =
            dev.yidafu.kortex.dispatch.geo.core.RegionMatch(
                regionKey = "rk",
                listKey = "lk",
                regionType = "GRID",
                level = "CUSTOM",
                adminCode = "4403",
                priority = 3,
            )
        assertEquals("lk", match.listKey)
        assertEquals("GRID", match.regionType)
        assertEquals("CUSTOM", match.level)
        assertEquals(3, match.priority)
        assertNull(match.copy(adminCode = null).adminCode)
        assertEquals("4403", match.copy().adminCode)
    }

    // ------------------------------------------------------------------ 时间静态供给

    @Test
    fun `dateType 与 slotType 静态判定`() {
        val timeDefaults = dev.yidafu.kortex.dispatch.pipeline.core.DispatchTimeDefaults
        assertEquals("WEEKEND", timeDefaults.dateTypeFromDate(kotlinx.datetime.Instant.parse("2026-11-14T12:00:00Z"))) // 周六
        assertEquals("WORKDAY", timeDefaults.dateTypeFromDate(kotlinx.datetime.Instant.parse("2026-11-16T12:00:00Z"))) // 周一
        assertEquals("WORK_SLOT", timeDefaults.slotTypeFromMoment(kotlinx.datetime.Instant.parse("2026-11-16T10:00:00Z")))
        assertEquals("DUTY_SLOT", timeDefaults.slotTypeFromMoment(kotlinx.datetime.Instant.parse("2026-11-16T03:00:00Z")))
        assertEquals("WORK_SLOT", timeDefaults.slotTypeFromMoment(kotlinx.datetime.Instant.parse("2026-11-16T17:00:00Z"))) // 上界含
        assertEquals("DUTY_SLOT", timeDefaults.slotTypeFromMoment(kotlinx.datetime.Instant.parse("2026-11-16T18:00:00Z"))) // 上界外
    }

    @Test
    fun `GeoJSON 环点非原语滤除与点 lat 形态`() {
        // 环点对象/数组形态 → mapNotNull 滤除；滤除后环 < 4 → 面无效（as? JsonPrimitive false 臂）
        assertNull(matcher.parseGeometry("""{"type":"Polygon","coordinates":[[[{"x":1},0],[0,0],[0,1],[0,0]]]}"""))
        assertNull(matcher.parseGeometry("""{"type":"Polygon","coordinates":[[[0,[1]],[0,0],[0,1],[0,0]]]}"""))
        // 点 lat 非原语形态（as? false → return null 臂）
        assertNull(matcher.parseGeometry("""{"type":"Point","coordinates":[2,[3]]}"""))
    }

    // ------------------------------------------------------------------ 区域行载体就近 enum

    @Test
    fun `geo 域载体与 Row 形态`() {
        assertEquals(RegionListType.SYSTEM, RegionListType.valueOf("SYSTEM"))
        assertEquals(RegionType.GRID, RegionType.valueOf("GRID"))
        assertEquals(RegionLevel.DISTRICT, RegionLevel.valueOf("DISTRICT"))
        assertEquals(
            dev.yidafu.kortex.dispatch.geo.domain.table.MappingTargetType.CREW,
            dev.yidafu.kortex.dispatch.geo.domain.table.MappingTargetType
                .valueOf("CREW"),
        )
        assertEquals(
            dev.yidafu.kortex.dispatch.geo.domain.table.CoordSystem.GCJ02,
            dev.yidafu.kortex.dispatch.geo.domain.table.CoordSystem
                .valueOf("GCJ02"),
        )
        assertEquals(
            dev.yidafu.kortex.dispatch.decision.domain.table.FallbackLevel.DISPATCH_CENTER,
            dev.yidafu.kortex.dispatch.decision.domain.table.FallbackLevel
                .valueOf("DISPATCH_CENTER"),
        )
        assertEquals(
            dev.yidafu.kortex.dispatch.decision.domain.table.FallbackReason.NO_ROSTER,
            dev.yidafu.kortex.dispatch.decision.domain.table.FallbackReason
                .valueOf("NO_ROSTER"),
        )
        assertEquals(
            dev.yidafu.kortex.dispatch.decision.domain.table.DecisionTriggerType.WO_CREATED,
            dev.yidafu.kortex.dispatch.decision.domain.table.DecisionTriggerType
                .valueOf("WO_CREATED"),
        )
    }
}
