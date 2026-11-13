package dev.yidafu.kortex.intake.web.admin

import dev.yidafu.kortex.intake.api.IdempotencyScope
import dev.yidafu.kortex.intake.api.Idempotent
import dev.yidafu.kortex.intake.api.model.IntakeCredentialIssueRequest
import dev.yidafu.kortex.intake.api.model.IntakeCredentialIssued
import dev.yidafu.kortex.intake.api.model.IntakeCredentialPage
import dev.yidafu.kortex.intake.api.model.IntakeCredentialView
import dev.yidafu.kortex.intake.api.rest.IntakeCredentialsApi
import dev.yidafu.kortex.intake.core.credential.IntakeCredentialService
import dev.yidafu.kortex.intake.web.admin.mapper.credentialPageOf
import dev.yidafu.kortex.intake.web.admin.mapper.toCmd
import dev.yidafu.kortex.intake.web.admin.mapper.toIssuedWire
import dev.yidafu.kortex.intake.web.admin.mapper.toView
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.RestController

/**
 * /intake/credentials 族（I1 管理面六操作——核心设计 §2-3-1；不挂 AK 走角色守卫 §7-6）：
 * 纯协议适配（实现生成接口 + mapper + 单行调服务）；五个写操作挂 @Idempotent(GENERIC)——
 * Idempotency-Key 建议携带（§2-4-3 消费矩阵），secret 永不回显（视图映射零 secret 字段）。
 */
@RestController
class IntakeCredentialController(
    private val service: IntakeCredentialService,
) : IntakeCredentialsApi {
    override fun listIntakeCredentials(
        page: Int,
        size: Int,
    ): ResponseEntity<IntakeCredentialPage> {
        val safePage = page.coerceAtLeast(1)
        val safeSize = size.coerceIn(1, 200)
        return ResponseEntity.ok(credentialPageOf(service.page(safePage, safeSize), safePage, safeSize))
    }

    @Idempotent(IdempotencyScope.GENERIC)
    override fun issueIntakeCredential(
        intakeCredentialIssueRequest: IntakeCredentialIssueRequest,
        idempotencyKey: String?,
    ): ResponseEntity<IntakeCredentialIssued> = ResponseEntity.ok(service.issue(intakeCredentialIssueRequest.toCmd()).toIssuedWire())

    @Idempotent(IdempotencyScope.GENERIC)
    override fun disableIntakeCredential(
        id: Long,
        idempotencyKey: String?,
    ): ResponseEntity<IntakeCredentialView> = ResponseEntity.ok(service.disable(id).toView())

    @Idempotent(IdempotencyScope.GENERIC)
    override fun enableIntakeCredential(
        id: Long,
        idempotencyKey: String?,
    ): ResponseEntity<IntakeCredentialView> = ResponseEntity.ok(service.enable(id).toView())

    @Idempotent(IdempotencyScope.GENERIC)
    override fun revokeIntakeCredential(
        id: Long,
        idempotencyKey: String?,
    ): ResponseEntity<IntakeCredentialView> = ResponseEntity.ok(service.revoke(id).toView())

    @Idempotent(IdempotencyScope.GENERIC)
    override fun rotateIntakeCredential(
        id: Long,
        idempotencyKey: String?,
    ): ResponseEntity<IntakeCredentialIssued> = ResponseEntity.ok(service.rotate(id).toIssuedWire())
}
