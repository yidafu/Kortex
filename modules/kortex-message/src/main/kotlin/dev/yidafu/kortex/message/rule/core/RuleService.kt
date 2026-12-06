package dev.yidafu.kortex.message.rule.core

import dev.yidafu.kortex.common.actor.ActorContext
import dev.yidafu.kortex.common.api.ErrorCodes
import dev.yidafu.kortex.common.api.FieldIssue
import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.common.api.audit.AuditEntry
import dev.yidafu.kortex.common.api.audit.AuditRecorder
import dev.yidafu.kortex.message.api.RecipientRuleDef
import dev.yidafu.kortex.message.core.MessageErrorCodes.MSG_INVALID_RECIPIENT_RULE
import dev.yidafu.kortex.message.core.MessageErrorCodes.MSG_RULE_KEY_CONFLICT
import dev.yidafu.kortex.message.core.MessageErrorCodes.MSG_RULE_NOT_FOUND
import dev.yidafu.kortex.message.core.MessageErrorCodes.MSG_RULE_NOT_PUBLISHED
import dev.yidafu.kortex.message.rule.domain.repository.MsgRuleRepository
import dev.yidafu.kortex.message.rule.domain.repository.RuleCreateCommand
import dev.yidafu.kortex.message.rule.domain.repository.RuleQuery
import dev.yidafu.kortex.message.rule.domain.repository.RuleUpdateCommand
import dev.yidafu.kortex.message.rule.domain.table.MsgRuleRow
import dev.yidafu.kortex.message.rule.domain.table.RuleStatus
import dev.yidafu.kortex.message.rule.domain.table.SendMode
import dev.yidafu.kortex.message.template.core.TemplateService
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

/*
 * 规则资产服务（消息通知域核心设计 §2.5.7 RuleService 行——原仓 RuleAdminService.kt 全文件行为基线；
 * @Transactional 挂 core 服务〔core 唯一事务层，规则 5〕）。
 * 状态机双轴（§2.5.9）：status × locked_template_version 正交——create 初始 DISABLED（locked=null，
 * version=0）；update 置回 DISABLED 待发布（locked 不清空——K2 实态口径，清空语义声明 = §7-15
 * 提案态）；publish 锁定模板当前已发布最高版 + version 递增（锁定版不存在 = 422，status 不翻转）；
 * enable 须已发布（40972）；启停可逆幂等。写路径同事务失效活跃规则缓存（≤1 分钟生效语义）。
 */
