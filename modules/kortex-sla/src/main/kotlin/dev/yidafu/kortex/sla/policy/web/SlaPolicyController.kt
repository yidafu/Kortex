package dev.yidafu.kortex.sla.policy.web

import dev.yidafu.kortex.sla.api.model.SlaPolicy
import dev.yidafu.kortex.sla.api.model.SlaPolicyUpsert
import dev.yidafu.kortex.sla.api.rest.SlaPoliciesApi
import dev.yidafu.kortex.sla.policy.core.SlaPolicyService
import dev.yidafu.kortex.sla.policy.web.mapper.toCommand
import dev.yidafu.kortex.sla.policy.web.mapper.toWire
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.RestController

/*
 * SLA 策略资产端点（§2.6.1 #1-5——CRUD 5，S1；信封包装由平台 converter 统一写路径）。
 */
@RestController
class SlaPolicyController(
    private val service: SlaPolicyService,
) : SlaPoliciesApi {
    override fun listSlaPolicies(): ResponseEntity<List<SlaPolicy>> = ResponseEntity.ok(service.listAll().map { it.toWire() })

    override fun createSlaPolicy(
        slaPolicyUpsert: SlaPolicyUpsert,
        idempotencyKey: String?,
    ): ResponseEntity<SlaPolicy> = ResponseEntity.ok(service.create(slaPolicyUpsert.toCommand()).toWire())

    override fun getSlaPolicy(slaKey: String): ResponseEntity<SlaPolicy> = ResponseEntity.ok(service.get(slaKey).toWire())

    override fun updateSlaPolicy(
        slaKey: String,
        slaPolicyUpsert: SlaPolicyUpsert,
        idempotencyKey: String?,
    ): ResponseEntity<SlaPolicy> = ResponseEntity.ok(service.update(slaKey, slaPolicyUpsert.toCommand()).toWire())

    override fun deleteSlaPolicy(
        version: Long,
        slaKey: String,
        idempotencyKey: String?,
    ): ResponseEntity<JsonElement> {
        val deleted = service.delete(slaKey, version)
        return ResponseEntity.ok(JsonObject(mapOf("slaKey" to JsonPrimitive(deleted.slaKey))))
    }
}
