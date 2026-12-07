package dev.yidafu.kortex.sla.clock.core

import dev.yidafu.kortex.common.actor.ActorContext
import dev.yidafu.kortex.common.api.ErrorCodes
import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.sla.api.SlaDocumentReadPort
import dev.yidafu.kortex.sla.clock.domain.repository.WoDeadlineRepository
import dev.yidafu.kortex.sla.clock.domain.table.DeadlineDocStatus
import dev.yidafu.kortex.sla.clock.domain.table.WoDeadlineRow
import dev.yidafu.kortex.sla.policy.core.SlaErrorCodes
import dev.yidafu.kortex.sla.policy.core.SlaPolicyService
import dev.yidafu.kortex.sla.policy.domain.table.ClockType
import java.time.Clock
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset
import org.springframework.beans.factory.ObjectProvider
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

/*
 * 单据时钟服务（§2.5.5 同事务直调管线——创建步序/延期批准/终态止表；调用方事务内 REQUIRED 加入，
 * 本域不自起事务）。next_due_at 反解 = DURATION 口径 advanceWorking(startedAt, duration)（§2.5.7-⑦）；
 * 重算时点 = 延期批准（startedAt 经 SlaDocumentReadPort live 读——§7-15 裁定②；缺位 = 保持原值降级）。
 * 过去时刻 42264 同事务拒（回滚提交——WorkorderWriteService.kt:199-206 行为对齐；与 runtime 侧
 * 建单预检同码值双防线）。
 */
