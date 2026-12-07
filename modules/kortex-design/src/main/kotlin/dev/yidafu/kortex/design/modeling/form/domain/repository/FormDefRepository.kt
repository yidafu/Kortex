package dev.yidafu.kortex.design.modeling.form.domain.repository

import dev.yidafu.kortex.common.db.stampCreated
import dev.yidafu.kortex.common.db.stampUpdated
import dev.yidafu.kortex.design.modeling.form.domain.table.FormDefRow
import dev.yidafu.kortex.design.modeling.form.domain.table.FormDefTable
import dev.yidafu.kortex.design.modeling.form.domain.table.FormSource
import dev.yidafu.kortex.design.modeling.form.domain.table.FormStatus
import dev.yidafu.kortex.dispatch.api.DispatchDslSpec
import dev.yidafu.kortex.runtime.api.PublishConfigView
import java.time.OffsetDateTime
import org.jetbrains.exposed.v1.core.Op
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.core.neq
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update
import org.springframework.stereotype.Component

/*
 * 表单主表仓（架构规则 5 / 表单域 §2.2）：仓不发起新事务；状态/乐观锁更新一律
 * status+version_no 双条件 CAS（0 行 = 冲突交 core 抛 40922/40927 语义码）。
 */

@Component
class FormDefRepository {
    @Suppress("LongParameterList") // 仓签名 = 业务键平铺 + 审计双尾参（actor/now 由 core 传入——表建模批同款口径）
    fun insert(
        formKey: String,
        name: String,
        category: String?,
        description: String?,
        woTypeCode: String?,
        actor: String,
        now: OffsetDateTime,
    ): Long =
        FormDefTable
            .insert {
                it[FormDefTable.formKey] = formKey
                it[FormDefTable.name] = name
                it[FormDefTable.category] = category
                it[FormDefTable.description] = description
                it[FormDefTable.woTypeCode] = woTypeCode
                it[status] = FormStatus.DRAFT.name
                it[assetSource] = FormSource.CUSTOM.name
                it.stampCreated(FormDefTable, actor, now)
            }.let { checkNotNull(it)[FormDefTable.id].value }

    fun findByKey(
        formKey: String,
        includeDeleted: Boolean = false,
    ): FormDefRow? =
        FormDefTable
            .selectAll()
            .where {
                if (includeDeleted) {
                    FormDefTable.formKey eq formKey
                } else {
                    (FormDefTable.formKey eq formKey) and (FormDefTable.deleted eq false)
                }
            }.firstOrNull()
            ?.let(FormDefRow::of)

    /** 草稿绑定检查与写入串行；联合发布复用 form_version 时也锁定草稿。 */
    fun lockForDispatch(formKey: String): FormDefRow? =
        FormDefTable
            .selectAll()
            .where { (FormDefTable.formKey eq formKey) and (FormDefTable.deleted eq false) }
            .forUpdate()
            .firstOrNull()
            ?.let(FormDefRow::of)

    fun findByWoTypeCode(typeCode: String): FormDefRow? =
        FormDefTable
            .selectAll()
            .where { (FormDefTable.woTypeCode eq typeCode) and (FormDefTable.deleted eq false) }
            .firstOrNull()
            ?.let(FormDefRow::of)

    fun list(
        page: Int,
        size: Int,
        category: String?,
        status: FormStatus?,
    ): Pair<List<FormDefRow>, Long> {
        val cond =
            combine(
                listOfNotNull(
                    FormDefTable.deleted eq false,
                    status?.let { FormDefTable.status eq it.name },
                    category?.takeIf { c -> c.isNotBlank() }?.let { c -> FormDefTable.category eq c },
                ),
            )
        val total = FormDefTable.selectAll().where { cond }.count()
        val rows =
            FormDefTable
                .selectAll()
                .where { cond }
                .orderBy(FormDefTable.updateTime to SortOrder.DESC)
                .orderBy(FormDefTable.formKey to SortOrder.ASC)
                .limit(size)
                .offset(((page - 1) * size).toLong())
                .map(FormDefRow::of)
        return rows to total
    }

    /**
     * 流程关联草稿的定义头配置。运行态发布配置由版本快照提供。
     */
    fun updatePublishConfig(
        id: Long,
        config: PublishConfigView,
        actor: String,
        now: OffsetDateTime,
    ) {
        FormDefTable.update({ FormDefTable.id eq id }) {
            it[FormDefTable.publishConfig] = config
            it.stampUpdated(FormDefTable, actor, now)
        }
    }

    /** 元信息更新（name/description/category 三列全量覆写；CAS version_no，0 行 = 40922） */
    @Suppress("LongParameterList") // 仓签名 = 业务键平铺 + 审计双尾参（actor/now 由 core 传入——表建模批同款口径）
    fun updateMeta(
        id: Long,
        expectedVersion: Long,
        name: String,
        description: String?,
        category: String?,
        actor: String,
        now: OffsetDateTime,
    ): Boolean =
        FormDefTable.update({
            (FormDefTable.id eq id) and (FormDefTable.versionNo eq expectedVersion) and (FormDefTable.deleted eq false)
        }) {
            it[FormDefTable.name] = name
            it[FormDefTable.description] = description
            it[FormDefTable.category] = category
            it[versionNo] = expectedVersion + 1
            it.stampUpdated(FormDefTable, actor, now)
        } > 0

