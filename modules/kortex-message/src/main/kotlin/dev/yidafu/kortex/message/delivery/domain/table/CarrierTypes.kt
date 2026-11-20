package dev.yidafu.kortex.message.delivery.domain.table

import dev.yidafu.kortex.common.json.KJson
import kotlinx.datetime.Instant
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer

/*
 * 投递子域 JSONB 载体（消息通知域核心设计 §2.3.1 节尾清单——MergedEventsCarrier 收编本子域
 * domain/table，同表单域定式；编解码统一走 KJson 单例）。结构坏行（SQL 漂移写入的非法 jsonb）
 * 解码抛 SerializationException——投递正文拼接降级原文不阻断投递（§2.5.4 清单解析失败降级）。
 */

/** 合并清单摘要行（{eventId, occurredAt, summary=渲染标题}，§2.5.10④；[0] = 主事件） */
@Serializable
data class MergedEventSummary(
    val eventId: String,
    /** 发生时刻（ISO-8601 UTC 瞬时——清单展示 `· MM-dd HH:mm 摘要` 取值源） */
    val occurredAt: Instant,
    val summary: String,
)

object MergedEventsCarrier {
    private val serializer = ListSerializer(MergedEventSummary.serializer())

    fun serialize(value: List<MergedEventSummary>): String = KJson.default.encodeToString(serializer, value)

    fun deserialize(raw: String): List<MergedEventSummary> = KJson.default.decodeFromString(serializer, raw)
}
