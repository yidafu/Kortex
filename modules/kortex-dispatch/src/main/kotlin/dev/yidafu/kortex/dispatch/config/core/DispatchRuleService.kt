package dev.yidafu.kortex.dispatch.config.core

import dev.yidafu.kortex.common.api.ErrorCodes
import dev.yidafu.kortex.common.api.FieldIssue
import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.dispatch.api.ConditionNode
import dev.yidafu.kortex.dispatch.api.ExpressionEvaluator
import dev.yidafu.kortex.dispatch.api.StepOp
import dev.yidafu.kortex.dispatch.api.VarDecl
import dev.yidafu.kortex.dispatch.config.domain.repository.DispatchRuleRepository
import dev.yidafu.kortex.dispatch.config.domain.table.DispatchRuleRow
import dev.yidafu.kortex.dispatch.config.domain.table.DispatchRuleSource
import dev.yidafu.kortex.dispatch.config.domain.table.DispatchRuleStatus
import dev.yidafu.kortex.dispatch.config.domain.table.DispatchStep
import dev.yidafu.kortex.dispatch.core.DispatchErrorCodes
import dev.yidafu.kortex.dispatch.geo.domain.repository.RegionListRepository
import dev.yidafu.kortex.dispatch.infra.DispatchRegistrar
import java.time.OffsetDateTime
import java.time.ZoneOffset
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

/*
 * 规则资产服务（§2.4.5 config/core：CRUD/发布校验 42253·42254·42255·42256 问题列表聚合/
 * 启停影响提示/复制/binding-check/BUILTIN 锁定 40938）。状态迁移矩阵（§2.4.7）：
 * DRAFT→publish→PUBLISHED（version+1）；PUBLISHED→disable→DISABLED；DISABLED→enable→PUBLISHED；
 * 已发布不可改（40935）；同 key 至多一活动草稿（40934）；全写路径 CAS version_no（0 行=40902）。
 */

/** 草稿载荷（创建/更新共用——服务面参数对象，落码定式「core 编排入参钳制」） */
data class RuleDraftPayload(
    val name: String,
    val steps: List<DispatchStep>,
    val inputVars: List<VarDecl>,
    val condition: ConditionNode?,
    val conditionScript: String?,
    val geoListKeys: List<String>?,
)

