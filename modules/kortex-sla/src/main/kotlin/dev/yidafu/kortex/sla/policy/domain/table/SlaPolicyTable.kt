package dev.yidafu.kortex.sla.policy.domain.table

import dev.yidafu.kortex.common.db.AuditColumns
import dev.yidafu.kortex.common.json.KJson
import java.time.OffsetDateTime
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.dao.id.LongIdTable
import org.jetbrains.exposed.v1.javatime.timestampWithTimeZone
import org.jetbrains.exposed.v1.json.jsonb

/*
 * kx_sla_policy 策略资产（§2.3.3——sla_key UQ；内容变更实时生效不进版本三元组；
 * 停用/缺位 = resolveEnabled null 无 SLA 退化；删除 = 物理删 CAS，原仓同口径无逻辑删列）。
 * jsonb 载体 = kotlinx 强类型（§2.3.9）；枚举列 varchar 无 CHECK，值域权威 = 就近 enum。
 */

object SlaPolicyTable : LongIdTable("kx_sla_policy"), AuditColumns {
    val slaKey = varchar("sla_key", 64)
    val name = varchar("name", 128)
    val enabled = integer("enabled").default(1)
    val ttoConfig =
        jsonb(
            "tto_config",
            { KJson.default.encodeToString(SlaClockSpec.serializer(), it) },
            { KJson.default.decodeFromString(SlaClockSpec.serializer(), it) },
        )
    val ttrConfig =
        jsonb(
            "ttr_config",
            { KJson.default.encodeToString(SlaClockSpec.serializer(), it) },
            { KJson.default.decodeFromString(SlaClockSpec.serializer(), it) },
        )
    val calendarKey = varchar("calendar_key", 64).nullable()
    val pauseConfig =
        jsonb(
            "pause_config",
            { KJson.default.encodeToString(SlaPauseSpec.serializer(), it) },
            { KJson.default.decodeFromString(SlaPauseSpec.serializer(), it) },
        )
    val ttoBreachAction = varchar("tto_breach_action", 32).default("REMIND")
    val escalationKey = varchar("escalation_key", 64).nullable()
    val description = varchar("description", 512).nullable()
    val versionNo = long("version_no").default(0)
    override val createBy = varchar("create_by", 64)
    override val createTime = timestampWithTimeZone("create_time")
    override val updateBy = varchar("update_by", 64)
    override val updateTime = timestampWithTimeZone("update_time")

    init {
        uniqueIndex(customIndexName = "uk_sla_policy_key", slaKey)
    }
}

/** 策略行载体（纯数据；唯一持久化接触点 = 伴生 of(ResultRow)） */
data class SlaPolicyRow(
    val id: Long,
    val slaKey: String,
    val name: String,
    val enabled: Boolean,
    val ttoConfig: SlaClockSpec,
    val ttrConfig: SlaClockSpec,
    val calendarKey: String?,
    val pauseConfig: SlaPauseSpec,
    val ttoBreachAction: String,
    val escalationKey: String?,
    val description: String?,
    val versionNo: Long,
    override val createBy: String,
    override val createTime: OffsetDateTime,
    override val updateBy: String,
    override val updateTime: OffsetDateTime,
) : AuditColumnsCarrier {
    companion object {
        fun of(r: ResultRow): SlaPolicyRow =
            SlaPolicyRow(
                id = r[SlaPolicyTable.id].value,
                slaKey = r[SlaPolicyTable.slaKey],
                name = r[SlaPolicyTable.name],
                enabled = r[SlaPolicyTable.enabled] == 1,
                ttoConfig = r[SlaPolicyTable.ttoConfig],
                ttrConfig = r[SlaPolicyTable.ttrConfig],
                calendarKey = r[SlaPolicyTable.calendarKey],
                pauseConfig = r[SlaPolicyTable.pauseConfig],
                ttoBreachAction = r[SlaPolicyTable.ttoBreachAction],
                escalationKey = r[SlaPolicyTable.escalationKey],
                description = r[SlaPolicyTable.description],
                versionNo = r[SlaPolicyTable.versionNo],
                createBy = r[SlaPolicyTable.createBy],
                createTime = r[SlaPolicyTable.createTime],
                updateBy = r[SlaPolicyTable.updateBy],
                updateTime = r[SlaPolicyTable.updateTime],
            )
    }
}

/** kx_escalation_policy 升级链资产（§2.3.5——tiers_json 有序档位 ≤20 强类型；链级防风暴参数可空取平台键缺省） */
object EscalationPolicyTable : LongIdTable("kx_escalation_policy"), AuditColumns {
    val escalationKey = varchar("escalation_key", 64)
    val name = varchar("name", 128)
    val enabled = integer("enabled").default(1)
    val tiersJson =
        jsonb(
            "tiers_json",
            { KJson.default.encodeToString(EscalationTiers.serializer(), it) },
            { KJson.default.decodeFromString(EscalationTiers.serializer(), it) },
        )
    val minGapMinutes = integer("min_gap_minutes").nullable()
    val repeatIntervalMinutes = integer("repeat_interval_minutes").nullable()
    val description = varchar("description", 512).nullable()
    val versionNo = long("version_no").default(0)
    override val createBy = varchar("create_by", 64)
    override val createTime = timestampWithTimeZone("create_time")
    override val updateBy = varchar("update_by", 64)
    override val updateTime = timestampWithTimeZone("update_time")

    init {
        uniqueIndex(customIndexName = "uk_escalation_policy_key", escalationKey)
    }
}

/** 升级链行载体（纯数据） */
data class EscalationPolicyRow(
    val id: Long,
    val escalationKey: String,
    val name: String,
    val enabled: Boolean,
    val tiers: EscalationTiers,
    val minGapMinutes: Int?,
    val repeatIntervalMinutes: Int?,
    val description: String?,
    val versionNo: Long,
    override val createBy: String,
    override val createTime: OffsetDateTime,
    override val updateBy: String,
    override val updateTime: OffsetDateTime,
) : AuditColumnsCarrier {
    companion object {
        fun of(r: ResultRow): EscalationPolicyRow =
            EscalationPolicyRow(
                id = r[EscalationPolicyTable.id].value,
                escalationKey = r[EscalationPolicyTable.escalationKey],
                name = r[EscalationPolicyTable.name],
                enabled = r[EscalationPolicyTable.enabled] == 1,
                tiers = r[EscalationPolicyTable.tiersJson],
                minGapMinutes = r[EscalationPolicyTable.minGapMinutes],
                repeatIntervalMinutes = r[EscalationPolicyTable.repeatIntervalMinutes],
                description = r[EscalationPolicyTable.description],
                versionNo = r[EscalationPolicyTable.versionNo],
                createBy = r[EscalationPolicyTable.createBy],
                createTime = r[EscalationPolicyTable.createTime],
                updateBy = r[EscalationPolicyTable.updateBy],
                updateTime = r[EscalationPolicyTable.updateTime],
            )
    }
}

/** 审计四件套行载体混入（of(ResultRow) 伴生收口定式的公共面——WorkOrderTable 同款） */
interface AuditColumnsCarrier {
    val createBy: String
    val createTime: OffsetDateTime
    val updateBy: String
    val updateTime: OffsetDateTime
}
