package dev.yidafu.kortex.message.channel.core

import dev.yidafu.kortex.common.actor.ActorContext
import dev.yidafu.kortex.common.api.ErrorCodes
import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.common.api.audit.AuditEntry
import dev.yidafu.kortex.common.api.audit.AuditRecorder
import dev.yidafu.kortex.message.channel.domain.repository.MsgChannelRepository
import dev.yidafu.kortex.message.channel.domain.repository.MsgHealthLogRepository
import dev.yidafu.kortex.message.channel.domain.table.MsgChannelRow
import dev.yidafu.kortex.message.channel.domain.table.MsgHealthLogRow
import dev.yidafu.kortex.message.core.MessageErrorCodes.MSG_CHANNEL_NOT_FOUND
import dev.yidafu.kortex.message.delivery.domain.repository.SendLogRepository
import dev.yidafu.kortex.message.infra.MessageRegistrar
import dev.yidafu.kortex.message.outbox.core.MessageClock
import dev.yidafu.kortex.message.rule.domain.repository.MsgRuleRepository
import dev.yidafu.kortex.message.template.domain.repository.MsgTemplateRepository
import java.time.OffsetDateTime
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

/*
 * 渠道管理服务（消息通知域核心设计 §2.5.7 ChannelAdminService 行——原仓 ChannelAdminService.kt
 * 行为基线；@Transactional 挂 core 服务〔core 唯一事务层，规则 5〕；§2.6.1 #11-15 渠道端点族）。
 * 渠道为注册资产（D12）——无新建/删除端点；列表 = 注册表投影 ∪ 配置行（无行时投影缺省行）；
 * 更新 = 字段级合并（null = 保持既有；version_no CAS；config_ciphertext 一期无消费方透传不动
 * ——加密面随外发渠道批 §7-2）；health-check 探活经适配器执行 + 留痕行与渠道行健康位同事务；
 * usage = 规则/模板引用反查 + 近 24h 投递量。
 */
