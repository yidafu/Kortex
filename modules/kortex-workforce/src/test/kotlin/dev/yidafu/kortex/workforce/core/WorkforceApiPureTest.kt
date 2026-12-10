package dev.yidafu.kortex.workforce.core

import dev.yidafu.kortex.common.actor.ActorResolutionOutcome
import dev.yidafu.kortex.common.actor.ActorSnapshot
import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.workforce.api.ActorResolution
import dev.yidafu.kortex.workforce.api.ActorResolutionService
import dev.yidafu.kortex.workforce.org.core.ProxyService
import dev.yidafu.kortex.workforce.org.core.rethrowMapped
import io.kotest.assertions.withClue
import io.kotest.core.spec.IsolationMode
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.booleans.shouldBeFalse
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeSameInstanceAs
import java.sql.SQLException
import java.time.OffsetDateTime
import java.time.ZoneOffset
import kotlinx.datetime.Instant
import kotlinx.datetime.LocalDate

/*
 * W4 纯 JVM 面（W4 单测行）：'[)' 区间命中纯函数 / 缺位供给语义（RosterViewStub）/
 * actor 桥三态投影（ActorResolutionService 接口缝直供——仓储零依赖）/ SQLState 对齐锚。
 */
class WorkforceApiPureTest :
    FunSpec({
        isolationMode = IsolationMode.InstancePerTest

        test("区间命中——引号开闭边界矩阵（start 含 end 开、open-end 长期）") {
            val utc = ZoneOffset.UTC
            val start = OffsetDateTime.of(2026, 11, 1, 0, 0, 0, 0, utc)
            val end = OffsetDateTime.of(2026, 11, 10, 0, 0, 0, 0, utc)
            val atStart = OffsetDateTime.of(2026, 11, 1, 0, 0, 0, 0, utc)
            val atEnd = OffsetDateTime.of(2026, 11, 10, 0, 0, 0, 0, utc)
            val middle = OffsetDateTime.of(2026, 11, 5, 0, 0, 0, 0, utc)
            WorkforceApiImpl.coversInterval(start, end, middle).shouldBeTrue()
            WorkforceApiImpl.coversInterval(start, end, atStart).shouldBeTrue() // start 含（闭）
            WorkforceApiImpl.coversInterval(start, end, atEnd).shouldBeFalse() // end 开
            WorkforceApiImpl.coversInterval(start, null, OffsetDateTime.of(2099, 1, 1, 0, 0, 0, 0, utc)).shouldBeTrue() // 长期含晚于 start
            WorkforceApiImpl.coversInterval(start, null, OffsetDateTime.of(2020, 1, 1, 0, 0, 0, 0, utc)).shouldBeFalse() // 长期早于 start 不命中
        }

        test("缺位供给——RosterViewStub 四面恒缺省") {
            val stub = RosterViewStub()
            val epoch = Instant.fromEpochMilliseconds(0)
            stub.onDuty(epoch, listOf(1L, 2L)).shouldBeEmpty()
            stub.dutySequence(epoch, rosterKey = "r").shouldBeNull()
            stub.dateType(LocalDate(2026, 11, 13)).shouldBeNull()
            stub.slotType(epoch).shouldBeNull()
        }

        test("actor 桥三态投影——规范快照全字段直传与入参透传") {
            // 用四字段互异的黄金快照：原测试只断言「自己刚塞进去的 username」，
            // 桥若把 personId / name / orgId 丢掉或串位，测试照样绿（测试自证）。
            val snapshot =
                ActorSnapshot(username = "actor-7", personId = "P-7001", name = "张甲", orgId = "ORG-42")

            val resolvedStub = StubResolution(ActorResolution.ResolvedActor(snapshot))
            val resolvedOutcome = ActorResolutionBridge(resolvedStub).resolve("actor-7") as ActorResolutionOutcome.Resolved
            withClue("ResolvedActor 必须把规范快照全字段原样投影到 common 出口") {
                resolvedOutcome.snapshot shouldBe
                    ActorSnapshot(username = "actor-7", personId = "P-7001", name = "张甲", orgId = "ORG-42")
            }
            withClue("actorId 必须原样透传到域解析服务") { resolvedStub.lastActorId shouldBe "actor-7" }

            val notFoundStub = StubResolution(ActorResolution.NotFound)
            ActorResolutionBridge(notFoundStub).resolve("ghost") shouldBe ActorResolutionOutcome.NotFound
            notFoundStub.lastActorId shouldBe "ghost"

            val resignedStub = StubResolution(ActorResolution.Resigned)
            ActorResolutionBridge(resignedStub).resolve("demo-carol") shouldBe ActorResolutionOutcome.Resigned
            resignedStub.lastActorId shouldBe "demo-carol"
        }

        test("桥每次 resolve 恰好委托一次且不做隐式缓存") {
            // 替代原「快照载体」自证用例（只断言自己刚构造的 data class 字段，零信息量）。
            val counting =
                object : ActorResolutionService {
                    var calls = 0

                    override fun resolve(actorId: String): ActorResolution {
                        calls++
                        return ActorResolution.NotFound
                    }
                }
            val bridge = ActorResolutionBridge(counting)
            bridge.resolve("a") shouldBe ActorResolutionOutcome.NotFound
            bridge.resolve("b") shouldBe ActorResolutionOutcome.NotFound
            withClue("每次 resolve 必须恰好委托一次") { counting.calls shouldBe 2 }
        }

        test("排他 SQLState 常量对齐 PG exclusion_violation") {
            ProxyService.SQLSTATE_EXCLUSION shouldBe "23P01"
        }
    })

class ProxyExclusionPureTest :
    FunSpec({
        isolationMode = IsolationMode.InstancePerTest

        /** 排他收口双臂直测（rethrowMapped 纯函数——23P01 映射 42201 / 其余原样穿透） */
        test("排他收口——23P01 映射同文案 42201、其余 SQLState 原样穿透") {
            val original = SQLException("boom", "23505", 0)
            val mapped = rethrowMapped("23P01", 42, original)
            (mapped is KortexException).shouldBeTrue()
            mapped.message!!.contains("排他约束拦截").shouldBeTrue()
            mapped.message!!.contains("42").shouldBeTrue()
            val passed = rethrowMapped("23505", 42, original)
            passed shouldBeSameInstanceAs original
            val nullState = rethrowMapped(null, 1, original)
            nullState shouldBeSameInstanceAs original
        }
    })

// ---------- 替身下移到文件级私有（原类级 private 嵌套类——spec 构造 lambda 内不得声明 private 类型） ----------

/** resolve 三态桩（桥接测试缝——按预设返回，记录透传入参） */
private class StubResolution(
    private val outcome: ActorResolution,
) : ActorResolutionService {
    var lastActorId: String? = null

    override fun resolve(actorId: String): ActorResolution {
        lastActorId = actorId
        return outcome
    }
}
