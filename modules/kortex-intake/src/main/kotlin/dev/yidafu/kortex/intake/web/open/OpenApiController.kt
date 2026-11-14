package dev.yidafu.kortex.intake.web.open

import dev.yidafu.kortex.common.api.ErrorCodes
import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.intake.api.OpenIntakeCredential
import dev.yidafu.kortex.intake.api.OpenWorkOrderIntakePort
import dev.yidafu.kortex.intake.api.model.OpenFormDataCreateRequest
import dev.yidafu.kortex.intake.api.model.OpenFormDataCreated
import dev.yidafu.kortex.intake.infra.auth.OpenApiAuthFilter
import dev.yidafu.kortex.intake.infra.auth.VerifiedCredential
import jakarta.servlet.http.HttpServletRequest
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestHeader
import org.springframework.web.bind.annotation.RestController

/*
 * 开放面控制器（接入集成域核心设计 §2-3-1 开放面 web/open 落位；I3 最小建单开放面）：
 * AK 验签由 OpenApiAuthFilter 前置（`/api/open/` 前缀 urlPattern——本类仅消费验签产物：凭证快照
 * request attribute + sys 主体 ActorContext 合成）。载荷 = 标准提交集直通（不走映射/去重管道），
 * 建单判定单点 = 表单域创建步序（OpenWorkOrderIntakePort → runtime 适配器），幂等键仅web 守卫
 * 缺键 42202 后透传，不重复挂幂等层（§2-4-3）。
 *
 * 详情读/列表对账读两端点契约占位不建（GET /open/form-data/{businessKey}、GET /open/work-orders
 * ——验签后 404 即一期语义，实现随工作台读面投影定稿）。
 */
@RestController
class OpenApiController(
    private val intake: OpenWorkOrderIntakePort,
) {
    @PostMapping("/open/form-data", consumes = [MediaType.APPLICATION_JSON_VALUE])
    fun createOpenFormData(
        @RequestHeader(value = "Idempotency-Key", required = false) idempotencyKey: String?,
        @RequestBody formData: OpenFormDataCreateRequest,
        request: HttpServletRequest,
    ): ResponseEntity<OpenFormDataCreated> {
        val key = idempotencyKey?.trim().orEmpty()
        if (key.isEmpty()) {
            throw KortexException(ErrorCodes.IDEMPOTENCY_KEY_MISSING, "幂等键缺失（开放创建面必填）")
        }
        if (key.length > MAX_IDEMPOTENCY_KEY_LENGTH) {
            throw KortexException(ErrorCodes.VALIDATION_FAILED, "幂等键超长（≤$MAX_IDEMPOTENCY_KEY_LENGTH）")
        }
        val result = intake.submit(formData, requireCredential(request).toPortContext(), key)
        return ResponseEntity.ok(OpenFormDataCreated(businessKey = result.businessKey))
    }

    /** 凭证快照取用（验签过滤器链保证存在——缺attribute = 链装配错误，防御性兜底 50001 不静默） */
    private fun requireCredential(request: HttpServletRequest): VerifiedCredential =
        request.getAttribute(OpenApiAuthFilter.CREDENTIAL_ATTRIBUTE) as? VerifiedCredential
            ?: throw KortexException(ErrorCodes.INTERNAL_ERROR, "开放面验签上下文缺失（过滤器链装配错误）")

    /** infra 凭证快照 → 端口上下文（同构映射收口——端口稳定面不透传 infra 类型） */
    private fun VerifiedCredential.toPortContext(): OpenIntakeCredential =
        OpenIntakeCredential(appKey = appKey, systemKey = systemKey, displayName = displayName, channel = channel)

    private companion object {
        /** 幂等键长度上界（intake.yaml Idempotency-Key header maxLength 64） */
        const val MAX_IDEMPOTENCY_KEY_LENGTH = 64
    }
}