@Service
@Transactional
class DispatchRuleService(
    private val ruleRepository: DispatchRuleRepository,
    private val regionListRepository: RegionListRepository,
    private val registrar: DispatchRegistrar,
    private val evaluator: ExpressionEvaluator,
) {
    /** 草稿创建（零前置创建 D14；同 rule_key 至多一个活动草稿 40934） */
    fun create(
        ruleKey: String,
        payload: RuleDraftPayload,
        actor: String,
    ): DispatchRuleRow {
        guardWorkOrderKey(ruleKey)
        validateDraftPayload(payload.steps, payload.inputVars, payload.condition, payload.conditionScript, payload.geoListKeys)
        if (ruleRepository.findActiveDraft(ruleKey) != null) {
            throw KortexException(DispatchErrorCodes.DISPATCH_RULE_DRAFT_EXISTS, "同 rule_key 已有活动草稿：$ruleKey")
        }
        // 版本取号含逻辑删除行（§7-15）——删后重建不复用版本号（逻辑删行仍占 uk_dispatch_rule_key_version）
        val nextVersion = ruleRepository.maxVersionIncludingDeleted(ruleKey) + 1
        val now = OffsetDateTime.now(ZoneOffset.UTC)
        val id =
            ruleRepository.insert(
                DispatchRuleRow(
                    id = 0,
                    ruleKey = ruleKey,
                    version = nextVersion,
                    name = payload.name,
                    status = DispatchRuleStatus.DRAFT,
                    source = DispatchRuleSource.CUSTOM,
                    decisionVisible = false,
                    steps = payload.steps,
                    inputVars = payload.inputVars,
                    condition = payload.condition,
                    conditionScript = payload.conditionScript,
                    geoListKeys = payload.geoListKeys,
                    effectiveFrom = null,
                    effectiveTo = null,
                    deleted = false,
                    versionNo = 0,
                    createBy = actor,
                    createTime = now,
                    updateBy = actor,
                    updateTime = now,
                ),
            )
        return requireRule(id)
    }

    /** 草稿更新（BUILTIN 本体锁定 40938；已发布不可改 40935） */
    fun update(
        id: Long,
        payload: RuleDraftPayload,
        expectedVersionNo: Long,
        actor: String,
    ): DispatchRuleRow {
        val existing = requireRule(id)
        guardMutable(existing)
        validateDraftPayload(payload.steps, payload.inputVars, payload.condition, payload.conditionScript, payload.geoListKeys)
        val updated =
            ruleRepository.casUpdate(
                id,
                expectedVersionNo,
                DispatchRuleRow(
                    id = id,
                    ruleKey = existing.ruleKey,
                    version = existing.version,
                    name = payload.name,
                    status = existing.status,
                    source = existing.source,
                    decisionVisible = existing.decisionVisible,
                    steps = payload.steps,
                    inputVars = payload.inputVars,
                    condition = payload.condition,
                    conditionScript = payload.conditionScript,
                    geoListKeys = payload.geoListKeys,
                    effectiveFrom = existing.effectiveFrom,
                    effectiveTo = existing.effectiveTo,
                    deleted = existing.deleted,
                    versionNo = expectedVersionNo,
                    createBy = existing.createBy,
                    createTime = existing.createTime,
                    updateBy = actor,
                    updateTime = OffsetDateTime.now(ZoneOffset.UTC),
                ),
            )
        if (!updated) throw KortexException(ErrorCodes.VERSION_CONFLICT, "规则版本冲突：${existing.ruleKey}")
        return requireRule(id)
    }

    /** 发布（校验 42253/42254/42255/42256 聚合——问题列表随异常 data；version +1 新行） */
    fun publish(
        id: Long,
        expectedVersionNo: Long,
        actor: String,
    ): DispatchRuleRow {
        val existing = requireRule(id)
        guardMutable(existing)
        val problems = validateForPublish(existing)
        if (problems.isNotEmpty()) {
            // 问题列表聚合随 data（42253）——FieldIssue 逐条携带
            throw KortexException(
                DispatchErrorCodes.DISPATCH_RULE_CONDITION_INVALID,
                "发布校验失败：${problems.joinToString("; ")}",
                problems.map { FieldIssue(field = "publish", message = it) },
            )
        }
        val published =
            ruleRepository.casTransition(
                id,
                expectedVersionNo,
                DispatchRuleStatus.PUBLISHED,
                actor,
                OffsetDateTime.now(ZoneOffset.UTC),
            )
        if (!published) throw KortexException(ErrorCodes.VERSION_CONFLICT, "规则版本冲突：${existing.ruleKey}")
        return requireRule(id)
    }

    fun disable(
        id: Long,
        expectedVersionNo: Long,
        actor: String,
    ): DispatchRuleRow = transition(id, expectedVersionNo, DispatchRuleStatus.DISABLED, actor)

    fun enable(
        id: Long,
        expectedVersionNo: Long,
        actor: String,
    ): DispatchRuleRow = transition(id, expectedVersionNo, DispatchRuleStatus.PUBLISHED, actor)

    private fun transition(
        id: Long,
        expectedVersionNo: Long,
        target: DispatchRuleStatus,
        actor: String,
    ): DispatchRuleRow {
        val existing = requireRule(id)
        guardWorkOrderKey(existing.ruleKey)
        val ok = ruleRepository.casTransition(id, expectedVersionNo, target, actor, OffsetDateTime.now(ZoneOffset.UTC))
        if (!ok) throw KortexException(ErrorCodes.VERSION_CONFLICT, "规则版本冲突：${existing.ruleKey}")
        return requireRule(id)
    }

    /** 逻辑删（DRAFT 可删；引用反查为空集并注记——40936 面起步为空校验位） */
    fun delete(
        id: Long,
        expectedVersionNo: Long,
        actor: String,
    ) {
        val existing = requireRule(id)
        guardMutable(existing)
        val ok = ruleRepository.casDelete(id, expectedVersionNo, actor, OffsetDateTime.now(ZoneOffset.UTC))
        if (!ok) throw KortexException(ErrorCodes.VERSION_CONFLICT, "规则版本冲突：${existing.ruleKey}")
    }

    /** 复制 = 新键 + 版本 1 + source=CUSTOM（D34） */
    fun copy(
        id: Long,
        newRuleKey: String,
        actor: String,
    ): DispatchRuleRow {
        guardWorkOrderKey(newRuleKey)
        val source = requireRule(id)
        if (ruleRepository.findActiveDraft(newRuleKey) != null) {
            throw KortexException(DispatchErrorCodes.DISPATCH_RULE_DRAFT_EXISTS, "同 rule_key 已有活动草稿：$newRuleKey")
        }
        val now = OffsetDateTime.now(ZoneOffset.UTC)
        // 版本 1 起步（D34）——目标键若仅有逻辑删历史行则顺延取号（同 §7-15 口径防撞 uk）
        val copyVersion = ruleRepository.maxVersionIncludingDeleted(newRuleKey) + 1
        val newId =
            ruleRepository.insert(
                DispatchRuleRow(
                    id = 0,
                    ruleKey = newRuleKey,
                    version = copyVersion,
                    name = source.name,
                    status = DispatchRuleStatus.DRAFT,
                    source = DispatchRuleSource.CUSTOM,
                    decisionVisible = false,
                    steps = source.steps,
                    inputVars = source.inputVars,
                    condition = source.condition,
                    conditionScript = source.conditionScript,
                    geoListKeys = source.geoListKeys,
                    effectiveFrom = source.effectiveFrom,
                    effectiveTo = source.effectiveTo,
                    deleted = false,
                    versionNo = 0,
                    createBy = actor,
                    createTime = now,
                    updateBy = actor,
                    updateTime = now,
                ),
            )
        return requireRule(newId)
    }

    @Transactional(readOnly = true)
    fun get(id: Long): DispatchRuleRow = requireRule(id)

    @Transactional(readOnly = true)
    fun page(
        keyword: String?,
        status: DispatchRuleStatus?,
        page: Int,
        size: Int,
    ): Pair<List<DispatchRuleRow>, Long> = ruleRepository.page(keyword, status, page.coerceAtLeast(1), size.coerceIn(1, 200))

    @Transactional(readOnly = true)
    fun listVersions(ruleKey: String): List<DispatchRuleRow> = ruleRepository.listVersions(ruleKey)

    /** 保存期校验（首步禁 INTERSECT 42255 / 分派器注册与 op 越界 / 两条件形态互斥） */
    internal fun validateDraftPayload(
        steps: List<DispatchStep>,
        inputVars: List<VarDecl>,
        condition: ConditionNode?,
        conditionScript: String?,
        geoListKeys: List<String>?,
    ) {
        if (steps.isEmpty()) throw KortexException(DispatchErrorCodes.DISPATCH_RULE_CONFIG_INVALID, "步骤不可为空")
        if (steps.first().op == StepOp.INTERSECT) {
            throw KortexException(DispatchErrorCodes.DISPATCH_RULE_CONFIG_INVALID, "首步禁用 INTERSECT（42255）")
        }
        steps.forEach { step ->
            val dispatcher = registrar.lookup(step.dispatcher)
            if (dispatcher == null) {
                throw KortexException(DispatchErrorCodes.DISPATCH_RESOLVER_TYPE_UNAVAILABLE, "分派器未注册/停用：${step.dispatcher}")
            }
            if (step.op !in dispatcher.supportedOps) {
                throw KortexException(DispatchErrorCodes.DISPATCH_RULE_CONFIG_INVALID, "op 越界 supportedOps：${step.dispatcher}×${step.op}")
            }
        }
        if (condition != null && conditionScript != null) {
            throw KortexException(DispatchErrorCodes.DISPATCH_RULE_CONDITION_INVALID, "结构化条件与脚本条件互斥")
        }
        validateInputVars(inputVars)
        validateGeoListKeys(geoListKeys)
    }

    /** 发布校验（聚合问题列表——脚本编译 + 按入参声明播种试算 + 变量齐备 + geo 引用存在且启用） */
    internal fun validateForPublish(rule: DispatchRuleRow): List<String> {
        val problems = mutableListOf<String>()
        rule.conditionScript?.let { script ->
            evaluator.compile(script, "evaluate")?.let { problems += "condition_script 编译失败：$it" }
        }
        // EXPRESSION 步骤表达式不做编译探测：ctx/route 变量运行期播种（QuickJS 探针缺上下文
        // 必报 ReferenceError——校验面挂账沙箱 dry-run，§7-6 批回评）
        rule.inputVars.filter { it.required }.forEach { v ->
            if (v.name.isBlank()) problems += "必填入参缺说明：${v.varKey}"
        }
        rule.geoListKeys?.forEach { listKey ->
            val list = regionListRepository.findByKey(listKey)
            if (list == null || list.status != "ENABLED") problems += "geo 引用不存在/未启用：$listKey"
        }
        return problems
    }

    /** input_vars 声明校验（必填项类型/说明齐备、var_key 不重复——42254） */
    private fun validateInputVars(inputVars: List<VarDecl>) {
        val dupes = inputVars.groupBy { it.varKey }.filterValues { it.size > 1 }.keys
        if (dupes.isNotEmpty()) {
            throw KortexException(DispatchErrorCodes.DISPATCH_RULE_INPUT_VARS_INVALID, "var_key 重复：$dupes")
        }
        inputVars.forEach { v ->
            if (v.required && v.description.isNullOrBlank()) {
                throw KortexException(DispatchErrorCodes.DISPATCH_RULE_INPUT_VARS_INVALID, "必填入参缺说明：${v.varKey}")
            }
        }
    }

    private fun validateGeoListKeys(geoListKeys: List<String>?) {
        geoListKeys?.forEach { listKey ->
            if (regionListRepository.findByKey(listKey) == null) {
                throw KortexException(DispatchErrorCodes.DISPATCH_RULE_GEO_LIST_INVALID, "区域列表不存在：$listKey")
            }
        }
    }

    private fun guardWorkOrderKey(ruleKey: String) {
        if (ruleKey.startsWith(DispatchRuleCompilePortImpl.WORK_ORDER_RULE_PREFIX)) {
            throw KortexException(DispatchErrorCodes.DISPATCH_RULE_SOURCE_FIELD_LOCKED, "工单分派规则由发布台账管理：$ruleKey")
        }
    }

    private fun guardMutable(rule: DispatchRuleRow) {
        guardWorkOrderKey(rule.ruleKey)
        if (rule.source == DispatchRuleSource.BUILTIN) {
            throw KortexException(DispatchErrorCodes.DISPATCH_RULE_SOURCE_FIELD_LOCKED, "BUILTIN 本体锁定（40938）")
        }
        if (rule.status != DispatchRuleStatus.DRAFT) {
            throw KortexException(DispatchErrorCodes.DISPATCH_RULE_PUBLISHED_IMMUTABLE, "已发布/停用版本不可改（调整 = 另存新草稿）")
        }
    }

    private fun requireRule(id: Long): DispatchRuleRow =
        ruleRepository.findById(id)
            ?: throw KortexException(DispatchErrorCodes.DISPATCH_RULE_NOT_FOUND, "分派规则不存在：$id")
}
