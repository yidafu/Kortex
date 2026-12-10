package dev.yidafu.kortex.message.delivery.core

import dev.yidafu.kortex.message.delivery.domain.table.MergedEventSummary
import io.kotest.assertions.withClue
import io.kotest.core.spec.IsolationMode
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.booleans.shouldBeFalse
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldStartWith
import io.kotest.matchers.types.shouldBeSameInstanceAs
import java.time.Instant as JavaInstant
import java.time.OffsetDateTime
import java.time.ZoneOffset
import kotlinx.datetime.Instant

/*
 * 投递子域纯函数单测（幂等键两式 / 窗口槽位 / 合并正文拼接 /
 * 限速令牌桶 / 租约锚推进；真库行为面 = N3DeliveryPipelineIT 承载，本件只收口纯函数臂）。
 */
class DeliveryModelsTest :
    FunSpec({
        isolationMode = IsolationMode.InstancePerTest

        test("三层幂等第二层——独立行 unique_id 四段 NUL 连接 sha256 确定性") {
            val first = DeliveryModels.uniqueIdOf("e-1", "rule-a", "alice", "TO")
            val again = DeliveryModels.uniqueIdOf("e-1", "rule-a", "alice", "TO")
            withClue("同键确定性") { first shouldBe again }
            withClue("sha256 hex 全长") { first.length shouldBe 64 }
            // 语义位隔离：recipient_type（cc 语义位）变 → 键变；recipient 变 → 键变
            withClue("TO/CC 独立幂等域") { (first != DeliveryModels.uniqueIdOf("e-1", "rule-a", "alice", "CC")).shouldBeTrue() }
            withClue("收件人变键变") { (first != DeliveryModels.uniqueIdOf("e-1", "rule-a", "bob", "TO")).shouldBeTrue() }
            // NUL 分隔防拼接歧义（e-1|rule-a 与 e|1-rule-a 不同键）
            val segmentAmbiguous =
                DeliveryModels.uniqueIdOf("e-1", "rule-a", "x", "TO") != DeliveryModels.uniqueIdOf("e", "1-rule-a", "x", "TO")
            withClue("NUL 分隔防段界歧义") { segmentAmbiguous.shouldBeTrue() }
        }

        test("合并窗口槽位——ceil 分槽与窗口结束推算") {
            withClue("epoch 0 落第 1 槽") { DeliveryModels.windowSlotOf(0, 300) shouldBe 1L }
            DeliveryModels.windowSlotOf(1, 300) shouldBe 1L
            withClue("恰在窗界 = 窗口末秒归本槽（ceil）") { DeliveryModels.windowSlotOf(300, 300) shouldBe 1L }
            DeliveryModels.windowSlotOf(301, 300) shouldBe 2L
            DeliveryModels.windowSlotOf(600, 300) shouldBe 2L
            withClue("10000/300 = 33.34 → ceil 34") { DeliveryModels.windowSlotOf(10_000, 300) shouldBe 34L }
            // merge_group_key 与 unique_id 同构四段式（window_slot 为第三段）
            val key = DeliveryModels.mergeGroupKeyOf("rule-a", "alice", 34L, "TO")
            key.length shouldBe 64
            withClue("窗口锚确定性") { key shouldBe DeliveryModels.mergeGroupKeyOf("rule-a", "alice", 34L, "TO") }
            withClue("槽位变锚变") { (key != DeliveryModels.mergeGroupKeyOf("rule-a", "alice", 35L, "TO")).shouldBeTrue() }
            withClue("抄送独立窗口域") { (key != DeliveryModels.mergeGroupKeyOf("rule-a", "alice", 34L, "CC")).shouldBeTrue() }
        }

        test("合并正文拼接——主事件文 + 分隔 + 清单逐行；清单缺失降级原文") {
            val base = "主事件正文"
            val t1 = Instant.parse("2026-11-18T08:00:00Z")
            val t2 = Instant.parse("2026-11-18T08:02:30Z")
            withClue("清单缺失降级原文") { DeliveryModels.assembleMergedBody(base, null) shouldBe base }
            DeliveryModels.assembleMergedBody(base, emptyList()) shouldBe base
            // 单元素 = 主事件自身（[0]）——无追加行可拼，降级原文
            DeliveryModels.assembleMergedBody(base, listOf(MergedEventSummary("e-1", t1, "超期单"))) shouldBe base
            val merged =
                DeliveryModels.assembleMergedBody(
                    base,
                    listOf(
                        MergedEventSummary("e-1", t1, "超期单甲"),
                        MergedEventSummary("e-2", t2, "超期单乙"),
                    ),
                )
            withClue("主事件文在前") { merged shouldStartWith base }
            withClue("合并计数分隔") { merged shouldContain "—— 本次合并 2 条同规则事件 ——" }
            withClue("清单行 = MM-dd HH:mm 摘要（UTC 展示）") { merged shouldContain "· 11-18 08:02 超期单乙" }
        }

        test("运行态错误留痕——errorCode 前缀形态 take 500 截断") {
            DeliveryModels.errorText(DeliveryModels.ERR_SEND_TIMEOUT, null) shouldBe "SEND_TIMEOUT: "
            DeliveryModels.errorText(DeliveryModels.ERR_CHANNEL_DISABLED, "渠道停用") shouldBe "CHANNEL_DISABLED: 渠道停用"
            val long = DeliveryModels.errorText("X", "y".repeat(600))
            withClue("take(500) 截断") { long.length shouldBe 500 }
        }

        test("租约锚——advance 推进后回写前置取推进值") {
            val t0 = OffsetDateTime.ofInstant(JavaInstant.parse("2026-11-18T08:00:00Z"), ZoneOffset.UTC)
            val t1 = t0.plusSeconds(10)
            val lease = SendLease(t0)
            lease.value shouldBe t0
            withClue("推进 = 心跳续期新值") { lease.advance(t1).value shouldBe t1 }
        }

        test("令牌桶——rate=1 首发消费次发让路 时间回填平滑") {
            var now = 0L
            val bucket = TokenBucket(1) { now }
            withClue("首发消费（满桶）") { bucket.tryAcquire().shouldBeTrue() }
            now += 1_000 // +1s → 回填 1/60 枚 < 1
            withClue("令牌不足让路（U6 #7 触发面）") { bucket.tryAcquire().shouldBeFalse() }
            now += 59_000 // 累计 60s → 回填 1 枚
            withClue("满一分钟回填 1 枚可再消费") { bucket.tryAcquire().shouldBeTrue() }
        }

        test("令牌桶——rate 大于 1 容量封顶与连续消费") {
            var now = 0L
            val bucket = TokenBucket(5) { now }
            repeat(5) { withClue("满桶 5 连发") { bucket.tryAcquire().shouldBeTrue() } }
            withClue("耗尽让路") { bucket.tryAcquire().shouldBeFalse() }
            now += 120_000 // 2 分钟 → 回填 10 封顶 5
            repeat(5) { withClue("回填至容量封顶") { bucket.tryAcquire().shouldBeTrue() } }
            bucket.tryAcquire().shouldBeFalse()
        }

        test("令牌桶——真实时钟缺省构造（System 时钟默认路径）") {
            withClue("缺省时钟构造可用（真实时钟单发）") { TokenBucket(1).tryAcquire().shouldBeTrue() }
        }

        test("令牌桶注册表——per-channel 惰性建桶同键复用") {
            var now = 0L
            val registry = TokenBucketRegistry { now }
            val a = registry.forChannel("ch-a", 1)
            withClue("同键复用既有桶（限速变更不换桶——TTL 缓存侧承载）") { registry.forChannel("ch-a", 99) shouldBeSameInstanceAs a }
            withClue("异键独立桶") { (registry.forChannel("ch-b", 1) !== a).shouldBeTrue() }
        }
    })
