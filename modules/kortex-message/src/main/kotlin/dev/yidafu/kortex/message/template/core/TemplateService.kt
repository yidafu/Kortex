package dev.yidafu.kortex.message.template.core

import dev.yidafu.kortex.common.actor.ActorContext
import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.common.api.audit.AuditEntry
import dev.yidafu.kortex.common.api.audit.AuditRecorder
import dev.yidafu.kortex.message.api.OutboundMessage
import dev.yidafu.kortex.message.api.Recipient
import dev.yidafu.kortex.message.core.MessageErrorCodes.MSG_TEMPLATE_NOT_FOUND
import dev.yidafu.kortex.message.core.MessageErrorCodes.MSG_TEMPLATE_PUBLISHED_IMMUTABLE
import dev.yidafu.kortex.message.delivery.core.DeliveryModels
import dev.yidafu.kortex.message.infra.MessageAssetCache
import dev.yidafu.kortex.message.infra.MessageRegistrar
import dev.yidafu.kortex.message.outbox.core.MessageClock
import dev.yidafu.kortex.message.rule.core.flattenPayload
import dev.yidafu.kortex.message.template.domain.repository.MsgTemplateRepository
import dev.yidafu.kortex.message.template.domain.repository.TemplateDraftCommand
import dev.yidafu.kortex.message.template.domain.table.MsgTemplateRow
import java.util.UUID
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

/*
 * 模板资产服务（消息通知域核心设计 §2.5.7 TemplateService 行——原仓 TemplateAdminService.kt 行为基线；
 * @Transactional 挂 core 服务〔core 唯一事务层，规则 5〕）。
 * 版本资产：同键已有版本 = 新草稿版本号自动递增（uk key+version 复合唯一承载）；发布不可变
 * （40971——仅 DRAFT 可编辑，调整 = 同键新草稿版本）；published 装载面带 TTL 缓存（发布同事务失效
 * ——C-36 回退链热路径降载）。
 */
