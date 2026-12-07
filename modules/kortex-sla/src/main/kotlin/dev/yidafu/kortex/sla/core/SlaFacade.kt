package dev.yidafu.kortex.sla.core

import dev.yidafu.kortex.runtime.api.SlaDocumentClockPort
import dev.yidafu.kortex.sla.clock.core.DeadlineService
import dev.yidafu.kortex.sla.clock.domain.table.DeadlineDocStatus
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

/*
 * SLA 域收口（§2.5.4 core/SlaFacade——SlaDocumentClockPort 域真实现，装配后经
 * RuntimePortDefaults @ConditionalOnMissingBean 让位替换 no-op stub）。方法 = §2.4.1/§4.12.4
 * 接线表的域侧承接：同事务直调族（onCreated/onDeadlineExtended/onClosed）+ doc_status 投影同步族
 * （onApproved/onProcessingStarted）+ 幂等 no-op（onTransferred——不重置已发生首响，§4.11.5 防
 * 「转派洗时效」）+ R11-e 首响族（arm/disarm/expectedResponseAt——expected_response_at 写值即
 * 武装位，C9 落地；⑤ 段首响越限扫描随 P6.6）。
 */
@Service
class SlaFacade(
    private val deadlineService: DeadlineService,
) : SlaDocumentClockPort {
    /** 按绑定策略计算主表截止（60100 18h / 20100 报文时限等——R4 权威上移入口） */
    override fun deadlineFor(
        slaKey: String?,
        startedAt: String,
    ): String? = slaKey?.let { deadlineService.deadlineFor(it, startedAt) }

    /** 创建步序「截止时间提取」后同事务直调（建投影行/复活 + bindSlaKey + DURATION 反解落值） */
    @Transactional(rollbackFor = [Exception::class])
    override fun onCreated(
        businessKey: String,
        deadlineAt: String?,
        startedAt: String,
        slaKey: String?,
        docStatus: String,
    ) {
        deadlineService.createOrRevive(businessKey, deadlineAt, startedAt, slaKey, docStatus)
    }

    /** 审批通过：doc_status 投影同步（首响 arm 由执行器随本钩点直调 [arm]——R11-e §4.11.5） */
    @Transactional(rollbackFor = [Exception::class])
    override fun onApproved(businessKey: String) {
        deadlineService.syncDocStatus(businessKey, DeadlineDocStatus.PENDING_DISPATCH)
    }

    /** 接单：doc_status 投影同步（首响停表由执行器随本钩点直调 [disarm]） */
    @Transactional(rollbackFor = [Exception::class])
    override fun onProcessingStarted(businessKey: String) {
        deadlineService.syncDocStatus(businessKey, DeadlineDocStatus.PROCESSING)
    }

    /** 转派/退回池：默认不重置已发生首响（防「转派洗时效」）——幂等 no-op，§4.11.5 */
    override fun onTransferred(businessKey: String) = Unit

    /** 终态止表（conclusion 判定权威在本域——禁止双算，§4.11.5） */
    @Transactional(rollbackFor = [Exception::class])
    override fun onClosed(
        businessKey: String,
        docStatus: String,
    ) {
        deadlineService.conclude(businessKey, docStatus)
    }

    /** 延期批准（副本同步 + 催办重臂 + DURATION 重算） */
    @Transactional(rollbackFor = [Exception::class])
    override fun onDeadlineExtended(
        businessKey: String,
        newDeadlineAt: String,
    ) {
        deadlineService.extendDeadline(businessKey, newDeadlineAt)
    }

    /** 首响钟武装（R11-e）：显式目标优先；null = 本域按绑定策略 TTO 自算（无策略/不可算不造值） */
    @Transactional(rollbackFor = [Exception::class])
    override fun arm(
        businessKey: String,
        expectedResponseAt: String?,
    ) {
        deadlineService.armResponse(businessKey, expectedResponseAt)
    }

    /** 首响钟解除（expected_response_at 清位——投影读取随之 null；幂等容缺行） */
    @Transactional(rollbackFor = [Exception::class])
    override fun disarm(businessKey: String) {
        deadlineService.disarmResponse(businessKey)
    }

    /** 申请人可见预计响应时间（读投影列；无行 / 未 arm / 已解除 = null 不造值） */
    override fun expectedResponseAt(businessKey: String): String? = deadlineService.expectedResponseAt(businessKey)
}
