package dev.yidafu.kortex.design.modeling.form.core.flowform

import dev.yidafu.kortex.common.actor.ActorContext
import dev.yidafu.kortex.common.api.ErrorCodes
import dev.yidafu.kortex.common.api.FieldIssue
import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.common.api.audit.AuditEntry
import dev.yidafu.kortex.common.api.audit.AuditRecorder
import dev.yidafu.kortex.design.api.model.PgColumnType
import dev.yidafu.kortex.design.api.model.TableGroupSave
import dev.yidafu.kortex.design.api.model.TableGroupSaveTablesInner
import dev.yidafu.kortex.design.api.model.TableStatus
import dev.yidafu.kortex.design.modeling.form.core.port.TableRegistryReadPort
import dev.yidafu.kortex.design.modeling.form.core.requireCas
import dev.yidafu.kortex.design.modeling.form.domain.repository.FormTableGroupRepository
import dev.yidafu.kortex.design.modeling.form.domain.table.FormTableGroupRow
import dev.yidafu.kortex.design.modeling.form.domain.table.TableGroupRole
import dev.yidafu.kortex.design.modeling.table.core.CompatMatrix
import dev.yidafu.kortex.design.modeling.table.core.TableErrorCodes
import dev.yidafu.kortex.design.modeling.table.domain.table.TableRegistryRow
import java.time.OffsetDateTime
import java.time.ZoneOffset
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.springframework.stereotype.Component
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

/*
 * 表组草稿写服务（R15-2 A 交付——表组与表关系 + 2026-11-14 用户裁定②「一表一次四类全独占」，
 * 裁定②覆盖的 MANAGED/ASSOC 共享豁免表述：任何角色，首次发布均把 kx_table_registry.
 * owner_form_key CAS 锁入本 form_key；已被他族锁定（非空且 ≠ 本 form）的表四类一律禁选/禁发布 42249。
 * 保存期 = 硬闸校验（owner 非空且非本 form 即拒），锁定写入 = 字段绑定写面先占声明（FieldBindingService）
 * + 联合发布事务 CAS 定案（TableGroupOwnerLocker——本服务生成的绑定行不占锁，见该器头注）。
 *
 * 全量替换 + CAS：version_no = 表组草稿行集体乐观锁（契约 TableGroupSave.versionNo；失配 40902）；
 * 保存成功后自动生成块目录草稿初始值（幂等——FlowFormBlockGeneration）。
 * 状态闸：可停用/草稿表单均可改表组（发布后角色不可原地改由 R15-4 发布面承接——本批不设状态机前置）。
 */

/** 表组草稿写缝（单测替换缝——仓为 final 类；适配器委托 FormTableGroupRepository） */
interface TableGroupDraftStore {
    fun listByFormKey(formKey: String): List<FormTableGroupRow>

    fun bumpVersion(
        formKey: String,
        expected: Long,
    ): Boolean

    fun deleteByFormKey(formKey: String)

    @Suppress("LongParameterList") // 写缝签名 = 仓业务键平铺 + 审计双尾参（FormTableGroupRepository.insert 同款口径）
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
    )
}

@Component
class TableGroupDraftStoreAdapter(
    private val repo: FormTableGroupRepository,
) : TableGroupDraftStore {
    override fun listByFormKey(formKey: String): List<FormTableGroupRow> = repo.listByFormKey(formKey)

    override fun bumpVersion(
        formKey: String,
        expected: Long,
    ): Boolean = repo.bumpVersion(formKey, expected)

    override fun deleteByFormKey(formKey: String) = repo.deleteByFormKey(formKey)

    override fun insert(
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
    ) {
        repo.insert(formKey, tableName, role, parentTableName, joinColumn, displayName, sortNo, versionNo, actor, now)
    }
}

