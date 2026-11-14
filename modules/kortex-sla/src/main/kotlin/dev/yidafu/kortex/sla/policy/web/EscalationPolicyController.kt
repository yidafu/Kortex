package dev.yidafu.kortex.sla.policy.web

import dev.yidafu.kortex.common.api.ErrorCodes
import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.sla.api.model.EscalationExecutionPage
import dev.yidafu.kortex.sla.api.model.EscalationPolicy
import dev.yidafu.kortex.sla.api.model.EscalationPolicyUpsert
import dev.yidafu.kortex.sla.api.rest.EscalationPoliciesApi
import dev.yidafu.kortex.sla.policy.core.EscalationPolicyService
import dev.yidafu.kortex.sla.policy.web.mapper.toCommand
import dev.yidafu.kortex.sla.policy.web.mapper.toWire
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.RestController

/*
 * 升级链资产端点（§2.6.1 #9-12 CRUD 5——S1 落 CRUD；#13 执行记录查询随 S4，占位 50101 显式可辨）。
 */
@RestController
class EscalationPolicyController(
    private val service: EscalationPolicyService,
) : EscalationPoliciesApi {
    override fun listEscalationPolicies(): ResponseEntity<List<EscalationPolicy>> = ResponseEntity.ok(service.listAll().map { it.toWire() })

    override fun createEscalationPolicy(
        escalationPolicyUpsert: EscalationPolicyUpsert,
        idempotencyKey: String?,
    ): ResponseEntity<EscalationPolicy> = ResponseEntity.ok(service.create(escalationPolicyUpsert.toCommand()).toWire())

    override fun getEscalationPolicy(escalationKey: String): ResponseEntity<EscalationPolicy> =
        ResponseEntity.ok(service.get(escalationKey).toWire())

    override fun updateEscalationPolicy(
        escalationKey: String,
        escalationPolicyUpsert: EscalationPolicyUpsert,
        idempotencyKey: String?,
    ): ResponseEntity<EscalationPolicy> = ResponseEntity.ok(service.update(escalationKey, escalationPolicyUpsert.toCommand()).toWire())

    override fun deleteEscalationPolicy(
        version: Long,
        escalationKey: String,
        idempotencyKey: String?,
    ): ResponseEntity<JsonElement> {
        val deleted = service.delete(escalationKey, version)
        return ResponseEntity.ok(JsonObject(mapOf("escalationKey" to JsonPrimitive(deleted.escalationKey))))
    }

    /** 档位执行记录分页——实现随 S4（升级链执行面整步；契约先行占位显式可辨） */
    override fun listEscalationExecutions(
        businessKey: String?,
        escalationKey: String?,
        page: Int,
        size: Int,
    ): ResponseEntity<EscalationExecutionPage> = throw KortexException(ErrorCodes.NOT_IMPLEMENTED, "escalation-executions 实现随 S4（升级链执行面整步）")
}
