package dev.yidafu.kortex.runtime.formdata.infra.gateway

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/*
 * 边驱动文档树组装（§4.3-23 三分之三；M07 §12.4 readTree 语义的 K2 两层形态）：
 * 主字段 ← 主表行（按 business_key 单行）按字段→列反向投影；子表容器 ← 子表行集。
 * 根恒 JSON 对象（§4.5）；businessKey 无业务表行 → 主段空对象（主表行缺失不 404——
 * 详情读主表投影恒有，表单数据段随行存在性）。
 */
object DocumentTreeAssembler {
    fun assemble(
        schema: TableGroupSchema,
        gateway: DynamicTableGateway,
        businessKey: String,
    ): JsonObject {
        val main =
            buildJsonObject {
                schema.mainTables.forEach { table ->
                    val member = schema.memberOf(table) ?: return@forEach
                    if (!member.hasBusinessKeyColumn) return@forEach
                    gateway.queryRows(member, businessKey, emptyList(), emptyList(), 1).firstOrNull()?.let { (_, cells) ->
                        cells.forEach { (column, value) ->
                            val field =
                                schema.fieldColumns.entries
                                    .firstOrNull { it.value == table to column }
                                    ?.key
                            if (field != null && schema.mainFieldKeys.contains(field)) put(field, value)
                        }
                    }
                }
            }
        val subtables =
            schema.subtableOf.entries.fold(main) { acc, (container, table) ->
                val member = schema.memberOf(table) ?: return@fold acc
                if (!member.hasBusinessKeyColumn) return@fold acc
                val children = schema.subtableChildren[container].orEmpty()
                val rows =
                    gateway.queryRows(member, businessKey, emptyList(), emptyList(), 200).map { (rowId, cells) ->
                        buildJsonObject {
                            put("\$rowId", kotlinx.serialization.json.JsonPrimitive(rowId))
                            cells.forEach { (column, value) ->
                                val field = children.firstOrNull { c -> schema.fieldColumns[c] == table to column }
                                if (field != null) put(field, value)
                            }
                        }
                    }
                JsonObject(acc + (container to JsonArray(rows)))
            }
        return subtables
    }
}
