package dev.yidafu.kortex.message.rule.core

import dev.yidafu.kortex.message.channel.core.ChannelDirectory
import dev.yidafu.kortex.message.rule.domain.table.MsgRuleRow
import dev.yidafu.kortex.message.template.core.TemplateRenderException
import dev.yidafu.kortex.message.template.core.TemplateRenderer
import dev.yidafu.kortex.message.template.core.TemplateService
import io.micrometer.core.instrument.MeterRegistry
import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.ObjectProvider
import org.springframework.stereotype.Component

/*
 * 匹配决策内核默认实现（消息通知域核心设计 §2.5.1 匹配算法步骤 3-4 / §2.5.7 RuleMatcher 行；
 * 原仓 RuleMatcherService.kt routeEvent/decideRule :190-376 段行为基线——决策段纯函数零落库零计数，
 * 落库外壳恒 outbox/core/OutboxMatcher 承载）。
 *
 * 单事件逐规则决策（顺序 = 活跃集装载序，§2.5.10①）：
 * ① eventType 内存过滤 → ② scope 匹配（scope_form_key 非空 → event.formKey 精确相等，NULL=全部）
 * → ③ condition_script 非空才求值（异常/沙箱缺席 = 不匹配 fail-closed + WARN——缺席放行会让
 * 全部条件规则失控误发的修复口径）→ ④ 接收人解析（TO 与 CC 皆空 → note EMPTY_RECIPIENTS 跳过）
 * → ⑤ 模板装载（锁定版精确匹配 → 渠道 default_template_key 回退 → 双缺 note TEMPLATE_MISSING 放弃）
 * → ⑥ renderStrict C-36 三级回退链（严格失败 → 渠道默认模板严格 → 原模板宽松原文兜底，消息不丢）
 * → ⑦ note 计数 `ruleKey:N`（N = 该规则草稿消息行数，TO+CC 合计）。
 *
 * 消息行落库（幂等键 / 合并窗口 / 事件状态机）随 N3 投递管道接续——本内核产渲染意图，壳层 N2 只
 * 消费 notes 置事件 MATCHED（§5 N2/N3 边界：kx_outbox_message 表 N3 建）。
 */