@Service
class TemplateService(
    private val repository: MsgTemplateRepository,
    private val auditRecorder: AuditRecorder,
    private val registrar: MessageRegistrar,
    private val clock: MessageClock,
) {
    /** 键 → 最高已发布版行（C-36 回退链 / 匹配段热路径；TTL 60s + 发布/编辑同事务失效——
     *  同键新草稿版本并存期最新版可能为 DRAFT，最高已发布版须全行扫描分组取 max） */
    private val publishedCache =
        MessageAssetCache<Map<String, MsgTemplateRow>>(clock = clock) {
            repository
                .listAll()
                .filter { it.status.wire == PUBLISHED }
                .groupBy { it.templateKey }
                .mapValues { (_, rows) -> rows.maxBy { it.version } }
        }

    @Transactional(rollbackFor = [Exception::class])
    fun create(
        templateKey: String,
        channelKey: String,
        title: String,
        body: String,
    ): MsgTemplateRow {
        val nextVersion = (repository.findMaxVersion(templateKey) ?: 0) + 1
        val now = clock.now()
        repository.insert(TemplateDraftCommand(templateKey, channelKey, title, body), nextVersion, actorKey(), now)
        audit("MSG_TEMPLATE_CREATE", templateKey) {
            put("templateKey", templateKey)
            put("version", nextVersion)
        }
        return repository.findByKeyAndVersion(templateKey, nextVersion)
            ?: error("模板行插入后回读缺失：$templateKey v$nextVersion")
    }

    @Transactional(rollbackFor = [Exception::class])
    fun get(templateKey: String): MsgTemplateRow =
        repository.findLatest(templateKey)
            ?: throw KortexException(MSG_TEMPLATE_NOT_FOUND, "消息模板不存在：$templateKey")

    /** 每键最新版投影列表（资产数小全量返回——管理页消费，§2.6.1 #6） */
    @Transactional(rollbackFor = [Exception::class])
    fun listLatest(): List<MsgTemplateRow> = repository.listLatest()

    /** 编辑（仅 DRAFT——PUBLISHED 40971；调整 = 同键新草稿版本） */
    @Transactional(rollbackFor = [Exception::class])
    fun update(
        templateKey: String,
        channelKey: String,
        title: String,
        body: String,
    ): MsgTemplateRow {
        val latest = get(templateKey)
        if (latest.status.wire != DRAFT) {
            throw KortexException(MSG_TEMPLATE_PUBLISHED_IMMUTABLE, "模板已发布，版本内容不可变：$templateKey v${latest.version}")
        }
        val updated =
            repository.updateDraft(TemplateDraftCommand(templateKey, channelKey, title, body), latest.version, actorKey())
                ?: throw KortexException(MSG_TEMPLATE_PUBLISHED_IMMUTABLE, "模板并发变更，编辑未生效：$templateKey")
        publishedCache.evict()
        audit("MSG_TEMPLATE_UPDATE", templateKey) {
            put("templateKey", templateKey)
            put("version", latest.version)
        }
        return updated
    }

    /** 发布（DRAFT → PUBLISHED 版本冻结；发布后不可变——publish-on-PUBLISHED 同码 40971 拒） */
    @Transactional(rollbackFor = [Exception::class])
    fun publish(templateKey: String): MsgTemplateRow {
        val latest = get(templateKey)
        if (latest.status.wire != DRAFT) {
            throw KortexException(MSG_TEMPLATE_PUBLISHED_IMMUTABLE, "模板已是发布态：$templateKey v${latest.version}")
        }
        val published =
            repository.publish(templateKey, latest.version, actorKey())
                ?: throw KortexException(MSG_TEMPLATE_PUBLISHED_IMMUTABLE, "模板并发变更，发布未生效：$templateKey")
        publishedCache.evict()
        audit("MSG_TEMPLATE_PUBLISH", templateKey) {
            put("templateKey", templateKey)
            put("version", latest.version)
        }
        return published
    }

    // ------------------------------------------------------------------ 匹配段装载面

    /** 发布锁定版精确匹配（§2.5.1 步骤 4——锁定版本不在 = null 由回退链消化） */
    fun findPublished(
        templateKey: String,
        version: Int,
    ): MsgTemplateRow? = repository.findByKeyAndVersion(templateKey, version)

    /** 键当前最高已发布版号（规则发布锁定取版——F-M10-03；不存在 = 422 校验失败） */
    fun findHighestPublishedVersion(templateKey: String): Int? = repository.findHighestPublishedVersion(templateKey)

    /** 键最高已发布版行（缓存装载——C-36 第二级渠道默认模板 / 第三级原文兜底） */
    fun findLatestPublished(templateKey: String): MsgTemplateRow? = publishedCache.get()[templateKey]

    // ------------------------------------------------------------------ test-send 直投（§2.6.1 #9）

    /**
     * 测试发送（样例上下文 + 指定接收人——直投渠道不经发件箱，零状态机写入零业务统计，§2.5.7
     * TemplateService 方法面「test-send 零状态机写入零计数」）。渲染宽松（未知键保留原样可排查
     * ——预览态消费）；渠道适配器缺位 = 失败结果（不抛——errorCode 面向运营诊断）。
     * idempotent_id = test-send 前缀随机锚（直投旁路语义——不发件箱无消息行对应）。
     */
    @Transactional(rollbackFor = [Exception::class])
    fun testSend(
        templateKey: String,
        recipientId: String,
        sampleContext: JsonObject,
    ): TestSendOutcome {
        val template = get(templateKey)
        val context = flattenPayload(sampleContext)
        val title = TemplateRenderer.render(template.title, context)
        val body = TemplateRenderer.render(template.body, context)
        // 样例上下文 businessKey 透传（站内信通知行 business_key 承载——深链定位面，§2.5.3）
        val adapter =
            registrar.adapterFor(template.channelKey)
                ?: return TestSendOutcome(
                    success = false,
                    channelKey = template.channelKey,
                    title = title,
                    body = body,
                    errorCode = DeliveryModels.ERR_CHANNEL_NOT_REGISTERED,
                )
        val result =
            adapter.send(
                OutboundMessage(
                    uniqueId = TEST_SEND_IDEMPOTENT_PREFIX + UUID.randomUUID().toString().replace("-", ""),
                    messageId = 0L,
                    eventId = TEST_SEND_EVENT_ID,
                    businessKey = context[CONTEXT_KEY_BUSINESS_KEY],
                    traceId = null,
                    ruleKey = TEST_SEND_EVENT_ID,
                    channelKey = template.channelKey,
                    title = title,
                    body = body,
                ),
                Recipient(recipientKey = recipientId, recipientName = null),
            )
        audit("MSG_TEMPLATE_TEST_SEND", templateKey) {
            put("recipientId", recipientId)
            put("channelKey", template.channelKey)
            put("success", result.success)
        }
        return TestSendOutcome(result.success, template.channelKey, title, body, result.errorCode)
    }

    // ------------------------------------------------------------------ internals

    private inline fun audit(
        action: String,
        templateKey: String,
        detail: kotlinx.serialization.json.JsonObjectBuilder.() -> Unit,
    ) {
        auditRecorder.record(
            AuditEntry(
                action = action,
                businessKey = templateKey,
                actor = actorKey(),
                detail = buildJsonObject(detail),
            ),
        )
    }

    private fun actorKey(): String = ActorContext.get()?.username ?: ActorContext.SYSTEM_ACTOR_KEY

    companion object {
        private const val DRAFT = "DRAFT"
        private const val PUBLISHED = "PUBLISHED"

        /** test-send 直投幂等锚前缀（旁路语义——不发件箱无消息行对应，§2.6.1 #9） */
        const val TEST_SEND_IDEMPOTENT_PREFIX = "test-send-"
        const val TEST_SEND_EVENT_ID = "test-send"

        /** 样例上下文 businessKey 键（载荷键字典同源，§2.4.2） */
        const val CONTEXT_KEY_BUSINESS_KEY = "businessKey"
    }
}

/** 测试发送结果（§2.6.1 #9 TestSendResult——渲染产物回显 + 渠道 errorCode 诊断面） */
data class TestSendOutcome(
    val success: Boolean,
    val channelKey: String,
    val title: String,
    val body: String,
    val errorCode: String?,
)
