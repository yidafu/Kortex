package dev.yidafu.kortex.design.modeling.table.web

import dev.yidafu.kortex.design.api.model.CompatMatrix
import dev.yidafu.kortex.design.api.model.DriftReport
import dev.yidafu.kortex.design.api.model.DriftStatus
import dev.yidafu.kortex.design.api.model.TableCreate
import dev.yidafu.kortex.design.api.model.TableDef
import dev.yidafu.kortex.design.api.model.TableDefUpdate
import dev.yidafu.kortex.design.api.model.TableEntryPage
import dev.yidafu.kortex.design.api.model.TableStatus
import dev.yidafu.kortex.design.api.rest.TablesApi
import dev.yidafu.kortex.design.modeling.table.core.TableModelService
import dev.yidafu.kortex.design.modeling.table.core.TableRegistryService
import dev.yidafu.kortex.design.modeling.table.web.mapper.compatMatrixOf
import dev.yidafu.kortex.design.modeling.table.web.mapper.tableEntryPage
import dev.yidafu.kortex.design.modeling.table.web.mapper.toCmd
import dev.yidafu.kortex.design.modeling.table.web.mapper.toDef
import dev.yidafu.kortex.design.modeling.table.web.mapper.toEntry
import dev.yidafu.kortex.design.modeling.table.web.mapper.toWire
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.RestController

/** /tables 族（S1 表建模 + 注册中心读面；R6 表结构先行，表单域 §4.10.4 定案①） */
@RestController
class TablesController(
    private val modelService: TableModelService,
    private val registryService: TableRegistryService,
) : TablesApi {
    override fun listTables(
        page: Int,
        size: Int,
        status: TableStatus?,
        driftStatus: DriftStatus?,
        keyword: String?,
    ): ResponseEntity<TableEntryPage> {
        val (views, total) = modelService.listTables(page, size, status, driftStatus, keyword)
        val safeSize = size.coerceIn(1, 200)
        return ResponseEntity.ok(
            tableEntryPage(views.map { it.row.toEntry(it.pendingPlanNo) }, page, safeSize, total),
        )
    }

    override fun createTable(
        tableCreate: TableCreate,
        idempotencyKey: String?,
    ): ResponseEntity<TableDef> {
        val row = modelService.createTable(tableCreate.toCmd())
        return ResponseEntity.ok(row.toDef())
    }

    override fun getTable(tableName: String): ResponseEntity<TableDef> = ResponseEntity.ok(modelService.getTable(tableName).toDef())

    override fun updateTable(
        tableName: String,
        tableDefUpdate: TableDefUpdate,
        idempotencyKey: String?,
    ): ResponseEntity<TableDef> {
        val row = modelService.updateTable(tableName, tableDefUpdate.toCmd())
        return ResponseEntity.ok(row.toDef())
    }

    override fun deleteTable(tableName: String): ResponseEntity<Unit> {
        modelService.deleteTable(tableName)
        return ResponseEntity.ok(Unit)
    }

    override fun driftCheckTable(tableName: String): ResponseEntity<DriftReport> {
        val report = registryService.driftCheck(tableName)
        val driftStatus =
            if (report.differences.isEmpty()) DriftStatus.CONSISTENT else DriftStatus.DRIFT_DETECTED
        return ResponseEntity.ok(report.toWire(tableName, driftStatus))
    }

    override fun getCompatMatrix(): ResponseEntity<CompatMatrix> = ResponseEntity.ok(compatMatrixOf())
}
