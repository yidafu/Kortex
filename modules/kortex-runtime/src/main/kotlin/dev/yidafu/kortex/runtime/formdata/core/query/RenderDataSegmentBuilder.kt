package dev.yidafu.kortex.runtime.formdata.core.query

import dev.yidafu.kortex.runtime.api.FormScriptContract
import dev.yidafu.kortex.runtime.api.PublishedSnapshot
import dev.yidafu.kortex.runtime.formdata.domain.table.WorkOrderRow
import dev.yidafu.kortex.script.BoundScriptEvaluator
import dev.yidafu.kortex.script.ScriptEvaluationException
import dev.yidafu.kortex.script.ScriptRejectException
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.put
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component

/*
 * 渲染回填数据段（工单工作台读面核心设计 §2-4-1 renderPackage 行——P6.3 RenderDataSegmentBuilder；
 * M05 §4 读侧语义承接：viewMode = EDIT/HISTORY、HISTORY 可编辑集 ∅ + deadline 字段剔除、
 * 中/高敏感非处置人掩码出口原值不下发）。与 formData 段解耦各自降级；脚本求值失败 = 字段级
 * 降级原值不阻断整包（对齐审计域「宁掩勿漏」降级方向）。
 */

@Component
class RenderDataSegmentBuilder(
    private val evaluator: BoundScriptEvaluator,
) {
    private val log = LoggerFactory.getLogger(RenderDataSegmentBuilder::class.java)

    /** 视角（M05 §4 :402——START 只存在于创建向导不入详情端点，封闭两值） */
    enum class ViewMode { EDIT, HISTORY }

    /** 渲染段 core 载体（web 层 RenderPackageSegment wire 投影源） */
    data class RenderPackageData(
        val viewMode: ViewMode,
        val editablePaths: List<String>,
        val main: JsonObject,
        val computed: JsonObject,
        val maskPolicy: List<MaskEntry>,
        val degraded: Boolean = false,
    )

    /** 掩码出口条目（fieldPath → maskRuleKey；前端不解释规则内容——contract/mask.ts 同形） */
    data class MaskEntry(
        val fieldPath: String,
        val maskRuleKey: String,
    )

    fun build(
        snapshot: PublishedSnapshot,
        order: WorkOrderRow,
        tree: JsonObject,
        actor: String,
        viewMode: ViewMode,
    ): RenderPackageData {
        val mainFieldKeys = snapshot.fields.filter { it.parentFieldKey == null }.map { it.fieldKey }
        val isHandler = actor == order.handlerActor
        val editablePaths =
            when {
                viewMode == ViewMode.HISTORY -> emptyList() // M05 §4 :417——HISTORY 恒只读
                isHandler || actor == order.startedBy -> mainFieldKeys // E8 缺位最小自持判定（收口挂账）
                else -> emptyList()
            }
        val sensitive = sensitiveKeysOf(snapshot, isHandler)
        val deadlinePaths =
            if (viewMode == ViewMode.HISTORY) {
                snapshot.fields
                    .filter { it.semanticRole == "deadline" }
                    .map { it.fieldKey }
                    .toSet() // M05 §4 :419
            } else {
                emptySet()
            }
        val main =
            buildJsonObject {
                mainFieldKeys.forEach { key ->
                    if (key in deadlinePaths) return@forEach
                    val original = tree[key] ?: JsonNull
                    put(key, if (key in sensitive.maskedKeys) maskedValue(original) else original)
                }
            }
        val computed = computeOf(snapshot, tree)
        return RenderPackageData(viewMode, editablePaths, main, computed, sensitive.entries)
    }

    /** 敏感级掩码出口（MEDIUM/HIGH 非处置人——掩码原值不下发；maskRuleKey = 级别标记，注册表挂账 E14） */
    private fun sensitiveKeysOf(
        snapshot: PublishedSnapshot,
        isHandler: Boolean,
    ): SensitiveResolution {
        if (isHandler) return SensitiveResolution(emptySet(), emptyList())
        val masked = mutableSetOf<String>()
        val entries = mutableListOf<MaskEntry>()
        snapshot.fields.forEach { field ->
            if (field.sensitivityLevel == "MEDIUM" || field.sensitivityLevel == "HIGH") {
                masked += field.fieldKey
                entries += MaskEntry(field.fieldKey, "MASK_${field.sensitivityLevel}")
            }
        }
        return SensitiveResolution(masked, entries)
    }

    /** 服务端脚本求值段（computeScript——D2 单栈 QuickJS；拒绝/失败字段级降级原值不阻断） */
    private fun computeOf(
        snapshot: PublishedSnapshot,
        tree: JsonObject,
    ): JsonObject {
        val variables = scriptVariablesOf(tree)
        val computed =
            buildJsonObject {
                snapshot.fields.forEach { field ->
                    if (field.parentFieldKey != null) return@forEach
                    val script = scriptOf(field.extJson) ?: return@forEach
                    val result =
                        try {
                            evaluator.evaluate(script, entryFunction = FormScriptContract.ENTRY_FUNCTION, variables = variables)
                        } catch (ex: ScriptRejectException) {
                            log.warn("渲染段计算脚本拒绝降级（原值回填）field={} messageKey={}", field.fieldKey, ex.messageKey)
                            null
                        } catch (ex: ScriptEvaluationException) {
                            log.warn("渲染段计算脚本失败降级（原值回填）field={}：{}", field.fieldKey, ex.message)
                            null
                        }
                    val fallback = tree[field.fieldKey] ?: JsonNull
                    put(field.fieldKey, if (result != null) resultNode(result) else fallback)
                }
            }
        return computed
    }

    /** ctx 扁平面（树全键——ctx.qty 等非绑定字段亦可见；SubmitScriptSupport 同口径 JSON 文本过界） */
    private fun scriptVariablesOf(tree: JsonObject): MutableMap<String, Any?> {
        val variables = mutableMapOf<String, Any?>()
        tree.forEach { (key, value) -> variables[key] = value.toScriptValue() }
        return variables
    }

    private fun scriptOf(extJson: JsonElement?): String? =
        (extJson as? JsonObject)?.get(FormScriptContract.COMPUTE)?.let { (it as? JsonPrimitive)?.content }?.takeIf { it.isNotBlank() }

    private fun maskedValue(original: JsonElement): JsonElement =
        if (original is JsonNull) {
            JsonNull
        } else {
            JsonPrimitive("******")
        }

    private fun resultNode(value: Any): JsonElement =
        when (value) {
            is Boolean -> JsonPrimitive(value)
            is Double ->
                if (!value.isInfinite() && value == kotlin.math.floor(value) && kotlin.math.abs(value) <= MAX_SAFE_LONG.toDouble()) {
                    JsonPrimitive(value.toLong())
                } else {
                    JsonPrimitive(value)
                }

            is Long -> JsonPrimitive(value)
            else -> JsonPrimitive(value.toString())
        }

    private companion object {
        const val MAX_SAFE_LONG = Long.MAX_VALUE / 1024
    }

    private fun JsonElement.toScriptValue(): Any? =
        when (this) {
            JsonNull -> null
            is JsonPrimitive ->
                when {
                    isString -> content
                    booleanOrNull != null -> booleanOrNull
                    doubleOrNull != null -> doubleOrNull
                    else -> content
                }

            else -> toString() // 复合值 JSON 文本过界（quickjs-kt 集合不直接过界——SubmitScriptSupport 同口径）
        }

    private data class SensitiveResolution(
        val maskedKeys: Set<String>,
        val entries: List<MaskEntry>,
    )
}
