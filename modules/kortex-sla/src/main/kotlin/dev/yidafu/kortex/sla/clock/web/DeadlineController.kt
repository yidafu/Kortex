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
 * 行缺席 = 404 NOT_FOUND（单据锚校验随 WB 批联裁收口——SLA 域禁直读 kx_work_order，域间零依赖）。
 */
@RestController
class DeadlineController(
    private val repository: WoDeadlineRepository,
) : SlaDeadlinesApi {
    override fun getDocumentDeadline(businessKey: String): ResponseEntity<DocumentDeadline> {
        val row =
            repository.findByBusinessKey(businessKey)
                ?: throw KortexException(ErrorCodes.NOT_FOUND, "单据时限投影行不存在：$businessKey")
        return ResponseEntity.ok(row.toWire())
    }

    /** 任务级 TTO 时钟记录——实现随 S6（TaskClockService + TaskLifecycleEventPort 消费整步） */
    override fun listTaskDeadlines(businessKey: String): ResponseEntity<List<TaskDeadlineRecord>> =
        throw NotImplementedError("task-deadlines 实现随 S6（TTO 任务时钟批）")

    /** 人工催办——实现随 S3（频控 + UrgeRecipientPort 整步） */
    override fun urgeDocument(
        businessKey: String,
        idempotencyKey: String?,
        urgeDocumentRequest: dev.yidafu.kortex.sla.api.model.UrgeDocumentRequest?,
    ): ResponseEntity<UrgeResult> = throw NotImplementedError("urge 实现随 S3（人工催办批）")
}
