package dev.yidafu.kortex.message.template.core

import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.common.api.audit.NoOpAuditRecorder
import dev.yidafu.kortex.message.infra.MessageRegistrar
import dev.yidafu.kortex.message.outbox.core.MessageClock
import dev.yidafu.kortex.message.template.domain.repository.MsgTemplateRepository
import dev.yidafu.kortex.message.template.domain.repository.TemplateDraftCommand
import dev.yidafu.kortex.message.template.domain.table.MsgTemplateRow
import dev.yidafu.kortex.message.template.domain.table.TemplateStatus
import java.time.Clock
import java.time.OffsetDateTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

/*
 * 模板资产服务单测（§2.5.9 模板状态机——仅 DRAFT 可编辑 / 发布不可变 40971 / 版本自动递增 /
 * 最高已发布版缓存装载与失效；并发 0 行臂经手写仓 fake 驱动——仓层真库行为由 N2 IT 承载）。
 */
class TemplateServiceTest {
    private val repository = FakeTemplateRepository()
    private val service =
        TemplateService(repository, NoOpAuditRecorder, MessageRegistrar(emptyList()), MessageClock(Clock.systemUTC()))

    /**
     * 仓 fake（内存行集 + 写路径回录；CAS 0 行臂 = conflict标志置真返回 null——Mockito 引用型匹配器
     * 与 Kotlin 非空参位不相容〔eq/any 返回 null 即 NPE〕，仓内测试一概手写 fake，workforce/design 同款）。
     */
    class FakeTemplateRepository : MsgTemplateRepository() {
        val rows = mutableListOf<MsgTemplateRow>()

        /** CAS 0 行臂开关（真：写方法返回 null 模拟并发改写/状态漂移） */
        var conflict = false
        var insertDropsRow = false
        var lastInsert: Pair<TemplateDraftCommand, Int>? = null
        var lastUpdateDraft: Pair<TemplateDraftCommand, Int>? = null

        override fun insert(
            cmd: TemplateDraftCommand,
            version: Int,
            actor: String,
            now: OffsetDateTime,
        ) {
            lastInsert = cmd to version
            if (insertDropsRow) return
            rows.add(
                MsgTemplateRow(
                    id = version.toLong(),
                    tenantId = "DEFAULT",
                    templateKey = cmd.templateKey,
                    version = version,
                    channelKey = cmd.channelKey,
                    title = cmd.title,
                    body = cmd.body,
                    status = TemplateStatus.DRAFT,
                    createBy = actor,
                    createTime = now,
                    updateBy = actor,
                    updateTime = now,
                ),
            )
        }

        override fun findByKeyAndVersion(
            templateKey: String,
            version: Int,
        ): MsgTemplateRow? = rows.firstOrNull { it.templateKey == templateKey && it.version == version }

        override fun findMaxVersion(templateKey: String): Int? = rows.filter { it.templateKey == templateKey }.maxOfOrNull { it.version }

        override fun findHighestPublishedVersion(templateKey: String): Int? =
            rows
                .filter { it.templateKey == templateKey && it.status == TemplateStatus.PUBLISHED }
                .maxOfOrNull { it.version }

        override fun findLatest(templateKey: String): MsgTemplateRow? =
            findByKeyAndVersion(templateKey, findMaxVersion(templateKey) ?: return null)

        override fun listAll(): List<MsgTemplateRow> = rows.toList()

        override fun updateDraft(
            cmd: TemplateDraftCommand,
            version: Int,
            actor: String,
        ): MsgTemplateRow? {
            lastUpdateDraft = cmd to version
            if (!conflict) {
                val index = rows.indexOfFirst { it.templateKey == cmd.templateKey && it.version == version }
                if (index >= 0 && rows[index].status == TemplateStatus.DRAFT) {
                    rows[index] =
                        rows[index].copy(channelKey = cmd.channelKey, title = cmd.title, body = cmd.body, updateBy = actor)
                }
            }
            return if (conflict) null else findByKeyAndVersion(cmd.templateKey, version)
        }

        override fun publish(
            templateKey: String,
            version: Int,
            actor: String,
        ): MsgTemplateRow? {
            if (!conflict) {
                val index = rows.indexOfFirst { it.templateKey == templateKey && it.version == version }
                if (index >= 0 && rows[index].status == TemplateStatus.DRAFT) {
                    rows[index] = rows[index].copy(status = TemplateStatus.PUBLISHED, updateBy = actor)
                }
            }
            return if (conflict) null else findByKeyAndVersion(templateKey, version)
        }
    }

