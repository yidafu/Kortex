package dev.yidafu.kortex.sla.policy.domain.repository

import dev.yidafu.kortex.common.db.stampCreated
import dev.yidafu.kortex.common.db.stampUpdated
import dev.yidafu.kortex.sla.policy.domain.table.EscalationPolicyRow
import dev.yidafu.kortex.sla.policy.domain.table.EscalationPolicyTable
import dev.yidafu.kortex.sla.policy.domain.table.EscalationTiers
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Repository

/*
 * 升级链资产仓（§2.5.4 同形——40954/40955；listEnabled 装载宽容映射：
 * tiers_json 解析失败行 warn 跳过 = 停用链不装载语义的邻接面——脏载不炸扫描轮）。
 */
@Repository
class EscalationPolicyRepository {
    private val log = LoggerFactory.getLogger(EscalationPolicyRepository::class.java)

    fun findByKey(escalationKey: String): EscalationPolicyRow? =
        EscalationPolicyTable
            .selectAll()
            .where { EscalationPolicyTable.escalationKey eq escalationKey }
            .limit(1)
            .singleOrNull()
            ?.let(EscalationPolicyRow.Companion::of)

    fun findAll(): List<EscalationPolicyRow> =
        EscalationPolicyTable
            .selectAll()
            .orderBy(EscalationPolicyTable.id)
            .map(EscalationPolicyRow.Companion::of)

    /** 启用链全量（S4 扫描装载——脏载行宽容跳过不炸整轮） */
    fun listEnabled(): List<EscalationPolicyRow> =
        EscalationPolicyTable
            .selectAll()
            .where { EscalationPolicyTable.enabled eq 1 }
            .mapNotNull { r ->
                runCatching { EscalationPolicyRow.of(r) }
                    .onFailure { log.warn("升级链档位载体解析失败，本轮不装载：{}", r[EscalationPolicyTable.escalationKey], it) }
                    .getOrNull()
            }

    @Suppress("LongParameterList") // 列集 1:1 对齐 §2.3.3/§2.3.5——命令载体化反增映射层，列直传保持单点映射
    fun insert(
        escalationKey: String,
        name: String,
        enabled: Boolean,
        tiers: EscalationTiers,
        minGapMinutes: Int?,
        repeatIntervalMinutes: Int?,
        description: String?,
        actor: String,
    ) {
        EscalationPolicyTable.insert {
            it[EscalationPolicyTable.escalationKey] = escalationKey
            it[EscalationPolicyTable.name] = name
            it[EscalationPolicyTable.enabled] = if (enabled) 1 else 0
            it[EscalationPolicyTable.tiersJson] = tiers
            it[EscalationPolicyTable.minGapMinutes] = minGapMinutes
            it[EscalationPolicyTable.repeatIntervalMinutes] = repeatIntervalMinutes
            it[EscalationPolicyTable.description] = description
            it.stampCreated(EscalationPolicyTable, actor)
        }
    }

    /** 内容 CAS 更新（0 行 → null = 40955） */
    @Suppress("LongParameterList") // 列集 1:1 对齐 §2.3.3/§2.3.5——命令载体化反增映射层，列直传保持单点映射
    fun update(
        id: Long,
        expectedVersion: Long,
        name: String,
        enabled: Boolean,
        tiers: EscalationTiers,
        minGapMinutes: Int?,
        repeatIntervalMinutes: Int?,
        description: String?,
        actor: String,
    ): EscalationPolicyRow? {
        val updated =
            EscalationPolicyTable.update({ (EscalationPolicyTable.id eq id) and (EscalationPolicyTable.versionNo eq expectedVersion) }) {
                it[EscalationPolicyTable.name] = name
                it[EscalationPolicyTable.enabled] = if (enabled) 1 else 0
                it[EscalationPolicyTable.tiersJson] = tiers
                it[EscalationPolicyTable.minGapMinutes] = minGapMinutes
                it[EscalationPolicyTable.repeatIntervalMinutes] = repeatIntervalMinutes
                it[EscalationPolicyTable.description] = description
                it[EscalationPolicyTable.versionNo] = expectedVersion + 1
                it.stampUpdated(EscalationPolicyTable, actor)
            }
        return if (updated == 1) findById(id) else null
    }

    fun delete(
        id: Long,
        expectedVersion: Long,
    ): Int =
        EscalationPolicyTable.deleteWhere {
            (EscalationPolicyTable.id eq id) and (EscalationPolicyTable.versionNo eq expectedVersion)
        }

    private fun findById(id: Long): EscalationPolicyRow? =
        EscalationPolicyTable
            .selectAll()
            .where { EscalationPolicyTable.id eq id }
            .limit(1)
            .singleOrNull()
            ?.let(EscalationPolicyRow.Companion::of)
}
