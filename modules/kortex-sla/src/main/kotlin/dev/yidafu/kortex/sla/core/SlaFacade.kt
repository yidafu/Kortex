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
 * （onApproved/onProcessingStarted）+ 幂等 no-op（onTransferred——不重置已发生首响）。
 * R11 首响 arm/disarm（response_deadline_at + ⑤ 段 + expectedResponseAt 投影）随 C9 P6.6 接线
 * （§7-16 批次位 M5——本批恒 null 不造值）。
 */
@Service
class SlaFacade(
    private val deadlineService: DeadlineService,
) : SlaDocumentClockPort {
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

    /** 审批通过：doc_status 投影同步（首响 arm 随 C9 P6.6） */
    @Transactional(rollbackFor = [Exception::class])
    override fun onApproved(businessKey: String) {
        deadlineService.syncDocStatus(businessKey, DeadlineDocStatus.PENDING_DISPATCH)
    }

    /** 接单：doc_status 投影同步（停首响钟随 C9 P6.6） */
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

    /** 申请人可见预计响应时间（无 TTO 策略 = null 不造值；首响接线随 C9 P6.6——本批恒 null） */
    override fun expectedResponseAt(businessKey: String): String? = null
}