@Service
@Suppress("LongParameterList") // 依赖直注（扇入汇聚点——渠道管理端 = 目录/健康/引用反查/发送日志四域汇聚，拆分损害内聚）
class ChannelAdminService(
    private val channelRepository: MsgChannelRepository,
    private val healthLogRepository: MsgHealthLogRepository,
    private val ruleRepository: MsgRuleRepository,
    private val templateRepository: MsgTemplateRepository,
    private val sendLogRepository: SendLogRepository,
    private val registrar: MessageRegistrar,
    private val auditRecorder: AuditRecorder,
    private val clock: MessageClock,
) {
    /** 渠道列表（注册表投影 ∪ 配置行——in-site 无行时投影缺省行，§2.6.1 #11） */
    @Transactional(rollbackFor = [Exception::class])
    fun list(): List<MsgChannelRow> {
        val rows = channelRepository.listAll().associateBy { it.channelKey }
        val keys = registrar.registeredKeys() + rows.keys
        return keys.map { key -> rows[key] ?: defaultAdapterRow(key) }.sortedBy { it.channelKey }
    }

    /** 渠道详情（注册资产缺行 = 缺省投影行；双缺 40405） */
    @Transactional(rollbackFor = [Exception::class])
    fun get(channelKey: String): MsgChannelRow =
        channelRepository.findByKey(channelKey)
            ?: registrar.adapterFor(channelKey)?.let { defaultAdapterRow(channelKey) }
            ?: throw KortexException(MSG_CHANNEL_NOT_FOUND, "消息渠道未注册：$channelKey")

    /**
     * 更新（字段级合并——null 字段保持既有；version_no CAS 冲突 409；configCiphertext 一期无
     * 消费方恒透传不动）。status 值域 ENABLED/DISABLED，非法值 422。
     */
    @Transactional(rollbackFor = [Exception::class])
    @Suppress("LongParameterList") // 字段级合并 = wire upsert 载荷 1:1 直传（RuleService.update 同款口径）
    fun update(
        channelKey: String,
        name: String?,
        defaultTemplateKey: String?,
        rateLimitPerMin: Int?,
        retryMax: Int?,
        sendTimeoutSec: Int?,
        status: String?,
        expectedVersionNo: Long?,
    ): MsgChannelRow {
        val existing =
            channelRepository.findByKey(channelKey)
                ?: throw KortexException(MSG_CHANNEL_NOT_FOUND, "消息渠道未注册：$channelKey")
        val expected =
            expectedVersionNo
                ?: throw KortexException(ErrorCodes.VALIDATION_FAILED, "更新须携带乐观锁 versionNo")
        status?.takeIf { it != STATUS_ENABLED && it != STATUS_DISABLED }?.let {
            throw KortexException(ErrorCodes.VALIDATION_FAILED, "渠道状态值域非法：$it")
        }
        if (sendTimeoutSec != null && sendTimeoutSec >= HANGING_WINDOW_SECONDS) {
            // M-7 硬约束：渠道发送超时必须 < 悬挂回收窗口 5min（超窗 = 发送中租约被回收误判重复外发）
            throw KortexException(ErrorCodes.VALIDATION_FAILED, "send_timeout_sec 须 < 悬挂回收窗口 300s：$sendTimeoutSec")
        }
        val updated =
            channelRepository.updateDetails(
                channelKey,
                name ?: existing.name,
                defaultTemplateKey ?: existing.defaultTemplateKey,
                rateLimitPerMin ?: existing.rateLimitPerMin,
                retryMax ?: existing.retryMax,
                sendTimeoutSec ?: existing.sendTimeoutSec,
                status ?: existing.status,
                expected,
                actorKey(),
            ) ?: throw KortexException(ErrorCodes.VERSION_CONFLICT, "渠道已被他人修改，请刷新重试：$channelKey")
        audit("MSG_CHANNEL_UPDATE", channelKey) {
            put("versionNo", expected + 1)
            put("status", updated.status)
        }
        return updated
    }

    /**
     * 健康检查（探活经适配器执行；留痕行与渠道行健康位同事务更新——§2.3.1 kx_msg_channel 注记；
     * 渠道缺行但有配置行的漂移态也可探活——健康位照写）。checkedBy = 操作人（SYSTEM = 定时探活预留）。
     */
    @Transactional(rollbackFor = [Exception::class])
    fun healthCheck(channelKey: String): ChannelHealthResult {
        val adapter =
            registrar.adapterFor(channelKey)
                ?: throw KortexException(MSG_CHANNEL_NOT_FOUND, "消息渠道未注册：$channelKey")
        val health = adapter.healthCheck()
        val now = clock.now()
        val row = channelRepository.findByKey(channelKey)
        if (row != null) {
            channelRepository.updateHealth(channelKey, if (health.healthy) HEALTH_OK else HEALTH_FAULT, now, actorKey())
        }
        healthLogRepository.append(channelKey, health.healthy, health.detail, actorKey(), now)
        audit("MSG_CHANNEL_HEALTH_CHECK", channelKey) {
            put("healthy", health.healthy)
        }
        return ChannelHealthResult(channelKey, health.healthy, health.detail, now)
    }

    /** 渠道用量（规则/模板引用反查 + 近 24h 投递量——§2.6.1 #14） */
    @Transactional(rollbackFor = [Exception::class])
    fun usage(channelKey: String): ChannelUsage {
        get(channelKey)
        val since = clock.now().minusHours(24)
        val (success, failed) = sendLogRepository.countAttemptsByChannelSince(channelKey, since)
        return ChannelUsage(
            channelKey = channelKey,
            ruleCount = ruleRepository.countByChannel(channelKey),
            templateCount = templateRepository.countByChannel(channelKey),
            deliverySentLast24h = success,
            deliveryFailedLast24h = failed,
        )
    }

    /** 健康记录倒序分页（成功失败均留痕——管理端「健康记录」数据源） */
    @Transactional(rollbackFor = [Exception::class])
    fun healthRecords(
        channelKey: String,
        page: Int,
        size: Int,
    ): Pair<List<MsgHealthLogRow>, Long> {
        get(channelKey)
        return healthLogRepository.page(channelKey, page.coerceAtLeast(1), size.coerceIn(1, MAX_PAGE_SIZE))
    }

    // ------------------------------------------------------------------ internals

    /** 注册表投影缺省行（in-site 无配置行时投影——source 恒 CORE / retry 5 / ENABLED，§2.5.3） */
    private fun defaultAdapterRow(channelKey: String): MsgChannelRow {
        val now = clock.now()
        return MsgChannelRow(
            id = 0L,
            tenantId = "DEFAULT",
            channelKey = channelKey,
            source = "CORE",
            name = channelKey,
            defaultTemplateKey = null,
            configSchema = null,
            configCiphertext = null,
            rateLimitPerMin = 0,
            retryMax = 5,
            sendTimeoutSec = 60,
            status = STATUS_ENABLED,
            healthStatus = HEALTH_UNKNOWN,
            lastHealthAt = null,
            versionNo = 0,
            createBy = "",
            createTime = now,
            updateBy = "",
            updateTime = now,
        )
    }

    private inline fun audit(
        action: String,
        channelKey: String,
        detail: kotlinx.serialization.json.JsonObjectBuilder.() -> Unit,
    ) {
        auditRecorder.record(
            AuditEntry(
                action = action,
                businessKey = channelKey,
                actor = actorKey(),
                detail = buildJsonObject(detail),
            ),
        )
    }

    private fun actorKey(): String = ActorContext.get()?.username ?: ActorContext.SYSTEM_ACTOR_KEY

    private companion object {
        const val STATUS_ENABLED = "ENABLED"
        const val STATUS_DISABLED = "DISABLED"
        const val HEALTH_OK = "OK"
        const val HEALTH_FAULT = "FAULT"
        const val HEALTH_UNKNOWN = "UNKNOWN"

        /** 悬挂回收窗口秒（M-7 硬约束——send_timeout_sec < 300） */
        const val HANGING_WINDOW_SECONDS = 300

        /** 分页上限（common.yaml SizeParam 平台硬约束 ≤200，RuleService 同款） */
        const val MAX_PAGE_SIZE = 200
    }
}

/** 健康检查结果（§2.6.1 #13 ChannelHealthResult） */
data class ChannelHealthResult(
    val channelKey: String,
    val healthy: Boolean,
    val detail: String?,
    val checkedAt: OffsetDateTime,
)

/** 渠道用量（§2.6.1 #14 ChannelUsage） */
data class ChannelUsage(
    val channelKey: String,
    val ruleCount: Long,
    val templateCount: Long,
    val deliverySentLast24h: Long,
    val deliveryFailedLast24h: Long,
)
