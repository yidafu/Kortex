package dev.yidafu.kortex.design.modeling.form.domain.repository

import dev.yidafu.kortex.common.db.stampCreated
import dev.yidafu.kortex.common.db.stampUpdated
import dev.yidafu.kortex.design.modeling.form.domain.table.FormLayoutRow
import dev.yidafu.kortex.design.modeling.form.domain.table.FormLayoutTable
import java.time.OffsetDateTime
import kotlinx.serialization.json.JsonElement
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update
import org.springframework.stereotype.Component

/** 布局仓：一表单一行草稿现态（uk form_key；upsert 语义由 core 编排） */
@Component
class FormLayoutRepository {
    fun findByKey(formKey: String): FormLayoutRow? =
        FormLayoutTable
            .selectAll()
            .where { FormLayoutTable.formKey eq formKey }
            .firstOrNull()
            ?.let(FormLayoutRow::of)

    fun insert(
        formKey: String,
        layoutTree: JsonElement,
        actor: String,
        now: OffsetDateTime,
    ): Long =
        FormLayoutTable
            .insert {
                it[FormLayoutTable.formKey] = formKey
                it[FormLayoutTable.layoutTree] = layoutTree
                it.stampCreated(FormLayoutTable, actor, now)
            }.let { checkNotNull(it)[FormLayoutTable.id].value }

    fun update(
        formKey: String,
        layoutTree: JsonElement,
        actor: String,
        now: OffsetDateTime,
    ): Int =
        FormLayoutTable.update({ FormLayoutTable.formKey eq formKey }) {
            it[FormLayoutTable.layoutTree] = layoutTree
            it.stampUpdated(FormLayoutTable, actor, now)
        }
}
