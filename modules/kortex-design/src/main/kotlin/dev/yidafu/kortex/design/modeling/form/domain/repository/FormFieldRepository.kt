package dev.yidafu.kortex.design.modeling.form.domain.repository

import dev.yidafu.kortex.common.db.stampCreated
import dev.yidafu.kortex.common.db.stampUpdated
import dev.yidafu.kortex.design.modeling.form.domain.table.FormFieldRow
import dev.yidafu.kortex.design.modeling.form.domain.table.FormFieldTable
import java.time.OffsetDateTime
import kotlinx.serialization.json.JsonElement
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
 * 字段行仓：uk(form_key, field_key) 含废弃行——废弃 key 永不复用（复用拦截在 core 校验）；
 * 行级更新不带 CAS（主锁 = def 行 casDraftWrite 先于行写，冲突整体回滚）。
 */

@Component
class FormFieldRepository {
    @Suppress("LongParameterList") // 仓签名 = 业务键平铺 + 审计双尾参（actor/now 由 core 传入——表建模批同款口径）
    fun insert(
        formKey: String,
        fieldKey: String,
        parentFieldKey: String?,
        label: String,
        dataType: String,
        widget: String,
        required: Boolean,
        readonly: Boolean,
        hidden: Boolean,
        dictKey: String?,
        dictLeafOnly: Boolean,
        semanticRole: String?,
        sensitivityLevel: String,
        sortNo: Int,
        groupName: String?,
        extJson: JsonElement?,
        actor: String,
        now: OffsetDateTime,
    ): Long =
        FormFieldTable
            .insert {
                it[FormFieldTable.formKey] = formKey
                it[FormFieldTable.fieldKey] = fieldKey
                it[FormFieldTable.parentFieldKey] = parentFieldKey
                it[FormFieldTable.label] = label
                it[FormFieldTable.dataType] = dataType
                it[FormFieldTable.widget] = widget
                it[requiredFlag] = required
                it[readonlyFlag] = readonly
                it[hiddenFlag] = hidden
                it[FormFieldTable.dictKey] = dictKey
                it[FormFieldTable.dictLeafOnly] = dictLeafOnly
                it[FormFieldTable.semanticRole] = semanticRole
                it[FormFieldTable.sensitivityLevel] = sensitivityLevel
                it[FormFieldTable.sortNo] = sortNo
                it[FormFieldTable.groupName] = groupName
                it[deprecated] = false
                it[FormFieldTable.extJson] = extJson
                it.stampCreated(FormFieldTable, actor, now)
            }.let { checkNotNull(it)[FormFieldTable.id].value }

    @Suppress("LongParameterList") // 仓签名 = 业务键平铺 + 审计双尾参（actor/now 由 core 传入——表建模批同款口径）
    fun update(
        id: Long,
        parentFieldKey: String?,
        label: String,
        dataType: String,
        widget: String,
        required: Boolean,
        readonly: Boolean,
        hidden: Boolean,
        dictKey: String?,
        dictLeafOnly: Boolean,
        semanticRole: String?,
        sensitivityLevel: String,
        sortNo: Int,
        groupName: String?,
        extJson: JsonElement?,
        actor: String,
        now: OffsetDateTime,
    ) {
        FormFieldTable.update({ FormFieldTable.id eq id }) {
            it[FormFieldTable.parentFieldKey] = parentFieldKey
            it[FormFieldTable.label] = label
            it[FormFieldTable.dataType] = dataType
            it[FormFieldTable.widget] = widget
            it[requiredFlag] = required
            it[readonlyFlag] = readonly
            it[hiddenFlag] = hidden
            it[FormFieldTable.dictKey] = dictKey
            it[FormFieldTable.dictLeafOnly] = dictLeafOnly
            it[FormFieldTable.semanticRole] = semanticRole
            it[FormFieldTable.sensitivityLevel] = sensitivityLevel
            it[FormFieldTable.sortNo] = sortNo
            it[FormFieldTable.groupName] = groupName
            it[FormFieldTable.extJson] = extJson
            it.stampUpdated(FormFieldTable, actor, now)
        }
    }

    fun findByKey(
        formKey: String,
        fieldKey: String,
    ): FormFieldRow? =
        FormFieldTable
            .selectAll()
            .where { (FormFieldTable.formKey eq formKey) and (FormFieldTable.fieldKey eq fieldKey) }
            .firstOrNull()
            ?.let(FormFieldRow::of)

    fun listByFormKey(
        formKey: String,
        includeDeprecated: Boolean,
    ): List<FormFieldRow> =
        FormFieldTable
            .selectAll()
            .where {
                if (includeDeprecated) {
                    FormFieldTable.formKey eq formKey
                } else {
                    (FormFieldTable.formKey eq formKey) and (FormFieldTable.deprecated eq false)
                }
            }.orderBy(FormFieldTable.sortNo to SortOrder.ASC)
            .orderBy(FormFieldTable.fieldKey to SortOrder.ASC)
            .map(FormFieldRow::of)

    /** 缺席行标记废弃（saveFields 全量保存语义；uk 含废弃行 → 键永不复用） */
    fun markDeprecated(
        formKey: String,
        absentKeys: List<String>,
        actor: String,
        now: OffsetDateTime,
    ) {
        if (absentKeys.isEmpty()) return
        FormFieldTable.update({
            (FormFieldTable.formKey eq formKey) and (FormFieldTable.fieldKey inList absentKeys)
        }) {
            it[deprecated] = true
            it.stampUpdated(FormFieldTable, actor, now)
        }
    }

    /** 组件引用反查（FormWidgetDetail.references 供给；含废弃行 = 历史引用仍可见） */
    fun referencesOfDict(dictKey: String): List<Pair<String, String>> =
        FormFieldTable
            .selectAll()
            .where { FormFieldTable.dictKey eq dictKey }
            .map { it[FormFieldTable.formKey] to it[FormFieldTable.fieldKey] }

    fun referencesOfWidget(widgetKey: String): List<Pair<String, String>> =
        FormFieldTable
            .selectAll()
            .where { FormFieldTable.widget eq widgetKey }
            .map { it[FormFieldTable.formKey] to it[FormFieldTable.fieldKey] }

    /** 供 IT 清场 */
    fun deleteAllForTest(formKeys: Collection<String>) {
        if (formKeys.isEmpty()) return
        FormFieldTable.deleteWhere { FormFieldTable.formKey inList formKeys }
    }
}
