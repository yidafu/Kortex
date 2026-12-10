package dev.yidafu.kortex.message.template.core

import dev.yidafu.kortex.common.actor.ActorContext
import dev.yidafu.kortex.common.actor.ActorSnapshot
import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.common.api.audit.NoOpAuditRecorder
import dev.yidafu.kortex.message.infra.MessageRegistrar
import dev.yidafu.kortex.message.outbox.core.MessageClock
import dev.yidafu.kortex.message.template.domain.repository.MsgTemplateRepository
import dev.yidafu.kortex.message.template.domain.repository.TemplateDraftCommand
import dev.yidafu.kortex.message.template.domain.table.MsgTemplateRow
import dev.yidafu.kortex.message.template.domain.table.TemplateStatus
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.withClue
import io.kotest.core.spec.IsolationMode
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import java.time.Clock
import java.time.OffsetDateTime

/*
 * 模板资产服务单测（模板状态机——仅 DRAFT 可编辑 / 发布不可变 40971 / 版本自动递增 /
 * 最高已发布版缓存装载与失效；并发 0 行臂经手写仓 fake 驱动——仓层真库行为由 N2 IT 承载）。
 */
class TemplateServiceTest :
    FunSpec({
        isolationMode = IsolationMode.InstancePerTest

        val repository = FakeTemplateRepository()
        val service =
            TemplateService(repository, NoOpAuditRecorder, MessageRegistrar(emptyList()), MessageClock(Clock.systemUTC()))

        fun row(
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

        test("create 同键版本自动递增") {
            repository.rows.add(row(version = 2))
            val created = service.create("tpl-x", "in-site", "标题", "正文")
            created.version shouldBe 3
            val (cmd, version) = repository.lastInsert ?: throw AssertionError("insert 未回录")
            cmd.templateKey shouldBe "tpl-x"
            cmd.channelKey shouldBe "in-site"
            cmd.title shouldBe "标题"
            cmd.body shouldBe "正文"
            version shouldBe 3
        }

        test("create 回读缺失防御臂与操作人快照盖戳") {
            // 插入后回读缺失 = 仓层不变式破坏 → IllegalStateException 显式暴露（防静默假成功）
            repository.insertDropsRow = true
            val ex = shouldThrow<IllegalStateException> { service.create("tpl-drop", "in-site", "标题", "正文") }
            ex.message.orEmpty() shouldContain "tpl-drop"
            repository.insertDropsRow = false

            // ActorContext 在场 → 审计操作人取快照（无上下文用例 = SYSTEM 兜底臂）
            ActorContext
                .set(
                    ActorSnapshot(username = "alice", name = "甲"),
                )
            try {
                val created = service.create("tpl-actor", "in-site", "标题", "正文")
                created.createBy shouldBe "alice"
            } finally {
                ActorContext
                    .clear()
            }
        }

        test("get 缺失 40404") {
            val ex = shouldThrow<KortexException> { service.get("tpl-x") }
            ex.errorCode.code shouldBe 40404
        }

        test("update PUBLISHED 拒 40971 CAS 0 行同码拒") {
            repository.rows.add(row(status = TemplateStatus.PUBLISHED))
            val ex = shouldThrow<KortexException> { service.update("tpl-x", "in-site", "标题", "正文") }
            withClue("发布后不可变") { ex.errorCode.code shouldBe 40971 }

            // CAS 0 行臂：行在但写返回 null（并发改写）→ 服务层同码 40971 拒
            repository.rows.clear()
            repository.rows.add(row(status = TemplateStatus.DRAFT))
            repository.conflict = true
            val conflictEx = shouldThrow<KortexException> { service.update("tpl-x", "in-site", "标题", "正文") }
            conflictEx.errorCode.code shouldBe 40971
        }

        test("publish PUBLISHED 拒 40971 CAS 0 行同码拒") {
            repository.rows.add(row(status = TemplateStatus.PUBLISHED))
            val ex = shouldThrow<KortexException> { service.publish("tpl-x") }
            ex.errorCode.code shouldBe 40971

            // CAS 0 行臂：DRAFT 行在但写返回 null → 同码 40971 拒
            repository.rows.clear()
            repository.rows.add(row(status = TemplateStatus.DRAFT))
            repository.conflict = true
            val conflictEx = shouldThrow<KortexException> { service.publish("tpl-x") }
            conflictEx.errorCode.code shouldBe 40971
        }

        test("最高已发布版缓存——TTL 装载 同键新草稿期取最高 PUBLISHED 版 evict 失效") {
            repository.rows.add(row(version = 1, status = TemplateStatus.PUBLISHED))
            repository.rows.add(row(version = 2, status = TemplateStatus.DRAFT))
            withClue("最新版为 DRAFT 时取最高 PUBLISHED 版") { service.findLatestPublished("tpl-x")?.version shouldBe 1 }
            withClue("缓存复用") { service.findLatestPublished("tpl-x")?.version shouldBe 1 }
            service.findLatestPublished("tpl-none").shouldBeNull()

            // 发布 v2 → evict → 重装载取 v2
            val published = service.publish("tpl-x")
            published.version shouldBe 2
            withClue("发布失效缓存后重装载") { service.findLatestPublished("tpl-x")?.version shouldBe 2 }
        }
    })

/**
 * 仓 fake（内存行集 + 写路径回录；CAS 0 行臂 = conflict标志置真返回 null——Mockito 引用型匹配器
 * 与 Kotlin 非空参位不相容〔eq/any 返回 null 即 NPE〕，仓内测试一概手写 fake，workforce/design 同款）。
 */
private class FakeTemplateRepository : MsgTemplateRepository() {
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
