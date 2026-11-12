package dev.yidafu.kortex.design.modeling.table.infra.seed

import dev.yidafu.kortex.design.api.model.PgColumnType
import dev.yidafu.kortex.design.api.model.TableRole
import dev.yidafu.kortex.design.modeling.table.domain.table.ColumnDef
import dev.yidafu.kortex.design.modeling.table.domain.table.IndexDef
import dev.yidafu.kortex.design.modeling.table.domain.table.TableStructure

/*
 * 预置登记表目录（§4.10.4 定案⑥）：
 * ① kx_work_order——ORDER 表组根（平台资产，只读登记展示、不可绑定、结构随平台迁移通道）；
 * ② wo_alarm_record——60100 一网统管告警扩展表示例（绑定编辑器/发布冒烟的常备可选表）。
 * 幂等预置：TableRegistryService.ensureSeeded 启动时按表名缺则插。
 */

data class TableSeed(
    val tableName: String,
    val displayName: String,
    val role: TableRole,
    val platform: Boolean,
    val structure: TableStructure,
)

object TableSeedCatalog {
    val seeds: List<TableSeed> =
        listOf(
            TableSeed(
                tableName = "kx_work_order",
                displayName = "工单主表",
                role = TableRole.MAIN,
                platform = true,
                structure = TableStructure(columns = emptyList(), indexes = emptyList()),
            ),
            TableSeed(
                tableName = "wo_alarm_record",
                displayName = "告警扩展记录",
                role = TableRole.MAIN,
                platform = false,
                structure =
                    TableStructure(
                        columns =
                            listOf(
                                ColumnDef("business_key", PgColumnType.VARCHAR, length = 64, nullable = false, comment = "业务号"),
                                ColumnDef("alarm_source", PgColumnType.VARCHAR, length = 64, nullable = false, comment = "告警源系统"),
                                ColumnDef("alarm_level", PgColumnType.VARCHAR, length = 32, nullable = false, comment = "告警等级"),
                                ColumnDef("alarm_time", PgColumnType.TIMESTAMPTZ, nullable = false, comment = "告警时间"),
                                ColumnDef("device_no", PgColumnType.VARCHAR, length = 64, nullable = false, comment = "设备编号"),
                                ColumnDef("occur_count", PgColumnType.INT, nullable = true, comment = "风暴合并条数"),
                                ColumnDef("raw_payload", PgColumnType.JSONB, nullable = true, comment = "原始告警报文"),
                                ColumnDef("handled_at", PgColumnType.TIMESTAMPTZ, nullable = true, comment = "处置完成时间"),
                            ),
                        indexes =
                            listOf(
                                IndexDef("uk_alarm_business_key", unique = true, columns = listOf("business_key")),
                                IndexDef("idx_alarm_time", unique = false, columns = listOf("alarm_time")),
                                IndexDef("idx_alarm_device", unique = false, columns = listOf("device_no", "alarm_time")),
                            ),
                    ),
            ),
        )
}
