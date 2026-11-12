package dev.yidafu.kortex.dispatch.config.core

import dev.yidafu.kortex.common.api.ErrorCodes
import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.dispatch.api.ActorSnapshot
import dev.yidafu.kortex.dispatch.api.DispatchPipelineApi
import dev.yidafu.kortex.dispatch.api.DispatchRole
import dev.yidafu.kortex.dispatch.api.DispatchTrigger
import dev.yidafu.kortex.dispatch.api.DispatchTriggerType
import dev.yidafu.kortex.dispatch.api.GeoPoint
import dev.yidafu.kortex.dispatch.api.TaskAssignmentPort
import dev.yidafu.kortex.dispatch.config.domain.repository.DispatchRuleRepository
import dev.yidafu.kortex.dispatch.config.domain.repository.DispatcherStateRepository
import dev.yidafu.kortex.dispatch.config.domain.table.DispatchRuleRow
import dev.yidafu.kortex.dispatch.config.domain.table.DispatchRuleStatus
import dev.yidafu.kortex.dispatch.core.DispatchErrorCodes
import dev.yidafu.kortex.dispatch.decision.domain.table.RuleHitTrace
import dev.yidafu.kortex.dispatch.infra.DispatchRegistrar
import java.time.OffsetDateTime
import java.time.ZoneOffset
import kotlinx.datetime.Instant
import kotlinx.serialization.json.JsonObject
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

/*
 * 分派器启停 + 沙箱 + 手动重派（§2.4.5 config/core 其余三服务）：
 * - DispatcherStateService：upsert + 注册表失效 + affectedRules 计数；
 * - DispatchSandboxService：dry-run 单入口（决策表零行 + 端口零调用三断言 §5.1 D4）；
 * - DispatchAdminService：手动重派（trigger=MANUAL_REDISPATCH；已签收守卫 TASK_CLAIMED）。
 */

@Service
@Transactional
class DispatcherStateService(
    private val dispatcherStateRepository: DispatcherStateRepository,
    private val ruleRepository: DispatchRuleRepository,
    private val registrar: DispatchRegistrar,
) {
    /** 启停 upsert（返回 affectedRules 计数——草稿引用该 typeKey 的规则数） */
    fun updateStatus(
        typeKey: String,
        enabled: Boolean,
        actor: String,
    ): Pair<String, Int> {
        val normalized = DispatchRegistrar.normalizeKey(typeKey)
        dispatcherStateRepository.upsert(normalized, enabled, actor, OffsetDateTime.now(ZoneOffset.UTC))
        registrar.refresh() // 注册表停用过滤重读（装配期只读例外——启停端点显式失效）
        val affected = countAffectedRules(normalized)
        return normalized to affected
    }

    /** 引用计数（管理面影响提示：全部规则行 steps_json 含该 typeKey） */
    private fun countAffectedRules(typeKey: String): Int =
        ruleRepository
            .page(null, null, 1, 200)
            .let { (rules, _) ->
                rules.count { rule ->
                    rule.status != DispatchRuleStatus.DISABLED &&
                        rule.steps.any { DispatchRegistrar.normalizeKey(it.dispatcher) == typeKey }
                }
            }.let { firstPage ->
                // 页上限 200 起步规模内单页即全量（§2 运行规模假设：规则资产百级）
                firstPage
            }
}

/** 沙箱入参命令（dryRun 单入口参数对象） */
data class SandboxDryRunCommand(
    val ruleKey: String,
    val role: DispatchRole,
    val ruleInputs: JsonObject,
    val variables: JsonObject?,
    val coordinate: GeoPoint?,
    val dispatchTime: Instant?,
)

/** 手动重派命令（redispatch 参数对象——写回 MANDATORY 宿主面） */
data class RedispatchCommand(
    val taskId: String,
    val instanceId: String,
    val defKey: String,
    val processVersion: Int,
    val nodeKey: String,
    val businessKey: String?,
    val role: DispatchRole,
    val coordinate: GeoPoint?,
    val actor: String,
)

