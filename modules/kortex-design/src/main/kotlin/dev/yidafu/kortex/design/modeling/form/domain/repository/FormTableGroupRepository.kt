package dev.yidafu.kortex.design.modeling.form.domain.repository

import dev.yidafu.kortex.design.modeling.form.domain.table.FormTableGroupRow
import dev.yidafu.kortex.design.modeling.form.domain.table.FormTableGroupTable
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.springframework.stereotype.Component

/*
 * 表组草稿仓（R15 §3.4 载体读面——R15-1 只读投影；写面〔全量替换 + CAS〕随 R15-2 批落位）。
 * 仓不发起新事务，事务边界在 core 服务层（平台定式）；一表一次第一层约束 = uk (form_key, table_name)。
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
}
