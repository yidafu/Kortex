package dev.yidafu.kortex.design.modeling.form.core.flowform

import dev.yidafu.kortex.common.actor.ActorContext
import dev.yidafu.kortex.common.api.ErrorCodes
import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.common.api.audit.AuditEntry
import dev.yidafu.kortex.common.api.audit.AuditRecorder
import dev.yidafu.kortex.design.api.model.ProcessLinkRequest
import dev.yidafu.kortex.design.modeling.form.domain.repository.FormDefRepository
import dev.yidafu.kortex.flow.api.FlowApiErrorCodes
import dev.yidafu.kortex.flow.api.FlowFormAssetReadPort
import dev.yidafu.kortex.flow.api.ProcessDefRef
import dev.yidafu.kortex.runtime.api.PublishConfigView
import java.time.OffsetDateTime
import java.time.ZoneOffset
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.stereotype.Component
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

/*
 * 流程定义创建/绑定服务（R15-3——流程表单设计核心设计 §5/§12.1#5，工作台第 ④ 步写缝）：
 * 1:1 绑定（approvalKey 已存在且 ≠ 请求 = 42201）；createIfAbsent 通道（ensureDefinition——查无且
 * 未请求创建 = 40412 经 FlowApiErrorCodes 收口）；绑定写面 = publishConfig.approvalKey
 * （FormDefRepository.updatePublishConfig 既有通道，同值幂等跳过）；返回绑定后投影。
 */

/** 流程绑定投影（#5 ProcessLinkView 源——core 载体；ref = kortex-api flow.api 单源引用） */
data class ProcessLinkProjection(
    val formKey: String,
    val ref: ProcessDefRef,
)

/** publishConfig 写缝（FormDefRepository final 类不可仿冒——接口即替换缝，单测 fake 位） */
interface PublishConfigStore {
    fun updatePublishConfig(
        id: Long,
        config: PublishConfigView,
        actor: String,
        now: OffsetDateTime,
    )
}

@Component
class PublishConfigStoreAdapter(
    private val repo: FormDefRepository,
) : PublishConfigStore {
    override fun updatePublishConfig(
        id: Long,
        config: PublishConfigView,
        actor: String,
        now: OffsetDateTime,
    ) {
        repo.updatePublishConfig(id, config, actor, now)
    }
}

@Service
class ProcessLinkService(
    private val assets: FlowFormAssetSource,
    private val configStore: PublishConfigStore,
    private val audit: AuditRecorder,
    /** 流程域模块缺位（独立 design 运行面）= null：绑定面 50101 显式可辨 */
    @Autowired(required = false) private val flowAssets: FlowFormAssetReadPort?,
) {
    /**
     * 创建/绑定流程定义（40439 / 42201 已绑他键 / 40412 查无且未请求创建 / 50101 flow 缺位）。
     * 同键重入 = 幂等（绑定写跳过、投影照返）。
     */
    @Transactional
    fun link(
        formKey: String,
        request: ProcessLinkRequest,
    ): ProcessLinkProjection {
        val def = requireFlowForm(assets, formKey)
        val current = def.publishConfig.approvalKey
        if (current != null && current != request.processDefKey) {
            throw KortexException(ErrorCodes.VALIDATION_FAILED, "表单已绑定流程定义（1:1 单值绑定）：$current ≠ ${request.processDefKey}")
        }
        val port =
            flowAssets
                ?: throw KortexException(ErrorCodes.NOT_IMPLEMENTED, "流程域模块未装配——流程创建/绑定不可用")
        val actor = ActorContext.require().username
        val now = OffsetDateTime.now(ZoneOffset.UTC)
        val ref =
            port.ensureDefinition(request.processDefKey, request.name, request.createIfAbsent, actor, now)
                ?: throw KortexException(FlowApiErrorCodes.PROCESS_DEF_NOT_FOUND, "流程定义不存在：${request.processDefKey}")
        if (current != request.processDefKey) {
            configStore.updatePublishConfig(def.id, def.publishConfig.copy(approvalKey = request.processDefKey), actor, now)
            audit.record(
                AuditEntry(
                    "FORM_PROCESS_LINK",
                    formKey,
                    actor,
                    buildJsonObject {
                        put("processDefKey", request.processDefKey)
                        put("previous", current)
                    },
                ),
            )
        }
        return ProcessLinkProjection(formKey, ref)
    }
}