    /** 草稿写路径统一 CAS：版本推进 + fields_finalized 复位；DISABLED 拒（状态双条件） */
    fun casDraftWrite(
        id: Long,
        expectedVersion: Long,
        actor: String,
        now: OffsetDateTime,
    ): Boolean =
        FormDefTable.update({
            (FormDefTable.id eq id) and
                (FormDefTable.versionNo eq expectedVersion) and
                (FormDefTable.deleted eq false) and
                (FormDefTable.status neq FormStatus.DISABLED.name)
        }) {
            it[fieldsFinalized] = false
            it[versionNo] = expectedVersion + 1
            it.stampUpdated(FormDefTable, actor, now)
        } > 0

    /** 绑定/解绑（casDraftWrite 同款草稿锁 + wo_type_code 覆写；DISABLED/已删拒） */
    fun casChangeBinding(
        id: Long,
        expectedVersion: Long,
        woTypeCode: String?,
        actor: String,
        now: OffsetDateTime,
    ): Boolean =
        FormDefTable.update({
            (FormDefTable.id eq id) and
                (FormDefTable.versionNo eq expectedVersion) and
                (FormDefTable.deleted eq false) and
                (FormDefTable.status neq FormStatus.DISABLED.name)
        }) {
            it[FormDefTable.woTypeCode] = woTypeCode
            it[fieldsFinalized] = false
            it[versionNo] = expectedVersion + 1
            it.stampUpdated(FormDefTable, actor, now)
        } > 0

    /** 只改工单族草稿；不影响字段定稿和 BPMN 草稿版本。 */
    fun casWorkOrderDispatch(
        id: Long,
        expectedVersion: Long,
        spec: DispatchDslSpec?,
        actor: String,
        now: OffsetDateTime,
    ): Boolean =
        FormDefTable.update({
            (FormDefTable.id eq id) and
                (FormDefTable.versionNo eq expectedVersion) and
                (FormDefTable.deleted eq false) and
                (FormDefTable.status neq FormStatus.DISABLED.name)
        }) {
            it[woDispatchSpec] = spec
            it[versionNo] = expectedVersion + 1
            it.stampUpdated(FormDefTable, actor, now)
        } > 0

    /** 定稿标记（fields_finalized=true；DISABLED 拒） */
    fun casFinalize(
        id: Long,
        expectedVersion: Long,
        actor: String,
        now: OffsetDateTime,
    ): Boolean =
        FormDefTable.update({
            (FormDefTable.id eq id) and
                (FormDefTable.versionNo eq expectedVersion) and
                (FormDefTable.deleted eq false) and
                (FormDefTable.status neq FormStatus.DISABLED.name)
        }) {
            it[fieldsFinalized] = true
            it[versionNo] = expectedVersion + 1
            it.stampUpdated(FormDefTable, actor, now)
        } > 0

    /** 发布登记（status→PUBLISHED + currentVersion 推进 + 快照固化配置；DISABLED 拒） */
    @Suppress("LongParameterList") // CAS 条件 + 列集插入面：拆参数对象只增解包噪音（同仓仓储口径）
    fun casPublish(
        id: Long,
        expectedVersion: Long,
        newVersion: Int,
        config: PublishConfigView,
        actor: String,
        now: OffsetDateTime,
    ): Boolean =
        FormDefTable.update({
            (FormDefTable.id eq id) and
                (FormDefTable.versionNo eq expectedVersion) and
                (FormDefTable.status neq FormStatus.DISABLED.name)
        }) {
            it[status] = FormStatus.PUBLISHED.name
            it[currentVersion] = newVersion
            it[publishConfig] = config
            it[versionNo] = expectedVersion + 1
            it.stampUpdated(FormDefTable, actor, now)
        } > 0

    /** 启停状态迁移（disable/enable；前置状态判定在 core 状态机，CAS 兜底并发） */
    fun updateStatus(
        id: Long,
        expectedVersion: Long,
        target: FormStatus,
        actor: String,
        now: OffsetDateTime,
    ): Boolean =
        FormDefTable.update({
            (FormDefTable.id eq id) and (FormDefTable.versionNo eq expectedVersion)
        }) {
            it[status] = target.name
            it[versionNo] = expectedVersion + 1
            it.stampUpdated(FormDefTable, actor, now)
        } > 0

    /** 草稿废弃 = 逻辑删除 + 清绑定（version 推进；仅 DRAFT，前置判定在 core） */
    fun markDeleted(
        id: Long,
        expectedVersion: Long,
        actor: String,
        now: OffsetDateTime,
    ): Boolean =
        FormDefTable.update({
            (FormDefTable.id eq id) and (FormDefTable.versionNo eq expectedVersion)
        }) {
            it[deleted] = true
            it[woTypeCode] = null
            it[versionNo] = expectedVersion + 1
            it.stampUpdated(FormDefTable, actor, now)
        } > 0

    /** 供 IT 清场（生产面无批量删除） */
    fun deleteAllForTest(formKeys: Collection<String>) {
        if (formKeys.isEmpty()) return
        FormDefTable.deleteWhere { FormDefTable.formKey inList formKeys }
    }
}

private fun combine(ops: List<Op<Boolean>>): Op<Boolean> =
    when (ops.size) {
        0 -> Op.TRUE
        else -> ops.reduce { acc, op -> acc and op }
    }
