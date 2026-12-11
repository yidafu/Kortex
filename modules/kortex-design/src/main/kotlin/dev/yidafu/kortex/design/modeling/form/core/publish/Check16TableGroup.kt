package dev.yidafu.kortex.design.modeling.form.core.publish

import dev.yidafu.kortex.design.api.model.PgColumnType
import dev.yidafu.kortex.design.api.model.TableStatus
import dev.yidafu.kortex.design.modeling.form.core.flowform.ColumnDataTypeMap
import dev.yidafu.kortex.design.modeling.form.domain.table.FormTableGroupRow
import dev.yidafu.kortex.design.modeling.form.domain.table.TableGroupRole
import dev.yidafu.kortex.design.modeling.table.core.CompatMatrix
import dev.yidafu.kortex.design.modeling.table.domain.table.TableRegistryRow
import org.springframework.stereotype.Component

/*
 *  表组校验（R15-2，checkId=16 severity=E，step="2" 表组口径）：
 * 主表恰 1；角色合法（行载体枚举封闭集——脏数据防御臂）；SUB 有 parent+join 且父表在场；表 ACTIVE；
 * 无重复；跨族 owner 未锁定（2026-11-14 用户裁定②四类全独占——覆盖 MANAGED/ASSOC 共享豁免，
 * 任何角色被他族锁定即拦；本闸 = 发布期复核，锁的写入点 = 联合发布事务 CAS 与字段绑定写面先占声明）；
 * join 列类型与父表 business_key 相容（相容矩阵唯一出处）。
 * drift 无阻断 = #11 既有漂移闸语义（表组表已入 ctx.tableEntries，本检查不重复报）。
 * 独立表单零回归：表组草稿行空 = 非流程表单，本检查跳过（MAIN 恰 1 语义不适用）。
 */
@Component
class Check16TableGroup : FormPublishCheck {
    override val order: Int = 16

    override fun check(ctx: PublishContext): List<PublishIssueValue> {
        if (ctx.tableGroup.isEmpty()) return emptyList()
        val issues = mutableListOf<PublishIssueValue>()
        val entryByName = ctx.tableEntries.associateBy { it.tableName }

        val mains = ctx.tableGroup.filter { it.role == TableGroupRole.MAIN }
        when {
            mains.isEmpty() -> issues += issue("表组未指定主表（MAIN 恰 1）")
            mains.size > 1 -> issues += issue("主表多于一张（MAIN 恰 1，当前 ${mains.size}）")
        }

        val seen = HashSet<String>()
        for (row in ctx.tableGroup) {
            if (!seen.add(row.tableName)) issues += issue("同一表单内重复表：${row.tableName}", tableName = row.tableName)
            val entry = entryByName[row.tableName]
            when {
                entry == null -> {
                    issues += issue("表悬空（注册中心查无此行）：${row.tableName}", tableName = row.tableName)
                }

                entry.status != TableStatus.ACTIVE -> {
                    issues += issue("表非 ACTIVE（当前 ${entry.status}）：${row.tableName}", tableName = row.tableName)
                }

                entry.ownerFormKey != null && entry.ownerFormKey != ctx.def.formKey -> {
                    issues +=
                        issue(
                            "跨族 owner 已锁定（一表一次四类全独占，2026-11-14 用户裁定②）：${row.tableName}" +
                                " 已被 ${entry.ownerFormKey} 占用（独占定案点 = 联合发布事务 CAS，本闸为其发布期复核）",
                            tableName = row.tableName,
                        )
                }
            }
            if (row.role != TableGroupRole.SUB) continue
            val parent = row.parentTableName
            val join = row.joinColumn
            val parentRow = ctx.tableGroup.firstOrNull { it.tableName == parent }
            when {
                parent.isNullOrBlank() || join.isNullOrBlank() -> {
                    issues += issue("子表必须声明父表与 join 列：${row.tableName}", tableName = row.tableName)
                }

                parentRow == null -> {
                    issues += issue("子表父表不在表组内：${row.tableName} → $parent", tableName = row.tableName)
                }

                parentRow.role != TableGroupRole.MAIN -> {
                    issues += issue("层级超上限（D40 两层——子表父级必须为 MAIN）：${row.tableName} → $parent", tableName = row.tableName)
                }

                else -> {
                    joinIssue(row, parent, join, entryByName, issues)
                }
            }
        }
        return issues
    }

    /** join 列存在性 + 与父表 business_key（系统列语义 varchar(64)）类型相容（parent = 声明臂过滤后 smart-cast 非空） */
    private fun joinIssue(
        row: FormTableGroupRow,
        parentTableName: String,
        joinColumn: String,
        entryByName: Map<String, TableRegistryRow>,
        issues: MutableList<PublishIssueValue>,
    ) {
        val parent = entryByName[parentTableName]
        val childEntry = entryByName[row.tableName]
        val column = childEntry?.let { it.structureDef.columnOf(joinColumn) }
        when {
            parent == null -> {
                return
            }

            // 父表悬空已在上段独立报——本臂不再重复
            column == null -> {
                issues += issue("join 列不存在（子表结构）：${row.tableName}.$joinColumn", fieldKey = row.tableName, tableName = row.tableName)
            }

            else -> {
                val businessKeyType =
                    parent.structureDef
                        .columnOf("business_key")
                        ?.spec()
                        ?.columnType ?: PgColumnType.VARCHAR
                val anchor = ColumnDataTypeMap.dataTypeOf(businessKeyType)
                if (!CompatMatrix.isCompatible(anchor, column.spec().columnType)) {
                    issues +=
                        issue(
                            "join 列类型与父表 business_key 不相容：${row.tableName}.$joinColumn（${column.spec().columnType}）",
                            fieldKey = row.tableName,
                            tableName = row.tableName,
                        )
                }
            }
        }
    }

    /** 表组 issue（step="2" 表组步骤口径——issue 定位结构）*/
    private fun issue(
        message: String,
        fieldKey: String? = null,
        tableName: String? = null,
    ): PublishIssueValue = PublishIssueValue(CHECK_ID, "ERROR", fieldKey, message, step = STEP, tableName = tableName)

    companion object {
        const val CHECK_ID = "16"
        const val STEP = "2"
    }
}
