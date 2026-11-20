package dev.yidafu.kortex.message.rule.domain.table

import dev.yidafu.kortex.common.json.KJson
import dev.yidafu.kortex.message.api.RecipientRuleDef
import kotlinx.serialization.builtins.ListSerializer

/*
 * 规则子域 JSONB 载体（消息通知域核心设计 §2.3.1 节尾清单——RecipientRulesCarrier 收编本子域
 * domain/table，同表单域定式；编解码统一走 KJson 单例）。结构坏行（SQL 漂移写入的非法 jsonb）
 * 解码抛 SerializationException——匹配缓存坏行容错装载跳行 + WARN（§2.5.1 加固语义）。
 */
object RecipientRulesCarrier {
    private val serializer = ListSerializer(RecipientRuleDef.serializer())

    fun serialize(value: List<RecipientRuleDef>): String = KJson.default.encodeToString(serializer, value)

    fun deserialize(raw: String): List<RecipientRuleDef> = KJson.default.decodeFromString(serializer, raw)
}
