package dev.yidafu.kortex.runtime.formdata.infra.gateway

import dev.yidafu.kortex.runtime.api.BusinessDataWritePort
import dev.yidafu.kortex.runtime.api.NormalizedSubmitSet
import dev.yidafu.kortex.runtime.api.PortRow
import dev.yidafu.kortex.runtime.api.PortRowCondition
import dev.yidafu.kortex.runtime.api.PortRowSort
import dev.yidafu.kortex.runtime.api.PublishedSnapshot
import java.time.OffsetDateTime
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.springframework.stereotype.Component

/*
 * BusinessDataWritePort 实现（§4.3-22 落库唯一底座）：组装 TableGroupSchema + DynamicTableGateway；
 * 事务随调用方编排事务（JdbcTemplate 经线程绑定连接加入 Spring 事务——不自开事务）；全部写产
 * 列级 diff → 审计壳（FormDataChangeRecorder 同管道）。默认级联（cascadeDefault / writeCascade）
 * 与 Port 行原语同底座——两通道同口径。
 */

@Component
class GatewayBusinessDataWritePort(
    private val schemaLoader: TableGroupSchemaLoader,
    private val gateway: DynamicTableGateway,
    private val changeRecorder: FormDataChangeRecorder,
) {
    /** 单据级 Port 装配（编排事务内一次装载，快照钉版；提交/接管共用） */
    fun forSnapshot(
        snapshot: PublishedSnapshot,
        businessKey: String,
        now: OffsetDateTime,
    ): PortImpl = PortImpl(schemaLoader.load(snapshot), businessKey, now)

    inner class PortImpl(
        private val schema: TableGroupSchema,
        private val businessKey: String,
        private val now: OffsetDateTime,
    ) : BusinessDataWritePort {
        override fun readTree(businessKey: String): JsonObject = DocumentTreeAssembler.assemble(schema, gateway, this.businessKey)

        override fun queryRows(
            table: String,
            conditions: List<PortRowCondition>,
            sorts: List<PortRowSort>,
            limit: Int,
        ): List<PortRow> =
            gateway
                .queryRows(
                    schema = schema.requireMember(table),
                    businessKey = businessKey,
                    conditions = conditions.map { Triple(it.column, it.op.name, it.values) },
                    sorts = sorts.map { it.column to it.descending },
                    limit = limit.coerceIn(1, BusinessDataWritePort.MAX_QUERY_LIMIT),
                ).map { (id, cells) -> PortRow(id, cells) }

        override fun insertRow(
            table: String,
            cells: JsonObject,
        ): Long {
            val (id, diffs) = gateway.insertRow(schema.requireMember(table), businessKey, cells)
            changeRecorder.record(diffs, businessKey, now)
            return id
        }

        override fun updateRow(
            table: String,
            rowId: Long,
            cells: JsonObject,
            expectedVersionNo: Long?,
        ) {
            val diffs = gateway.updateRow(schema.requireMember(table), businessKey, rowId, cells, expectedVersionNo)
            changeRecorder.record(diffs, businessKey, now)
        }

        override fun deleteRow(
            table: String,
            rowId: Long,
        ) {
            val diffs = gateway.deleteRow(schema.requireMember(table), businessKey, rowId)
            changeRecorder.record(diffs, businessKey, now)
        }

        /** 混合委托回默认级联（与未声明接管的默认级联完全一致——D40 让位语义） */
        override fun cascadeDefault(writeSet: NormalizedSubmitSet) {
            changeRecorder.record(cascade(writeSet), businessKey, now)
        }

        /** 默认级联本体（提交集路径 + 管控列闸 + diff 审计——Null Object 通道同一实现，§4.3-27） */
        fun cascade(writeSet: NormalizedSubmitSet): List<ColumnDiff> {
            val diffs = mutableListOf<ColumnDiff>()
            // 主表：按表分组 upsert 单主行（主行按 business_key 单行语义）
            writeSet.mainWrites.groupBy { it.table }.forEach { (table, writes) ->
                val member = schema.requireMember(table)
                val cells = buildJsonObject { writes.forEach { w -> put(w.column, w.value) } }
                val existingId = gateway.findMainRowId(member, businessKey)
                diffs +=
                    if (existingId == null) {
                        gateway.insertRow(member, businessKey, cells).second
                    } else {
                        gateway.updateRow(member, businessKey, existingId, cells, null)
                    }
            }
            // 子表：行 upsert（rowId null = 新增）+ 行删除
            writeSet.subWrites.forEach { sub ->
                val member = schema.requireMember(sub.table)
                sub.upserts.forEach { upsert ->
                    val existingRowId = upsert.rowId
                    diffs +=
                        if (existingRowId == null) {
                            gateway.insertRow(member, businessKey, upsert.cells).second
                        } else {
                            gateway.updateRow(member, businessKey, existingRowId, upsert.cells, null)
                        }
                }
                sub.deletes.forEach { rowId -> diffs += gateway.deleteRow(member, businessKey, rowId) }
            }
            return diffs
        }
    }
}
