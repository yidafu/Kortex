package dev.yidafu.kortex.dispatch.pipeline.core

import dev.yidafu.kortex.dispatch.api.AbnormalKind
import dev.yidafu.kortex.dispatch.api.AbnormalMark
import dev.yidafu.kortex.dispatch.api.ScoredTarget
import dev.yidafu.kortex.dispatch.decision.domain.table.CandidateProfile
import dev.yidafu.kortex.dispatch.decision.domain.table.FallbackReason
import org.springframework.stereotype.Component

/*
 * 降级框架（F-M06-25；§2.4.5 DispatchGuard）：超时/异常/低置信度/不可用四场景拦截 →
 * AbnormalMark → 规则兜底/未分配 + degraded 事件 + fallback_reason 留痕。K2 起步
 * 有效场景 = TIMEOUT/ERROR（AI 面低置信度/不可用随 §6-6 批）。
 */

@Component
class DispatchGuard {
    /** 超时降级标记（预算耗尽——cancel 后总收口） */
    fun timeout(): AbnormalMark = AbnormalMark(AbnormalKind.TIMEOUT, FallbackReason.RULE_TIMEOUT.name)

    /** 异常降级标记（管道总 catch 收口） */
    fun error(): AbnormalMark = AbnormalMark(AbnormalKind.ERROR, FallbackReason.RULE_ERROR.name)

    /** 候选画像投影（决策行 candidates_json 组装面——早期仅 username，画像字段可空保留） */
    fun profileOf(keys: List<ScoredTarget>): List<CandidateProfile> = keys.map { target -> CandidateProfile(username = target.username) }
}
