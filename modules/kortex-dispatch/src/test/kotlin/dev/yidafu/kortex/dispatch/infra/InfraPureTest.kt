package dev.yidafu.kortex.dispatch.infra

import dev.yidafu.kortex.common.spi.PluginStateSource
import dev.yidafu.kortex.common.spi.SpiRegistry
import dev.yidafu.kortex.dispatch.api.ConditionNode
import dev.yidafu.kortex.dispatch.api.DispatchEvent
import dev.yidafu.kortex.dispatch.api.GeoPoint
import dev.yidafu.kortex.dispatch.api.PersonStatus
import dev.yidafu.kortex.dispatch.api.StepOp
import dev.yidafu.kortex.dispatch.config.domain.table.ConditionNodeCarrier
import dev.yidafu.kortex.dispatch.config.domain.table.DispatchStep
import dev.yidafu.kortex.dispatch.config.domain.table.DispatchStepsCarrier
import dev.yidafu.kortex.dispatch.config.domain.table.InputVarsCarrier
import dev.yidafu.kortex.dispatch.config.domain.table.StringListCarrier
import dev.yidafu.kortex.dispatch.decision.domain.table.CandidateProfile
import dev.yidafu.kortex.dispatch.decision.domain.table.CandidatesCarrier
import dev.yidafu.kortex.dispatch.decision.domain.table.DecisionTriggerType
import dev.yidafu.kortex.dispatch.decision.domain.table.FallbackLevel
import dev.yidafu.kortex.dispatch.decision.domain.table.FallbackReason
import dev.yidafu.kortex.dispatch.decision.domain.table.FilterRemovedTarget
import dev.yidafu.kortex.dispatch.decision.domain.table.FilterStepTrace
import dev.yidafu.kortex.dispatch.decision.domain.table.FilterTraceCarrier
import dev.yidafu.kortex.dispatch.decision.domain.table.HitChainCarrier
import dev.yidafu.kortex.dispatch.decision.domain.table.RuleHitTrace
import dev.yidafu.kortex.dispatch.decision.domain.table.StepHitTrace
import dev.yidafu.kortex.dispatch.decision.domain.table.WriteBackCarrier
import dev.yidafu.kortex.dispatch.decision.domain.table.WriteBackRecord
import dev.yidafu.kortex.dispatch.geo.core.RegionMatch
import dev.yidafu.kortex.dispatch.geo.domain.table.CoordSystem
import dev.yidafu.kortex.dispatch.geo.domain.table.MappingTargetType
import dev.yidafu.kortex.dispatch.geo.domain.table.RegionLevel
import dev.yidafu.kortex.dispatch.geo.domain.table.RegionListType
import dev.yidafu.kortex.dispatch.geo.domain.table.RegionType
import dev.yidafu.kortex.dispatch.pipeline.core.DispatchTimeDefaults
import dev.yidafu.kortex.script.BoundScriptEvaluator
import dev.yidafu.kortex.script.ScriptFunctionRegistry
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.withClue
import io.kotest.core.spec.IsolationMode
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.booleans.shouldBeFalse
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import kotlinx.datetime.Instant
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import org.locationtech.jts.geom.Coordinate
import org.locationtech.jts.geom.GeometryFactory
import org.springframework.transaction.support.TransactionSynchronizationManager

/*
 * infra/geo 匹配器/载体/注册表归一纯 JVM 单测。DB 面（仓/服务）由 IT 承载。
 */

class InfraPureTest : FunSpec() {
    // ------------------------------------------------------------------ JTS 线性扫

    private val matcher = JtsLinearScanMatcher()

    private fun polygonJson(vararg coords: Pair<Double, Double>): String {
        val points = (coords.toList() + coords.first()).joinToString(",") { (lon, lat) -> "[$lon,$lat]" }
        return """{"type":"Polygon","coordinates":[[$points]]}"""
    }

