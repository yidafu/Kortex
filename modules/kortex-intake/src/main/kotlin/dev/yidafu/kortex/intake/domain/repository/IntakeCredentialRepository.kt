package dev.yidafu.kortex.intake.domain.repository

import dev.yidafu.kortex.common.db.stampCreated
import dev.yidafu.kortex.common.db.stampUpdated
import dev.yidafu.kortex.intake.domain.table.CredentialStatus
import dev.yidafu.kortex.intake.domain.table.IntakeCredentialRow
import dev.yidafu.kortex.intake.domain.table.IntakeCredentialTable
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update
import org.springframework.stereotype.Repository

/**
 * kx_intake_credential 仓储（核心设计 §2-11）：全部查询在事务上下文内执行（调用方收口）。
 * 验签路径 findByAppKey 直查 DB 不走缓存（凭证表量级小、开放面 QPS 低——吊销/停用即时生效，
 * 正确性优先，§2-2-1 判定序④）；CAS = status 谓词 + version_no 同语句读后写守卫（§2-2-2）。
 */
@Repository
class IntakeCredentialRepository {
    /** 分页投影（items + total；排蓄 id 升序稳定） */
    data class CredentialPage(
        val items: List<IntakeCredentialRow>,
        val total: Long,
    )

    fun findById(id: Long): IntakeCredentialRow? =
        IntakeCredentialTable
            .selectAll()
            .where { IntakeCredentialTable.id eq id }
            .limit(1)
            .firstOrNull()
            ?.let(::rowOf)

    /** 验签直查（不走缓存——吊销/停用即时生效） */
    fun findByAppKey(appKey: String): IntakeCredentialRow? =
        IntakeCredentialTable
            .selectAll()
            .where { IntakeCredentialTable.appKey eq appKey }
            .limit(1)
            .firstOrNull()
            ?.let(::rowOf)

    /** 分页（secret 恒密文出仓——视图投影在 mapper 层裁，本层不做视图拼装） */
    fun page(
        page: Int,
        size: Int,
    ): CredentialPage {
        val safePage = page.coerceAtLeast(1)
        val safeSize = size.coerceIn(1, 200)
        val total = IntakeCredentialTable.selectAll().count()
        val items =
            IntakeCredentialTable
                .selectAll()
                .orderBy(IntakeCredentialTable.id)
                .limit(safeSize)
                .offset(((safePage - 1) * safeSize).toLong())
                .map(::rowOf)
        return CredentialPage(items, total)
    }

    /** 新签发落行（secret 密文入参——明文在服务层生成时短暂持有）；返回行 id */
    fun insert(
        row: IntakeCredentialRow,
        actorKey: String,
    ): Long =
        IntakeCredentialTable
            .insert {
                it[appName] = row.appName
                it[appKey] = row.appKey
                it[secretEnc] = row.secretEnc
                it[status] = row.status.name
                it[systemKey] = row.systemKey
                it[displayName] = row.displayName
                it[channel] = row.channel
                it[payloadMapping] = row.payloadMapping
                it[pullConfig] = row.pullConfig
                it[dedupWindowSeconds] = row.dedupWindowSeconds
                it[remark] = row.remark
                it.stampCreated(IntakeCredentialTable, actorKey)
            }[IntakeCredentialTable.id]
            .value

    /**
     * CAS 状态迁移（WHERE id + 行当前 status 状态机谓词；version_no 同语句读后写自增不参与匹配——
     * 状态谓词已足够实现状态机 CAS，rotate×disable 并发仅一方生效）：返回受影响行数
     * （0 = 状态机冲突，服务层翻 40944）。入参 = 迁移前读得行 + 目标态（from 态与乐观锁版本取自行）。
     */
    fun casStatus(
        row: IntakeCredentialRow,
        toStatus: CredentialStatus,
        actorKey: String,
        remark: String? = null,
    ): Int =
        IntakeCredentialTable.update({
            (IntakeCredentialTable.id eq row.id) and (IntakeCredentialTable.status eq row.status.name)
        }) {
            it[status] = toStatus.name
            it[versionNo] = row.versionNo + 1
            if (remark != null) it[IntakeCredentialTable.remark] = remark
            it.stampUpdated(IntakeCredentialTable, actorKey)
        }

    private fun rowOf(row: ResultRow): IntakeCredentialRow = IntakeCredentialRow.of(row)
}
