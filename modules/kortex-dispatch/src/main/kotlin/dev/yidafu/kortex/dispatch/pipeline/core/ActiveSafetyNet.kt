package dev.yidafu.kortex.dispatch.pipeline.core

import dev.yidafu.kortex.dispatch.api.PersonProfileApi
import dev.yidafu.kortex.dispatch.api.PersonStatus
import dev.yidafu.kortex.dispatch.api.ProxyApi
import dev.yidafu.kortex.dispatch.api.ScoredTarget
import dev.yidafu.kortex.dispatch.decision.domain.table.FilterRemovedTarget
import dev.yidafu.kortex.dispatch.decision.domain.table.FilterStepTrace
import java.time.OffsetDateTime
import java.time.ZoneOffset
import kotlinx.datetime.Instant
import org.springframework.beans.factory.ObjectProvider
import org.springframework.stereotype.Component

/*
 * 强制在职安全网（ACTIVE 行）：不可 off——离职（RESIGNED）与画像缺失
 * 硬过滤；LEAVE 按 PROXY_POLICY：REPLACE 代理人替换（reason 注记「代理:xx」）/ FILTER 及
 * 缺省过滤。画像批量一次禁 N+1；异常/注册表缺失降级保留全量 + trace 注记（不 fail-closed，
 * U4-8）。dimension = "active"（安全网段留痕键）。
 */

@Component
class ActiveSafetyNet(
    private val personProfileApi: PersonProfileApi,
    private val proxyProvider: ObjectProvider<ProxyApi>,
) {
    /** 安全网收口：kept 保留集 + removed 留痕（供决策行 filter_trace 累积） */
    fun apply(keys: List<ScoredTarget>): SafetyNetResult =
        try {
            applyInternal(keys)
        } catch (exception: Exception) {
            // U4-8：安全网执行异常降级保留全量（不 fail-closed）+ trace 注记
            SafetyNetResult(
                keys,
                FilterStepTrace(
                    dimension = DIMENSION,
                    keptCount = keys.size,
                    note = "安全网异常降级保留全量：${exception.message}",
                ),
            )
        }

    private fun applyInternal(keys: List<ScoredTarget>): SafetyNetResult {
        val profiles = personProfileApi.batchByUsername(keys.map { it.username }).associateBy { it.username }
        val proxyApi = proxyProvider.ifAvailable
        val kept = mutableListOf<ScoredTarget>()
        val removed = mutableListOf<FilterRemovedTarget>()
        val moment = OffsetDateTime.now(ZoneOffset.UTC)
        for (target in keys) {
            val profile = profiles[target.username]
            when {
                profile == null -> {
                    removed += FilterRemovedTarget(target.username, "画像缺失")
                }

                profile.status == PersonStatus.RESIGNED -> {
                    removed += FilterRemovedTarget(target.username, "离职")
                }

                profile.status == PersonStatus.LEAVE -> {
                    val proxy =
                        proxyApi?.findActiveProxy(
                            target.username,
                            Instant.fromEpochMilliseconds(moment.toInstant().toEpochMilli()),
                        )
                    if (proxy == null) {
                        removed += FilterRemovedTarget(target.username, "长期请假（无代理策略=过滤）")
                    } else {
                        kept += ScoredTarget(proxy, reason = "代理:${target.username}")
                    }
                }

                else -> {
                    kept += target
                }
            }
        }
        return SafetyNetResult(kept, FilterStepTrace(dimension = DIMENSION, removed = removed, keptCount = kept.size))
    }

    companion object {
        const val DIMENSION = "active"
    }
}

/** 安全网产物（kept + trace——兜底链每级命中重过安全网复用同构） */
data class SafetyNetResult(
    val keys: List<ScoredTarget>,
    val trace: FilterStepTrace,
)
