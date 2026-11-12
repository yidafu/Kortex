package dev.yidafu.kortex.design.modeling.table.core

import dev.yidafu.kortex.common.actor.ActorContext
import dev.yidafu.kortex.common.api.ErrorCodes
import dev.yidafu.kortex.common.api.FieldIssue
import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.design.api.model.DriftStatus
import dev.yidafu.kortex.design.api.model.TableRole
import dev.yidafu.kortex.design.api.model.TableStatus
import dev.yidafu.kortex.design.modeling.table.domain.repository.SchemaPlanRepository
import dev.yidafu.kortex.design.modeling.table.domain.repository.TableRegistryRepository
import dev.yidafu.kortex.design.modeling.table.domain.table.TableRegistryRow
import dev.yidafu.kortex.design.modeling.table.domain.table.TableStructure
import java.time.OffsetDateTime
import java.time.ZoneOffset
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

/*
 * S1 表建模服务（四步工作流第一步；表单域 §4.10.1 ①/§4.10.4 定案⑤）：
 * 表/列/索引建模定义的草稿编辑与演进白名单即时校验（保存即拒，不入方案）。
 * 约束作用于已执行结构，草稿期自由编辑——DRAFT 表仅基础结构校验，ACTIVE 表叠加白名单校验。
 */

@Service
class TableModelService(
    private val registryRepo: TableRegistryRepository,
    private val planRepo: SchemaPlanRepository,
) {
    data class CreateCmd(
        val tableName: String,
        val displayName: String?,
        val role: TableRole,
        val structure: TableStructure,
    )

    data class UpdateCmd(
        val displayName: String?,
        val structure: TableStructure,
        val expectedVersion: Long,
    )

    @Transactional
    fun createTable(cmd: CreateCmd): TableRegistryRow {
        val actor = ActorContext.require().username
        val now = OffsetDateTime.now(ZoneOffset.UTC)
        TableValidator.validateTableName(cmd.tableName)
        TableValidator.validateStructure(cmd.structure)
        registryRepo.findByName(cmd.tableName)?.let {
            throw KortexException(TableErrorCodes.TABLE_NAME_EXISTS, "表已存在：${cmd.tableName}")
        }
        val id = registryRepo.insert(cmd.tableName, cmd.displayName, cmd.role, cmd.structure, actor, now)
        return java.util.Objects.requireNonNull<TableRegistryRow>(registryRepo.findById(id))
    }

    @Transactional(readOnly = true)
    fun getTable(tableName: String): TableRegistryRow = requireRow(tableName)

    @Transactional
    fun updateTable(
        tableName: String,
        cmd: UpdateCmd,
    ): TableRegistryRow {
        val actor = ActorContext.require().username
        val now = OffsetDateTime.now(ZoneOffset.UTC)
        val row = requireRow(tableName)
        if (row.platform) {
            throw KortexException(TableErrorCodes.TABLE_STATE_CONFLICT, "平台资产表只读：$tableName")
        }
        TableValidator.validateStructure(cmd.structure)
        // 演进白名单（ACTIVE 表相对已执行结构；DRAFT 自由编辑）
        val evolutionIssues =
            StructureDiffer.validateEvolution(
                executed = if (row.status == TableStatus.ACTIVE) row.structureDef else null,
                next = cmd.structure,
            )
        if (evolutionIssues.isNotEmpty()) {
            throw KortexException(
                TableErrorCodes.TABLE_CHANGE_NOT_ALLOWED,
                "白名单外结构变更（${evolutionIssues.size} 项）：列只增不删 · 不改名 · 类型仅无损放大",
                evolutionIssues.map { FieldIssue(it.first, it.second) },
            )
        }
        val updated =
            registryRepo.updateModeling(row.id, cmd.expectedVersion, cmd.displayName, cmd.structure, actor, now)
        if (!updated) {
            throw KortexException(ErrorCodes.VERSION_CONFLICT, "建模定义已被并发修改，请刷新后重试（version=${cmd.expectedVersion}）")
        }
        return java.util.Objects.requireNonNull<TableRegistryRow>(registryRepo.findById(row.id))
    }

    @Transactional
    fun deleteTable(tableName: String) {
        val row = requireRow(tableName)
        if (row.platform || row.status != TableStatus.DRAFT) {
            throw KortexException(TableErrorCodes.TABLE_STATE_CONFLICT, "仅草稿表可删除（当前 ${row.status}）")
        }
        registryRepo.deleteDraft(row.id)
    }

    /** 列表视图（附在审方案号——表量级低（30+ 业务表），逐表反查可接受） */
    data class TableListView(
        val row: TableRegistryRow,
        val pendingPlanNo: String?,
    )

    @Transactional(readOnly = true)
    fun listTables(
        page: Int,
        size: Int,
        status: TableStatus?,
        driftStatus: DriftStatus?,
        keyword: String?,
    ): Pair<List<TableListView>, Long> {
        val safePage = if (page < 1) 1 else page
        val safeSize = size.coerceIn(1, 200)
        val (rows, total) = registryRepo.list(safePage, safeSize, status, driftStatus, keyword)
        return rows.map { TableListView(it, planRepo.findActiveOf(it.tableName)?.planNo) } to total
    }

    fun requireRow(tableName: String): TableRegistryRow =
        registryRepo.findByName(tableName)
            ?: throw KortexException(TableErrorCodes.TABLE_NOT_FOUND, "表不存在：$tableName")
}
