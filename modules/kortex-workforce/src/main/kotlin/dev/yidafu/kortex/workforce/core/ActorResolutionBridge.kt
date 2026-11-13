package dev.yidafu.kortex.workforce.core

import dev.yidafu.kortex.common.actor.ActorResolutionOutcome
import dev.yidafu.kortex.common.actor.ActorResolutionPort
import dev.yidafu.kortex.workforce.api.ActorResolution
import dev.yidafu.kortex.workforce.api.ActorResolutionService
import org.springframework.stereotype.Component

/*
 * actor 横切面桥（双面单实现接驳，§2.6/ActorResolutionPort.kt 注记）：common 侧
 * ActorResolutionPort（过滤器消费，域间零依赖——common 不能反向依赖 workforce）→ 本域
 * ActorResolutionService 契约实现委托，解析逻辑零重复。SYSTEM 键豁免在过滤器侧（不经本桥）。
 */
@Component
class ActorResolutionBridge(
    private val resolutionService: ActorResolutionService,
) : ActorResolutionPort {
    /** 出口三态投影：ResolvedActor → Resolved（规范快照直传）/ NotFound·Resigned 同语义映射 */
    override fun resolve(actorId: String): ActorResolutionOutcome =
        when (val outcome = resolutionService.resolve(actorId)) {
            is ActorResolution.ResolvedActor -> ActorResolutionOutcome.Resolved(outcome.snapshot)
            ActorResolution.NotFound -> ActorResolutionOutcome.NotFound
            ActorResolution.Resigned -> ActorResolutionOutcome.Resigned
        }
}