@Service
class DeadlineService(
    private val repository: WoDeadlineRepository,
    private val policyService: SlaPolicyService,
    private val calendar: BusinessCalendar,
    private val clock: Clock,
    private val documentRead: ObjectProvider<SlaDocumentReadPort>,
) {
    /**
     * 按策略计算主表截止时刻（R4 上移／类型时限入口——60100 一级告警 18h、20100 报文截止等）：
     * DURATION 沿业务日历自 startedAt 前推；AT 当日 HH:mm；ABSOLUTE 取策略绝对时点。
     * 无策略/停用/不可计算 = null（不造值，调用方保持显式截止为空）。
     */
    @Transactional(readOnly = true)
    fun deadlineFor(
        slaKey: String,
        startedAt: String,
    ): String? {
        val policy = policyService.resolveEnabled(slaKey) ?: return null
        val ttr = policy.ttrConfig
        val start = parseOffset(startedAt).toInstant()
        return when (ttr.type) {
            ClockType.DURATION -> calendar.advanceWorking(start, ttr.duration)?.let(::toOffset)?.toString()
            ClockType.AT ->
                ttr.at
                    ?.let { calendar.atOnDate(it, start) }
                    ?.let(::toOffset)
                    ?.toString()
            ClockType.ABSOLUTE -> ttr.at
        }
    }

    /** TTR 建行 / INVALID 复活 + bindSlaKey + DURATION 预滤上界落值（ABSOLUTE/无 SLA 恒 NULL） */
    @Transactional(rollbackFor = [Exception::class])
    fun createOrRevive(
        businessKey: String,
        deadlineAt: String?,
        startedAt: String,
        slaKey: String?,
        docStatus: String,
    ): WoDeadlineRow {
        val deadline = deadlineAt?.let(::parseOffset)
        if (deadline != null && !deadline.isAfter(now())) {
            throw KortexException(SlaErrorCodes.WO_DEADLINE_PAST, "截止时间早于当前时刻（$businessKey）")
        }
        val policy = slaKey?.let { policyService.resolveEnabled(it) }
        val row =
            repository.upsertRevive(
                businessKey,
                deadline,
                slaKey,
                DeadlineDocStatus.of(docStatus),
                actorKey(),
            )
        val due =
            if (policy?.ttrConfig?.type == ClockType.DURATION) {
                calendar.advanceWorking(parseOffset(startedAt).toInstant(), policy.ttrConfig.duration)?.let(::toOffset)
            } else {
                null
            }
        repository.setNextDueAt(businessKey, due)
        // 刚写值直构（写后重读死臂消除——kover 追逐裁定②；next_due_at 以计算值补齐）
        return row.copy(nextDueAt = due)
    }

    /** 延期批准：deadline 副本同步 + 催办标记自然重臂（不等式成立，无显式清列）+ DURATION next_due_at 重算 */
    @Transactional(rollbackFor = [Exception::class])
    fun extendDeadline(
        businessKey: String,
        newDeadlineAt: String,
    ): WoDeadlineRow {
        repository.updateDeadline(businessKey, parseOffset(newDeadlineAt), actorKey())
        val row = rowOf(businessKey)
        recomputeNextDue(businessKey, row.slaKey)
        return rowOf(businessKey)
    }

    /** 终态止表：CANCELLED → conclusion 恒 NONE（不进统计分母）；其余 → CASE 判定 + INVALID（终态幂等） */
    @Transactional(rollbackFor = [Exception::class])
    fun conclude(
        businessKey: String,
        docStatus: String,
    ) {
        val status = DeadlineDocStatus.of(docStatus)
        if (status == DeadlineDocStatus.CANCELLED) {
            repository.cancelAndInvalidate(businessKey, actorKey())
        } else {
            repository.writeConclusionAndInvalidate(businessKey, now(), actorKey())
        }
    }

    /** doc_status 投影同步（审批通过 → PENDING_DISPATCH / 接单 → PROCESSING——行缺席 = 无投影，0 行 no-op） */
    @Transactional(rollbackFor = [Exception::class])
    fun syncDocStatus(
        businessKey: String,
        docStatus: DeadlineDocStatus,
    ) {
        repository.updateDocStatus(businessKey, docStatus)
    }

    /**
     * 首响钟武装（R11-e，§4.11.5）：显式目标优先（调用方已备时刻）；null = 按绑定策略 TTO 自算——
     * DURATION 沿业务日历自 now 前推 / AT 当日 HH:mm 自然时刻（不因日历漂移，§2.4.1 提案形态）/
     * ABSOLUTE 防御位不落值（TTO 分侧值域已拦）。无行 / 无策略 / 无 TTO 可算口径 = no-op 不造值；
     * 重 arm 覆盖前值（幂等）。
     */
    @Transactional(rollbackFor = [Exception::class])
    fun armResponse(
        businessKey: String,
        expectedResponseAt: String?,
    ): WoDeadlineRow? {
        val target = expectedResponseAt?.let(::parseOffset) ?: computeTtoTarget(businessKey) ?: return null
        repository.armResponse(businessKey, target)
        return repository.findByBusinessKey(businessKey)?.copy(expectedResponseAt = target)
    }

    /** 首响钟解除（expected_response_at 清位——投影读取随之 null；行缺席 = 0 行 no-op 幂等） */
    @Transactional(rollbackFor = [Exception::class])
    fun disarmResponse(businessKey: String): WoDeadlineRow? {
        repository.disarmResponse(businessKey)
        return repository.findByBusinessKey(businessKey)
    }

    /** 首响投影读取（无行 / 未 arm / 已解除 = null 不造值——申请人可见预计响应时间投影点） */
    @Transactional(readOnly = true)
    fun expectedResponseAt(businessKey: String): String? = repository.findByBusinessKey(businessKey)?.expectedResponseAt?.toString()

    /** 绑定策略 TTO 目标自算（SLA 域权威——执行器不计算策略，§4.11.5；无行/无策略/不可算 = null） */
    private fun computeTtoTarget(businessKey: String): OffsetDateTime? {
        val row = repository.findByBusinessKey(businessKey) ?: return null
        val policy = row.slaKey?.let { policyService.resolveEnabled(it) } ?: return null
        val tto = policy.ttoConfig
        return when (tto.type) {
            ClockType.DURATION -> calendar.advanceWorking(clock.instant(), tto.duration)?.let(::toOffset)
            ClockType.AT -> tto.at?.let { calendar.atOnDate(it, clock.instant()) }?.let(::toOffset)
            ClockType.ABSOLUTE -> null // 防御位：TTO 分侧值域校验已拒 ABSOLUTE，理论不可达——降级不造值
        }
    }

    /** DURATION 预滤上界重算（live startedAt 经单据维度读端口；缺位 = 保持原值降级——§7-15 端口缺位面） */
    private fun recomputeNextDue(
        businessKey: String,
        slaKey: String?,
    ) {
        val policy = slaKey?.let { policyService.resolveEnabled(it) } ?: return
        if (policy.ttrConfig.type != ClockType.DURATION) {
            repository.setNextDueAt(businessKey, null)
            return
        }
        val startedAt =
            documentRead.ifAvailable
                ?.byBusinessKeys(listOf(businessKey))
                ?.get(businessKey)
                ?.startedAt
        if (startedAt != null) {
            repository.setNextDueAt(
                businessKey,
                calendar.advanceWorking(parseOffset(startedAt).toInstant(), policy.ttrConfig.duration)?.let(::toOffset),
            )
        }
    }

    private fun rowOf(businessKey: String): WoDeadlineRow =
        repository.findByBusinessKey(businessKey)
            ?: throw KortexException(ErrorCodes.NOT_FOUND, "单据时钟投影行不存在：$businessKey")

    private fun now(): OffsetDateTime = toOffset(clock.instant())

    private fun toOffset(instant: Instant): OffsetDateTime = OffsetDateTime.ofInstant(instant, ZoneOffset.UTC)

    private fun parseOffset(raw: String): OffsetDateTime = OffsetDateTime.parse(raw)

    private fun actorKey(): String = ActorContext.get()?.username ?: ActorContext.SYSTEM_ACTOR_KEY
}
