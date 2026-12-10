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
 * subtable 字段整表绑定形态随绑定编辑器批（P5.4/C6）定案——本面暂拒列绑定。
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
    )

    /** table → form 影响面反查唯一委托点（DDL 审核单影响报告消费） */
    @Transactional(readOnly = true)
    fun impactOf(tableName: String): List<FieldBindingRow> = repo.listByTableName(tableName)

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
        val actor = ActorContext.require().username
        val now = OffsetDateTime.now(ZoneOffset.UTC)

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

        // owner 首绑锁定 / 解绑释放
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

    /** 绑定校验聚检（字段存在/重复/子表形态/表注册与 ACTIVE/平台拒绑/owner 锁/列存在/类型相容） */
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
                continue
            }
            val row = rowByField[cmd.fieldKey]
            when {
                row == null -> {
                    issues += FieldIssue(cmd.fieldKey, "字段不存在：${cmd.fieldKey}")
                }

                row.dataType == FieldKeySpecs.DATA_TYPE_SUBTABLE -> {
                    issues += FieldIssue(cmd.fieldKey, "子表字段为整表绑定形态（随绑定编辑器批定案），暂不支持列绑定")
                }
            }
        }
        for (tableName in entries.values) {
            if (tableName.platform) {
                issues += FieldIssue("tableName", "平台资产表不可绑定（ORDER 主表恒为 kx_work_order）：${tableName.tableName}")
            }
            if (tableName.status != TableStatus.ACTIVE) {
                issues += FieldIssue("tableName", "绑定表非 ACTIVE（当前 ${tableName.status}）：${tableName.tableName}")
            }
            if (tableName.ownerFormKey != null && tableName.ownerFormKey != formKey) {
                throw KortexException(
                    TableErrorCodes.TABLE_OWNER_LOCKED,
                    "表已被表单 ${tableName.ownerFormKey} 绑定（跨 form_key 共表拦截）：${tableName.tableName}",
                )
            }
        }
        for (name in cmds.map { it.tableName }.distinct() - entries.keys) {
            issues += FieldIssue("tableName", "绑定表未注册：$name")
        }
        for (cmd in cmds) {
            val row = rowByField[cmd.fieldKey] ?: continue
            val entry = entries[cmd.tableName] ?: continue
            val column = entry.structureDef.columnOf(cmd.columnName)
            when {
                column == null -> {
                    issues += FieldIssue(cmd.fieldKey, "绑定列不存在：${cmd.tableName}.${cmd.columnName}")
                }

                !CompatMatrix.isCompatible(row.dataType, column.columnType) -> {
                    issues += FieldIssue(cmd.fieldKey, "类型不相容：${row.dataType} ↔ ${cmd.tableName}.${cmd.columnName}（${column.columnType}）")
                }
            }
        }
        return issues
    }
}
