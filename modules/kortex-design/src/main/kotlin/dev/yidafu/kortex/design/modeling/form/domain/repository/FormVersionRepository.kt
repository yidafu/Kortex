package dev.yidafu.kortex.design.modeling.form.domain.repository

import dev.yidafu.kortex.common.db.stampCreated
import dev.yidafu.kortex.design.modeling.form.domain.table.FormVersionRow
import dev.yidafu.kortex.design.modeling.form.domain.table.FormVersionTable
import java.time.OffsetDateTime
import kotlinx.serialization.json.JsonElement
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.springframework.stereotype.Component

/** 版本快照仓：发布后不可变（仅 INSERT + 读，无 UPDATE/DELETE 面） */
@Component
class FormVersionRepository {
    @Suppress("LongParameterList") // 仓签名 = 业务键平铺 + 审计双尾参（actor/now 由 core 传入——表建模批同款口径）
    fun insert(
        formKey: String,
        version: Int,
        snapshot: JsonElement,
        dictKeys: List<String>,
        deprecatedKeys: List<String>,
        actor: String,
        now: OffsetDateTime,
    ): Long =
        FormVersionTable
            .insert {
                it[FormVersionTable.formKey] = formKey
                it[FormVersionTable.version] = version
                it[FormVersionTable.snapshot] = snapshot
                it[FormVersionTable.dictKeys] = dictKeys
                it[FormVersionTable.deprecatedKeys] = deprecatedKeys
                it.stampCreated(FormVersionTable, actor, now)
            }.let { checkNotNull(it)[FormVersionTable.id].value }

    fun findByVersion(
        formKey: String,
        version: Int,
    ): FormVersionRow? =
        FormVersionTable
            .selectAll()
            .where { (FormVersionTable.formKey eq formKey) and (FormVersionTable.version eq version) }
            .firstOrNull()
            ?.let(FormVersionRow::of)

    fun listByFormKey(formKey: String): List<FormVersionRow> =
        FormVersionTable
            .selectAll()
            .where { FormVersionTable.formKey eq formKey }
            .orderBy(FormVersionTable.version to SortOrder.DESC)
            .map(FormVersionRow::of)
}
