package dev.yidafu.kortex.workforce.org.web

import dev.yidafu.kortex.workforce.api.model.ProxyConfig
import dev.yidafu.kortex.workforce.api.model.ProxyUpsert
import dev.yidafu.kortex.workforce.api.rest.ProxyConfigsApi
import dev.yidafu.kortex.workforce.org.core.ProxyService
import dev.yidafu.kortex.workforce.org.web.mapper.toCommand
import dev.yidafu.kortex.workforce.org.web.mapper.toWire
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.RestController

/*
 * /proxy-configs 2 path 3 op 控制器（§2.5.1 #34-35）：C3 W3 面接线。
 * 区间互斥（前置校验 + 23P01 兜底收码 42201）在 ProxyService——controller 只做协议适配。
 */
@RestController
class ProxyController(
    private val proxyService: ProxyService,
) : ProxyConfigsApi {
    override fun listProxyConfigs(personId: Long): ResponseEntity<List<ProxyConfig>> =
        ResponseEntity.ok(proxyService.listByPerson(personId).map { it.toWire() })

    override fun createProxyConfig(
        personId: Long,
        proxyUpsert: ProxyUpsert,
        idempotencyKey: String?,
    ): ResponseEntity<ProxyConfig> = ResponseEntity.ok(proxyService.create(personId, proxyUpsert.toCommand()).toWire())

    override fun updateProxyConfig(
        id: Long,
        proxyUpsert: ProxyUpsert,
    ): ResponseEntity<ProxyConfig> = ResponseEntity.ok(proxyService.update(id, proxyUpsert.toCommand()).toWire())
}
