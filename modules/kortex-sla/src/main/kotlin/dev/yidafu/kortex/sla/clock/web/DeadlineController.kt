package dev.yidafu.kortex.sla.clock.web

import dev.yidafu.kortex.common.api.ErrorCodes
import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.sla.api.model.DocumentDeadline
import dev.yidafu.kortex.sla.api.model.TaskDeadlineRecord
import dev.yidafu.kortex.sla.api.model.UrgeDocumentRequest
import dev.yidafu.kortex.sla.api.model.UrgeResult
import dev.yidafu.kortex.sla.api.rest.SlaDeadlinesApi
import dev.yidafu.kortex.sla.clock.domain.repository.TaskDeadlineRepository
import dev.yidafu.kortex.sla.clock.domain.repository.WoDeadlineRepository
import dev.yidafu.kortex.sla.clock.web.mapper.toWire
import dev.yidafu.kortex.sla.urge.core.UrgePass
import dev.yidafu.kortex.sla.urge.core.UrgeService
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.RestController

/*
 * 单据时限端点（deadline 详情 = S2 落码；#7 task-deadlines = S6 落码〔时钟行事件供给
 * 挂账——空集如实返回〕；#8 urge = S3 落码。生成接口三方法同面打包，端点就地补位——
 * 子域可裁层口径，urge 业务面 = urge/core/UrgeService）。
 * 行缺席 = 40490 WO_NOT_FOUND（2026-11-14 WB 批联裁定案——businessKey 权威查无此行同码防枚举，
 * 承 ErrorCodes.WO_NOT_FOUND「工单工作台/表单域同码同义」既有语义；建单即建行〔onCreated 复活制〕
 * 使投影行缺席 ≈ 单据缺席。SLA 域禁直读 kx_work_order，域间零依赖不变。服务层幽灵行防御臂
 * 〔DeadlineService.rowOf——extendDeadline 调用前单据已过 40490 校验〕维持 40401：语义为
 * 投影行缺非单据缺）。
 */
@RestController
class DeadlineController(
    private val repository: WoDeadlineRepository,
    private val taskDeadlineRepository: TaskDeadlineRepository,
    private val urgeService: UrgeService,
) : SlaDeadlinesApi {
    override fun getDocumentDeadline(businessKey: String): ResponseEntity<DocumentDeadline> {
        val row =
            repository.findByBusinessKey(businessKey)
                ?: throw KortexException(ErrorCodes.WO_NOT_FOUND, "单据不存在：$businessKey（无时限投影行）")
        return ResponseEntity.ok(row.toWire())
    }

    /** 任务级 TTO 时钟记录（S6——该单全部任务起算/签收/止表/结论/已升级，startedAt 升序；供给面挂账期空集） */
    override fun listTaskDeadlines(businessKey: String): ResponseEntity<List<TaskDeadlineRecord>> =
        ResponseEntity.ok(taskDeadlineRepository.findByBusinessKey(businessKey).map { it.toWire() })

    /** 人工催办（S3——逐接收人频控；全命中 40975 显式拒绝） */
    override fun urgeDocument(
        businessKey: String,
        idempotencyKey: String?,
        urgeDocumentRequest: UrgeDocumentRequest?,
    ): ResponseEntity<UrgeResult> {
        val pass =
            urgeService.urge(
                businessKey,
                idempotencyKey,
                urgeDocumentRequest?.comment,
            )
        return ResponseEntity.ok(
            when (pass) {
                is UrgePass.Passed -> UrgeResult(passed = pass.passed, throttled = pass.throttled)
                UrgePass.ThrottledAll -> UrgeResult(passed = 0, throttled = 0)
            },
        )
    }
}
