package dev.yidafu.kortex.dispatch.dispatcher.core

import dev.yidafu.kortex.dispatch.api.BuiltinDispatcherKeys
import dev.yidafu.kortex.dispatch.api.DispatchRole
import dev.yidafu.kortex.dispatch.api.DispatchStepContext
import dev.yidafu.kortex.dispatch.api.DispatcherConfigSchemas
import dev.yidafu.kortex.dispatch.api.ScoredTarget
import dev.yidafu.kortex.dispatch.api.StepOp
import dev.yidafu.kortex.dispatch.api.VarDecl
import kotlinx.serialization.json.JsonObject
import org.springframework.stereotype.Component

/*
 * 上级分派器族（§2.4.3——SuperiorDispatchers.kt:18-77 对齐）：INITIATOR_SUPERIOR =
 * 主体 kx:initiator → OrgSuperiorResolver 单人产出；initiator 缺位（实例级触发）=
 * 空结果参与组合；免投影免配置（空 schema）。PREV_HANDLER_SUPERIOR 随流程运行时批
 * §6-16（R1 去流程化后无「上一节点办理人」来源，SPI 缝保留零改管道）。
 */

@Component
class InitiatorSuperiorDispatcher(
    private val superiorResolver: OrgSuperiorResolver,
) : AbstractAtomicDispatcher() {
    override val typeKey: String = BuiltinDispatcherKeys.INITIATOR_SUPERIOR
    override val title: String = "发起人直属上级"
    override val supportedRoles: Set<DispatchRole> = setOf(DispatchRole.HANDLER, DispatchRole.REVIEWER, DispatchRole.CC)
    override val inputSchema: List<VarDecl> = emptyList()
    override val configSchema: JsonObject = DispatcherConfigSchemas.nullSchema()

    override fun resolve(
        ctx: DispatchStepContext,
        config: JsonObject?,
        candidates: List<ScoredTarget>,
        op: StepOp,
    ): List<ScoredTarget> {
        if (op == StepOp.INTERSECT) return candidates // 无收窄分支
        val initiator = initiatorOf(ctx) ?: return emptyList<ScoredTarget>().also { ctx.note("initiator-superior 主体缺位——空结果") }
        val superior = superiorResolver.resolveSuperior(initiator)
        return if (superior == null) {
            emptyList<ScoredTarget>().also { ctx.note("initiator-superior 无主属组织/未设负责人——空结果") }
        } else {
            listOf(ScoredTarget(superior, reason = "initiator-superior:$initiator"))
        }
    }

    /** kx:initiator 内置上下文键（管道组装步 0 投影） */
    private fun initiatorOf(ctx: DispatchStepContext): String? =
        (ctx.kx["kx:initiator"] as? kotlinx.serialization.json.JsonPrimitive)?.takeIf { it.isString }?.content
}
