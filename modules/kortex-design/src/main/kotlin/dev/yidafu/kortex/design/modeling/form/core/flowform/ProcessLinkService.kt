package dev.yidafu.kortex.design.modeling.form.core.flowform

import dev.yidafu.kortex.common.actor.ActorContext
import dev.yidafu.kortex.common.api.ErrorCodes
import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.common.api.audit.AuditEntry
import dev.yidafu.kortex.common.api.audit.AuditRecorder
import dev.yidafu.kortex.design.api.model.ProcessLinkRequest
import dev.yidafu.kortex.design.modeling.form.core.FormErrorCodes
import dev.yidafu.kortex.design.modeling.form.domain.repository.FormDefRepository
import dev.yidafu.kortex.design.modeling.form.domain.table.FormStatus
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
 * 解绑（unlink，2026-11-26 补——绑错键自救通道）：DRAFT 限定（已发布 40927），未绑幂等。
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

    /**
     * 解绑流程定义（R15-3 补解绑路径——2026-11-26；40439 / 40927 已发布拒 / 未绑幂等 no-op）。
     * 只清表单侧声明（publishConfig.approvalKey = null），不动流程定义资产与节点绑定草稿；
     * flow 模块缺位不拦（解绑是纯表单侧写——坏键残留的自救通道，link 面才依赖 flow 域）。
     * 「已发布」双闸（评审 F2 定案）：联合发布台账闸 + def.status==PUBLISHED 状态闸——独立发布
     * （不联合发布）的表单 release 台账恒缺位，仅台账闸会漏放；运行态发起闸以 status==PUBLISHED
     * 为 launchable 权威（RuntimeApiBridge 同源），已发布表单解绑将令新建单据静默跳审批。
     * DISABLED（废弃）放行 = 报错文案「废弃表单后重试」的落点。
     */
    @Transactional
    fun unlink(formKey: String) {
        val def = requireFlowForm(assets, formKey)
        val current = def.publishConfig.approvalKey ?: return
        val released = flowAssets?.latestReleaseVersion(formKey)
        if (released != null) {
            throw KortexException(
                FormErrorCodes.FORM_STATUS_INVALID,
                "已发布表单不可解绑流程定义：$formKey（release=$released）——废弃表单后重试",
            )
        }
        if (def.status == FormStatus.PUBLISHED) {
            throw KortexException(
                FormErrorCodes.FORM_STATUS_INVALID,
                "已发布表单不可解绑流程定义：$formKey——废弃表单后重试",
            )
        }
        val actor = ActorContext.require().username
        val now = OffsetDateTime.now(ZoneOffset.UTC)
        configStore.updatePublishConfig(def.id, def.publishConfig.copy(approvalKey = null), actor, now)
        audit.record(
            AuditEntry(
                "FORM_PROCESS_UNLINK",
                formKey,
                actor,
                buildJsonObject { put("previous", current) },
            ),
        )
    }
}
