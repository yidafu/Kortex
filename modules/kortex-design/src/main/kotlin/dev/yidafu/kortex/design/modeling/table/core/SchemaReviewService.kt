package dev.yidafu.kortex.design.modeling.table.core

import dev.yidafu.kortex.common.actor.ActorContext
import dev.yidafu.kortex.common.api.ErrorCodes
import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.design.api.model.SchemaPlanStatus
import dev.yidafu.kortex.design.modeling.table.domain.repository.SchemaPlanRepository
import dev.yidafu.kortex.design.modeling.table.domain.table.SchemaPlanRow
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.Objects
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import org.springframework.transaction.support.TransactionCallback
import org.springframework.transaction.support.TransactionTemplate

/*
 * S3 人工审核服务（四步工作流第三步；表单域 ③——M04 状态机语义照搬）：
 * 批准/驳回带乐观锁 CAS；驳回意见必填留痕（REJECTED 单修改重提回 PENDING_REVIEW）。
 */

@Service
class SchemaReviewService(
    private val planRepo: SchemaPlanRepository,
    private val planService: SchemaPlanService,
    private val txTemplate: TransactionTemplate,
) {
    @Transactional
    fun approve(
        planId: Long,
        expectedVersion: Long? = null,
    ): SchemaPlanRow {
        val actor = ActorContext.require().username
        val now = OffsetDateTime.now(ZoneOffset.UTC)
        val plan = planService.requirePlan(planId)
        requirePendingReview(plan)
        val updated = planRepo.approve(planId, expectedVersion ?: plan.versionNo, actor, now)
        if (!updated) throw SchemaPlanService.versionConflict()
        return tx<SchemaPlanRow> { Objects.requireNonNull<SchemaPlanRow>(planRepo.findById(planId)) }
    }

    @Transactional
    fun reject(
        planId: Long,
        reason: String,
        expectedVersion: Long? = null,
    ): SchemaPlanRow {
        val actor = ActorContext.require().username
        val now = OffsetDateTime.now(ZoneOffset.UTC)
        val plan = planService.requirePlan(planId)
        requirePendingReview(plan)
        if (reason.isBlank()) {
            throw KortexException(
                ErrorCodes.VALIDATION_FAILED,
                "驳回意见必填（留痕语义）",
            )
        }
        val updated = planRepo.reject(planId, expectedVersion ?: plan.versionNo, reason.trim().take(512), actor, now)
        if (!updated) throw SchemaPlanService.versionConflict()
        return tx<SchemaPlanRow> { Objects.requireNonNull<SchemaPlanRow>(planRepo.findById(planId)) }
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T> tx(block: () -> T): T =
        txTemplate.execute(
            TransactionCallback { block() },
        ) as T

    private fun requirePendingReview(plan: SchemaPlanRow) {
        if (plan.status != SchemaPlanStatus.PENDING_REVIEW) {
            throw KortexException(
                TableErrorCodes.SCHEMA_PLAN_STATE_CONFLICT,
                "方案 ${plan.planNo} 状态为 ${plan.status}，仅 PENDING_REVIEW 可审核",
            )
        }
    }
}
