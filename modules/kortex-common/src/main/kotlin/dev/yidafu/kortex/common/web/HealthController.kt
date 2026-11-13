package dev.yidafu.kortex.common.web

import java.time.OffsetDateTime
import javax.sql.DataSource
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RestController

/**
 * 自研健康探针（切片 C2 平台底座，rewrite-plan §4.8——待裁定⑩「/api/health 提前随切片 C2」前移项）。
 *
 * 缘由：actuator 无 Jackson 不可用（脚手架期 IT 实证——HealthComponent 非 @Serializable 无 converter
 * 可写 → 500，AGENTS.md 落地实证节）；观测面以本端点自研承载，重估最小 Jackson 面的选项随之关闭。
 *
 * 语义：
 * - GET /api/health（/api 前缀由 [KortexWebConfiguration] 平台包谓词统一挂）→ 信封 data = [HealthStatus]
 * - db 组件 = DataSource 连接 isValid(2s) 探测；探测异常 / DataSource 缺位（无库装配面）均判 DOWN
 * - HTTP 状态随健康态：UP → 200 / DOWN → 503（负载均衡与 K8s probe 只看状态码；信封 code 仍为
 *   成功段 0——HTTP 传达传输面健康、信封 code 表达业务码域，两者分工不矛盾）
 * - 不进 openapi 契约（观测端点非业务接口，与 actuator 同口径）
 */
@RestController
class HealthController(
    // 平台恒有 PG 装配；构造注入可选以防无库测试上下文（required=false + nullable）
    @Autowired(required = false) private val dataSource: DataSource?,
) {
    @GetMapping("/health")
    fun health(): ResponseEntity<HealthStatus> {
        val dbUp = probeDb(dataSource)
        val status = if (dbUp) HealthStatus.UP else HealthStatus.DOWN
        val body =
            HealthStatus(
                status = status,
                db = status,
                checkedAt = OffsetDateTime.now().toString(),
            )
        return if (dbUp) {
            ResponseEntity.ok(body)
        } else {
            ResponseEntity.status(503).body(body)
        }
    }
}

/** 健康载荷（信封 data；字符串时间戳 = OffsetDateTime ISO 格式，观测端点不引 kotlinx-datetime 载体） */
@kotlinx.serialization.Serializable
data class HealthStatus(
    val status: String,
    val db: String,
    val checkedAt: String,
) {
    companion object {
        const val UP = "UP"
        const val DOWN = "DOWN"
    }
}

/** db 连通探测：isValid(2s)；任何异常（含 DataSource 缺位）一律判 false（fail-safe 宁报 DOWN 不误报 UP） */
internal fun probeDb(dataSource: DataSource?): Boolean =
    runCatching {
        dataSource?.connection?.use { it.isValid(PROBE_TIMEOUT_SECONDS) } == true
    }.getOrDefault(false)

private const val PROBE_TIMEOUT_SECONDS = 2