    private fun row(
        templateKey: String = "tpl-x",
        version: Int = 1,
        status: TemplateStatus = TemplateStatus.DRAFT,
    ) = MsgTemplateRow(
        id = version.toLong(),
        tenantId = "DEFAULT",
        templateKey = templateKey,
        version = version,
        channelKey = "in-site",
        title = "标题 {{businessKey}}",
        body = "正文 {{businessKey}}",
        status = status,
        createBy = "seed",
        createTime = OffsetDateTime.now(),
        updateBy = "seed",
        updateTime = OffsetDateTime.now(),
    )

    @Test
    fun `create 同键版本自动递增`() {
        repository.rows.add(row(version = 2))
        val created = service.create("tpl-x", "in-site", "标题", "正文")
        assertEquals(3, created.version)
        val (cmd, version) = repository.lastInsert ?: throw AssertionError("insert 未回录")
        assertEquals("tpl-x", cmd.templateKey)
        assertEquals("in-site", cmd.channelKey)
        assertEquals("标题", cmd.title)
        assertEquals("正文", cmd.body)
        assertEquals(3, version)
    }

    @Test
    fun `create 回读缺失防御臂与操作人快照盖戳`() {
        // 插入后回读缺失 = 仓层不变式破坏 → IllegalStateException 显式暴露（防静默假成功）
        repository.insertDropsRow = true
        val ex = assertFailsWith<IllegalStateException> { service.create("tpl-drop", "in-site", "标题", "正文") }
        assertTrue(ex.message.orEmpty().contains("tpl-drop"))
        repository.insertDropsRow = false

        // ActorContext 在场 → 审计操作人取快照（无上下文用例 = SYSTEM 兜底臂）
        dev.yidafu.kortex.common.actor.ActorContext
            .set(
                dev.yidafu.kortex.common.actor
                    .ActorSnapshot(username = "alice", name = "甲"),
            )
        try {
            val created = service.create("tpl-actor", "in-site", "标题", "正文")
            assertEquals("alice", created.createBy)
        } finally {
            dev.yidafu.kortex.common.actor.ActorContext
                .clear()
        }
    }

    @Test
    fun `get 缺失 40404`() {
        assertEquals(40404, assertFailsWith<KortexException> { service.get("tpl-x") }.errorCode.code)
    }

    @Test
    fun `update PUBLISHED 拒 40971 CAS 0 行同码拒`() {
        repository.rows.add(row(status = TemplateStatus.PUBLISHED))
        assertEquals(
            40971,
            assertFailsWith<KortexException> { service.update("tpl-x", "in-site", "标题", "正文") }.errorCode.code,
            "发布后不可变",
        )

        // CAS 0 行臂：行在但写返回 null（并发改写）→ 服务层同码 40971 拒
        repository.rows.clear()
        repository.rows.add(row(status = TemplateStatus.DRAFT))
        repository.conflict = true
        assertEquals(40971, assertFailsWith<KortexException> { service.update("tpl-x", "in-site", "标题", "正文") }.errorCode.code)
    }

    @Test
    fun `publish PUBLISHED 拒 40971 CAS 0 行同码拒`() {
        repository.rows.add(row(status = TemplateStatus.PUBLISHED))
        assertEquals(40971, assertFailsWith<KortexException> { service.publish("tpl-x") }.errorCode.code)

        // CAS 0 行臂：DRAFT 行在但写返回 null → 同码 40971 拒
        repository.rows.clear()
        repository.rows.add(row(status = TemplateStatus.DRAFT))
        repository.conflict = true
        assertEquals(40971, assertFailsWith<KortexException> { service.publish("tpl-x") }.errorCode.code)
    }

    @Test
    fun `最高已发布版缓存——TTL 装载 同键新草稿期取最高 PUBLISHED 版 evict 失效`() {
        repository.rows.add(row(version = 1, status = TemplateStatus.PUBLISHED))
        repository.rows.add(row(version = 2, status = TemplateStatus.DRAFT))
        assertEquals(1, service.findLatestPublished("tpl-x")?.version, "最新版为 DRAFT 时取最高 PUBLISHED 版")
        assertEquals(1, service.findLatestPublished("tpl-x")?.version, "缓存复用")
        assertNull(service.findLatestPublished("tpl-none"))

        // 发布 v2 → evict → 重装载取 v2
        val published = service.publish("tpl-x")
        assertEquals(2, published.version)
        assertEquals(2, service.findLatestPublished("tpl-x")?.version, "发布失效缓存后重装载")
        assertTrue(true)
    }
}
