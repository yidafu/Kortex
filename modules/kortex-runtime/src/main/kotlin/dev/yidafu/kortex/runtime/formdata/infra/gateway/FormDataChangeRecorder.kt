package dev.yidafu.kortex.runtime.formdata.infra.gateway

import dev.yidafu.kortex.common.db.table.FormDataChangeTable
import java.time.OffsetDateTime
import org.jetbrains.exposed.v1.jdbc.insert
import org.springframework.stereotype.Component

/*
 * 审计壳记录器（§4.6 平台壳：列级前后值 diff → kx_form_data_change——与默认通道同管道同口径）。
 * 平台表无 create_by 列（V3 表定义），操作人经 outbox 事件与迁移日志承载；changeType =
 * INSERT/UPDATE/DELETE；masked 位随掩码策略接通（E14 mask 规则批），本批恒 false。
 */

@Component
class FormDataChangeRecorder {
    fun record(
        diffs: List<ColumnDiff>,
        businessKey: String,
        now: OffsetDateTime,
    ) {
        diffs.forEach { diff ->
            FormDataChangeTable.insert {
                it[FormDataChangeTable.businessKey] = businessKey
                it[FormDataChangeTable.dataTable] = diff.table
                it[FormDataChangeTable.rowKey] = diff.rowKey.toString()
                it[FormDataChangeTable.parentRowKey] = null
                it[FormDataChangeTable.columnName] = diff.column
                it[FormDataChangeTable.changeType] =
                    if (diff.before == null) {
                        "INSERT"
                    } else if (diff.after == null) {
                        "DELETE"
                    } else {
                        "UPDATE"
                    }
                it[FormDataChangeTable.beforeValue] = diff.before
                it[FormDataChangeTable.afterValue] = diff.after
                it[FormDataChangeTable.masked] = false
                it[FormDataChangeTable.createTime] = now
            }
        }
    }

    companion object {
        /** 主记录切换标记值（rowKey 列语义锚——§4.3-22） */
        const val MAIN_ROW_MARKER = -1L
    }
}
