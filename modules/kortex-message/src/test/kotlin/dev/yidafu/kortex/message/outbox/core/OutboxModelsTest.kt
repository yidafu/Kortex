package dev.yidafu.kortex.message.outbox.core

import io.kotest.core.spec.IsolationMode
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

/*
 * 退避纯函数与常量族单测（N1 ④ 的序列断言底稿：60/120/240/480/960/封顶 1800）。
 */
class OutboxModelsTest :
    FunSpec({
        isolationMode = IsolationMode.InstancePerTest

        test("退避序列 60s 起步指数翻倍封顶 30min") {
            OutboxModels.backoffSeconds(0) shouldBe 60L
            OutboxModels.backoffSeconds(1) shouldBe 120L
            OutboxModels.backoffSeconds(2) shouldBe 240L
            OutboxModels.backoffSeconds(3) shouldBe 480L
            OutboxModels.backoffSeconds(4) shouldBe 960L
            // 60 shl 5 = 1920 → 封顶 1800；n 继续放大恒 1800
            OutboxModels.backoffSeconds(5) shouldBe 1800L
            OutboxModels.backoffSeconds(6) shouldBe 1800L
            OutboxModels.backoffSeconds(7) shouldBe 1800L
            OutboxModels.backoffSeconds(100) shouldBe 1800L
        }

        test("零计数起步基期 60s") {
            OutboxModels.backoffSeconds(0) shouldBe 60L
        }

        test("批常量对齐设计口径") {
            OutboxModels.MATCH_BATCH shouldBe 100
            OutboxModels.MATCH_RETRY_MAX shouldBe 8
        }
    })
