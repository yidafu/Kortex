package dev.yidafu.kortex.sla.escalation.domain.table

import dev.yidafu.kortex.common.db.AuditColumns
import dev.yidafu.kortex.common.json.KJson
import java.time.OffsetDateTime
import kotlinx.serialization.Serializable
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.dao.id.LongIdTable
import org.jetbrains.exposed.v1.javatime.timestampWithTimeZone
import org.jetbrains.exposed.v1.json.jsonb

/*
 * kx_escalation_execution 档位执行记录（§2.3.6——只追加，幂等判定输入 + 报表聚合面；
 * 无 version_no〔只追加豁免 §2.3.1〕；分区/归档后置随量触发——§2 容量注记）。
 * object_type 收窄 DOC/TASK 为原仓即有值域（Kortex2 不扩）；TTO 越限直接动作行 tier_index 恒 0。
 */

object EscalationExecutionTable : LongIdTable("kx_escalation_execution"), AuditColumns {
    /** 链锚（幂等谓词首列；TTO 直接动作 = 时钟行 slaKey ∣ "sla-direct"——§2.5.3） */
    val escalationKey = varchar("escalation_key", 64)
    val objectType = varchar("object_type", 16)

    /** 对象键（businessKey 或 taskId） */
    val objectKey = varchar("object_key", 128)

    /** 工单维查询锚（TASK 行冗余——按单据查执行记录免 taskId 回查） */
    val businessKey = varchar("business_key", 64).nullable()

    /** 档位序（0 起；TTO 越限直接动作恒 0——TTO_DIRECT_TIER_INDEX） */
    val tierIndex = integer("tier_index")
    val triggerType = varchar("trigger_type", 32)

    /** 内置七键 ∪ 插件键（开放集 String 形态——§2.3.9 载体纪律） */
    val action = varchar("action", 64)

    /** 目标解析结果（FAILED 行 null——StringListCarrier） */
    val targetsJson =
        jsonb(
            "targets_json",
            { KJson.default.encodeToString(StringListCarrier.serializer(), it) },
            { KJson.default.decodeFromString(StringListCarrier.serializer(), it) },
        ).nullable()

    /** SUCCESS / FAILED / SKIPPED（终态 SUCCESS/SKIPPED 消耗幂等；FAILED 下轮重试） */
    val status = varchar("status", 16)

    /** 结果注记（SKIPPED 原因 / 插件 detail / FAILED 异常消息截 500） */
    val detail = varchar("detail", 512).nullable()

    /** 执行时刻（latestSuccessByObject / latestTerminal 排序与 min-gap 锚） */
    val executedAt = timestampWithTimeZone("executed_at")
    override val createBy = varchar("create_by", 64)
    override val createTime = timestampWithTimeZone("create_time")
    override val updateBy = varchar("update_by", 64)
    override val updateTime = timestampWithTimeZone("update_time")

    init {
        index(customIndexName = "idx_escalation_exec_lookup", isUnique = false, escalationKey, objectKey, tierIndex, status)
        index(customIndexName = "idx_escalation_exec_time", isUnique = false, executedAt)
    }
}

/** 目标集载体（targets_json——StringListCarrier 同构 §2.3.9；非空元素约束由解析面保证） */
@Serializable
data class StringListCarrier(
    val values: List<String>,
)

/** 档位执行状态词表（EscalationExecution.status 值域——§2.5.3 三态封闭集） */
enum class EscalationExecutionStatus {
    SUCCESS,
    FAILED,
    SKIPPED,
    ;

    companion object {
        fun of(raw: String): EscalationExecutionStatus = entries.first { it.name == raw }
    }
}

/** 执行对象类型词表（object_type 收窄 DOC/TASK——原仓即有值域，Kortex2 不扩） */
enum class EscalationObjectType {
    DOC,
    TASK,
    ;

    companion object {
        fun of(raw: String): EscalationObjectType = entries.first { it.name == raw }
    }
}

/** 执行记录行载体（纯数据） */
data class EscalationExecutionRow(
    val id: Long,
    val escalationKey: String,
    val objectType: EscalationObjectType,
    val objectKey: String,
    val businessKey: String?,
    val tierIndex: Int,
    val triggerType: String,
    val action: String,
    val targets: List<String>?,
    val status: EscalationExecutionStatus,
    val detail: String?,
    val executedAt: OffsetDateTime,
) {
    companion object {
        fun of(r: ResultRow): EscalationExecutionRow =
            EscalationExecutionRow(
                id = r[EscalationExecutionTable.id].value,
                escalationKey = r[EscalationExecutionTable.escalationKey],
                objectType = EscalationObjectType.of(r[EscalationExecutionTable.objectType]),
                objectKey = r[EscalationExecutionTable.objectKey],
                businessKey = r[EscalationExecutionTable.businessKey],
                tierIndex = r[EscalationExecutionTable.tierIndex],
                triggerType = r[EscalationExecutionTable.triggerType],
                action = r[EscalationExecutionTable.action],
                targets = r[EscalationExecutionTable.targetsJson]?.values,
                status = EscalationExecutionStatus.of(r[EscalationExecutionTable.status]),
                detail = r[EscalationExecutionTable.detail],
                executedAt = r[EscalationExecutionTable.executedAt],
            )
    }
}
