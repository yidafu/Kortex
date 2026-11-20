package dev.yidafu.kortex.message.delivery.core

import dev.yidafu.kortex.common.crypto.CryptoBox
import dev.yidafu.kortex.message.delivery.domain.table.MergedEventSummary
import java.time.OffsetDateTime
import java.util.concurrent.ConcurrentHashMap
import kotlinx.datetime.Instant

/*
 * 投递子域常量族与纯函数 / 投递器可变态载体（消息通知域核心设计 §2.5.7 DeliveryModels 行——
 * 常量起步内置不进 yaml，转配置随压测证据 §7-11；TokenBucket / SendLease 为投递器内可变态、
 * 单投递器实例私有〔单实例 D9 口径，多实例 §7-7〕）。
 */
object DeliveryModels {
    /** 单批投递（§2.5.4 deliverDueBatch limit=50） */
    const val DELIVER_BATCH = 50

    /** 悬挂回收批界（§2.5.4 recoverHanging 批 100） */
    const val RECOVER_BATCH = 100

    /** 悬挂回收窗口（秒）——SENDING 滞留超窗置回 PENDING（§1.2-7 / M-7 渠道超时硬约束对照面） */
    const val HANGING_WINDOW_SECONDS = 300L

    /** 认领租约心跳切片（秒）——发送等待按 10s 切片轮询，切片间隙 CAS 续期（U6 #8，§2.5.4） */
    const val HEARTBEAT_SLICE_SECONDS = 10L

    /** 限速让路退让（秒）——RATE_LIMITED 独立分支 +15s 置回 PENDING（U6 #7） */
    const val RATE_LIMIT_DEFER_SECONDS = 15L

    /** 死信导出行上限（§2.6.1 #19——上限 10000 行如实截断） */
    const val EXPORT_LIMIT = 10_000

    /** 运行态失败 errorCode 词表（不进五位错误码段——走重试链路，§2.5.5） */
    const val ERR_CHANNEL_DISABLED = "CHANNEL_DISABLED"
    const val ERR_CHANNEL_NOT_REGISTERED = "CHANNEL_NOT_REGISTERED"
    const val ERR_SEND_TIMEOUT = "SEND_TIMEOUT"
    const val ERR_ADAPTER_ERROR = "ADAPTER_ERROR"
    const val ERR_IN_SITE_INSERT_FAILED = "IN_SITE_INSERT_FAILED"

    /** 运行态错误留痕统一形态（errorCode: message take(500)，§2.3.1 last_error 行注记） */
    fun errorText(
        errorCode: String,
        detail: String?,
    ): String = "$errorCode: ${detail.orEmpty()}".take(500)

    /**
     * 三层幂等第二层两式（§2.5.10②，NUL 分隔符 ␀；hex 编码走平台 sha256Hex 负字节掩码定式）：
     * 独立行 unique_id = sha256(event_id ␀ rule_key ␀ recipient_id ␀ recipient_type)——
     * recipient_type 为 cc 语义位（抄送独立幂等域）。
     */
    fun uniqueIdOf(
        eventId: String,
        ruleKey: String,
        recipientId: String,
        recipientType: String,
    ): String = CryptoBox.sha256Hex(listOf(eventId, ruleKey, recipientId, recipientType).joinToString(NUL).toByteArray(Charsets.UTF_8))

    /**
     * 合并行窗口幂等锚（§2.5.10②④）：merge_group_key = sha256(rule_key ␀ recipient ␀ window_slot
     * ␀ recipient_type)——合并行 unique_id 同值。
     */
    fun mergeGroupKeyOf(
        ruleKey: String,
        recipientId: String,
        windowSlot: Long,
        recipientType: String,
    ): String =
        CryptoBox.sha256Hex(
            listOf(ruleKey, recipientId, windowSlot.toString(), recipientType).joinToString(NUL).toByteArray(Charsets.UTF_8),
        )

    /**
     * 合并窗口槽位（§2.5.10④）：window_slot = ceil(occurred_at / window)——窗口覆盖
     * [(slot-1)·w, slot·w)；窗口结束时刻 = slot·w（消息行 next_attempt_at）。
     * 槽位自 1 起算（非正 epoch 漂移行归首槽——窗口锚恒面向未来，next_attempt_at 不落过去）。
     */
    fun windowSlotOf(
        occurredAtEpochSecond: Long,
        windowSec: Int,
    ): Long = ((occurredAtEpochSecond + windowSec - 1) / windowSec).coerceAtLeast(1)

