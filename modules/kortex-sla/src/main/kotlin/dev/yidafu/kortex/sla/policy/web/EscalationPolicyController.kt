package dev.yidafu.kortex.sla.policy.web

import dev.yidafu.kortex.sla.api.model.EscalationExecutionPage
import dev.yidafu.kortex.sla.api.model.EscalationPolicy
import dev.yidafu.kortex.sla.api.model.EscalationPolicyUpsert
import dev.yidafu.kortex.sla.api.rest.EscalationPoliciesApi
import dev.yidafu.kortex.sla.escalation.core.EscalationQueryService
import dev.yidafu.kortex.sla.escalation.web.toWire
import dev.yidafu.kortex.sla.policy.core.EscalationPolicyService
import dev.yidafu.kortex.sla.policy.web.mapper.toCommand
import dev.yidafu.kortex.sla.policy.web.mapper.toWire
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.RestController

/*
 * 升级链资产端点（§2.6.1 #9-12 CRUD 5——S1 落 CRUD）+ #13 档位执行记录查询（S4 8b 批换真——
 * 生成接口与 CRUD 同面打包，端点就地补位；分页钳制 / 双锚校验收口 EscalationQueryService）。
 */
@RestController
class EscalationPolicyController(
    private val service: EscalationPolicyService,
    private val executionQueryService: EscalationQueryService,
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

    /** 档位执行记录分页（S4 8b 批换真——幂等查询 + 报表聚合面） */
    override fun listEscalationExecutions(
        businessKey: String?,
        escalationKey: String?,
        page: Int,
        size: Int,
    ): ResponseEntity<EscalationExecutionPage> {
        val (rows, total) = executionQueryService.page(escalationKey, businessKey, page, size)
        return ResponseEntity.ok(
            EscalationExecutionPage(
                items = rows.map { it.toWire() },
                total = total,
                page = page.coerceAtLeast(1),
                propertySize = size.coerceIn(1, 200),
            ),
        )
    }
}
