package dev.yidafu.kortex.dispatch.dispatcher.core

import dev.yidafu.kortex.dispatch.api.BuiltinDispatcherKeys
import dev.yidafu.kortex.dispatch.api.DispatchRole
import dev.yidafu.kortex.dispatch.api.DispatchStepContext
import dev.yidafu.kortex.dispatch.api.DispatcherConfigSchemas
import dev.yidafu.kortex.dispatch.api.ScoredTarget
import dev.yidafu.kortex.dispatch.api.StepOp
import dev.yidafu.kortex.dispatch.api.VarDecl
import dev.yidafu.kortex.dispatch.pipeline.core.ActiveSafetyNet
import kotlinx.serialization.json.JsonObject
import org.springframework.stereotype.Component

/*
 * ACTIVE 收窄器（§2.4.3——ActiveDispatcher.kt:14-77 对齐）：安全网载体——规则步骤显式
 * 形态（supportedOps 覆写仅 INTERSECT：声明外步骤发布校验拦截 42253 + 运行期 check 防御
 * 拒绝）；过滤逻辑单源 = ActiveSafetyNet（管道首轮 / 兜底命中级 / 本显式步骤三处接线）。
 */

@Component
class ActiveDispatcher(
    private val safetyNet: ActiveSafetyNet,
) : AbstractAtomicDispatcher() {
    override val typeKey: String = BuiltinDispatcherKeys.ACTIVE
    override val title: String = "在职安全网收窄器"
    override val supportedRoles: Set<DispatchRole> = setOf(DispatchRole.HANDLER, DispatchRole.REVIEWER, DispatchRole.CC)
    override val inputSchema: List<VarDecl> = emptyList()
    override val configSchema: JsonObject = DispatcherConfigSchemas.nullSchema()
    override val supportedOps: Set<StepOp> = setOf(StepOp.INTERSECT)

    override fun resolve(
        ctx: DispatchStepContext,
        config: JsonObject?,
        candidates: List<ScoredTarget>,
        op: StepOp,
    ): List<ScoredTarget> {
        check(op in supportedOps) { "ACTIVE 仅支持 INTERSECT（声明外步骤发布校验 42253 + 运行期防御拒绝）" }
        return safetyNet.apply(candidates).keys
    }
}
