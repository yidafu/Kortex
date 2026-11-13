package dev.yidafu.kortex.audit.core.record

import dev.yidafu.kortex.common.actor.ActorSnapshot

/*
 * 富面审计记录契约族（审计域核心设计 §2-1-3 Kortex2 收敛形态——AuditLogType 四值 / AuditScope
 * 去流程五字段 / OpDetail / FormDataChange / FormDataChangeTypes / MASK_ALL_RULE_KEY 哨兵 / BuiltinMaskKeys）。
 *
 * 承载注记：§2-1-3 定位该族落 kortex-common api/audit（跨域调用面——表单域 P6.4 / 人员组织域
 * ConfigAudit 等消费）；common 侧现有 AuditRecorder 为最小面（action/businessKey/actor/detail/
 * traceId），契约族扩展 = 主会话集线批收口项（本会话禁碰 common）。过渡期本文件 = 族唯一声明处，
 * 收口时整体上提 common、本文件删除或转 re-export，行为零变更。
 */

/** 日志类型四值（§2-1-6：DOCUMENT_OP 承接任务动作去任务化 / FORM_DATA / CONFIG / AUDIT_ACCESS） */
enum class AuditLogType { DOCUMENT_OP, FORM_DATA, CONFIG, AUDIT_ACCESS }

/** 操作结果（kx_op_log.op_result 值域） */
enum class OpResult { SUCCESS, FAILURE }

/** 操作作用域（§2-1-3 去流程五字段——保留 businessKey/formKey/formVersion） */
data class AuditScope(
    val businessKey: String? = null,
    val formKey: String? = null,
    val formVersion: Int? = null,
)

/**
 * 操作明细（→ kx_op_detail）：[maskRuleKey] 为写入侧字段级脱敏通道（§2-3）——敏感字段由表单字段
 * 敏感级标记驱动、调用方携带内建规则键；record 管线落库前统一掩码（fail-safe 宁掩勿漏），
 * 无标记 = 非敏感直存。[changeType] 值域 = ADD / UPDATE / REMOVE / SWITCH。
 */
data class OpDetail(
    val fieldPath: String,
    val changeType: String,
    val valueType: String,
    val beforeValue: String? = null,
    val afterValue: String? = null,
    val maskRuleKey: String? = null,
    val fieldLabel: String? = null,
)

/**
 * 表单数据变更（→ kx_form_data_change；business_key 取 [AuditScope.businessKey]，已 diff）。
 * [changeType] 值域 = [FormDataChangeTypes]（row 级四态）；[parentRowKey] 孙表所属父行键
 * （主/子表行 null）；[fieldPath] 层级路径（`detail.rows[2].parts[0].qty`）。
 */
data class FormDataChange(
    val tableName: String,
    val rowKey: String,
    val columnName: String,
    val beforeValue: String? = null,
    val afterValue: String? = null,
    val maskRuleKey: String? = null,
    val changeType: String = FormDataChangeTypes.COLUMN_UPDATE,
    val parentRowKey: String? = null,
    val fieldPath: String? = null,
    val fieldLabel: String? = null,
)

/** kx_form_data_change.change_type 值域（row 级四态；主记录切换列名定值 [MAIN_ROW_COLUMN]） */
object FormDataChangeTypes {
    const val ROW_INSERT = "ROW_INSERT"
    const val ROW_DELETE = "ROW_DELETE"
    const val COLUMN_UPDATE = "COLUMN_UPDATE"
    const val MAIN_ROW_SWITCH = "MAIN_ROW_SWITCH"

    /** 主记录切换记 `__main_row__`（before/after = 前后主记录行键） */
    const val MAIN_ROW_COLUMN = "__main_row__"
}

/**
 * fail-safe 全掩码哨兵键（§2-3 判定序 2，宁掩勿漏）：脱敏规则键通道自身降级（渲染包/字段元数据
 * 读取失败，敏感级不可判定）时调用方携本键——写入侧见键即全掩码占位 + masked=true，不经任何
 * 规则解析（防「元数据降级 → 明文直存只追加表」）。
 */
const val MASK_ALL_RULE_KEY = "__kx_mask_all__"

/** 内建脱敏规则键常量族（§2-3 内建三规则；键集封闭，扩值随域变更评审 §9） */
object BuiltinMaskKeys {
    /** 手机号（保留前 3 后 4，串内逐处命中替换） */
    const val PHONE = "phone"

    /** 邮箱（保留本地部分首字符 + 域名完整；本地单字符 → 全掩码占位） */
    const val EMAIL = "email"

    /** 全掩码占位（无条件 `***`） */
    const val ALL = "all"

    val ALL_KEYS: Set<String> = setOf(PHONE, EMAIL, ALL)
}

/** 富面记录条目（core record 管线入参——掩码 → 截断 → 上限 → 批量落库 §2-11-①） */
data class AuditRecordEntry(
    val logType: AuditLogType,
    val opType: String,
    val actor: ActorSnapshot,
    val scope: AuditScope = AuditScope(),
    val result: OpResult = OpResult.SUCCESS,
    val errorMessage: String? = null,
    val traceId: String? = null,
    val details: List<OpDetail> = emptyList(),
    val dataChanges: List<FormDataChange> = emptyList(),
)

/** record 执行回执（观测点位载体——§2-1-3 truncated 计数语义先钉，暴露通道随观测面落码另议） */
data class AuditRecordResult(
    val opLogId: Long,
    val detailsWritten: Int,
    val changesWritten: Int,
    /** 超 DETAIL_LIMIT(2000) 截断的 dataChanges 行数（M-10 接受并截断 + 计数——非拒绝） */
    val changesTruncated: Int,
)
