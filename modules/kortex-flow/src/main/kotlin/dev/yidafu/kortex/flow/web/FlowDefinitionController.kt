package dev.yidafu.kortex.flow.web

import dev.yidafu.kortex.common.actor.ActorContext
import dev.yidafu.kortex.design.api.model.BpmnPublishRequest
import dev.yidafu.kortex.design.api.model.BpmnValidateRequest
import dev.yidafu.kortex.design.api.model.DefinitionDetail
import dev.yidafu.kortex.design.api.model.DefinitionPage
import dev.yidafu.kortex.design.api.model.DraftSaveRequest
import dev.yidafu.kortex.design.api.model.DraftSaveView
import dev.yidafu.kortex.design.api.model.ProcessDefinition
import dev.yidafu.kortex.design.api.model.ProcessDefinitionStatusRequest
import dev.yidafu.kortex.design.api.model.PublishResult
import dev.yidafu.kortex.design.api.model.ValidationReport
import dev.yidafu.kortex.design.api.model.VersionDetail
import dev.yidafu.kortex.design.api.model.VersionPage
import dev.yidafu.kortex.design.api.rest.ProcessDefinitionsApi
import dev.yidafu.kortex.flow.core.definition.CompileIssueLevel
import dev.yidafu.kortex.flow.core.definition.DefinitionListQuery
import dev.yidafu.kortex.flow.core.definition.FlowDefinitionQueryService
import dev.yidafu.kortex.flow.core.definition.FlowDefinitionService
import dev.yidafu.kortex.flow.core.definition.ProcessDraftService
import dev.yidafu.kortex.flow.web.mapper.definitionDetailOf
import dev.yidafu.kortex.flow.web.mapper.definitionPageOf
import dev.yidafu.kortex.flow.web.mapper.publishResultOf
import dev.yidafu.kortex.flow.web.mapper.toWire
import dev.yidafu.kortex.flow.web.mapper.versionDetailOf
import dev.yidafu.kortex.flow.web.mapper.versionPageOf
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.RestController

/*
 * F1 定义面 web 薄层（流程域契约——定义面随 F1 进 design.yaml；R15-3 起 PUT draft 草稿轴
 * 在场〔绑定/分派 moddle 扩展唯一草稿源〕；POST 创建 / versions diff 仍裁二期，spec 清单已注记）。
 * actor 面：定义面端点无 X-Actor-Id 头形参——ActorContext 过滤器装配位取用，缺省机器主体。
 * IR 不进契约：VersionDetail 只回 XML / irHash / snapshotRef（投影在 web/mapper 单源）。
 *
 * 本层只做两件事：取身份、把读门面的领域视图交给 mapper 投影成 wire。翻页钳制、事务边界、40412
 * 判定都在 `FlowDefinitionQueryService`；校验口径在 `FlowDefinitionService.validate`（与发布管线
 * 同源）——协议层不持编译器、校验器、仓或事务执行器，那些依赖一旦留在这一层，编程 API 就只是
 * 端点的别名。分层方向由 kortex-app 的 FlowLayeringDependencyTest 机器钉住。
 */

@RestController
class FlowDefinitionController(
    private val definitions: FlowDefinitionService,
    private val drafts: ProcessDraftService,
    private val query: FlowDefinitionQueryService,
) : ProcessDefinitionsApi {
    override fun listProcessDefinitions(
        page: Int,
        size: Int,
        source: String?,
        categoryKey: String?,
        status: String?,
    ): ResponseEntity<DefinitionPage> =
        ResponseEntity.ok(definitionPageOf(query.page(DefinitionListQuery(source, categoryKey, status, page, size))))

    override fun getProcessDefinition(defKey: String): ResponseEntity<DefinitionDetail> =
        ResponseEntity.ok(definitionDetailOf(query.detail(defKey)))

    override fun listProcessDefinitionVersions(
        defKey: String,
        page: Int,
        size: Int,
    ): ResponseEntity<VersionPage> = ResponseEntity.ok(versionPageOf(query.versions(defKey, page, size)))

    override fun getProcessDefinitionVersion(
        defKey: String,
        version: Int,
    ): ResponseEntity<VersionDetail> = ResponseEntity.ok(versionDetailOf(query.versionDetail(defKey, version)))

    /** 显式校验（与发布管线同一校验源：编译器本地族 + V2 跨域绑定族，零副作用不发发布写） */
    override fun validateProcessDefinition(
        defKey: String,
        bpmnValidateRequest: BpmnValidateRequest,
    ): ResponseEntity<ValidationReport> {
        val issues = definitions.validate(defKey, bpmnValidateRequest.bpmnXml)
        return ResponseEntity.ok(
            ValidationReport(
                valid = issues.none { it.level == CompileIssueLevel.ERROR },
                issues = issues.map { it.toWire() },
            ),
        )
    }

    override fun publishProcessDefinition(
        defKey: String,
        bpmnPublishRequest: BpmnPublishRequest,
        idempotencyKey: String?,
    ): ResponseEntity<PublishResult> =
        ResponseEntity.ok(publishResultOf(definitions.publish(defKey, bpmnPublishRequest.bpmnXml, actor = actorOf())))

    /** 定义态两动作：意图交写门面映射词表，响应回读同一定义（不拿请求值冒充当前态） */
    override fun changeProcessDefinitionStatus(
        defKey: String,
        processDefinitionStatusRequest: ProcessDefinitionStatusRequest,
    ): ResponseEntity<ProcessDefinition> {
        val actor = actorOf()
        when (processDefinitionStatusRequest.action) {
            ProcessDefinitionStatusRequest.Action.SUSPEND -> definitions.suspendDefinition(defKey, actor)
            ProcessDefinitionStatusRequest.Action.ACTIVATE -> definitions.activateDefinition(defKey, actor)
        }
        return ResponseEntity.ok(query.item(defKey).toWire())
    }

    /** 草稿保存（编译保存档 PARSE 恒 ERROR 拒存 + draft_version_no CAS 40980；42304/40980/40412）*/
    override fun saveProcessDefinitionDraft(
        defKey: String,
        draftSaveRequest: DraftSaveRequest,
    ): ResponseEntity<DraftSaveView> =
        ResponseEntity.ok(
            DraftSaveView(draftVersionNo = drafts.saveDraft(defKey, draftSaveRequest.bpmnXml, draftSaveRequest.draftVersionNo, actorOf())),
        )

    private fun actorOf(): String = ActorContext.get()?.username ?: "sys:flow-console"
}