@Service
class RuleService(
    private val repository: MsgRuleRepository,
    private val templateService: TemplateService,
    private val activeRuleCache: ActiveRuleCache,
    private val auditRecorder: AuditRecorder,
) {
    @Transactional(rollbackFor = [Exception::class])
    fun create(cmd: RuleCreateCommand): MsgRuleRow {
        validateRecipientRules(cmd.recipientRules)
        cmd.ccRules?.let(::validateRecipientRules)
        validateSendMode(cmd.sendMode, cmd.mergeWindowSec)
        if (repository.findByKey(cmd.ruleKey) != null) {
            throw KortexException(MSG_RULE_KEY_CONFLICT, "消息规则键已存在：${cmd.ruleKey}")
        }
        repository.insert(cmd, actorKey())
        // 偏离注记：未建 UQ 23505 兜底臂——并发同键二建直达 50001（管理面低频；唯一性权威 =
        // uk_msg_rule_key；SLA insertOf UQ race 臂钉版残差先例不被 100/100 模块接受，故以服务层
        // 预查为唯一 40970 收口面）。
        activeRuleCache.evict()
        audit("MSG_RULE_CREATE", cmd.ruleKey) {
            put("ruleKey", cmd.ruleKey)
            put("eventType", cmd.eventType)
        }
        return repository.findByKey(cmd.ruleKey) ?: error("规则行插入后回读缺失：${cmd.ruleKey}")
    }

    @Transactional(rollbackFor = [Exception::class])
    fun get(ruleKey: String): MsgRuleRow =
        repository.findByKey(ruleKey)
            ?: throw KortexException(MSG_RULE_NOT_FOUND, "消息规则不存在：$ruleKey")

    @Transactional(rollbackFor = [Exception::class])
    fun page(
        eventType: String?,
        status: RuleStatus?,
        page: Int,
        size: Int,
    ): Pair<List<MsgRuleRow>, Long> = repository.page(RuleQuery(eventType, status, page.coerceAtLeast(1), size.coerceIn(1, MAX_PAGE_SIZE)))

    /**
     * 编辑 CAS（rule_key/event_type 不可改；编辑置回 DISABLED 待发布——locked 不清空；
     * version_no 失配 = 40902）。
     */
    @Transactional(rollbackFor = [Exception::class])
    // 编辑面 = wire upsert 载荷 1:1 直传（乐观锁可缺位 → 422 语义服务层收口——命令对象 expectedVersionNo
    // 非空强转须前移校验，FormPublishService 依赖直注同款口径）
    @Suppress("LongParameterList")
    fun update(
        ruleKey: String,
        name: String,
        eventType: String,
        scopeFormKey: String?,
        conditionScript: String?,
        channelKey: String,
        templateKey: String,
        recipientRules: List<RecipientRuleDef>,
        ccRules: List<RecipientRuleDef>?,
        sendMode: SendMode,
        mergeWindowSec: Int?,
        expectedVersionNo: Long?,
    ): MsgRuleRow {
        validateRecipientRules(recipientRules)
        ccRules?.let(::validateRecipientRules)
        validateSendMode(sendMode, mergeWindowSec)
        val existing = get(ruleKey)
        if (eventType != existing.eventType) {
            throw KortexException(ErrorCodes.VALIDATION_FAILED, "eventType 创建后不可改（载荷 $eventType ≠ 既有 ${existing.eventType}）")
        }
        val expected = requireVersion(expectedVersionNo)
        val updated =
            repository.updateDetails(
                ruleKey,
                RuleUpdateCommand(
                    name = name,
                    scopeFormKey = scopeFormKey,
                    conditionScript = conditionScript,
                    channelKey = channelKey,
                    templateKey = templateKey,
                    recipientRules = recipientRules,
                    ccRules = ccRules,
                    sendMode = sendMode,
                    mergeWindowSec = mergeWindowSec,
                    expectedVersionNo = expected,
                ),
                actor = actorKey(),
            ) ?: throw KortexException(ErrorCodes.VERSION_CONFLICT, "规则已被他人修改，请刷新重试：$ruleKey")
        activeRuleCache.evict()
        audit("MSG_RULE_UPDATE", ruleKey) {
            put("ruleKey", ruleKey)
            put("versionNo", expected + 1)
        }
        return updated
    }

    /** 发布（version 递增 + 锁定模板当前已发布最高版 F-M10-03；锁定版本不存在 422；status 不翻转） */
    @Transactional(rollbackFor = [Exception::class])
    fun publish(ruleKey: String): MsgRuleRow {
        val existing = get(ruleKey)
        val lockedVersion =
            templateService.findHighestPublishedVersion(existing.templateKey)
                ?: throw KortexException(ErrorCodes.VALIDATION_FAILED, "锁定模板版本不存在（未发布或键无效）：${existing.templateKey}")
        val updated =
            repository.publish(ruleKey, existing.versionNo, lockedVersion, actorKey())
                ?: throw KortexException(ErrorCodes.VERSION_CONFLICT, "规则已被他人修改，发布未生效：$ruleKey")
        activeRuleCache.evict()
        audit("MSG_RULE_PUBLISH", ruleKey) {
            put("ruleKey", ruleKey)
            put("lockedTemplateVersion", lockedVersion)
            put("version", updated.version)
        }
        return updated
    }

    /** 启用（须已发布——locked 非空判据，未发布 40972；已启用幂等） */
    @Transactional(rollbackFor = [Exception::class])
    fun enable(ruleKey: String): MsgRuleRow {
        val existing = get(ruleKey)
        if (existing.lockedTemplateVersion == null) {
            throw KortexException(MSG_RULE_NOT_PUBLISHED, "规则未发布，启用被拒（先发布再启用）：$ruleKey")
        }
        if (existing.status == RuleStatus.ENABLED) return existing
        val updated =
            repository.setStatus(ruleKey, existing.versionNo, RuleStatus.ENABLED, actorKey())
                ?: throw KortexException(ErrorCodes.VERSION_CONFLICT, "规则已被他人修改，启用未生效：$ruleKey")
        activeRuleCache.evict()
        audit("MSG_RULE_ENABLE", ruleKey) { put("ruleKey", ruleKey) }
        return updated
    }

    /** 停用（可逆；已停用幂等） */
    @Transactional(rollbackFor = [Exception::class])
    fun disable(ruleKey: String): MsgRuleRow {
        val existing = get(ruleKey)
        if (existing.status == RuleStatus.DISABLED) return existing
        val updated =
            repository.setStatus(ruleKey, existing.versionNo, RuleStatus.DISABLED, actorKey())
                ?: throw KortexException(ErrorCodes.VERSION_CONFLICT, "规则已被他人修改，停用未生效：$ruleKey")
        activeRuleCache.evict()
        audit("MSG_RULE_DISABLE", ruleKey) { put("ruleKey", ruleKey) }
        return updated
    }

    // ------------------------------------------------------------------ 校验面

    /**
     * 接收人规则语义完整性（42220——FIXED_USERS 缺 users / DISPATCH_RESULT 缺 roleKey /
     * ORG_ROLE 缺 orgKey·roleKey / EXPRESSION 缺 script；原仓 RuleAdminService.validateRules
     * :271-283 收口面。结构坏行走 wire 反序列化 40001，语义面在此收口）。
     */
    internal fun validateRecipientRules(defs: List<RecipientRuleDef>) {
        val issues =
            buildList {
                defs.forEachIndexed { index, def ->
                    when (def) {
                        is RecipientRuleDef.FixedUsers -> {
                            if (def.users.none { it.isNotBlank() }) add(issue(index, "users 缺失（非空必携）"))
                        }

                        is RecipientRuleDef.DispatchResult -> {
                            if (def.roleKey.isBlank()) add(issue(index, "roleKey 缺失"))
                        }

                        is RecipientRuleDef.OrgRole -> {
                            if (def.orgKey.isBlank()) add(issue(index, "orgKey 缺失"))
                            if (def.roleKey.isBlank()) add(issue(index, "roleKey 缺失"))
                        }

                        is RecipientRuleDef.Expression -> {
                            if (def.script.isBlank()) add(issue(index, "script 缺失"))
                        }

                        else -> {
                            Unit
                        }
                    }
                }
            }
        if (issues.isNotEmpty()) {
            throw KortexException(MSG_INVALID_RECIPIENT_RULE, "接收人规则配置不完整：${issues.size} 项", issues)
        }
    }

    /** MERGE 须携正窗口（>0 且 MERGE 才走合并路径，§2.5.10④；非 MERGE 忽略窗口值置空） */
    internal fun validateSendMode(
        sendMode: SendMode,
        mergeWindowSec: Int?,
    ) {
        if (sendMode == SendMode.MERGE) {
            val window =
                mergeWindowSec
                    ?: throw KortexException(ErrorCodes.VALIDATION_FAILED, "MERGE 模式须携带 merge_window_sec")
            if (window <= 0) {
                throw KortexException(ErrorCodes.VALIDATION_FAILED, "merge_window_sec 须 > 0：$window")
            }
        }
    }

    private fun issue(
        index: Int,
        message: String,
    ): FieldIssue = FieldIssue(field = "recipientRules[$index]", message = message)

    private fun requireVersion(expectedVersionNo: Long?): Long =
        expectedVersionNo
            ?: throw KortexException(ErrorCodes.VALIDATION_FAILED, "更新须携带乐观锁 versionNo")

    private inline fun audit(
        action: String,
        ruleKey: String,
        detail: kotlinx.serialization.json.JsonObjectBuilder.() -> Unit,
    ) {
        auditRecorder.record(
            AuditEntry(
                action = action,
                businessKey = ruleKey,
                actor = actorKey(),
                detail = buildJsonObject(detail),
            ),
        )
    }

    private fun actorKey(): String = ActorContext.get()?.username ?: ActorContext.SYSTEM_ACTOR_KEY

    companion object {
        /** 分页上限（common.yaml SizeParam 平台硬约束 ≤200） */
        const val MAX_PAGE_SIZE = 200
    }
}