    /**
     * 合并行投递正文拼接（§2.5.4——主事件落库文 + `—— 本次合并 N 条同规则事件 ——` +
     * merged_events[1..] 逐条 `· MM-dd HH:mm 摘要`；清单解析失败降级原文不阻断投递）。
     */
    fun assembleMergedBody(
        baseBody: String,
        mergedEvents: List<MergedEventSummary>?,
    ): String {
        if (mergedEvents.isNullOrEmpty() || mergedEvents.size <= 1) return baseBody
        return buildString {
            append(baseBody)
            append(MERGE_SEPARATOR_PREFIX).append(mergedEvents.size).append(MERGE_SEPARATOR_SUFFIX)
            mergedEvents.drop(1).forEach { summary ->
                append('\n')
                append("· ").append(displayTime(summary.occurredAt)).append(' ').append(summary.summary)
            }
        }
    }

    /** 摘要时刻展示形态（`MM-dd HH:mm` UTC——清单行时刻锚；epoch 瞬时格式化无失败面） */
    internal fun displayTime(occurredAt: Instant): String {
        val zdt =
            java.time.Instant
                .ofEpochMilli(occurredAt.toEpochMilliseconds())
                .atZone(java.time.ZoneOffset.UTC)
        return java.time.format.DateTimeFormatter
            .ofPattern("MM-dd HH:mm")
            .format(zdt)
    }

    private const val NUL = "\u0000"
    private const val MERGE_SEPARATOR_PREFIX = "\n—— 本次合并 "
    private const val MERGE_SEPARATOR_SUFFIX = " 条同规则事件 ——"
}

/**
 * 渠道发送配置投影（ChannelDirectory 缓存载体——投递管道限速/重试/超时/启停守卫取值源；
 * 「同名键同载体」坑④纪律：配置消费与渲染回退键共用同一 ChannelDirectory 缓存，不建第二载体）。
 */
data class ChannelSendConfig(
    val enabled: Boolean,
    val rateLimitPerMin: Int,
    val retryMax: Int,
    val sendTimeoutSec: Int,
) {
    companion object {
        /** 无配置行缺省（ChannelConfigStore.kt:137-147 口径——缺省行语义：ENABLED / 不限速 / retry 5 / 超时 60s） */
        val DEFAULT = ChannelSendConfig(enabled = true, rateLimitPerMin = 0, retryMax = 5, sendTimeoutSec = 60)
    }
}

/** 认领租约锚（§2.5.4——sending_since 当前值；心跳 CAS 续期推进后回写前置比对取推进值） */
data class SendLease(
    val value: OffsetDateTime,
) {
    /** 续期推进（renewLease CAS 成功后推进本锚——回写前置 = 推进后的租约当前值） */
    fun advance(renewedAt: OffsetDateTime): SendLease = SendLease(renewedAt)
}

/**
 * 合并窗口落库三态（§2.5.10④）：CREATED = 本事件建行（首事件）/ APPENDED = 窗口内追加成功
 * （含同事件重放幂等跳过）/ DOWNGRADED = 窗口已关闭（已投递/发送中）→ 降级独立消息。
 */
enum class MergeOutcome {
    CREATED,
    APPENDED,
    DOWNGRADED,
}

/**
 * 渠道令牌桶（§2.5-④ 单实例内存 / §2.5.10⑤——每分钟按比率平滑回填、tokens≥1 消费；
 * rate_limit_per_min ≤0 不限速不建桶。回填按流逝时间折算小数 token——突发平滑为持续流，
 * 测试无真实时钟依赖）。
 */
class TokenBucket(
    private val ratePerMin: Int,
    private val nowMillis: () -> Long = System::currentTimeMillis,
) {
    private val capacity = ratePerMin.coerceAtLeast(1).toDouble()
    private var tokens = capacity
    private var lastRefillAt = nowMillis()

    /** 消费一枚令牌（≥1 消费；不足 = false → 调用方 RATE_LIMITED 让路 +15s，U6 #7） */
    fun tryAcquire(): Boolean {
        refill()
        if (tokens < 1.0) return false
        tokens -= 1.0
        return true
    }

    private fun refill() {
        val now = nowMillis()
        val elapsedMinutes = (now - lastRefillAt).coerceAtLeast(0) / 60_000.0
        if (elapsedMinutes <= 0.0) return
        tokens = (tokens + elapsedMinutes * ratePerMin.coerceAtLeast(1)).coerceAtMost(capacity)
        lastRefillAt = now
    }
}

/** 渠道令牌桶注册表（per-channel 惰性建桶——投递器实例私有，单实例 D9 口径） */
class TokenBucketRegistry(
    private val nowMillis: () -> Long = System::currentTimeMillis,
) {
    private val buckets = ConcurrentHashMap<String, TokenBucket>()

    /** 取渠道桶（缺桶按当前限速建；限速 0 不建桶——调用方不限速直通） */
    fun forChannel(
        channelKey: String,
        ratePerMin: Int,
    ): TokenBucket = buckets.computeIfAbsent(channelKey) { TokenBucket(ratePerMin, nowMillis) }
}
