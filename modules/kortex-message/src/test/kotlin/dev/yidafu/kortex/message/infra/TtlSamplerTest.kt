package dev.yidafu.kortex.message.infra

import kotlin.test.Test
import kotlin.test.assertEquals

/*
 * TTL 采样器单测（Gauge 抓取降频收口——TTL 窗口内复用上次采样值，过期才重算；§2.5-① 30s TTL 口径
 * 以短 TTL 等价验证）。
 */
class TtlSamplerTest {
    @Test
    fun `TTL 窗口内复用上次采样值`() {
        val sampler = TtlSampler(ttlMs = 60_000)
        var loadCount = 0
        assertEquals(
            1.0,
            sampler.sample {
                loadCount++
                1.0
            },
        )
        // 窗口内二次采样：不重算（loader 不执行），返回缓存值
        assertEquals(
            1.0,
            sampler.sample {
                loadCount++
                2.0
            },
        )
        assertEquals(1, loadCount)
    }

    @Test
    fun `TTL 过期后重算新值`() {
        val sampler = TtlSampler(ttlMs = 1)
        assertEquals(1.0, sampler.sample { 1.0 })
        // TTL 1ms——越过窗口即重算
        Thread.sleep(5)
        assertEquals(2.0, sampler.sample { 2.0 })
    }

    @Test
    fun `首采样无缓存直达 loader`() {
        val sampler = TtlSampler(ttlMs = 60_000)
        assertEquals(7.0, sampler.sample { 7.0 })
    }
}
