package dev.yidafu.kortex.assembly

import dev.yidafu.kortex.dispatch.api.ActorSnapshot
import dev.yidafu.kortex.dispatch.api.DispatchTrigger
import dev.yidafu.kortex.dispatch.api.WorkOrderDispatchOutcome
import dev.yidafu.kortex.dispatch.api.WorkOrderDispatchPort as PipelineWorkOrderDispatchPort
import dev.yidafu.kortex.runtime.api.WorkOrderDispatchPort
import dev.yidafu.kortex.runtime.api.WorkOrderDispatchTrigger
import org.springframework.stereotype.Component

/*
 * 工单族派单端口桥（切片 C9 R11-c 收尾——app 装配层编排）：runtime.api.WorkOrderDispatchPort（工单
 * 执行器消费面，§4.11.6）→ dispatch.api.WorkOrderDispatchPort（分派域 WorkOrderDispatchAdapter
 * 实现——resolve 管道复用 + poolKey 派生）。两侧接口各自钉住消费域触发器形态（模块解耦裁定——
 * runtime 不依赖 dispatch，经本桥在装配层换型），装配后 RuntimePortDefaults 分派 stub
 * @ConditionalOnMissingBean 让位。
 *
 * 换型映射：defKey = formKey（WO 族绑定锚 = 发布快照键）；instanceId = businessKey（工单无流程
 * 实例——单据键即上下文锚，决策行留痕）；nodeKey = "dispatch" 固定语义位（工单无节点——决策行
 * 可读性占位）；initiator/actor = 触发 actor；ruleInputs / coordinate 直带透传。
 */

@Component
class WorkOrderDispatchBridge(
    private val pipelinePort: PipelineWorkOrderDispatchPort,
) : WorkOrderDispatchPort {
    override fun resolveForWorkOrder(trigger: WorkOrderDispatchTrigger): WorkOrderDispatchOutcome {
        val actor = ActorSnapshot(username = trigger.actor)
        return pipelinePort.resolveForWorkOrder(
            DispatchTrigger(
                triggerType = trigger.triggerType,
                defKey = trigger.formKey,
                instanceId = trigger.businessKey,
                nodeKey = NODE_KEY_DISPATCH,
                businessKey = trigger.businessKey,
                initiator = actor,
                actor = actor,
                ruleInputs = trigger.ruleInputs,
                coordinate = trigger.coordinate,
            ),
        )
    }

    companion object {
        /** 工单族固定节点语义位（无节点本体——决策行 node_key 留痕占位，DispatchDomainIT 同值） */
        const val NODE_KEY_DISPATCH = "dispatch"
    }
}
