package dev.yidafu.kortex.workforce.core

import dev.yidafu.kortex.common.actor.ActorResolutionOutcome
import dev.yidafu.kortex.common.actor.ActorSnapshot
import dev.yidafu.kortex.workforce.api.ActorResolution
import dev.yidafu.kortex.workforce.api.ActorResolutionService
import dev.yidafu.kortex.workforce.org.core.ProxyService
import dev.yidafu.kortex.workforce.org.core.rethrowMapped
import java.time.OffsetDateTime
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/*
 * W4 纯 JVM 面（§5.1 W4 单测行）：'[)' 区间命中纯函数 / 缺位供给语义（RosterViewStub）/
 * actor 桥三态投影（ActorResolutionService 接口缝直供——仓储零依赖）/ SQLState 对齐锚。
 */
class WorkforceApiPureTest {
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

    @Test
    fun `区间命中——引号开闭边界矩阵（start 含 end 开、open-end 长期）`() {
        val utc = ZoneOffset.UTC
        val start = OffsetDateTime.of(2026, 11, 1, 0, 0, 0, 0, utc)
        val end = OffsetDateTime.of(2026, 11, 10, 0, 0, 0, 0, utc)
        val atStart = OffsetDateTime.of(2026, 11, 1, 0, 0, 0, 0, utc)
        val atEnd = OffsetDateTime.of(2026, 11, 10, 0, 0, 0, 0, utc)
        val middle = OffsetDateTime.of(2026, 11, 5, 0, 0, 0, 0, utc)
        assertTrue(WorkforceApiImpl.coversInterval(start, end, middle))
        assertTrue(WorkforceApiImpl.coversInterval(start, end, atStart)) // start 含（闭）
        assertFalse(WorkforceApiImpl.coversInterval(start, end, atEnd)) // end 开
        assertTrue(WorkforceApiImpl.coversInterval(start, null, OffsetDateTime.of(2099, 1, 1, 0, 0, 0, 0, utc))) // 长期含晚于 start
        assertFalse(WorkforceApiImpl.coversInterval(start, null, OffsetDateTime.of(2020, 1, 1, 0, 0, 0, 0, utc))) // 长期早于 start 不命中
    }

    @Test
    fun `缺位供给——RosterViewStub 四面恒缺省`() {
        val stub = RosterViewStub()
        val epoch = kotlinx.datetime.Instant.fromEpochMilliseconds(0)
        assertTrue(stub.onDuty(epoch, listOf(1L, 2L)).isEmpty())
        assertEquals(null, stub.dutySequence(epoch, rosterKey = "r"))
        assertEquals(null, stub.dateType(kotlinx.datetime.LocalDate(2026, 11, 13)))
        assertEquals(null, stub.slotType(epoch))
    }

    @Test
    fun `actor 桥三态投影——规范快照全字段直传与入参透传`() {
        // 用四字段互异的黄金快照：原测试只断言「自己刚塞进去的 username」，
        // 桥若把 personId / name / orgId 丢掉或串位，测试照样绿（测试自证）。
        val snapshot =
            ActorSnapshot(username = "actor-7", personId = "P-7001", name = "张甲", orgId = "ORG-42")

        val resolvedStub = StubResolution(ActorResolution.ResolvedActor(snapshot))
        val resolvedOutcome = ActorResolutionBridge(resolvedStub).resolve("actor-7") as ActorResolutionOutcome.Resolved
        assertEquals(
            ActorSnapshot(username = "actor-7", personId = "P-7001", name = "张甲", orgId = "ORG-42"),
            resolvedOutcome.snapshot,
            "ResolvedActor 必须把规范快照全字段原样投影到 common 出口",
        )
        assertEquals("actor-7", resolvedStub.lastActorId, "actorId 必须原样透传到域解析服务")

        val notFoundStub = StubResolution(ActorResolution.NotFound)
        assertEquals(ActorResolutionOutcome.NotFound, ActorResolutionBridge(notFoundStub).resolve("ghost"))
        assertEquals("ghost", notFoundStub.lastActorId)

        val resignedStub = StubResolution(ActorResolution.Resigned)
        assertEquals(ActorResolutionOutcome.Resigned, ActorResolutionBridge(resignedStub).resolve("demo-carol"))
        assertEquals("demo-carol", resignedStub.lastActorId)
    }

    @Test
    fun `桥每次 resolve 恰好委托一次且不做隐式缓存`() {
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
        assertEquals(ActorResolutionOutcome.NotFound, bridge.resolve("a"))
        assertEquals(ActorResolutionOutcome.NotFound, bridge.resolve("b"))
        assertEquals(2, counting.calls, "每次 resolve 必须恰好委托一次")
    }

    @Test
    fun `排他 SQLState 常量对齐 PG exclusion_violation`() {
        assertEquals("23P01", ProxyService.SQLSTATE_EXCLUSION)
    }
}

class ProxyExclusionPureTest {
    /** 排他收口双臂直测（rethrowMapped 纯函数——23P01 映射 42201 / 其余原样穿透） */
    @Test
    fun `排他收口——23P01 映射同文案 42201、其余 SQLState 原样穿透`() {
        val original = java.sql.SQLException("boom", "23505", 0)
        val mapped = rethrowMapped("23P01", 42, original)
        assertTrue(mapped is dev.yidafu.kortex.common.api.KortexException)
        assertTrue(mapped.message!!.contains("排他约束拦截"))
        assertTrue(mapped.message!!.contains("42"))
        val passed = rethrowMapped("23505", 42, original)
        assertTrue(passed === original)
        val nullState = rethrowMapped(null, 1, original)
        assertTrue(nullState === original)
    }
}
