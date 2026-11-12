package dev.yidafu.kortex.dispatch.config.domain.table

import dev.yidafu.kortex.common.db.AuditColumns
import dev.yidafu.kortex.dispatch.api.ConditionNode
import dev.yidafu.kortex.dispatch.api.VarDecl
import java.time.OffsetDateTime
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.dao.id.LongIdTable
import org.jetbrains.exposed.v1.javatime.timestampWithTimeZone
import org.jetbrains.exposed.v1.json.jsonb

/*
 * kx_dispatch_rule 规则资产（一行一版本，D14/D47 终态——无 combine_mode 列，组合语义全在
 * steps_json 步骤级 op/runIf；分派域核心设计 §2.3.2）。全写路径 CAS version_no（0 行 = 40902）。
 * jsonb 列一律 String 裸形态（serialize/deserialize 恒等），强类型解码收口在 [DispatchRuleRow.of]
 * 列边界——JSON 互转只发生在 jsonb 列边界（§2.3.7 纪律）。
 */

enum class DispatchRuleStatus { DRAFT, PUBLISHED, DISABLED }

/** 规则来源（D34）：BUILTIN 本体锁定（40938，首批无行机制照建 §7-12）/ CUSTOM */
enum class DispatchRuleSource { BUILTIN, CUSTOM }

object DispatchRuleTable : LongIdTable("kx_dispatch_rule"), AuditColumns {
    val ruleKey = varchar("rule_key", 64)
    val version = integer("version")
    val name = varchar("name", 128)
    val status = varchar("status", 16)
    val assetSource = varchar("source", 16).default(DispatchRuleSource.CUSTOM.name)
    val decisionVisible = bool("decision_visible").default(false)
    val stepsJson = jsonb<String>("steps_json", { raw -> raw }, { raw -> raw })
    val inputVarsJson = jsonb<String>("input_vars_json", { raw -> raw }, { raw -> raw })
    val conditionJson = jsonb<String>("condition_json", { raw -> raw }, { raw -> raw }).nullable()
    val conditionScript = text("condition_script").nullable()
    val geoListKeysJson = jsonb<String>("geo_list_keys_json", { raw -> raw }, { raw -> raw }).nullable()
    val effectiveFrom = timestampWithTimeZone("effective_from").nullable()
    val effectiveTo = timestampWithTimeZone("effective_to").nullable()
    val deleted = bool("deleted").default(false)
    val versionNo = long("version_no").default(0)
    override val createBy = varchar("create_by", 64)
    override val createTime = timestampWithTimeZone("create_time")
    override val updateBy = varchar("update_by", 64)
    override val updateTime = timestampWithTimeZone("update_time")

    init {
        uniqueIndex(customIndexName = "uk_dispatch_rule_key_version", ruleKey, version)
        index(customIndexName = "idx_dispatch_rule_key", isUnique = false, ruleKey)
        index(customIndexName = "idx_dispatch_rule_status", isUnique = false, status)
        index(customIndexName = "idx_dispatch_rule_source", isUnique = false, assetSource)
    }
}

/** 规则行载体（强类型解码收口点） */
data class DispatchRuleRow(
    val id: Long,
    val ruleKey: String,
    val version: Int,
    val name: String,
    val status: DispatchRuleStatus,
    val source: DispatchRuleSource,
    val decisionVisible: Boolean,
    val steps: List<DispatchStep>,
    val inputVars: List<VarDecl>,
    val condition: ConditionNode?,
    val conditionScript: String?,
    val geoListKeys: List<String>?,
    val effectiveFrom: OffsetDateTime?,
    val effectiveTo: OffsetDateTime?,
    val deleted: Boolean,
    val versionNo: Long,
    val createBy: String,
    val createTime: OffsetDateTime,
    val updateBy: String,
    val updateTime: OffsetDateTime,
) {
    companion object {
        fun of(r: ResultRow): DispatchRuleRow =
            DispatchRuleRow(
                id = r[DispatchRuleTable.id].value,
                ruleKey = r[DispatchRuleTable.ruleKey],
                version = r[DispatchRuleTable.version],
                name = r[DispatchRuleTable.name],
                status = DispatchRuleStatus.valueOf(r[DispatchRuleTable.status]),
                source = DispatchRuleSource.valueOf(r[DispatchRuleTable.assetSource]),
                decisionVisible = r[DispatchRuleTable.decisionVisible],
                steps = DispatchStepsCarrier.decode(r[DispatchRuleTable.stepsJson]),
                inputVars = InputVarsCarrier.decode(r[DispatchRuleTable.inputVarsJson]),
                condition = ConditionNodeCarrier.decode(r[DispatchRuleTable.conditionJson]),
                conditionScript = r[DispatchRuleTable.conditionScript],
                geoListKeys = StringListCarrier.decode(r[DispatchRuleTable.geoListKeysJson]),
                effectiveFrom = r[DispatchRuleTable.effectiveFrom],
                effectiveTo = r[DispatchRuleTable.effectiveTo],
                deleted = r[DispatchRuleTable.deleted],
                versionNo = r[DispatchRuleTable.versionNo],
                createBy = r[DispatchRuleTable.createBy],
                createTime = r[DispatchRuleTable.createTime],
                updateBy = r[DispatchRuleTable.updateBy],
                updateTime = r[DispatchRuleTable.updateTime],
            )
    }
}
