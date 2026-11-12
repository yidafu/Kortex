package dev.yidafu.kortex.dispatch.dispatcher.core

import dev.yidafu.kortex.dispatch.api.AtomicDispatcher
import dev.yidafu.kortex.dispatch.api.DispatchStepContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull

/*
 * 分派器共享基元：config 双通道取参（分派域核心设计 §2.4.3 共享基元表——承原仓
 * AbstractAtomicDispatcher.kt:79-103）：config 直配优先（camel/snake 双形态键）→
 * 投影同名变量回落；PERSON 兼容别名 target_username（D34 seed 投影名）。
 * SPI 面零集合代数——实现只管产 S，acc = op(acc, S) 全在管道 executeStepPipe（§2.4.7）。
 */

/** camelCase → snake_case 归一（config 键双形态比对面） */
internal fun String.toSnakeCase(): String = replace(Regex("([a-z0-9])([A-Z])"), "$1_$2").lowercase()

/** 双通道字符串取值：config camel/snake 直配 → 投影变量回落（字符串原语或标量 content） */
fun dualString(
    config: JsonObject?,
    ctx: DispatchStepContext,
    varKey: String,
): String? = configString(config, varKey) ?: ctx.ruleInputs[varKey]?.primitiveContent()

/** 双通道字符串列表取值：数组原语集 / 逗号分隔串 / 单值列表；空集 = 未声明 */
fun dualStrings(
    config: JsonObject?,
    ctx: DispatchStepContext,
    varKey: String,
): List<String> {
    config?.let { cfg ->
        cfg.arrayOf(varKey)?.let { return it }
        cfg.arrayOf(varKey.toSnakeCase())?.let { return it }
        configString(cfg, varKey)?.let { return splitCsv(it) }
    }
    return when (val projected = ctx.ruleInputs[varKey]) {
        is JsonArray -> projected.mapNotNull { it.primitiveContent() }
        is JsonPrimitive -> projected.primitiveContent()?.let(::splitCsv).orEmpty()
        else -> emptyList()
    }
}

/** 双通道布尔取值（缺省 default） */
fun dualBoolean(
    config: JsonObject?,
    ctx: DispatchStepContext,
    varKey: String,
    default: Boolean,
): Boolean =
    configString(config, varKey)?.lowercase()?.toBooleanStrictOrNull()
        ?: (ctx.ruleInputs[varKey] as? JsonPrimitive)?.booleanOrNull
        ?: default

/** 双通道整数取值（缺省 null） */
fun dualInt(
    config: JsonObject?,
    ctx: DispatchStepContext,
    varKey: String,
): Int? =
    configString(config, varKey)?.toIntOrNull()
        ?: (ctx.ruleInputs[varKey] as? JsonPrimitive)?.intOrNull

/** 双通道小数取值（缺省 null） */
fun dualDouble(
    config: JsonObject?,
    ctx: DispatchStepContext,
    varKey: String,
): Double? =
    configString(config, varKey)?.toDoubleOrNull()
        ?: (ctx.ruleInputs[varKey] as? JsonPrimitive)?.doubleOrNull

/** config 直配单值（camel/snake 双形态键；仅字符串原语——数值形态取 content 兜底） */
fun configString(
    config: JsonObject?,
    varKey: String,
): String? {
    config ?: return null
    return config.primitiveContent(varKey) ?: config.primitiveContent(varKey.toSnakeCase())
}

/** JsonElement 字符串原语内容（非字符串标量取 content——脏键防御 Q-02-01：对象/数组形态弃取） */
fun JsonElement?.primitiveContent(): String? =
    (this as? JsonPrimitive)?.takeIf { it.isString || it.content.toDoubleOrNull() != null || it.booleanOrNull != null }?.content

private fun JsonObject.primitiveContent(varName: String): String? = this[varName]?.primitiveContent()

private fun JsonObject.arrayOf(varName: String): List<String>? =
    (this[varName] as? JsonArray)?.mapNotNull { it.primitiveContent() }?.takeIf { it.isNotEmpty() }

private fun splitCsv(raw: String): List<String> = raw.split(',').map { it.trim() }.filter { it.isNotEmpty() }

/** 就地取值助手：节点类型宽容取文本集（数组 = 字符串元素；文本 = CSV 切分——原仓
 * DispatchConfigJson.stringListOf 同款，Q-02-01 脏键防御：非字符串元素/非文本节点跳过） */
fun JsonObject.stringList(varName: String): List<String> =
    when (val node = this[varName]) {
        is JsonArray -> node.mapNotNull { item -> (item as? JsonPrimitive)?.takeIf { it.isString }?.content }.filter { it.isNotBlank() }
        is JsonPrimitive -> if (node.isString) splitCsv(node.content) else emptyList()
        else -> emptyList()
    }

/** 抽象基类：双通道取参助手内聚（具体类按行为卡实现 resolve） */
abstract class AbstractAtomicDispatcher : AtomicDispatcher {
    protected fun stringConfig(
        ctx: DispatchStepContext,
        config: JsonObject?,
        varKey: String,
    ): String? = dualString(config, ctx, varKey)

    protected fun stringsConfig(
        ctx: DispatchStepContext,
        config: JsonObject?,
        varKey: String,
    ): List<String> = dualStrings(config, ctx, varKey)

    protected fun booleanConfig(
        ctx: DispatchStepContext,
        config: JsonObject?,
        varKey: String,
        default: Boolean,
    ): Boolean = dualBoolean(config, ctx, varKey, default)

    protected fun intConfig(
        ctx: DispatchStepContext,
        config: JsonObject?,
        varKey: String,
    ): Int? = dualInt(config, ctx, varKey)
}
