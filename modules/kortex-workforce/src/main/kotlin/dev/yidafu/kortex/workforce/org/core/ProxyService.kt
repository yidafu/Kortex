package dev.yidafu.kortex.workforce.org.core

import dev.yidafu.kortex.common.actor.ActorContext
import dev.yidafu.kortex.common.api.ErrorCodes
import dev.yidafu.kortex.common.api.FieldIssue
import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.workforce.org.domain.repository.PersonRepository
import dev.yidafu.kortex.workforce.org.domain.repository.ProxyRepository
import dev.yidafu.kortex.workforce.org.domain.table.PersonStatus
import dev.yidafu.kortex.workforce.org.domain.table.ProxyConfigRow
import java.sql.SQLException
import java.time.OffsetDateTime
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

/*
 * 代理关系应用服务（原仓 ProxyService 行为对齐；§2.3.8/§2.5.1 #34-35/§2.4.8⑧）：
 * 同时段仅一个有效代理 = 区间互斥双保险——服务层 listOverlapping 前置校验（'[)' 边界，
 * 与 ex_proxy_config_person_period 排他约束同口径）+ insert/update catch SQLState 23P01
 * （exclusion_violation）兜底收码同文案 42201。代理人须 ACTIVE（ProxyService.kt:146-148 实码）；
 * 起止倒序 42201；区间行整行更新无 version_no 无 CAS；无删除端点（W0 面无 DELETE）。
 */
@Service
class ProxyService(
    private val proxyRepo: ProxyRepository,
    private val personRepo: PersonRepository,
) {
    @Transactional(readOnly = true, rollbackFor = [Exception::class])
    fun listByPerson(personId: Long): List<ProxyConfigRow> {
        requirePerson(personId)
        return proxyRepo.listByPerson(personId)
    }

    @Transactional(rollbackFor = [Exception::class])
    fun create(
        personId: Long,
        cmd: ProxyUpsertCommand,
    ): ProxyConfigRow {
        requirePerson(personId)
        val (proxyPersonId, startAt, endAt) = validated(cmd)
        val reason = cmd.reason?.trim()
        requireNoOverlap(personId, startAt, endAt, excludeId = null)
        return try {
            val id = proxyRepo.insert(personId, proxyPersonId, startAt, endAt, reason, currentActor())
            ProxyConfigRow(id, personId, proxyPersonId, startAt, endAt, reason) // 同事务刚写值直构（无重读死臂）
        } catch (ex: SQLException) {
            throw rethrowMapped(ex.sqlState, personId, ex)
        }
    }

    @Transactional(rollbackFor = [Exception::class])
    fun update(
        id: Long,
        cmd: ProxyUpsertCommand,
    ): ProxyConfigRow {
        val row = proxyRepo.findById(id) ?: throw KortexException(ErrorCodes.NOT_FOUND, "代理配置不存在")
        val (proxyPersonId, startAt, endAt) = validated(cmd)
        val reason = cmd.reason?.trim()
        requireNoOverlap(row.personId, startAt, endAt, excludeId = id)
        try {
            proxyRepo.update(id, proxyPersonId, startAt, endAt, reason, currentActor())
        } catch (ex: SQLException) {
            throw rethrowMapped(ex.sqlState, row.personId, ex)
        }
        return ProxyConfigRow(id, row.personId, proxyPersonId, startAt, endAt, reason)
    }

    // ------------------------------------------------------------ 内部（区间互斥双保险第一道，§2.4.8⑧）

    /** 写入面校验三件：代理人存在且 ACTIVE / 起止有序（start < end，end 可空 = 长期） */
    private fun validated(cmd: ProxyUpsertCommand): Triple<Long, OffsetDateTime, OffsetDateTime?> {
        val proxy = requirePerson(cmd.proxyPersonId)
        requireField(proxy.status == PersonStatus.ACTIVE, "proxyPersonId", "代理人须在职：${proxy.username}")
        val endAt = cmd.endAt
        requireField(endAt == null || cmd.startAt.isBefore(endAt), "startAt", "起止倒序（start_at 须早于 end_at）")
        return Triple(cmd.proxyPersonId, cmd.startAt, endAt)
    }

    /** 区间重叠前置（'[)' 边界：start ≤ 存量 end 且 存量 start < end；end NULL = 长期） */
    private fun requireNoOverlap(
        personId: Long,
        startAt: OffsetDateTime,
        endAt: OffsetDateTime?,
        excludeId: Long?,
    ) {
        val overlapping = proxyRepo.listOverlapping(personId, startAt, endAt, excludeId)
        if (overlapping.isNotEmpty()) {
            throw fieldError("startAt", "同时段仅允许一个有效代理（与区间 ${overlapping.first().startAt} 起的重叠配置冲突）")
        }
    }

    private fun requirePerson(id: Long) = personRepo.findById(id) ?: throw KortexException(ErrorCodes.NOT_FOUND, "人员不存在")

    private fun requireField(
        ok: Boolean,
        field: String,
        message: String,
    ) {
        if (!ok) throw fieldError(field, message)
    }

    private fun fieldError(
        field: String,
        message: String,
    ): KortexException = KortexException(ErrorCodes.VALIDATION_FAILED, message, listOf(FieldIssue(field, message)))

    private fun currentActor(): String = ActorContext.get()?.username ?: "system"

    companion object {
        /** PG exclusion_violation（btree_gist EXCLUDE 约束冲突） */
        const val SQLSTATE_EXCLUSION = "23P01"
    }
}

/**
 * 排他约束兜底收口（§2.4.8⑧并发窗口第二道；internal 直测位——requireInserted 先例同款纯函数）：
 * 23P01 → 与前置校验同文案 42201；其余 SQLException（真库异常面）→ 原样穿透。
 */
internal fun rethrowMapped(
    sqlState: String?,
    personId: Long,
    original: SQLException,
): Exception =
    if (sqlState == ProxyService.SQLSTATE_EXCLUSION) {
        KortexException(
            ErrorCodes.VALIDATION_FAILED,
            "同时段仅允许一个有效代理（人员 $personId 排他约束拦截）",
            listOf(FieldIssue("startAt", "同时段仅允许一个有效代理（人员 $personId 排他约束拦截）")),
        )
    } else {
        original
    }

/** 代理配置新增/编辑命令（契约 ProxyUpsert 同构；update 复用同形态——区间行整行覆盖） */
data class ProxyUpsertCommand(
    val proxyPersonId: Long,
    val startAt: OffsetDateTime,
    val endAt: OffsetDateTime?,
    val reason: String?,
)
