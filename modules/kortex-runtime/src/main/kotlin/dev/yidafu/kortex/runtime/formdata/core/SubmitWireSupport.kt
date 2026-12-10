package dev.yidafu.kortex.runtime.formdata.core

import dev.yidafu.kortex.runtime.api.OrderRowSnapshot
import dev.yidafu.kortex.runtime.api.RowOpType
import dev.yidafu.kortex.runtime.api.RowOperationRequest
import dev.yidafu.kortex.runtime.api.SubmitFields
import dev.yidafu.kortex.runtime.api.SubmitPackage
import dev.yidafu.kortex.runtime.api.SubtablePayload
import dev.yidafu.kortex.runtime.formdata.domain.table.WorkOrderRow
import java.time.Instant as JavaInstant
import java.time.OffsetDateTime
import java.time.ZoneOffset
import kotlinx.datetime.Instant
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.longOrNull

/*
 * 提交线 wire 支撑单源（2026-12-06 重复代码收敛批——jscpd 簇①）：此前三件逐键双份——
 * ① payload 线格式解析（FormDataController.parsePayload ↔ OpenFormDataSubmitAdapter.parseOpenPayload，
 *    旧注释自称「两通道单源语义」实为两份实现）；
 * ② kotlinx Instant ⇄ OffsetDateTime 换算（controller/adapter 各持私有件）；
 * ③ WorkOrderRow → OrderRowSnapshot 投影（DocumentSubmitService.toSnapshot ↔ DocumentQueryService
 *    .toOrderSnapshot，两份已漂移：submit 版缺 handlerActor/poolKey——本批收敛补齐，接管脚本
 *    上下文 CTX_ORDER_ROW 随之补全 handler/pool 现值，属信息增量非破坏）。
 * 人工/机器两通道同一线格式、同一时间口径、同一单据投影——改此一处。
 */

/** payload 线格式解析（标准提交集 main/subtables/clearedKeys/rowOperations——FormDataSubmitRequest
 * 同名同形。形态不符段丢弃 = 空值语义，越界值交表单域校验管线权威拒绝，此处零校验零翻译）。 */
internal fun parseSubmitPayload(payload: JsonElement): SubmitPackage {
    val obj = payload as? JsonObject ?: return SubmitPackage()
    val main = obj["main"] as? JsonObject ?: JsonObject(emptyMap())
    val subtables =
        (obj["subtables"] as? JsonArray).orEmpty().mapNotNull { el ->
            val sub = el as? JsonObject ?: return@mapNotNull null
            SubtablePayload(
                key = (sub["key"] as? JsonPrimitive)?.content ?: return@mapNotNull null,
                rows = (sub["rows"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>(),
            )
        }
    val cleared = (obj["clearedKeys"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.content }
    val rowOps =
        (obj["rowOperations"] as? JsonArray).orEmpty().mapNotNull { el ->
            val op = el as? JsonObject ?: return@mapNotNull null
            val subtableKey = (op["subtableKey"] as? JsonPrimitive)?.content ?: return@mapNotNull null
            val opName = (op["op"] as? JsonPrimitive)?.content ?: return@mapNotNull null
            val rowIds = (op["rowIds"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.longOrNull }
            RowOperationRequest(subtableKey, RowOpType.valueOf(opName), rowIds)
        }
    return SubmitPackage(SubmitFields(main, subtables, cleared), rowOps)
}

// ------------------------------------------------------------ 时间载体换算（kotlinx Instant ⇄ OffsetDateTime——kotlinx-datetime 0.8 无互转扩展）

internal fun odtToInstant(o: OffsetDateTime?): Instant? = o?.let { Instant.fromEpochMilliseconds(it.toInstant().toEpochMilli()) }

internal fun instantToOdt(i: Instant?): OffsetDateTime? =
    i?.let { OffsetDateTime.ofInstant(JavaInstant.ofEpochMilli(it.toEpochMilliseconds()), ZoneOffset.UTC) }

internal fun odtOf(i: Instant): OffsetDateTime = instantToOdt(i) ?: OffsetDateTime.now()

/** 单据行 → wire 快照（提交/查询两通道单源；handlerActor/poolKey 全字段承载——见文件头收敛注记） */
internal fun WorkOrderRow.toOrderSnapshot(): OrderRowSnapshot =
    OrderRowSnapshot(
        id = id,
        businessKey = businessKey,
        formKey = formKey,
        formVersion = formVersion,
        woTypeCode = woTypeCode,
        woTypeSubCode = woTypeSubCode,
        deptCode = deptCode,
        deptName = deptName,
        status = status,
        title = title,
        startedBy = startedBy,
        startedByName = startedByName,
        priority = priority,
        docVersion = docVersion,
        versionNo = versionNo,
        longitude = longitude?.toDouble(),
        latitude = latitude?.toDouble(),
        coordSystem = coordSystem,
        handlerActor = handlerActor,
        poolKey = poolKey,
    )
