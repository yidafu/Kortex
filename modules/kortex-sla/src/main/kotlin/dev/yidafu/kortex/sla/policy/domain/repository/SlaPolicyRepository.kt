package dev.yidafu.kortex.sla.policy.domain.repository

import dev.yidafu.kortex.common.db.stampCreated
import dev.yidafu.kortex.common.db.stampUpdated
import dev.yidafu.kortex.sla.policy.domain.table.SlaClockSpec
import dev.yidafu.kortex.sla.policy.domain.table.SlaPauseSpec
import dev.yidafu.kortex.sla.policy.domain.table.SlaPolicyRow
import dev.yidafu.kortex.sla.policy.domain.table.SlaPolicyTable
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update
import org.springframework.stereotype.Repository

/*
 * 策略资产仓（§2.5.4——CAS update/启停/findByKey/listEnabled；CAS 0 行 = 版本冲突 40994 由服务层判）：
 * 仓不发起事务（@Transactional 声明在 core 服务层）；删除 = 物理删 CAS（原仓同口径无逻辑删列）。
 */
@Repository
class SlaPolicyRepository {
    fun findByKey(slaKey: String): SlaPolicyRow? =
        SlaPolicyTable
            .selectAll()
            .where { SlaPolicyTable.slaKey eq slaKey }
            .limit(1)
            .singleOrNull()
            ?.let(SlaPolicyRow.Companion::of)

    /** 全量清单（含停用；资产数小全量返回——绑定引用选择与管理页消费） */
    fun findAll(): List<SlaPolicyRow> =
        SlaPolicyTable
            .selectAll()
            .orderBy(SlaPolicyTable.id)
            .map(SlaPolicyRow.Companion::of)

    /** 启用策略全量（扫描轮首装载——资产数小免缓存，§2.5.1 段③） */
    fun listEnabled(): List<SlaPolicyRow> =
        SlaPolicyTable
            .selectAll()
            .where { SlaPolicyTable.enabled eq 1 }
            .map(SlaPolicyRow.Companion::of)

    @Suppress("LongParameterList") // 列集 1:1 对齐 §2.3.3/§2.3.5——命令载体化反增映射层，列直传保持单点映射
    fun insert(
        slaKey: String,
        name: String,
        enabled: Boolean,
        tto: SlaClockSpec,
        ttr: SlaClockSpec,
        calendarKey: String?,
        pause: SlaPauseSpec,
        ttoBreachAction: String,
        escalationKey: String?,
        description: String?,
        actor: String,
    ) {
        SlaPolicyTable.insert {
            it[SlaPolicyTable.slaKey] = slaKey
            it[SlaPolicyTable.name] = name
            it[SlaPolicyTable.enabled] = if (enabled) 1 else 0
            it[SlaPolicyTable.ttoConfig] = tto
            it[SlaPolicyTable.ttrConfig] = ttr
            it[SlaPolicyTable.calendarKey] = calendarKey
            it[SlaPolicyTable.pauseConfig] = pause
            it[SlaPolicyTable.ttoBreachAction] = ttoBreachAction
            it[SlaPolicyTable.escalationKey] = escalationKey
            it[SlaPolicyTable.description] = description
            it.stampCreated(SlaPolicyTable, actor)
        }
    }

    /**
     * 内容 CAS 更新（id + version 双条件；version_no = 读后写自增——Exposed 写链 DSL 实证口径；
     * CAS 0 行（他人已改）→ null 由服务层抛 40994）
     */
    @Suppress("LongParameterList") // 列集 1:1 对齐 §2.3.3/§2.3.5——命令载体化反增映射层，列直传保持单点映射
    fun update(
        id: Long,
        expectedVersion: Long,
        name: String,
        enabled: Boolean,
        tto: SlaClockSpec,
        ttr: SlaClockSpec,
        calendarKey: String?,
        pause: SlaPauseSpec,
        ttoBreachAction: String,
        escalationKey: String?,
        description: String?,
        actor: String,
    ): SlaPolicyRow? {
        val updated =
            SlaPolicyTable.update({ (SlaPolicyTable.id eq id) and (SlaPolicyTable.versionNo eq expectedVersion) }) {
                it[SlaPolicyTable.name] = name
                it[SlaPolicyTable.enabled] = if (enabled) 1 else 0
                it[SlaPolicyTable.ttoConfig] = tto
                it[SlaPolicyTable.ttrConfig] = ttr
                it[SlaPolicyTable.calendarKey] = calendarKey
                it[SlaPolicyTable.pauseConfig] = pause
                it[SlaPolicyTable.ttoBreachAction] = ttoBreachAction
                it[SlaPolicyTable.escalationKey] = escalationKey
                it[SlaPolicyTable.description] = description
                it[SlaPolicyTable.versionNo] = expectedVersion + 1
                it.stampUpdated(SlaPolicyTable, actor)
            }
        return if (updated == 1) findById(id) else null
    }

    /** 物理删 CAS（id + version 双条件；返回影响行数） */
    fun delete(
        id: Long,
        expectedVersion: Long,
    ): Int =
        SlaPolicyTable.deleteWhere {
            (SlaPolicyTable.id eq id) and (SlaPolicyTable.versionNo eq expectedVersion)
        }

    private fun findById(id: Long): SlaPolicyRow? =
        SlaPolicyTable
            .selectAll()
            .where { SlaPolicyTable.id eq id }
            .limit(1)
            .singleOrNull()
            ?.let(SlaPolicyRow.Companion::of)
}
