package dev.yidafu.kortex.runtime.formdata.core

import dev.yidafu.kortex.intake.api.OpenIntakeCredential
import dev.yidafu.kortex.intake.api.OpenSubmissionResult
import dev.yidafu.kortex.intake.api.OpenWorkOrderIntakePort
import dev.yidafu.kortex.intake.api.model.OpenFormDataCreateRequest
import dev.yidafu.kortex.runtime.api.ActorInfo
import dev.yidafu.kortex.runtime.api.RowOpType
import dev.yidafu.kortex.runtime.api.SubmitFields
import dev.yidafu.kortex.runtime.api.SubmitPackage
import dev.yidafu.kortex.runtime.api.SubtablePayload
import java.time.OffsetDateTime
import java.time.ZoneOffset
import kotlinx.datetime.Instant
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.longOrNull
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

        /** wire → 创建命令映射（机器主体盖戳 + 标准提交集解析——纯函数） */
        internal fun toCommand(
            formData: OpenFormDataCreateRequest,
            credential: OpenIntakeCredential,
            idemKey: String,
        ): DocumentSubmitCommand =
            DocumentSubmitCommand(
                formKey = formData.formKey,
                payload = parseOpenPayload(formData.payload),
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
            )

        /** 机器主体合成（sys:<system_key>——R5；display_name 快照随凭证） */
        internal fun machineActor(credential: OpenIntakeCredential): ActorInfo =
            ActorInfo(username = SYS_ACTOR_PREFIX + credential.systemKey, displayName = credential.displayName)

        /**
         * payload 线格式解析（标准提交集 main/subtables/clearedKeys/rowOperations——FormDataSubmitRequest
         * 同名同形，与 FormDataController.parsePayload 逐键同构〔人工/机器两通道同一线格式单源语义〕；
         * 形态不符段丢弃 = 空值语义，越界值交表单域校验管线权威拒绝，此处零校验零翻译）。
         */
        internal fun parseOpenPayload(payload: JsonElement): SubmitPackage {
            val obj = payload as? JsonObject ?: return SubmitPackage()
            val main = obj["main"] as? JsonObject ?: JsonObject(emptyMap())
            val subtables =
                (obj["subtables"] as? JsonArray).orEmpty().mapNotNull { el ->
                    val sub = el as? JsonObject ?: return@mapNotNull null
                    SubtablePayload(
                        key = (sub["key"] as? JsonPrimitive)?.content ?: return@mapNotNull null,
                        rows = (sub["rows"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>(),
                    )
                }
            val cleared = (obj["clearedKeys"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.content }
            val rowOps =
                (obj["rowOperations"] as? JsonArray).orEmpty().mapNotNull { el ->
                    val op = el as? JsonObject ?: return@mapNotNull null
                    val subtableKey = (op["subtableKey"] as? JsonPrimitive)?.content ?: return@mapNotNull null
                    val opName = (op["op"] as? JsonPrimitive)?.content ?: return@mapNotNull null
                    val rowIds = (op["rowIds"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.longOrNull }
                    dev.yidafu.kortex.runtime.api
                        .RowOperationRequest(subtableKey, RowOpType.valueOf(opName), rowIds)
                }
            return SubmitPackage(SubmitFields(main, subtables, cleared), rowOps)
        }

        /** kotlinx Instant → OffsetDateTime（kotlinx-datetime 0.8 无互转扩展——FormDataController 同款换算） */
        private fun instantToOdt(i: Instant?): OffsetDateTime? =
            i?.let { OffsetDateTime.ofInstant(java.time.Instant.ofEpochMilli(it.toEpochMilliseconds()), ZoneOffset.UTC) }
    }
}
