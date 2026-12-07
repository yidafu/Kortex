package dev.yidafu.kortex.design.api

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement

/** 必传的 spec 以 JsonNull 表示显式清除，与缺键区分。 */
@Serializable
data class WorkOrderDispatchRequest(
    val versionNo: Long,
    val spec: JsonElement,
)

/** spec 为 JsonNull 时也必须输出该字段。 */
@Serializable
data class WorkOrderDispatchResponse(
    val versionNo: Long,
    val spec: JsonElement,
)
