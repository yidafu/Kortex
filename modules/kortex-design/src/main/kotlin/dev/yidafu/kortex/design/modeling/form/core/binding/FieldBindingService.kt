package dev.yidafu.kortex.design.modeling.form.core.binding

import dev.yidafu.kortex.common.actor.ActorContext
import dev.yidafu.kortex.common.api.ErrorCodes
import dev.yidafu.kortex.common.api.FieldIssue
import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.common.api.audit.AuditEntry
import dev.yidafu.kortex.common.api.audit.AuditRecorder
import dev.yidafu.kortex.design.api.model.TableStatus
import dev.yidafu.kortex.design.modeling.form.core.FormErrorCodes
import dev.yidafu.kortex.design.modeling.form.core.requireCas
import dev.yidafu.kortex.design.modeling.form.core.spec.FieldKeySpecs
import dev.yidafu.kortex.design.modeling.form.core.state.FormEvent
import dev.yidafu.kortex.design.modeling.form.core.state.FormStateMachine
import dev.yidafu.kortex.design.modeling.form.domain.repository.FieldBindingRepository
import dev.yidafu.kortex.design.modeling.form.domain.repository.FormDefRepository
import dev.yidafu.kortex.design.modeling.form.domain.repository.FormFieldRepository
import dev.yidafu.kortex.design.modeling.form.domain.table.FieldBindingRow
import dev.yidafu.kortex.design.modeling.form.domain.table.FormFieldRow
import dev.yidafu.kortex.design.modeling.table.core.CompatMatrix
import dev.yidafu.kortex.design.modeling.table.core.TableErrorCodes
import dev.yidafu.kortex.design.modeling.table.core.TableRegistryService
import dev.yidafu.kortex.design.modeling.table.domain.table.TableRegistryRow
import java.time.OffsetDateTime
import java.time.ZoneOffset
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

/*
 * 字段↔列绑定服务（R6 换轨 kx_form_field_binding）：
 * saveBindings = 全量替换 + 强校验（字段存在/表 ACTIVE/列存在/类型相容/owner 首绑锁定）；
 * 整表声明行 = 主表 fieldKey "" + columnName "" / subtable 容器 fieldKey=<容器键> + columnName ""（已落库）；
 * subtable 仍只接受整表声明，不接受列绑定。
 */

