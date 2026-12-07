package dev.yidafu.kortex.design.modeling.form.core.flowform

import dev.yidafu.kortex.common.actor.ActorContext
import dev.yidafu.kortex.common.api.ErrorCodes
import dev.yidafu.kortex.common.api.FieldIssue
import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.common.api.audit.AuditEntry
import dev.yidafu.kortex.common.api.audit.AuditRecorder
import dev.yidafu.kortex.design.modeling.form.core.FormErrorCodes
import dev.yidafu.kortex.design.modeling.form.core.publish.Check19NodeDispatch
import dev.yidafu.kortex.design.modeling.form.core.requireCas
import dev.yidafu.kortex.design.modeling.form.core.state.FormEvent
import dev.yidafu.kortex.design.modeling.form.core.state.FormStateMachine
import dev.yidafu.kortex.design.modeling.form.domain.repository.FormDefRepository
import dev.yidafu.kortex.design.modeling.form.domain.repository.FormFieldRepository
import dev.yidafu.kortex.dispatch.api.DispatchDslSpec
import dev.yidafu.kortex.flow.api.FlowApiErrorCodes
import java.time.OffsetDateTime
import java.time.ZoneOffset
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

@Service
class WorkOrderDispatchService(
    private val defs: FormDefRepository,
    private val fields: FormFieldRepository,
    private val check19: Check19NodeDispatch,
    private val audit: AuditRecorder,
) {
    /** 全量替换工单族分派草稿；null 清除，使用表单定义版本轴。 */
    @Transactional
    fun save(
        formKey: String,
        versionNo: Long,
        spec: DispatchDslSpec?,
    ): Long {
        val def =
            defs.lockForDispatch(formKey)
                ?: throw KortexException(ErrorCodes.FLOW_FORM_NOT_FOUND, "流程表单不存在：$formKey")
        val processKey =
            def.publishConfig.approvalKey
                ?: throw KortexException(FlowApiErrorCodes.PROCESS_DEF_NOT_FOUND, "表单未绑定流程定义（先经④创建/绑定流程）")
        FormStateMachine.assertCan(def.status, FormEvent.EDIT_DRAFT)
        val conflict = "表单已被并发修改，请刷新后重试（version=$versionNo）"
        requireCas(def.versionNo == versionNo, FormErrorCodes.FORM_VERSION_CONFLICT, conflict)
        if (spec != null) {
            val issues = check19.checkWorkOrder(spec, fields.listByFormKey(formKey, includeDeprecated = false))
            if (issues.isNotEmpty()) {
                throw KortexException(
                    ErrorCodes.VALIDATION_FAILED,
                    "工单族分派配置校验未通过（${issues.size} 项）",
                    issues.map { FieldIssue("spec", it.message) },
                )
            }
        }
        val actor = ActorContext.require().username
        requireCas(
            defs.casWorkOrderDispatch(def.id, versionNo, spec, actor, OffsetDateTime.now(ZoneOffset.UTC)),
            FormErrorCodes.FORM_VERSION_CONFLICT,
            conflict,
        )
        val nextVersion = versionNo + 1
        audit.record(
            AuditEntry(
                "FORM_WORK_ORDER_DISPATCH_SAVE",
                formKey,
                actor,
                buildJsonObject {
                    put("processDefKey", processKey)
                    put("versionNo", nextVersion)
                    put("configured", spec != null)
                },
            ),
        )
        return nextVersion
    }
}
