package dev.yidafu.kortex.common.json

import kotlinx.serialization.json.JsonElement

/**
 * JSONB 列值载体（kotlinx 口径，对位原仓 JsonNodeCarrier）：Exposed jsonb 列的
 * serialize/deserialize 双函数单源，编解码统一走 KJson 单例（ignoreUnknownKeys 语义同源）。
 */
object JsonElementCarrier {
    fun serialize(value: JsonElement): String = KJson.default.encodeToString(JsonElement.serializer(), value)

    fun deserialize(raw: String): JsonElement = KJson.default.parseToJsonElement(raw)
}
