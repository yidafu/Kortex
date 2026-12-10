package dev.yidafu.kortex.message.infra

import io.kotest.core.spec.IsolationMode
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

/*
 * TTL 采样器单测（Gauge 抓取降频收口——TTL 窗口内复用上次采样值，过期才重算；30s TTL 口径
 * 以短 TTL 等价验证）。
 */
class TtlSamplerTest :
    FunSpec({
        isolationMode = IsolationMode.InstancePerTest

        test("TTL 窗口内复用上次采样值") {
            val sampler = TtlSampler(ttlMs = 60_000)
            var loadCount = 0
            sampler.sample {
                loadCount++
                1.0
            } shouldBe 1.0
            // 窗口内二次采样：不重算（loader 不执行），返回缓存值
            sampler.sample {
                loadCount++
                2.0
            } shouldBe 1.0
            loadCount shouldBe 1
        }

        test("TTL 过期后重算新值") {
            val sampler = TtlSampler(ttlMs = 1)
            sampler.sample { 1.0 } shouldBe 1.0
            // TTL 1ms——越过窗口即重算
            @Suppress("SleepInsteadOfDelay") // TTL 口径 = 真实墙钟；刻意阻塞跨窗，挂起会引入调度重排
            Thread.sleep(5)
            sampler.sample { 2.0 } shouldBe 2.0
        }

        test("首采样无缓存直达 loader") {
            val sampler = TtlSampler(ttlMs = 60_000)
            sampler.sample { 7.0 } shouldBe 7.0
        }
    })
