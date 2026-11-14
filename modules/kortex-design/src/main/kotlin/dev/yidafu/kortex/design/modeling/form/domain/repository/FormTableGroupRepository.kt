package dev.yidafu.kortex.design.modeling.form.domain.repository

import dev.yidafu.kortex.common.db.stampCreated
import dev.yidafu.kortex.design.modeling.form.domain.table.FormTableGroupRow
import dev.yidafu.kortex.design.modeling.form.domain.table.FormTableGroupTable
import dev.yidafu.kortex.design.modeling.form.domain.table.TableGroupRole
import java.time.OffsetDateTime
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update
import org.springframework.stereotype.Component

/*
 * 表组草稿仓（R15 §3.4 载体——R15-1 只读投影 + R15-2 写面）：
 * 写通道 = 全量替换（deleteByFormKey + 逐条 insert，uk (form_key, table_name) 兜底行内重复）；
 * CAS = 行级 version_no 集体推进（bumpVersion 条件更新，0 行 = 他方已先行替换 → 40902 语义交 core）。
 * 仓不发起新事务，事务边界在 core 服务层（平台定式）。
 */

@Component
class FormTableGroupRepository {
    /** 表组草稿行（sortNo 升序——主表置顶投影顺序由 sortNo 语义承载） */
    fun listByFormKey(formKey: String): List<FormTableGroupRow> =
        FormTableGroupTable
            .selectAll()
            .where { FormTableGroupTable.formKey eq formKey }
            .orderBy(FormTableGroupTable.sortNo to SortOrder.ASC)
            .map(FormTableGroupRow::of)

    /** 全量替换第一段：清空本表单草稿行（同事务第二段 insert 由调用方逐条执行） */
    fun deleteByFormKey(formKey: String) {
        FormTableGroupTable.deleteWhere { FormTableGroupTable.formKey eq formKey }
    }

    /** CAS 闸：version_no 集体推进（expected 失配 0 行 = 并发抢先，交 core 抛 40902） */
    fun bumpVersion(
        formKey: String,
        expected: Long,
    ): Boolean =
        FormTableGroupTable.update({ (FormTableGroupTable.formKey eq formKey) and (FormTableGroupTable.versionNo eq expected) }) {
            it[versionNo] = expected + 1
        } > 0

    @Suppress("LongParameterList") // 仓签名 = 业务键平铺 + 审计双尾参（actor/now 由 core 传入——表建模批同款口径）
    fun insert(
        formKey: String,
        tableName: String,
        role: TableGroupRole,
        parentTableName: String?,
        joinColumn: String?,
        displayName: String?,
        sortNo: Int,
        versionNo: Long,
        actor: String,
        now: OffsetDateTime,
    ): Long =
        FormTableGroupTable
            .insert {
                it[FormTableGroupTable.formKey] = formKey
                it[FormTableGroupTable.dataTable] = tableName
                it[FormTableGroupTable.role] = role.name
                it[FormTableGroupTable.parentTableName] = parentTableName
                it[FormTableGroupTable.joinColumn] = joinColumn
                it[FormTableGroupTable.displayName] = displayName
                it[FormTableGroupTable.sortNo] = sortNo
                it[FormTableGroupTable.versionNo] = versionNo
                it.stampCreated(FormTableGroupTable, actor, now)
            }.let { checkNotNull(it)[FormTableGroupTable.id].value }

    /** 供 IT 清场 */
    fun deleteAllForTest(formKeys: Collection<String>) {
        if (formKeys.isEmpty()) return
        FormTableGroupTable.deleteWhere { FormTableGroupTable.formKey inList formKeys }
    }
}
