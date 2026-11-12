package dev.yidafu.kortex.dispatch.config.domain.table

import dev.yidafu.kortex.common.json.KJson
import dev.yidafu.kortex.dispatch.api.ConditionNode
import dev.yidafu.kortex.dispatch.api.RunIf
import dev.yidafu.kortex.dispatch.api.StepOp
import dev.yidafu.kortex.dispatch.api.VarDecl
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/*
 * 规则侧 JSONB 载体（分派域核心设计 §2.3.7；kotlinx @Serializable 强类型——禁 String/Map 裸承载）：
 * op/runIf 写侧恒显式落盘，读侧宽容解析（缺省 REPLACE / ALWAYS——原仓存量行口径，绿地宽容保留）。
 */

/** 有序分派步骤（steps_json 数组元素；config = 真自由载荷 JsonObject，D48 ① 豁免清单） */
@Serializable
data class DispatchStep(
    val dispatcher: String,
    val config: JsonObject? = null,
    val op: StepOp,
    val runIf: RunIf = RunIf.ALWAYS,
)

/** steps_json 载体（List<DispatchStep>；jsonb 列绑定边界序列化） */
object DispatchStepsCarrier {
    fun decode(json: String?): List<DispatchStep> =
        if (json.isNullOrBlank()) {
            emptyList()
        } else {
            KJson.default.decodeFromString(ListSerializer(DispatchStep.serializer()), json)
        }

    fun encode(steps: List<DispatchStep>): String = KJson.default.encodeToString(ListSerializer(DispatchStep.serializer()), steps)
}

/** input_vars_json 载体（List<VarDecl>——api 手写契约单源；发布校验必填项类型/说明齐备消费） */
object InputVarsCarrier {
    fun decode(json: String?): List<VarDecl> =
        if (json.isNullOrBlank()) {
            emptyList()
        } else {
            KJson.default.decodeFromString(ListSerializer(VarDecl.serializer()), json)
        }

    fun encode(vars: List<VarDecl>): String = KJson.default.encodeToString(ListSerializer(VarDecl.serializer()), vars)
}

/** condition_json 载体（ConditionNode 密封族——api 手写契约单源贯穿 wire→领域→jsonb） */
object ConditionNodeCarrier {
    fun decode(json: String?): ConditionNode? =
        json?.takeIf { it.isNotBlank() }?.let { KJson.default.decodeFromString(ConditionNode.serializer(), it) }

    fun encode(node: ConditionNode?): String? = node?.let { KJson.default.encodeToString(ConditionNode.serializer(), it) }
}

/** 通用 String 列表载体（geo_list_keys_json / allowed_region_types_json / final_assignees_json） */
object StringListCarrier {
    fun decode(json: String?): List<String>? =
        json?.takeIf { it.isNotBlank() }?.let { carrier ->
            KJson.default.decodeFromString(ListSerializer(String.serializer()), carrier)
        }

    fun encode(values: List<String>?): String? = values?.let { KJson.default.encodeToString(ListSerializer(String.serializer()), it) }
}

/** 就地取值助手：JsonObject 数组字段 → List<String>（脏键防御——非字符串元素跳过，Q-02-01 口径） */
fun JsonObject.stringList(varName: String): List<String> {
    val arr = this[varName] as? JsonArray ?: return emptyList()
    return arr.mapNotNull { item -> (item as? JsonPrimitive)?.takeIf { it.isString }?.content }
}

/** 就地取值助手：JsonObject 字符串字段（camel/snake 双形态键由调用面归一后取值） */
fun JsonObject.string(varName: String): String? = (this[varName] as? JsonPrimitive)?.takeIf { it.isString }?.content