@Component
class RuleMatcher(
    private val activeRuleCache: ActiveRuleCache,
    private val recipientResolver: RecipientResolver,
    private val templateService: TemplateService,
    private val channelDirectory: ChannelDirectory,
    private val evaluator: ExpressionEvaluator,
    meterProvider: ObjectProvider<MeterRegistry>,
) : RouteKernel {
    private val log = LoggerFactory.getLogger(RuleMatcher::class.java)

    /**
     * 渲染失败计数（C-36 回退链观测面——§2.7 render.failure.count）。观测面在构造期解析为非空
     * registry（缺位 = 模块私有 SimpleMeterRegistry 缺省——计数落本地实例零外泄，语义等价
     * no-op）——求值热路径零可空分支；缺位/在场双臂 = 纯 JVM 与 Spring IT 两个构造上下文承载。
     */
    private val renderFailureCounter: MeterRegistry =
        meterProvider.ifAvailable ?: SimpleMeterRegistry()

    override fun route(event: MessageRoutingEvent): MessageRoutingOutcome {
        val notes = mutableListOf<String>()
        val messages = mutableListOf<RoutedMessage>()
        for (rule in activeRuleCache.snapshot()) {
            if (rule.eventType != event.eventType) continue
            // 逐规则 runCatching 异常隔离（§2.5.7——单规则异常跳过 + WARN，不塌整事件）；
            // null 结果 = scope/condition 失配不参与——不落 note（§2.5.1 步骤 3，非 ruleKey:0 计数）
            runCatching { decideRule(rule, event) }
                .onSuccess { result ->
                    if (result != null) {
                        val (drafts, note) = result
                        if (note != null) {
                            notes.add(note)
                        } else {
                            messages.addAll(drafts)
                            notes.add("${rule.ruleKey}:${drafts.size}")
                        }
                    }
                }.onFailure { ex ->
                    log.warn("规则决策异常隔离跳过 ruleKey={} eventId={}", rule.ruleKey, event.eventId, ex)
                }
        }
        return MessageRoutingOutcome(messages, notes)
    }

    // ------------------------------------------------------------------ 单规则决策

    /**
     * 返回 (草稿集, 诊断 note)；note 非空 = 该规则本轮无消息产出（EMPTY_RECIPIENTS / TEMPLATE_MISSING）；
     * null = scope/condition 失配规则不参与（不落 note——非 `ruleKey:0` 计数，§2.5.1 步骤 3）。
     */
    private fun decideRule(
        rule: MsgRuleRow,
        event: MessageRoutingEvent,
    ): Pair<List<RoutedMessage>, String?>? {
        if (!scopeMatches(rule, event)) return null
        val script = rule.conditionScript
        if (script != null && script.isNotBlank() && !conditionMatches(script, event)) {
            return null
        }

        val toRecipients = recipientResolver.resolve(rule.recipientRules, event)
        val ccRecipients = rule.ccRules?.let { recipientResolver.resolve(it, event) } ?: LinkedHashSet()
        if (toRecipients.isEmpty() && ccRecipients.isEmpty()) {
            return emptyList<RoutedMessage>() to "${rule.ruleKey}:${MessageRoutingOutcome.NOTE_EMPTY_RECIPIENTS}"
        }

        val rendered =
            renderWithFallback(rule, event)
                ?: return emptyList<RoutedMessage>() to "${rule.ruleKey}:${MessageRoutingOutcome.NOTE_TEMPLATE_MISSING}"

        val names = recipientResolver.resolveNames(toRecipients + ccRecipients)
        val addressees =
            buildList {
                toRecipients.forEach { add(Addressee(it, names[it], RECIPIENT_TO)) }
                ccRecipients.forEach { add(Addressee(it, names[it], RECIPIENT_CC)) }
            }
        return addressees.map { draftOf(rule, event, rendered, it) } to null
    }

    /** scope 匹配（scope_form_key 非空 → event.formKey 精确相等；NULL=全部，§2.5.1 步骤 3） */
    private fun scopeMatches(
        rule: MsgRuleRow,
        event: MessageRoutingEvent,
    ): Boolean = rule.scopeFormKey == null || rule.scopeFormKey == event.formKey

    /** 条件求值 fail-closed（异常/超时/沙箱缺席 = 不匹配——缺席放行会让全部条件规则失控误发） */
    private fun conditionMatches(
        script: String,
        event: MessageRoutingEvent,
    ): Boolean =
        runCatching {
            ExpressionVerdict.normalize(evaluator.evaluate(script, conditionContextOf(event)))
        }.getOrElse { ex ->
            log.warn("条件脚本求值失败 fail-closed 不匹配 ruleKey={} eventId={}", event.eventId, ex)
            false
        }

    // ------------------------------------------------------------------ 模板装载与 C-36 回退链

    /**
     * C-36 三级回退链（消息不丢，验收 3）：renderStrict 失败（或锁定版缺失）→ render.failure 计数
     * + WARN → 渠道 default_template_key renderStrict → 再失败 → 计数 + 原模板宽松渲染原文兜底
     * （残留占位可排查）。模板缺失（键无效/未发布/锁定版不在）走同一回退链（decideRule :217-229）。
     */
    private fun renderWithFallback(
        rule: MsgRuleRow,
        event: MessageRoutingEvent,
    ): RenderedContent? {
        val context = renderContextOf(event)
        val channelDefaultKey = channelDirectory.defaultTemplateKey(rule.channelKey)
        val primary = rule.lockedTemplateVersion?.let { templateService.findPublished(rule.templateKey, it) }
        val fallback = channelDefaultKey?.let { templateService.findLatestPublished(it) }

        // 第一级：锁定模板严格渲染（锁定版缺失视同失败进回退）
        val strictPrimary =
            primary?.let { template ->
                runStrict(template.title, template.body, context)
                    .onFailure { ex -> renderFailure(rule, event, ex) }
                    .getOrNull()
                    ?.let { (title, body) -> RenderedContent(title, body, template.templateKey, template.version) }
            }
        if (strictPrimary != null) return strictPrimary

        // 第二级：渠道默认模板严格渲染（primary 缺失 / 严格失败——同键去重防二次失败）
        val strictFallback =
            fallback?.takeIf { primary == null || it.templateKey != primary.templateKey }?.let { template ->
                runStrict(template.title, template.body, context)
                    .onFailure { ex -> renderFailure(rule, event, ex) }
                    .getOrNull()
                    ?.let { (title, body) -> RenderedContent(title, body, template.templateKey, template.version) }
            }
        if (strictFallback != null) return strictFallback

        // 第三级：原文兜底（宽松渲染——残留占位可排查；原模板缺失时退渠道默认模板宽松渲染）；
        // 双缺（键无效/未发布/锁定版不在且渠道无默认）→ null = 决策段 TEMPLATE_MISSING 放弃
        val looseTemplate = primary ?: fallback ?: return null
        return RenderedContent(
            TemplateRenderer.render(looseTemplate.title, context),
            TemplateRenderer.render(looseTemplate.body, context),
            looseTemplate.templateKey,
            looseTemplate.version,
        )
    }

    /** 严格渲染（title/body 双字段联动——任一缺键即失败，missingKeys 并集） */
    private fun runStrict(
        title: String,
        body: String,
        context: Map<String, String?>,
    ): Result<Pair<String, String>> =
        runCatching {
            TemplateRenderer.renderStrict(title, context) to TemplateRenderer.renderStrict(body, context)
        }

    private fun renderFailure(
        rule: MsgRuleRow,
        event: MessageRoutingEvent,
        ex: Throwable,
    ) {
        renderFailureCounter.counter(RENDER_FAILURE_METRIC).increment()
        val missing = (ex as TemplateRenderException).missingKeys.joinToString(",")
        log.warn("渲染严格失败进回退链 ruleKey={} eventId={} missing={}", rule.ruleKey, event.eventId, missing)
    }

    private fun draftOf(
        rule: MsgRuleRow,
        event: MessageRoutingEvent,
        rendered: RenderedContent,
        addressee: Addressee,
    ): RoutedMessage =
        RoutedMessage(
            eventId = event.eventId,
            businessKey = event.businessKey,
            traceId = event.traceId,
            occurredAt = event.occurredAt,
            ruleKey = rule.ruleKey,
            ruleVersion = rule.version,
            templateKey = rendered.templateKey,
            templateVersion = rendered.templateVersion,
            channelKey = rule.channelKey,
            recipientId = addressee.recipientId,
            recipientName = addressee.recipientName,
            recipientType = addressee.recipientType,
            title = rendered.title,
            body = rendered.body,
            sendMode = rule.sendMode.wire,
            mergeWindowSec = rule.mergeWindowSec?.takeIf { rule.sendMode.wire == MERGE_WIRE },
        )

    companion object {
        const val RECIPIENT_TO = "TO"
        const val RECIPIENT_CC = "CC"
        const val MERGE_WIRE = "MERGE"

        /** 渲染失败计数指标键（§2.7——消息域指标族 kortex.message.*） */
        const val RENDER_FAILURE_METRIC = "kortex.message.render.failure"

        /**
         * 条件脚本 ctx（§2.5.10①——事件载荷扁平面 + scope 键 eventType/businessKey/formKey/taskId
         * 四键并入；原仓 nodeKey 键随 R1 收窄失效）。EXPRESSION 接收人与条件脚本同源。
         */
        fun conditionContextOf(event: MessageRoutingEvent): Map<String, Any?> =
            buildMap {
                putAll(flattenPayload(event.payload))
                put("eventType", event.eventType)
                event.businessKey?.let { put("businessKey", it) }
                event.formKey?.let { put("formKey", it) }
                event.taskId?.let { put("taskId", it) }
            }

        /**
         * 模板渲染上下文（§2.5.2——变量字典 = §2.4.2 载荷键字典 + 事件元数据；initiator 无载荷键时
         * 落 actor 快照兜底。null 值键不注入——严格渲染按缺键拦截，不产 "null" 字面量）。
         */
        fun renderContextOf(event: MessageRoutingEvent): Map<String, String?> {
            val flat = flattenPayload(event.payload)
            return buildMap {
                putAll(flat)
                put("eventType", event.eventType)
                put("businessKey", event.businessKey)
                put("formKey", event.formKey)
                put("taskId", event.taskId)
                put("initiator", flat[INITIATOR_KEY] ?: event.actorUsername)
                put("initiatorName", flat[INITIATOR_NAME_KEY] ?: event.actorUsername)
            }
        }

        private const val INITIATOR_KEY = "initiator"
        private const val INITIATOR_NAME_KEY = "initiatorName"
    }
}

/** 渲染产物（实际渲染模板键/版 = 回退链命中值——非规则锁定键，§2.3.1 注记） */
private data class RenderedContent(
    val title: String,
    val body: String,
    val templateKey: String,
    val templateVersion: Int,
)

/** 收件人三元（id + 姓名快照 + TO/CC 语义位——TO/CC 两族共 draftOf 装配缝） */
private data class Addressee(
    val recipientId: String,
    val recipientName: String?,
    val recipientType: String,
)
