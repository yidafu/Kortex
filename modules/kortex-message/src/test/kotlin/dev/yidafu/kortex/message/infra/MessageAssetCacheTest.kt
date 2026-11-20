package dev.yidafu.kortex.message.infra

import dev.yidafu.kortex.message.outbox.core.MessageClock
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals

/*
 * 域内资产 TTL 缓存单测（§2.7——TTL 复用 / 过期重装载 / 变更失效三臂；§2.5.7 MessageClock 单源）。
 */
class MessageAssetCacheTest {
    private class MutableClock(
        start: Instant,
    ) : Clock() {
        private var current = start

        override fun getZone(): ZoneId = ZoneOffset.UTC

        override fun withZone(zone: ZoneId): Clock = this

        override fun instant(): Instant = current

        fun advance(delta: Duration) {
            current = current.plus(delta)
        }
    }

    @Test
    fun `TTL 内复用装载值 过期重装载`() {
        val clock = MutableClock(Instant.parse("2026-11-17T00:00:00Z"))
        var loads = 0
        val cache = MessageAssetCache(clock = MessageClock(clock)) { ++loads }
        assertEquals(1, cache.get())
        assertEquals(1, cache.get(), "TTL 窗口内复用不重装载")
        clock.advance(Duration.ofSeconds(61))
        assertEquals(2, cache.get(), "TTL 过期重装载")
        assertEquals(2, loads)
    }

    @Test
    fun `evict 变更失效后首读重装载`() {
        val clock = MutableClock(Instant.parse("2026-11-17T00:00:00Z"))
        var loads = 0
        val cache = MessageAssetCache(clock = MessageClock(clock)) { ++loads }
        cache.get()
        cache.evict()
        assertEquals(2, cache.get(), "失效后首读重装载")
    }

    @Test
    fun `并发装载——等待线程双检后复用先到线程新装载值（不重复装载）`() {
        val clock = MutableClock(Instant.parse("2026-11-17T00:00:00Z"))
        val firstGate = java.util.concurrent.CountDownLatch(1)
        val releaseGate = java.util.concurrent.CountDownLatch(1)
        var loads = 0
        val cache =
            MessageAssetCache(clock = MessageClock(clock)) {
                ++loads
                if (loads == 1) {
                    firstGate.countDown()
                    releaseGate.await()
                }
                loads
            }
        val results = java.util.concurrent.ConcurrentHashMap<String, Int>()
        // 线程 A 首装载（在锁内阻塞于 releaseGate）；线程 B 拿不到锁、A 装载完成后双检命中新值
        val a =
            Thread {
                results["a"] = cache.get()
            }
        val b =
            Thread {
                firstGate.await()
                results["b"] = cache.get()
            }
        a.start()
        b.start()
        firstGate.await()
        // 确定性时序：等 b 进入 BLOCKED（阻塞于 synchronized——volatile 读已错过且必错过）再放行 A，
        // 消除「B 晚到走 volatile 命中臂」的调度竞态（全量套件下偶发双检臂漏测的根因）
        val deadline = System.currentTimeMillis() + 5_000
        while (b.state != Thread.State.BLOCKED && System.currentTimeMillis() < deadline) {
            Thread.sleep(10)
        }
        releaseGate.countDown()
        a.join(5_000)
        b.join(5_000)
        assertEquals(1, loads, "B 双检命中 A 装载值——零二次装载")
        assertEquals(1, results["a"])
        assertEquals(1, results["b"])
    }
}
