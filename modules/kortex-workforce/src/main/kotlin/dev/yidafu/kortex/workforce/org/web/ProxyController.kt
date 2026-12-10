package dev.yidafu.kortex.workforce.org.web

import dev.yidafu.kortex.common.api.ErrorCodes
import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.workforce.api.model.ProxyConfig
import dev.yidafu.kortex.workforce.api.model.ProxyUpsert
import dev.yidafu.kortex.workforce.api.rest.ProxyConfigsApi
import dev.yidafu.kortex.workforce.org.core.ProxyService
import dev.yidafu.kortex.workforce.org.web.mapper.toCommand
import dev.yidafu.kortex.workforce.org.web.mapper.toWire
import org.springframework.beans.factory.annotation.Value
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.RestController

/*
 * /proxy-configs 2 path 3 op 控制器：C3 W3 面接线。
 * 区间互斥（前置校验 + 23P01 兜底收码 42201）在 ProxyService——controller 只做协议适配。
 *
 * **双主表收口（2026-12-10，core change）**：`uwoc.workforce.enabled=true` 时本面三条操作一律 501，
 * 指向 `/api/uwoc/workforce/proxy-configs`。理由不是「新面更好」，是这两条轴**各写一张表**：
 * 本面写 `kx_proxy_config`（本地 personId 轴），而分派链与安全网读的是 `dispatch.api.ProxyApi` ⇒
 * `uwoc_workforce_proxy_config`（公司 userId 轴）——配在本面的委托没有任何生产消费方，**界面看着配好了、
 * 实际永不生效**。双主表比没有主表更坏：它让「没配」和「配了不生效」在界面上长得一模一样。
 *
 * 因此开闸态直接把旧面关掉（501 带去处），而不是留一条静默失效的暗路；关闸态（缺省 false）行为逐字不变，
 * 本地轴仍是唯一供给方。两轴之间**没有** personId↔userId 映射，故不做双写、不做搬迁——
 * 挂账：`apps/web` 的后台代理页仍打本面，开闸部署前须改指新面。
 */
@RestController
class ProxyController(
    private val proxyService: ProxyService,
    /** 与 `:uwoc-workforce` 的整模块开关同键：开闸 = 该模块成为代理人配置唯一主表面 */
    @Value("\${uwoc.workforce.enabled:false}") private val uwocWorkforceEnabled: Boolean = false,
) : ProxyConfigsApi {
    override fun listProxyConfigs(personId: Long): ResponseEntity<List<ProxyConfig>> {
        rejectIfUwocWorkforceOwnsProxies()
        return ResponseEntity.ok(proxyService.listByPerson(personId).map { it.toWire() })
    }

    override fun createProxyConfig(
        personId: Long,
        proxyUpsert: ProxyUpsert,
        idempotencyKey: String?,
    ): ResponseEntity<ProxyConfig> {
        rejectIfUwocWorkforceOwnsProxies()
        return ResponseEntity.ok(proxyService.create(personId, proxyUpsert.toCommand()).toWire())
    }

    override fun updateProxyConfig(
        id: Long,
        proxyUpsert: ProxyUpsert,
    ): ResponseEntity<ProxyConfig> {
        rejectIfUwocWorkforceOwnsProxies()
        return ResponseEntity.ok(proxyService.update(id, proxyUpsert.toCommand()).toWire())
    }

    private fun rejectIfUwocWorkforceOwnsProxies() {
        if (!uwocWorkforceEnabled) return
        throw KortexException(ErrorCodes.NOT_IMPLEMENTED, "代理人配置已迁至 $UWOC_PROXY_FACE（开闸后唯一主表）；本面写 $LEGACY_TABLE，配置不再生效")
    }

    private companion object {
        const val UWOC_PROXY_FACE = "/api/uwoc/workforce/proxy-configs"

        const val LEGACY_TABLE = "kx_proxy_config"
    }
}