    init {
        isolationMode = IsolationMode.InstancePerTest

        test("JTS Polygon 命中与多命中 priority 裁决") {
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
            matcher.firstMatch(GeoPoint(5.0, 5.0), listOf(a, b))?.regionKey shouldBe "rb" // 双命中取 priority 高
            matcher.firstMatch(GeoPoint(1.0, 1.0), listOf(a, b))?.regionKey shouldBe "ra"
            matcher.firstMatch(GeoPoint(20.0, 20.0), listOf(a, b)).shouldBeNull() // 界外
        }

        test("JTS MultiPolygon 与 Point 与非法 GeoJSON") {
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
            matcher.firstMatch(GeoPoint(12.0, 12.0), listOf(multi))?.regionKey shouldBe "rm"
            matcher.parseGeometry("""{"type":"LineString","coordinates":[[0,0],[1,1]]}""").shouldBeNull() // 不支持类型
            matcher.parseGeometry("not-json").shouldBeNull()
            matcher.parseGeometry("""{"type":"Point","coordinates":[1,2]}""")?.geometryType shouldBe "Point"
            val prepared = matcher.prepare(matcher.parseGeometry(polygonJson(0.0 to 0.0, 0.0 to 2.0, 2.0 to 2.0, 2.0 to 0.0))!!)
            val factory =
                GeometryFactory()
            prepared
                .intersects(
                    factory.createPoint(
                        Coordinate(1.0, 1.0),
                    ),
                ).shouldBeTrue()
        }

        test("圆缓冲判定") {
            matcher.withinCircle(GeoPoint(0.001, 0.001), 0.0, 0.0, 200.0).shouldBeTrue()
            matcher.withinCircle(GeoPoint(0.01, 0.01), 0.0, 0.0, 200.0).shouldBeFalse()
        }

        test("GeoJSON 解析余臂 环洞修复与畸形面") {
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
            matcher.firstMatch(GeoPoint(1.0, 1.0), listOf(withHole))?.regionKey shouldBe "rh"
            matcher.firstMatch(GeoPoint(5.0, 5.0), listOf(withHole)).shouldBeNull()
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
            (matcher.parseGeometry(bowtie.geoJsonText) != null).shouldBeTrue() // 无效但可修复
            // 畸形面：缺 coordinates / 短点对 / 非数值点 / 短环 / 非数组坐标 / 空 MultiPolygon
            matcher.parseGeometry("""{"type":"Polygon"}""").shouldBeNull()
            matcher.parseGeometry("""{"type":"Point","coordinates":[1]}""").shouldBeNull()
            matcher.parseGeometry("""{"type":"Point","coordinates":["a","b"]}""").shouldBeNull()
            matcher.parseGeometry("""{"type":"Polygon","coordinates":[[[0],[1]]]}""").shouldBeNull() // 点对 < 2
            matcher.parseGeometry("""{"type":"Polygon","coordinates":[[0,0]]}""").shouldBeNull() // 坐标非环数组
            matcher.parseGeometry("""{"type":"MultiPolygon","coordinates":[[[]]]}""").shouldBeNull() // 全空片
            matcher.parseGeometry("""{"type":"Polygon","coordinates":[[[0,0],[1,1],[0,0]]]}""").shouldBeNull() // 环 < 4 点
            // 非对象根 / 缺 type
            matcher.parseGeometry("""[1,2]""").shouldBeNull()
            matcher.parseGeometry("""{"coordinates":[0,0]}""").shouldBeNull()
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
            matcher.firstMatch(GeoPoint(1.0, 1.0), listOf(bad, withHole))?.regionKey shouldBe "rh"
            // 载体 getter 面（adminCode 可空位）
            bad.regionType shouldBe "GRID"
            bad.level shouldBe "CUSTOM"
            bad.adminCode.shouldBeNull()
            bad.copy(adminCode = "CODE-1").adminCode shouldBe "CODE-1"
            // 显式 null coordinates / 非数值点 / 字符串坐标
            matcher.parseGeometry("""{"type":"Polygon","coordinates":null}""").shouldBeNull()
            matcher.parseGeometry("""{"type":"MultiPolygon","coordinates":null}""").shouldBeNull()
            matcher.parseGeometry("""{"type":"Point","coordinates":null}""").shouldBeNull()
            matcher.parseGeometry("""{"type":"Point","coordinates":["a",2]}""").shouldBeNull() // lon 非数值
            matcher.parseGeometry("""{"type":"Point","coordinates":[2,"b"]}""").shouldBeNull() // lat 非数值
            // 坐标非数值
            matcher.parseGeometry("""{"type":"Polygon","coordinates":[[["a","b"],["c","d"],["e","f"],["a","b"]]]}""").shouldBeNull()
            matcher.parseGeometry("""{"type":123,"coordinates":[0,0]}""").shouldBeNull() // type 非字符串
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
        test("决策载体编解码往返") {
            val chain =
                listOf(
                    RuleHitTrace("r1", 1, conditionMet = true, resultKeys = listOf("a"), steps = listOf(StepHitTrace("org", listOf("a")))),
                )
            HitChainCarrier.decode(
                HitChainCarrier
                    .encode(chain),
            ) shouldBe chain

            val trace = listOf(FilterStepTrace("active", listOf(FilterRemovedTarget("x", "离职")), keptCount = 3, note = "n"))
            FilterTraceCarrier.decode(
                FilterTraceCarrier
                    .encode(trace),
            ) shouldBe trace

            val candidates = listOf(CandidateProfile("a", name = "A", orgKey = "o", skills = listOf("s"), workload = 1, onDuty = true))
            CandidatesCarrier.decode(
                CandidatesCarrier
                    .encode(candidates),
            ) shouldBe candidates

            WriteBackCarrier.decode(
                WriteBackCarrier.encode(
                    WriteBackRecord(listOf("VARIABLE"), listOf("X"), true),
                ),
            ) shouldBe WriteBackRecord(plan = listOf("VARIABLE"), failures = listOf("X"), claimedSkip = true)
            WriteBackCarrier
                .decode(null)
                .shouldBeNull()

            HitChainCarrier
                .decode(null)
                .shouldBeEmpty()
            FilterTraceCarrier
                .decode(" ")
                .shouldBeEmpty()
            CandidatesCarrier
                .decode(null)
                .shouldBeEmpty()
        }

        test("规则载体宽容解析") {
            val steps =
                listOf(
                    DispatchStep(
                        dispatcher = "org",
                        config = null,
                        op = StepOp.REPLACE,
                    ),
                )
            val encoded =
                DispatchStepsCarrier
                    .encode(steps)
            DispatchStepsCarrier
                .decode(encoded) shouldBe steps
            DispatchStepsCarrier
                .decode(null)
                .shouldBeEmpty()
            // 宽容读：缺省 op/runIf（原仓存量行口径）
            DispatchStepsCarrier
                .decode("""[{"dispatcher":"org"}]""") shouldBe steps

            InputVarsCarrier
                .decode(null)
                .shouldBeEmpty()
            InputVarsCarrier
                .decode("""[{"varKey":"k","name":"n","dataType":"TEXT"}]""")
                .size shouldBe 1

            ConditionNodeCarrier
                .decode(null)
                .shouldBeNull()
            ConditionNodeCarrier
                .encode(null)
                .shouldBeNull()

            StringListCarrier
                .decode("""["a"]""") shouldBe listOf("a")
            StringListCarrier
                .decode(null)
                .shouldBeNull()
            StringListCarrier
                .encode(null)
                .shouldBeNull()
        }

        test("条件树载体嵌套往返与未知 op 拒") {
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
            ConditionNodeCarrier.decode(ConditionNodeCarrier.encode(tree)) shouldBe tree // 嵌套树往返等价
            // 值型保真：数组、数值、null 同形贯穿
            val nullLeaf: ConditionNode = ConditionNode.Le("v", null)
            ConditionNodeCarrier.decode(ConditionNodeCarrier.encode(nullLeaf)) shouldBe nullLeaf
            // 未知 op 即拒（判别键封闭集——KJson strict；判别键声明源 ConditionNode.kt:21
            // @JsonClassDiscriminator("op")）：只额外钉「抛点确为该判别值」，kotlinx 内部措辞不钉
            val ex =
                shouldThrow<SerializationException> {
                    ConditionNodeCarrier.decode("""{"op":"ghost","var":"a","value":1}""")
                }
            withClue("须回显被拒判别值，实际：${ex.message}") {
                ex.message
                    .orEmpty()
                    .contains("ghost")
                    .shouldBeTrue()
            }
        }

        // ------------------------------------------------------------------ 注册表归一
        test("DispatchRegistrar typeKey 归一形") {
            DispatchRegistrar.normalizeKey("Region_Mapping") shouldBe "region-mapping"
            DispatchRegistrar.normalizeKey(" GRID ") shouldBe "grid"
            // 注册/停用过滤面由 IT 承载（refresh 读库）
        }

        // ------------------------------------------------------------------ 端口缺省装配
        test("Workforce 缺省 assume-active 与空组织世界") {
            val profile = DispatchWorkforceDefaults().devPersonProfileApi()
            profile.byUsername("anyone")?.status shouldBe PersonStatus.ACTIVE
            profile.batchByUsername(listOf("a", "a", "b")) shouldHaveSize 2
            profile.listByRoleKey("eng").shouldBeEmpty()

            val org = DispatchWorkforceDefaults().devOrgQueryApi()
            org.getOrgByKey("x").shouldBeNull()
            org.listOrgMembers("x").shouldBeEmpty()
            org.listSubtreeOrgKeys("x") shouldBe listOf("x")
            org.resolveCompany("x").shouldBeNull()
            org.listByCrewTree("t").shouldBeEmpty()
        }

        test("端口缺省 NoOp 任务面与事件与配置源") {
            val defaults = DispatchPortDefaults()
            val task = defaults.noOpTaskAssignmentPort()
            task.addCandidatesIfUnclaimed("t", listOf("a"), null).shouldBeTrue()
            task.getTask("t").shouldBeNull()
            task.setVariables("i", emptyMap())
            task.addCandidateUser("t", "a")
            task.addCandidateGroup("t", "g")
            task.removeCandidateUser("t", "a")
            task.setAssignee("t", "a")

            defaults.springDispatchEventPublisher().publishAfterCommit(
                DispatchEvent(type = "x"),
            ) // afterCommit 档无事务即时（零观测面——决策表聚合权威自愈）
            // 事务同步激活档：注册 afterCommit 回调不即时发（事务边界由 Spring 触发）
            TransactionSynchronizationManager
                .setActualTransactionActive(true)
            TransactionSynchronizationManager
                .initSynchronization()
            try {
                defaults.springDispatchEventPublisher().publishAfterCommit(
                    DispatchEvent(type = "in-tx"),
                )
                // 同步器手动触发 afterCommit（尽力而为档空体）
                TransactionSynchronizationManager
                    .getSynchronizations()
                    .forEach { it.afterCommit() }
            } finally {
                TransactionSynchronizationManager
                    .clearSynchronization()
                TransactionSynchronizationManager
                    .setActualTransactionActive(false)
            }

            val config = defaults.defaultDispatchConfigSource()
            config.resolveStrategy("def") shouldBe "RULE"
            config.ruleBudgetMs() shouldBe 500L
            config.capacityEnabled().shouldBeFalse()
            config.capacityMetric() shouldBe "IN_FLIGHT"
            config.capacityMaxInFlight() shouldBe 20
            config.capacityExempt().shouldBeTrue()
            config.maskKeys().shouldBeEmpty()
        }

        test("ScriptExpressionEvaluator 适配 QuickJS 底座") {
            val evaluator =
                ScriptExpressionEvaluator(
                    BoundScriptEvaluator(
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
            evaluator
                .compile(
                    """
                    function evaluate(ctx) { return "a,b"; }
                    """.trimIndent(),
                    "evaluate",
                ).shouldBeNull()
            evaluator.evaluate(
                """
                function evaluate(ctx) { return "a,b"; }
                """.trimIndent(),
                "evaluate",
                emptyMap(),
            ) shouldBe "a,b"
            (evaluator.compile("function broken(", "evaluate") != null).shouldBeTrue()
        }

        test("RegionMatch 载体 getter 与 copy 面") {
            val match =
                RegionMatch(
                    regionKey = "rk",
                    listKey = "lk",
                    regionType = "GRID",
                    level = "CUSTOM",
                    adminCode = "4403",
                    priority = 3,
                )
            match.listKey shouldBe "lk"
            match.regionType shouldBe "GRID"
            match.level shouldBe "CUSTOM"
            match.priority shouldBe 3
            match.copy(adminCode = null).adminCode.shouldBeNull()
            match.copy().adminCode shouldBe "4403"
        }

        // ------------------------------------------------------------------ 时间静态供给
        test("dateType 与 slotType 静态判定") {
            val timeDefaults = DispatchTimeDefaults
            timeDefaults.dateTypeFromDate(Instant.parse("2026-11-14T12:00:00Z")) shouldBe "WEEKEND" // 周六
            timeDefaults.dateTypeFromDate(Instant.parse("2026-11-16T12:00:00Z")) shouldBe "WORKDAY" // 周一
            timeDefaults.slotTypeFromMoment(Instant.parse("2026-11-16T10:00:00Z")) shouldBe "WORK_SLOT"
            timeDefaults.slotTypeFromMoment(Instant.parse("2026-11-16T03:00:00Z")) shouldBe "DUTY_SLOT"
            timeDefaults.slotTypeFromMoment(Instant.parse("2026-11-16T17:00:00Z")) shouldBe "WORK_SLOT" // 上界含
            timeDefaults.slotTypeFromMoment(Instant.parse("2026-11-16T18:00:00Z")) shouldBe "DUTY_SLOT" // 上界外
        }

        test("GeoJSON 环点非原语滤除与点 lat 形态") {
            // 环点对象/数组形态 → mapNotNull 滤除；滤除后环 < 4 → 面无效（as? JsonPrimitive false 臂）
            matcher.parseGeometry("""{"type":"Polygon","coordinates":[[[{"x":1},0],[0,0],[0,1],[0,0]]]}""").shouldBeNull()
            matcher.parseGeometry("""{"type":"Polygon","coordinates":[[[0,[1]],[0,0],[0,1],[0,0]]]}""").shouldBeNull()
            // 点 lat 非原语形态（as? false → return null 臂）
            matcher.parseGeometry("""{"type":"Point","coordinates":[2,[3]]}""").shouldBeNull()
        }

        // ------------------------------------------------------------------ 区域行载体就近 enum
        test("geo 域载体与 Row 形态") {
            RegionListType.valueOf("SYSTEM") shouldBe RegionListType.SYSTEM
            RegionType.valueOf("GRID") shouldBe RegionType.GRID
            RegionLevel.valueOf("DISTRICT") shouldBe RegionLevel.DISTRICT
            MappingTargetType
                .valueOf("CREW") shouldBe MappingTargetType.CREW
            CoordSystem
                .valueOf("GCJ02") shouldBe CoordSystem.GCJ02
            FallbackLevel
                .valueOf("DISPATCH_CENTER") shouldBe FallbackLevel.DISPATCH_CENTER
            FallbackReason
                .valueOf("NO_ROSTER") shouldBe FallbackReason.NO_ROSTER
            DecisionTriggerType
                .valueOf("WO_CREATED") shouldBe DecisionTriggerType.WO_CREATED
        }
    }
}
