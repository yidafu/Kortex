package dev.yidafu.kortex.runtime.formdata.core

import dev.yidafu.kortex.intake.api.OpenIntakeCredential
import dev.yidafu.kortex.intake.api.OpenSubmissionResult
import dev.yidafu.kortex.intake.api.OpenWorkOrderIntakePort
import dev.yidafu.kortex.intake.api.model.OpenFormDataCreateRequest
import dev.yidafu.kortex.runtime.api.ActorInfo
import org.springframework.stereotype.Component

/*
 * 开放面建单适配器（I3 最小建单开放面；接入集成域核心设计 §2-3-1 开放面定式的 runtime 侧落位）：
 * 实现 intake.api OpenWorkOrderIntakePort，内部只编排复用 DocumentSubmitService 创建步序全量
 * （幂等/校验管线/发号/R4 定值链/主表骨架/接管级联/事件审计/自动派单触发）——零旁路零重实现。
 *
 * 机器主体映射（R5 盖戳四元组，§4.9.1 + 接入域 §2-1 渠道矩阵行）：
 * - sourceChannel = API 定值（开放面即 API 通道——凭证 channel 为凭证属性溯源参考，不改写盖戳）；
 * - sourceSystem = credential.systemKey；
 * - actor = sys:<system_key>（机器主体，人员键空间保留前缀；显示名 = 通道显示名快照）。
 * 幂等判定单点 = 创建步序内建（idemKey 透传——适配器不重复挂幂等层，§2-4-3）。
 */
@Component
class OpenFormDataSubmitAdapter(
    private val submitService: DocumentSubmitService,
) : OpenWorkOrderIntakePort {
    override fun submit(
        formData: OpenFormDataCreateRequest,
        credential: OpenIntakeCredential,
        idemKey: String,
    ): OpenSubmissionResult = OpenSubmissionResult(businessKey = submitService.create(toCommand(formData, credential, idemKey)).businessKey)

    companion object {
        /** 开放面盖戳渠道定值（R5 渠道封闭集 SourceChannel.API——开放面即 API 通道） */
        const val OPEN_SOURCE_CHANNEL = "API"

        /** 机器主体前缀（R5 sys:*——人员键空间保留字；OpenApiAuthFilter 合成主体同前缀） */
        const val SYS_ACTOR_PREFIX = "sys:"

        // ---------------------------------------------------- 载体换算（wire → 域命令；纯函数单测直测位）

        /** wire → 创建命令映射（机器主体盖戳 + 标准提交集解析——纯函数；payload 解析/时间换算 = SubmitWireSupport 单源） */
        internal fun toCommand(
            formData: OpenFormDataCreateRequest,
            credential: OpenIntakeCredential,
            idemKey: String,
        ): DocumentSubmitCommand =
            DocumentSubmitCommand(
                formKey = formData.formKey,
                payload = parseSubmitPayload(formData.payload),
                title = formData.title,
                description = formData.description,
                priority = formData.priority,
                sourceChannel = OPEN_SOURCE_CHANNEL,
                sourceSystem = credential.systemKey,
                deadlineAt = instantToOdt(formData.deadlineAt),
                longitude = formData.longitude,
                latitude = formData.latitude,
                coordSystem = formData.coordSystem,
                actor = machineActor(credential),
                idemKey = idemKey,
                businessKey = null,
                initialStatus = formData.initialStatus,
                assignee = formData.assignee,
            )

        /** 机器主体合成（sys:<system_key>——R5；display_name 快照随凭证） */
        internal fun machineActor(credential: OpenIntakeCredential): ActorInfo =
            ActorInfo(username = SYS_ACTOR_PREFIX + credential.systemKey, displayName = credential.displayName)
    }
}
