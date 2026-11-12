package dev.yidafu.kortex.design.modeling.form.domain.repository

import dev.yidafu.kortex.common.db.stampCreated
import dev.yidafu.kortex.common.db.stampUpdated
import dev.yidafu.kortex.design.modeling.form.domain.table.FormWidgetRow
import dev.yidafu.kortex.design.modeling.form.domain.table.FormWidgetTable
import dev.yidafu.kortex.design.modeling.form.domain.table.WidgetSource
import dev.yidafu.kortex.design.modeling.form.domain.table.WidgetStatus
import java.time.OffsetDateTime
import kotlinx.serialization.json.JsonElement
import org.jetbrains.exposed.v1.core.Op
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.like
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update
import org.springframework.stereotype.Component

/*
 * 组件注册表仓（D20）：三来源 BUILTIN/CUSTOM/PLUGIN；写面（注册/更新/启停）随 C1——
 * A2 = 种子 upsert（seeder）+ 查询面。
 */

@Component
class FormWidgetRepository {
    fun findByKey(widgetKey: String): FormWidgetRow? =
        FormWidgetTable
            .selectAll()
            .where { FormWidgetTable.widgetKey eq widgetKey }
            .firstOrNull()
            ?.let(FormWidgetRow::of)

    @Suppress("LongParameterList") // 仓签名 = 业务键平铺 + 审计双尾参（actor/now 由 core 传入——表建模批同款口径）
    fun list(
        page: Int,
        size: Int,
        source: WidgetSource?,
        status: WidgetStatus?,
        category: String?,
        keyword: String?,
    ): Pair<List<FormWidgetRow>, Long> {
        val cond =
            combine(
                listOfNotNull(
                    source?.let { FormWidgetTable.assetSource eq it.name },
                    status?.let { FormWidgetTable.status eq it.name },
                    category?.takeIf { c -> c.isNotBlank() }?.let { c -> FormWidgetTable.category eq c },
                    keyword?.takeIf { k -> k.isNotBlank() }?.let { k -> FormWidgetTable.name like "%$k%" },
                ),
            )
        val total = FormWidgetTable.selectAll().where { cond }.count()
        val rows =
            FormWidgetTable
                .selectAll()
                .where { cond }
                .orderBy(FormWidgetTable.sortNo to SortOrder.ASC)
                .orderBy(FormWidgetTable.widgetKey to SortOrder.ASC)
                .limit(size)
                .offset(((page - 1) * size).toLong())
                .map(FormWidgetRow::of)
        return rows to total
    }

    fun listEnabled(): List<FormWidgetRow> =
        FormWidgetTable
            .selectAll()
            .where { FormWidgetTable.status eq WidgetStatus.ENABLED.name }
            .orderBy(FormWidgetTable.sortNo to SortOrder.ASC)
            .map(FormWidgetRow::of)

    /** 种子插入（seeder 专用；不存在时插入） */
    @Suppress("LongParameterList") // 仓签名 = 业务键平铺 + 审计双尾参（actor/now 由 core 传入——表建模批同款口径）
    fun insertSeed(
        widgetKey: String,
        name: String,
        category: String?,
        sortNo: Int,
        dataTypes: List<String>,
        defaultFor: List<String>?,
        dictStructure: String?,
        configSchema: JsonElement?,
        actor: String,
        now: OffsetDateTime,
    ): Long =
        FormWidgetTable
            .insert {
                it[FormWidgetTable.widgetKey] = widgetKey
                it[FormWidgetTable.name] = name
                it[FormWidgetTable.category] = category
                it[FormWidgetTable.sortNo] = sortNo
                it[FormWidgetTable.dataTypes] = dataTypes
                it[FormWidgetTable.defaultFor] = defaultFor
                it[FormWidgetTable.dictStructure] = dictStructure
                it[FormWidgetTable.configSchema] = configSchema
                it[FormWidgetTable.assetSource] = WidgetSource.BUILTIN.name
                it[status] = WidgetStatus.ENABLED.name
                it.stampCreated(FormWidgetTable, actor, now)
            }.let { checkNotNull(it)[FormWidgetTable.id].value }

    /** 种子刷新（BUILTIN 行结构列随平台演进；保留人工元数据 name/icon/sort/启停） */
    @Suppress("LongParameterList") // 仓签名 = 业务键平铺 + 审计双尾参（actor/now 由 core 传入——表建模批同款口径）
    fun refreshSeedStructure(
        id: Long,
        dataTypes: List<String>,
        defaultFor: List<String>?,
        dictStructure: String?,
        configSchema: JsonElement?,
        actor: String,
        now: OffsetDateTime,
    ) {
        FormWidgetTable.update({ FormWidgetTable.id eq id }) {
            it[FormWidgetTable.dataTypes] = dataTypes
            it[FormWidgetTable.defaultFor] = defaultFor
            it[FormWidgetTable.dictStructure] = dictStructure
            it[FormWidgetTable.configSchema] = configSchema
            it.stampUpdated(FormWidgetTable, actor, now)
        }
    }
}

private fun combine(ops: List<Op<Boolean>>): Op<Boolean> =
    when (ops.size) {
        0 -> Op.TRUE
        else -> ops.reduce { acc, op -> acc and op }
    }
