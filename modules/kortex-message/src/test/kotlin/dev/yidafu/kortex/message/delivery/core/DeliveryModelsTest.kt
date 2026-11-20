package dev.yidafu.kortex.message.delivery.core

import java.time.OffsetDateTime
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.datetime.Instant

/*
 * 投递子域纯函数单测（消息通知域核心设计 §2.5.10②④——幂等键两式 / 窗口槽位 / 合并正文拼接 /
 * 限速令牌桶 / 租约锚推进；真库行为面 = N3DeliveryPipelineIT 承载，本件只收口纯函数臂）。
 */
class DeliveryModelsTest {
    @Test
    fun `三层幂等第二层——独立行 unique_id 四段 NUL 连接 sha256 确定性`() {
        val first = DeliveryModels.uniqueIdOf("e-1", "rule-a", "alice", "TO")
        val again = DeliveryModels.uniqueIdOf("e-1", "rule-a", "alice", "TO")
        assertEquals(first, again, "同键确定性")
        assertEquals(64, first.length, "sha256 hex 全长")
        // 语义位隔离：recipient_type（cc 语义位）变 → 键变；recipient 变 → 键变
        assertTrue(first != DeliveryModels.uniqueIdOf("e-1", "rule-a", "alice", "CC"), "TO/CC 独立幂等域")
        assertTrue(first != DeliveryModels.uniqueIdOf("e-1", "rule-a", "bob", "TO"), "收件人变键变")
        // NUL 分隔防拼接歧义（e-1|rule-a 与 e|1-rule-a 不同键）
        assertTrue(
            DeliveryModels.uniqueIdOf("e-1", "rule-a", "x", "TO") != DeliveryModels.uniqueIdOf("e", "1-rule-a", "x", "TO"),
            "NUL 分隔防段界歧义",
        )
    }

    @Test
    fun `合并窗口槽位——ceil 分槽与窗口结束推算`() {
        assertEquals(1L, DeliveryModels.windowSlotOf(0, 300), "epoch 0 落第 1 槽")
        assertEquals(1L, DeliveryModels.windowSlotOf(1, 300))
        assertEquals(1L, DeliveryModels.windowSlotOf(300, 300), "恰在窗界 = 窗口末秒归本槽（ceil）")
        assertEquals(2L, DeliveryModels.windowSlotOf(301, 300))
        assertEquals(2L, DeliveryModels.windowSlotOf(600, 300))
        assertEquals(34L, DeliveryModels.windowSlotOf(10_000, 300), "10000/300 = 33.34 → ceil 34")
        // merge_group_key 与 unique_id 同构四段式（window_slot 为第三段）
        val key = DeliveryModels.mergeGroupKeyOf("rule-a", "alice", 34L, "TO")
        assertEquals(64, key.length)
        assertEquals(key, DeliveryModels.mergeGroupKeyOf("rule-a", "alice", 34L, "TO"), "窗口锚确定性")
        assertTrue(key != DeliveryModels.mergeGroupKeyOf("rule-a", "alice", 35L, "TO"), "槽位变锚变")
        assertTrue(key != DeliveryModels.mergeGroupKeyOf("rule-a", "alice", 34L, "CC"), "抄送独立窗口域")
    }

    @Test
    fun `合并正文拼接——主事件文 + 分隔 + 清单逐行；清单缺失降级原文`() {
        val base = "主事件正文"
        val t1 = Instant.parse("2026-11-18T08:00:00Z")
        val t2 = Instant.parse("2026-11-18T08:02:30Z")
        assertEquals(base, DeliveryModels.assembleMergedBody(base, null), "清单缺失降级原文")
        assertEquals(base, DeliveryModels.assembleMergedBody(base, emptyList()))
        // 单元素 = 主事件自身（[0]）——无追加行可拼，降级原文
        assertEquals(
            base,
            DeliveryModels.assembleMergedBody(
                base,
                listOf(
                    dev.yidafu.kortex.message.delivery.domain.table
                        .MergedEventSummary("e-1", t1, "超期单"),
                ),
            ),
        )
        val merged =
            DeliveryModels.assembleMergedBody(
                base,
                listOf(
                    dev.yidafu.kortex.message.delivery.domain.table
                        .MergedEventSummary("e-1", t1, "超期单甲"),
                    dev.yidafu.kortex.message.delivery.domain.table
                        .MergedEventSummary("e-2", t2, "超期单乙"),
                ),
            )
        assertTrue(merged.startsWith(base), "主事件文在前")
        assertTrue(merged.contains("—— 本次合并 2 条同规则事件 ——"), "合并计数分隔")
        assertTrue(merged.contains("· 11-18 08:02 超期单乙"), "清单行 = MM-dd HH:mm 摘要（UTC 展示）")
    }

    @Test
    fun `运行态错误留痕——errorCode 前缀形态 take 500 截断`() {
        assertEquals("SEND_TIMEOUT: ", DeliveryModels.errorText(DeliveryModels.ERR_SEND_TIMEOUT, null))
        assertEquals("CHANNEL_DISABLED: 渠道停用", DeliveryModels.errorText(DeliveryModels.ERR_CHANNEL_DISABLED, "渠道停用"))
        val long = DeliveryModels.errorText("X", "y".repeat(600))
        assertEquals(500, long.length, "take(500) 截断")
    }

    @Test
    fun `租约锚——advance 推进后回写前置取推进值`() {
        val t0 = OffsetDateTime.ofInstant(java.time.Instant.parse("2026-11-18T08:00:00Z"), ZoneOffset.UTC)
        val t1 = t0.plusSeconds(10)
        val lease = SendLease(t0)
        assertEquals(t0, lease.value)
        assertEquals(t1, lease.advance(t1).value, "推进 = 心跳续期新值")
    }

    @Test
    fun `令牌桶——rate=1 首发消费次发让路 时间回填平滑`() {
        var now = 0L
        val bucket = TokenBucket(1) { now }
        assertTrue(bucket.tryAcquire(), "首发消费（满桶）")
        now += 1_000 // +1s → 回填 1/60 枚 < 1
        assertFalse(bucket.tryAcquire(), "令牌不足让路（U6 #7 触发面）")
        now += 59_000 // 累计 60s → 回填 1 枚
        assertTrue(bucket.tryAcquire(), "满一分钟回填 1 枚可再消费")
    }

    @Test
    fun `令牌桶——rate 大于 1 容量封顶与连续消费`() {
        var now = 0L
        val bucket = TokenBucket(5) { now }
        repeat(5) { assertTrue(bucket.tryAcquire(), "满桶 5 连发") }
        assertFalse(bucket.tryAcquire(), "耗尽让路")
        now += 120_000 // 2 分钟 → 回填 10 封顶 5
        repeat(5) { assertTrue(bucket.tryAcquire(), "回填至容量封顶") }
        assertFalse(bucket.tryAcquire())
    }

    @Test
    fun `令牌桶——真实时钟缺省构造（System 时钟默认路径）`() {
        assertTrue(TokenBucket(1).tryAcquire(), "缺省时钟构造可用（真实时钟单发）")
    }

    @Test
    fun `令牌桶注册表——per-channel 惰性建桶同键复用`() {
        var now = 0L
        val registry = TokenBucketRegistry { now }
        val a = registry.forChannel("ch-a", 1)
        assertTrue(registry.forChannel("ch-a", 99) === a, "同键复用既有桶（限速变更不换桶——TTL 缓存侧承载）")
        assertTrue(registry.forChannel("ch-b", 1) !== a, "异键独立桶")
    }
}