/** 沙箱产物（dryRun 全管道隔离——跳写回/落库/入箱三断言；wire 投影 = 生成 SandboxReport DTO） */
data class SandboxRunReport(
    val ruleKey: String,
    val candidates: List<String>,
    val hitChain: List<RuleHitTrace>,
    val writeBackPlan: List<String>,
    val fallbackLevel: String?,
    val fallbackReason: String?,
    val durationMs: Long,
)

@Service
class DispatchSandboxService(
    private val facade: DispatchPipelineApi,
    private val ruleRepository: DispatchRuleRepository,
) {
    /** dry-run 单入口（dryRun=true 全管道隔离：决策表零行 + TaskAssignmentPort 零调用 + 零入箱） */
    @Transactional(readOnly = true)
    fun dryRun(command: SandboxDryRunCommand): SandboxRunReport {
        val ruleKey = command.ruleKey
        val role = command.role
        val ruleInputs = command.ruleInputs
        val variables = command.variables
        val coordinate = command.coordinate
        val dispatchTime = command.dispatchTime
        val rule = latestPublishedOrDraft(ruleKey)
        val trigger =
            DispatchTrigger(
                triggerType = DispatchTriggerType.TASK_CREATED,
                defKey = "sandbox",
                instanceId = "sandbox-${rule.ruleKey}",
                nodeKey = "sandbox",
                role = role,
                initiator = ActorSnapshot(username = "sandbox"),
                ruleKeys = listOf(rule.ruleKey),
                ruleInputs = ruleInputs,
                variables = variables ?: JsonObject(emptyMap()),
                coordinate = coordinate,
                dispatchTime = dispatchTime,
                dryRun = true, // 三断言隔离
            )
        val outcome = facade.resolve(trigger)
        return SandboxRunReport(
            ruleKey = rule.ruleKey,
            candidates = outcome.candidates.map { it.username },
            hitChain = emptyList(),
            writeBackPlan = outcome.writeBack?.plan.orEmpty(),
            fallbackLevel = outcome.fallbackLevel,
            fallbackReason = outcome.fallbackReason,
            durationMs = outcome.durationMs,
        )
    }

    private fun latestPublishedOrDraft(ruleKey: String): DispatchRuleRow =
        ruleRepository.listVersions(ruleKey).firstOrNull()
            ?: throw KortexException(DispatchErrorCodes.DISPATCH_RULE_NOT_FOUND, "分派规则不存在：$ruleKey")
}

@Service
class DispatchAdminService(
    private val facade: DispatchPipelineApi,
    private val taskAssignment: TaskAssignmentPort,
) {
    /** 手动重派（trigger=MANUAL_REDISPATCH；服务方法持事务 = 写回 MANDATORY 宿主） */
    @Transactional
    fun redispatch(command: RedispatchCommand): Pair<Long?, List<String>> {
        val taskId = command.taskId
        val instanceId = command.instanceId
        val defKey = command.defKey
        val processVersion = command.processVersion
        val nodeKey = command.nodeKey
        val businessKey = command.businessKey
        val role = command.role
        val coordinate = command.coordinate
        val actor = command.actor
        val task = taskAssignment.getTask(taskId)
        if (task?.claimed == true) {
            // 已签收守卫：不自动改派（§2.4-4 认领列改派守卫——40901 状态冲突面）
            throw KortexException(ErrorCodes.STATE_CONFLICT, "任务已签收（TASK_CLAIMED）")
        }
        val trigger =
            DispatchTrigger(
                triggerType = DispatchTriggerType.MANUAL_REDISPATCH,
                defKey = defKey,
                processVersion = processVersion,
                instanceId = instanceId,
                taskId = taskId,
                nodeKey = nodeKey,
                businessKey = businessKey,
                role = role,
                initiator = ActorSnapshot(username = actor),
                actor = ActorSnapshot(username = actor),
                coordinate = coordinate,
            )
        val outcome = facade.resolve(trigger)
        return outcome.decisionId to outcome.candidates.map { it.username }
    }
}