@Service
class FieldBindingService(
    private val defRepo: FormDefRepository,
    private val fieldRepo: FormFieldRepository,
    private val repo: FieldBindingRepository,
    private val tableRegistry: TableRegistryService,
    private val audit: AuditRecorder,
) {
    data class BindingCmd(
        val fieldKey: String,
        val tableName: String,
        val columnName: String,
    ) {
        /** 整表声明行（主表 fieldKey="" / subtable 容器 columnName=""）——非叶子列绑定 */
        val isDeclaration: Boolean get() = columnName.isEmpty()
    }

    /** table → form 影响面反查唯一委托点（DDL 审核单影响报告消费——声明行不计入字段引用） */
    @Transactional(readOnly = true)
    fun impactOf(tableName: String): List<FieldBindingRow> = repo.listByTableName(tableName).filterNot { it.isDeclaration }

    @Transactional(readOnly = true)
    fun getBindings(formKey: String): List<FieldBindingRow> = repo.listByFormKey(formKey)

    @Transactional
    fun saveBindings(
        formKey: String,
        cmds: List<BindingCmd>,
    ) {
        val def =
            defRepo.findByKey(formKey) ?: throw KortexException(FormErrorCodes.FORM_DEF_NOT_FOUND, "表单不存在：$formKey")
        FormStateMachine.assertCan(def.status, FormEvent.EDIT_DRAFT)
        saveBindingsWithinForm(formKey, cmds, ActorContext.require().username, OffsetDateTime.now(ZoneOffset.UTC))
    }

    /**
     * 事务内绑定写段（草稿单事务保存复用）：校验 + 全量替换 + owner 认领/释放 + 审计；
     * 不读 def、不做状态闸与 CAS——调用方（saveBindings / FormDraftService）已持有事务与主锁。
     */
    internal fun saveBindingsWithinForm(
        formKey: String,
        cmds: List<BindingCmd>,
        actor: String,
        now: OffsetDateTime,
    ) {
        val rows = fieldRepo.listByFormKey(formKey, includeDeprecated = false)
        val tableNames = cmds.map { it.tableName }.distinct()
        val entries = tableRegistry.entriesOf(tableNames).associateBy { it.tableName }
        val issues = bindingIssues(formKey, cmds, rows.associateBy { it.fieldKey }, entries)
        if (issues.isNotEmpty()) {
            throw KortexException(ErrorCodes.VALIDATION_FAILED, "绑定校验未通过（${issues.size} 项）", issues)
        }

        // 全量替换（uk form_key+field_key 兜底行内重复；行锁由 def 行状态机闸保证单写者串行面）
        val previousTables = repo.listByFormKey(formKey).map { it.tableName }.distinct()
        repo.deleteByFormKey(formKey)
        cmds.forEach { repo.insert(formKey, it.fieldKey, it.tableName, it.columnName, actor, now) }

        // owner 首绑先占声明 / 解绑释放（早告警面——独占的权威定案点在联合发布事务 CAS，
        // 见 TableGroupOwnerLocker；本处锁随绑定存续，解绑即释放）
        val newTables = tableNames
        for (tableName in newTables) {
            // 校验段已保证注册（getValue 不二判）；owner==formKey 已持有 = 全量替换幂等跳过
            if (entries.getValue(tableName).ownerFormKey == null) {
                requireCas(
                    tableRegistry.claimOwnerForForm(tableName, formKey, actor, now),
                    TableErrorCodes.TABLE_OWNER_LOCKED,
                    "表已被其他表单并发绑定（owner 锁竞态）：$tableName",
                )
            }
        }
        for (tableName in previousTables - newTables.toSet()) {
            tableRegistry.releaseOwnerForForm(tableName, formKey, actor, now)
        }
        audit.record(
            AuditEntry(
                "FORM_BINDING_SAVE",
                formKey,
                actor,
                buildJsonObject {
                    put("bindingCount", cmds.size)
                    put("tables", newTables.size)
                },
            ),
        )
    }

    /** 绑定校验聚检（字段存在/重复/子表形态/表注册与 ACTIVE/平台拒绑/owner 锁/列存在/类型相容/声明行形态） */
    private fun bindingIssues(
        formKey: String,
        cmds: List<BindingCmd>,
        rowByField: Map<String, FormFieldRow>,
        entries: Map<String, TableRegistryRow>,
    ): List<FieldIssue> {
        val issues = mutableListOf<FieldIssue>()
        val seen = HashSet<String>()
        for (cmd in cmds) {
            if (!seen.add(cmd.fieldKey)) {
                issues += FieldIssue(cmd.fieldKey, "重复绑定字段：${cmd.fieldKey}")
            } else {
                fieldShapeIssue(cmd, rowByField[cmd.fieldKey])?.let { issues += it }
            }
        }
        declarationTableIssue(cmds)?.let { issues += it }
        tableIssues(formKey, cmds, entries, issues)
        for (cmd in cmds) {
            if (!cmd.isDeclaration) {
                val row = rowByField[cmd.fieldKey]
                val entry = entries[cmd.tableName]
                if (row != null && entry != null) issues += columnIssues(cmd, row, entry)
            }
        }
        return issues
    }

    /** 单行形态（主表声明 / 字段不存在 / 子表整表声明 / 非容器空列）——合法返回 null */
    private fun fieldShapeIssue(
        cmd: BindingCmd,
        row: FormFieldRow?,
    ): FieldIssue? =
        when {
            cmd.fieldKey.isEmpty() ->
                if (cmd.isDeclaration) {
                    null
                } else {
                    FieldIssue(cmd.fieldKey, "主表声明行不带列：${cmd.tableName}.${cmd.columnName}")
                }

            row == null -> {
                FieldIssue(cmd.fieldKey, "字段不存在：${cmd.fieldKey}")
            }

            row.dataType == FieldKeySpecs.DATA_TYPE_SUBTABLE ->
                if (cmd.isDeclaration) {
                    null
                } else {
                    FieldIssue(cmd.fieldKey, "子表字段为整表绑定形态（容器声明 columnName 必须为空），不支持列绑定")
                }

            cmd.isDeclaration -> {
                FieldIssue(cmd.fieldKey, "非子表字段必须绑定具体列：${cmd.fieldKey}")
            }

            else -> {
                null
            }
        }

    /** 声明行表名去重（主表 / 各容器不得指向同一张表；叶子行同表多列不受影响） */
    private fun declarationTableIssue(cmds: List<BindingCmd>): FieldIssue? {
        val duplicated =
            cmds
                .filter { it.isDeclaration }
                .map { it.tableName }
                .groupingBy { it }
                .eachCount()
                .filterValues { it > 1 }
                .keys
        return if (duplicated.isEmpty()) {
            null
        } else {
            FieldIssue("tableName", "声明行重复绑定同一张表：${duplicated.joinToString()}")
        }
    }

    /** 表级聚检（平台资产 / ACTIVE / owner 锁 / 未注册）——owner 冲突直接抛 42249 语义 */
    private fun tableIssues(
        formKey: String,
        cmds: List<BindingCmd>,
        entries: Map<String, TableRegistryRow>,
        issues: MutableList<FieldIssue>,
    ) {
        for (entry in entries.values) {
            if (entry.platform) {
                issues += FieldIssue("tableName", "平台资产表不可绑定（ORDER 主表恒为 kx_work_order）：${entry.tableName}")
            }
            if (entry.status != TableStatus.ACTIVE) {
                issues += FieldIssue("tableName", "绑定表非 ACTIVE（当前 ${entry.status}）：${entry.tableName}")
            }
            if (entry.ownerFormKey != null && entry.ownerFormKey != formKey) {
                throw KortexException(
                    TableErrorCodes.TABLE_OWNER_LOCKED,
                    "表已被表单 ${entry.ownerFormKey} 绑定（跨 form_key 共表拦截）：${entry.tableName}",
                )
            }
        }
        for (name in cmds.map { it.tableName }.distinct() - entries.keys) {
            issues += FieldIssue("tableName", "绑定表未注册：$name")
        }
    }

    /** 列级聚检（声明行不进入；列存在性 + dataType↔列类型相容） */
    private fun columnIssues(
        cmd: BindingCmd,
        row: FormFieldRow,
        entry: TableRegistryRow,
    ): List<FieldIssue> {
        val column =
            entry.structureDef.columnOf(cmd.columnName)
                ?: return listOf(FieldIssue(cmd.fieldKey, "绑定列不存在：${cmd.tableName}.${cmd.columnName}"))
        return if (CompatMatrix.isCompatible(row.dataType, column.columnType)) {
            emptyList()
        } else {
            listOf(FieldIssue(cmd.fieldKey, "类型不相容：${row.dataType} ↔ ${cmd.tableName}.${cmd.columnName}（${column.columnType}）"))
        }
    }
}
