package dev.yidafu.kortex.sla.clock.web

import dev.yidafu.kortex.common.api.ErrorCodes
import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.sla.api.model.DocumentDeadline
import dev.yidafu.kortex.sla.api.model.TaskDeadlineRecord
import dev.yidafu.kortex.sla.api.model.UrgeResult
import dev.yidafu.kortex.sla.api.rest.SlaDeadlinesApi
import dev.yidafu.kortex.sla.clock.domain.repository.WoDeadlineRepository
import dev.yidafu.kortex.sla.clock.web.mapper.toWire
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.RestController

/*
 * 单据时限端点（§2.6.1 #6 deadline 详情 = S2 落码；#7 task-deadlines 随 S6 任务面供给批、
 * #8 urge 随 S3 人工催办——占位 NotImplementedError 50101 显式可辨）。
 * 行缺席 = 40490 WO_NOT_FOUND（2026-11-14 WB 批联裁定案——businessKey 权威查无此行同码防枚举，
 * 承 ErrorCodes.WO_NOT_FOUND「工单工作台/表单域同码同义」既有语义；建单即建行〔onCreated 复活制〕
 * 使投影行缺席 ≈ 单据缺席。SLA 域禁直读 kx_work_order，域间零依赖不变。服务层幽灵行防御臂
 * 〔DeadlineService.rowOf——extendDeadline 调用前单据已过 40490 校验〕维持 40401：语义为
 * 投影行缺非单据缺）。
 */
@RestController
class DeadlineController(
    private val repository: WoDeadlineRepository,
) : SlaDeadlinesApi {
    override fun getDocumentDeadline(businessKey: String): ResponseEntity<DocumentDeadline> {
        val row =
            repository.findByBusinessKey(businessKey)
                ?: throw KortexException(ErrorCodes.WO_NOT_FOUND, "单据不存在：$businessKey（无时限投影行）")
        return ResponseEntity.ok(row.toWire())
    }

    /** 任务级 TTO 时钟记录——实现随 S6（TaskClockService + TaskLifecycleEventPort 消费整步） */
    override fun listTaskDeadlines(businessKey: String): ResponseEntity<List<TaskDeadlineRecord>> =
        throw KortexException(ErrorCodes.NOT_IMPLEMENTED, "task-deadlines 实现随 S6（TTO 任务时钟批）")

    /** 人工催办——实现随 S3（频控 + UrgeRecipientPort 整步） */
    override fun urgeDocument(
        businessKey: String,
        idempotencyKey: String?,
        urgeDocumentRequest: dev.yidafu.kortex.sla.api.model.UrgeDocumentRequest?,
    ): ResponseEntity<UrgeResult> = throw KortexException(ErrorCodes.NOT_IMPLEMENTED, "urge 实现随 S3（人工催办批）")
}