@Service
class TableGroupService(
    private val assets: FlowFormAssetSource,
    private val tableRegistry: TableRegistryReadPort,
    private val draftStore: TableGroupDraftStore,
    private val blockGeneration: FlowFormBlockGeneration,
    private val audit: AuditRecorder,
) {
    /** 表组全量替换保存（40439/40423/40902/42201/42249；返回保存后投影——含注册中心现状富化） */
    @Transactional
    fun save(
        formKey: String,
        save: TableGroupSave,
    ): List<GroupEntryProjection> {
        requireFlowForm(assets, formKey)
        val actor = ActorContext.require().username
        val now = OffsetDateTime.now(ZoneOffset.UTC)

        val entries = tableRegistry.entriesOf(save.tables.map { it.tableName }.distinct()).associateBy { it.tableName }
        val issues = shapeIssues(save.tables, entries)
        if (issues.isNotEmpty()) {
            throw KortexException(ErrorCodes.VALIDATION_FAILED, "表组保存校验未通过（${issues.size} 项）", issues)
        }
        // 一表一次保存期硬闸（裁定②四类全独占——owner 非空且非本 form 即拒，角色不限）
        entries.values
            .firstOrNull { it.ownerFormKey != null && it.ownerFormKey != formKey }
            ?.let {
                throw KortexException(
                    TableErrorCodes.TABLE_OWNER_LOCKED,
                    "表已被表单 ${it.ownerFormKey} 占用（一表一次四类全独占，2026-11-14 用户裁定②）：${it.tableName}",
                )
            }

        // CAS：表组行集体 version_no（空表组基线 0——首存携带非 0 版本同判失配）
        val existing = draftStore.listByFormKey(formKey)
        val expected = existing.firstOrNull()?.versionNo ?: 0L
        if (save.versionNo != expected) {
            throw KortexException(ErrorCodes.VERSION_CONFLICT, "表组已被并发修改，请刷新后重试（version=$expected）")
        }
        if (existing.isNotEmpty()) {
            requireCas(
                draftStore.bumpVersion(formKey, expected),
                ErrorCodes.VERSION_CONFLICT,
                "表组已被并发修改，请刷新后重试（version=$expected）",
            )
        }
        draftStore.deleteByFormKey(formKey)
        val nextVersion = save.versionNo + 1
        save.tables.forEachIndexed { index, cmd ->
            draftStore.insert(
                formKey,
                cmd.tableName,
                TableGroupRole.valueOf(cmd.role),
                cmd.parentTableName,
                cmd.joinColumn,
                cmd.displayName,
                cmd.sortNo ?: index, // sortNo 缺省 = 载荷序（契约 optional）
                nextVersion,
                actor,
                now,
            )
        }
        val savedRows = draftStore.listByFormKey(formKey)
        blockGeneration.generateIfAbsent(formKey, savedRows, entries, actor, now)
        audit.record(
            AuditEntry(
                "FORM_TABLE_GROUP_SAVE",
                formKey,
                actor,
                buildJsonObject {
                    put("tables", savedRows.size)
                    put("version", nextVersion)
                },
            ),
        )
        return projectGroupEntries(savedRows, tableRegistry)
    }

    /** 形态聚检（角色封闭集/重复/MAIN 恰 1/SUB 关系声明/层级 ≤2/表 ACTIVE/平台拒入——42201 聚合） */
    private fun shapeIssues(
        tables: List<TableGroupSaveTablesInner>,
        entries: Map<String, TableRegistryRow>,
    ): List<FieldIssue> {
        for (name in tables.map { it.tableName }.distinct()) {
            if (name !in entries) {
                throw KortexException(TableErrorCodes.TABLE_NOT_FOUND, "表不存在（注册中心查无此行）：$name")
            }
        }
        val issues = mutableListOf<FieldIssue>()
        val roleByName =
            tables.associate { cmd ->
                cmd.tableName to TableGroupRole.entries.firstOrNull { role -> role.name == cmd.role }
            }
        for ((name, role) in roleByName) {
            if (role == null) issues += FieldIssue(name, "角色非法（MAIN/SUB/MANAGED/ASSOC 封闭集）")
        }
        val seen = HashSet<String>()
        for (cmd in tables) {
            if (!seen.add(cmd.tableName)) issues += FieldIssue(cmd.tableName, "同一表单内重复表：${cmd.tableName}")
        }
        val mainCount = roleByName.values.count { it == TableGroupRole.MAIN }
        when {
            mainCount == 0 -> issues += FieldIssue("tables", "表组未指定主表（MAIN 恰 1）")
            mainCount > 1 -> issues += FieldIssue("tables", "主表多于一张（MAIN 恰 1，当前 $mainCount）")
        }
        for (cmd in tables) {
            val entry = entries.getValue(cmd.tableName)
            if (entry.platform) {
                issues += FieldIssue(cmd.tableName, "平台资产表不可入表组（ORDER 主表恒为 $ORDER_TABLE）：${cmd.tableName}")
            }
            if (entry.status != TableStatus.ACTIVE) {
                issues += FieldIssue(cmd.tableName, "表非 ACTIVE（当前 ${entry.status}）不可选入表组：${cmd.tableName}")
            }
            if (roleByName[cmd.tableName] != TableGroupRole.SUB) continue
            val parent = cmd.parentTableName
            val join = cmd.joinColumn
            when {
                parent.isNullOrBlank() || join.isNullOrBlank() -> {
                    issues += FieldIssue(cmd.tableName, "子表必须声明父表与 join 列：${cmd.tableName}")
                }

                parent !in roleByName -> {
                    issues += FieldIssue(cmd.tableName, "子表父表不在本次提交的表组内：${cmd.tableName} → $parent")
                }

                roleByName[parent] != TableGroupRole.MAIN -> {
                    issues += FieldIssue(cmd.tableName, "层级超上限（D40 两层——子表父级必须为 MAIN）：${cmd.tableName} → $parent")
                }

                else -> {
                    joinIssues(cmd.tableName, parent, join, entries, issues)
                }
            }
        }
        return issues
    }

    /** join 列校验（子表存在列 + 类型与父表 business_key 相容——相容矩阵唯一出处 modeling.table） */
    private fun joinIssues(
        childTable: String,
        parentTable: String,
        joinColumn: String,
        entries: Map<String, TableRegistryRow>,
        issues: MutableList<FieldIssue>,
    ) {
        val child = entries.getValue(childTable)
        val parent = entries.getValue(parentTable)
        val column = child.structureDef.columnOf(joinColumn)
        if (column == null) {
            issues += FieldIssue(childTable, "join 列不存在（子表结构）：$childTable.$joinColumn")
            return
        }
        // business_key = 系统列语义恒 varchar(64)（结构缺声明亦按系统列缺省参与相容判定）
        val businessKeyType =
            parent.structureDef
                .columnOf("business_key")
                ?.spec()
                ?.columnType
        val anchor = ColumnDataTypeMap.dataTypeOf(businessKeyType ?: PgColumnType.VARCHAR)
        if (!CompatMatrix.isCompatible(anchor, column.spec().columnType)) {
            issues +=
                FieldIssue(
                    childTable,
                    "join 列类型与父表 business_key 不相容：$childTable.$joinColumn（${column.spec().columnType}）",
                )
        }
    }
}
