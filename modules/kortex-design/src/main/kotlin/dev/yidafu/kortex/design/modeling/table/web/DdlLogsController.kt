package dev.yidafu.kortex.design.modeling.table.web

import dev.yidafu.kortex.design.api.model.DdlLogPage
import dev.yidafu.kortex.design.api.rest.DdlLogsApi
import dev.yidafu.kortex.design.modeling.table.core.SchemaPlanService
import dev.yidafu.kortex.design.modeling.table.web.mapper.ddlLogPage
import dev.yidafu.kortex.design.modeling.table.web.mapper.toWire
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.RestController

/** /ddl-change-logs 族（台账只读流水；只追加面无写端点——落账在 S2 生成与 S4 执行内联完成） */
@RestController
class DdlLogsController(
    private val planService: SchemaPlanService,
) : DdlLogsApi {
    override fun listDdlChangeLogs(
        page: Int,
        size: Int,
        tableName: String?,
        result: String?,
    ): ResponseEntity<DdlLogPage> {
        val (rows, total) = planService.listLogs(page, size, tableName, result)
        return ResponseEntity.ok(ddlLogPage(rows.map { it.toWire() }, page, size, total))
    }
}
