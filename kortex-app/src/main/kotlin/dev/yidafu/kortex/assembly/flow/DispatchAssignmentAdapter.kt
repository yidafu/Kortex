package dev.yidafu.kortex.assembly.flow

import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.dispatch.api.ActorSnapshot
import dev.yidafu.kortex.dispatch.api.DispatchPipelineApi
import dev.yidafu.kortex.dispatch.api.DispatchTrigger
import dev.yidafu.kortex.dispatch.api.DispatchTriggerType
import dev.yidafu.kortex.flow.api.FlowDispatchBindingPort
import dev.yidafu.kortex.flow.api.NodeRuleRef
import dev.yidafu.kortex.flow.core.kernel.FlowErrorCodes
import dev.yidafu.kortex.flow.core.kernel.ports.AssignmentPort
import dev.yidafu.kortex.flow.core.kernel.ports.AssignmentQuery
import dev.yidafu.kortex.runtime.api.FormSnapshotApi
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.springframework.stereotype.Component
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate

/*
 * 候选集解析真身（S1 候选直取接线——替 DefaultAssignmentPort fixedUsers-only，三域交互 G1 缺口收口）：
 * fixedUsers 非空直带（既有 BPMN 语料零回归）→ 否则实例钉版 release dispatch_refs 查 (ruleKey,
 * ruleVersion) → 分派管道 candidateOnly 直取（规则版本精确解析 + 决策行同事务落库）。空候选 /
 * 无绑定 ref = 40950 全锚点消息；管道异常 = 降级空集留痕（内核 40950 节点锚点收口——分派异常
 * 不阻塞主链，PRD 硬约束 3）。三态开关 kortex.flow.assignment.mode 止血回落 FIXED_ONLY。
 */

@Component
class DispatchAssignmentAdapter(
    private val bindingPort: FlowDispatchBindingPort,
    private val pipeline: DispatchPipelineApi,
    private val snapshotApi: FormSnapshotApi,
    private val props: FlowProperties,
    transactionManager: PlatformTransactionManager,
) : AssignmentPort {
    override fun resolve(query: AssignmentQuery): List<String> {
        val fixed =
            query.node.assignee
                ?.fixedUsers
                .orEmpty()
        // 三态闭集（FlowProperties.AssignmentProps init 已校验）：其余 = RULES_ONLY（规则臂优先）
        when (props.assignment.mode) {
            FlowProperties.MODE_FIXED_ONLY -> return fixed
            FlowProperties.MODE_RULES_FIRST -> if (fixed.isNotEmpty()) return fixed
        }
        return resolveByRules(query)
    }

    /** 规则解析臂（钉版 ref 查找 + candidateOnly 直取；40950 锚点直传，其余异常降级空集） */
    private fun resolveByRules(query: AssignmentQuery): List<String> {
        // 钉版臂直查 release_id 不探单据——snapshotOf 桥是 @Transactional 面，无单据 40490 穿过
        // 代理边界会毒化命令事务（rollback-only）；存量回落臂的探针走 REQUIRES_NEW 自亡事务
        val formKey = if (query.releaseId == null) probeFormKey(query.instanceId) else null
        val ref =
            bindingPort.ref(query.defKey, query.releaseId, formKey, query.node.key)
                ?: throw KortexException(
                    FlowErrorCodes.OPERATION_NOT_ALLOWED,
                    anchorMessage(query, ref = null, note = if (query.releaseId == null) DEGRADED_NO_RELEASE_PIN else null),
                )
        val outcome = pipeline.resolve(triggerOf(query, ref))
        val users = outcome.candidates.map { it.username }
        if (users.isEmpty()) {
            throw KortexException(FlowErrorCodes.OPERATION_NOT_ALLOWED, anchorMessage(query, ref, note = "规则命中空候选"))
        }
        return users
    }

    /**
     * 单据钉版快照反查 formKey（存量实例回落臂需要 (formKey × defKey) 组合；纯审批链无单据 = null）。
     * REQUIRES_NEW 独立事务：40490/异常毒化自亡事务，不碰调用方命令事务（同事务探针实证毒化——
     * FlowAssignmentSeamIT 首轮 rollback-only 根因）。仅存量回落臂触达——第二连接面随池容量口径登记。
     */
    private fun probeFormKey(instanceId: String): String? =
        runCatching {
            probeTx.execute { snapshotApi.snapshotOf(instanceId).formKey }
        }.getOrNull()

    private val probeTx: TransactionTemplate =
        TransactionTemplate(transactionManager).apply {
            propagationBehavior = TransactionTemplate.PROPAGATION_REQUIRES_NEW
        }

    /** 40950 全锚点消息（nodeKey/ruleKey/ruleVersion/releaseId/mode——排查面一次到位） */
    private fun anchorMessage(
        query: AssignmentQuery,
        ref: NodeRuleRef?,
        note: String?,
    ): String =
        buildString {
            append("分派候选解析为空（任务面不可开工）：nodeKey=").append(query.node.key)
            append(", ruleKey=").append(ref?.ruleKey ?: "无绑定ref")
            append(", ruleVersion=").append(ref?.ruleVersion ?: "-")
            append(", releaseId=").append(query.releaseId ?: "未钉版")
            append(", mode=").append(props.assignment.mode)
            note?.let { append(", note=").append(it) }
        }

    internal companion object {
        const val DEGRADED_NO_RELEASE_PIN = "DEGRADED_NO_RELEASE_PIN（存量实例未钉版——按组合最新台账回落）"

        /**
         * 触发组装（单测锚点——三处口径单点收口）：
         * ① `ruleInputs` = FL8 投影的 `form` 段**扁平直带**（DSL 变量是裸字段键，整段 {form,task,env}
         *    传下去会让条件与字段型分派器全部取不到值——曾因此静默改派兜底人）；
         * ② 钉版 = 发布快照的精确 (ruleKey, ruleVersion)；
         * ③ 作者声明面（兜底链级别序 / 条目级多人策略）随 ref 下发，运行期不再走缺省推断。
         */
        fun triggerOf(
            query: AssignmentQuery,
            ref: NodeRuleRef,
        ): DispatchTrigger =
            DispatchTrigger(
                triggerType = DispatchTriggerType.TASK_CREATED,
                defKey = query.defKey,
                processVersion = query.defVersion,
                instanceId = query.instanceId,
                nodeKey = query.node.key,
                businessKey = query.instanceId,
                initiator = ActorSnapshot(username = query.initiator),
                ruleKeys = listOf(ref.ruleKey),
                ruleVersionPins = mapOf(ref.ruleKey to ref.ruleVersion),
                ruleInputs = query.projection["form"]?.jsonObject ?: JsonObject(emptyMap()),
                fallbackChain = ref.fallbackChain,
                multiPersonStrategyOverride = ref.multiPersonStrategy,
                candidateOnly = true,
            )
    }
}
