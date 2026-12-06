package dev.yidafu.kortex.runtime.formdata.core.query

import dev.yidafu.kortex.common.json.KJson
import dev.yidafu.kortex.runtime.api.FormScriptContract
import dev.yidafu.kortex.runtime.api.PublishedSnapshot
import dev.yidafu.kortex.runtime.api.SnapshotBlockView
import dev.yidafu.kortex.runtime.api.SnapshotFieldView
import dev.yidafu.kortex.runtime.formdata.domain.table.WorkOrderRow
import dev.yidafu.kortex.script.BoundScriptEvaluator
import dev.yidafu.kortex.script.ScriptEvaluationException
import dev.yidafu.kortex.script.ScriptRejectException
import kotlinx.serialization.builtins.ListSerializer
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

    /**
     * 视角（M05 §4 :402 两值起点 + R15-6 §10.4 扩四值）：EDIT = 无显式视角的详情既有语义
     * （handler/发起人自持判定）；START = 发起面全块全编辑；TASK = 任务面按节点绑定块裁剪；
     * HISTORY = 快照只读。
     */
    enum class ViewMode { EDIT, START, TASK, HISTORY }

    /** 块级投影（R15-6 §10.3——流程侧节点视图解析产物；null = 未换轨旧链路，裁剪零执行） */
    data class BlockProjection(
        val displayBlocks: List<String>,
        val editableBlocks: List<String>,
    )

    /** 渲染段 core 载体（web 层 RenderPackageSegment wire 投影源） */
    data class RenderPackageData(
        val viewMode: ViewMode,
        val editablePaths: List<String>,
        val main: JsonObject,
        val computed: JsonObject,
        val maskPolicy: List<MaskEntry>,
        val degraded: Boolean = false,
        /** 可见块集（裁剪结果；空 = 旧形态未裁剪） */
        val visibleBlocks: List<String> = emptyList(),
        /** 可编辑块集（HISTORY 恒空） */
        val editableBlocks: List<String> = emptyList(),
        /** 结构段（按可见块收窄的 fields + 块目录；null = 旧形态不下发，前端回落快照三读） */
        val form: JsonObject? = null,
    )

    /** 掩码出口条目（fieldPath → maskRuleKey；前端不解释规则内容——contract/mask.ts 同形） */
    data class MaskEntry(
        val fieldPath: String,
        val maskRuleKey: String,
    )

    @Suppress("LongParameterList") // 渲染段装配面：快照 + 单据行 + 数据树 + 操作人 + 视角 + 块投影（六元组皆段装配必需——参数对象化只切边界不降耦合）
    fun build(
        snapshot: PublishedSnapshot,
        order: WorkOrderRow,
        tree: JsonObject,
        actor: String,
        viewMode: ViewMode,
        projection: BlockProjection? = null,
    ): RenderPackageData {
        // R15-6 §10.3 结构裁剪：可见块集非空 → fields 按 groupName 归属收窄（无归属字段恒保留，
        // 历史无块表单零回归）；projection null = 旧链路，全字段下发（回归护栏）
        val visible = projection?.displayBlocks.orEmpty()
        val narrowed = projection != null && visible.isNotEmpty()
        val visibleFields =
            if (narrowed) {
                snapshot.fields.filter { it.groupName == null || it.groupName in visible }
            } else {
                snapshot.fields
            }
        val mainFieldKeys = visibleFields.filter { it.parentFieldKey == null }.map { it.fieldKey }
        val isHandler = actor == order.handlerActor
        val editableBlocks = projection?.editableBlocks.orEmpty()
        val editablePaths =
            when {
                viewMode == ViewMode.HISTORY -> emptyList()

                // M05 §4 :417——HISTORY 恒只读
                // R15-6：块投影在场 → 可编辑块展开（替换 E8 缺位的最小白名单判定，收口挂账；
                // 绑定全 VIEW 时展开为空集 = 只读，不回落 handler 自持臂）
                narrowed -> visibleFields.filter { it.groupName in editableBlocks }.map { it.fieldKey }

                viewMode == ViewMode.START -> mainFieldKeys

                isHandler || actor == order.startedBy -> mainFieldKeys

                // E8 缺位最小自持判定（收口挂账）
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
        return RenderPackageData(
            viewMode = viewMode,
            editablePaths = editablePaths,
            main = main,
            computed = computed,
            maskPolicy = sensitive.entries,
            visibleBlocks = if (narrowed) visible else emptyList(),
            editableBlocks = if (narrowed) editableBlocks.filter { it in visible } else emptyList(),
            form = if (narrowed) structureOf(snapshot, visibleFields, visible) else null,
        )
    }

    /**
     * 结构段（R15-6 §10.3——fields 已按可见块收窄 + 块目录；wire 形态与 RenderPackage.form 对齐：
     * `{fields:[SnapshotFieldView], blocks:[SnapshotBlockView]}`，前端 coerceRenderPackage 直接消费）。
     */
    private fun structureOf(
        snapshot: PublishedSnapshot,
        fields: List<SnapshotFieldView>,
        visible: List<String>,
    ): JsonObject =
        buildJsonObject {
            put("fields", KJson.default.encodeToJsonElement(FIELD_LIST, fields))
            put(
                "blocks",
                KJson.default.encodeToJsonElement(
                    BLOCK_LIST,
                    snapshot.blocks.filter { it.blockKey in visible },
                ),
            )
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
            is Boolean -> {
                JsonPrimitive(value)
            }

            is Double -> {
                if (!value.isInfinite() && value == kotlin.math.floor(value) && kotlin.math.abs(value) <= MAX_SAFE_LONG.toDouble()) {
                    JsonPrimitive(value.toLong())
                } else {
                    JsonPrimitive(value)
                }
            }

            is Long -> {
                JsonPrimitive(value)
            }

            else -> {
                JsonPrimitive(value.toString())
            }
        }

    private companion object {
        const val MAX_SAFE_LONG = Long.MAX_VALUE / 1024

        /** 结构段串行化器（kotlinx 无内置集合 serializer 反射——显式 ListSerializer 构造一次复用） */
        val FIELD_LIST = ListSerializer(SnapshotFieldView.serializer())
        val BLOCK_LIST = ListSerializer(SnapshotBlockView.serializer())
    }

    private fun JsonElement.toScriptValue(): Any? =
        when (this) {
            JsonNull -> {
                null
            }

            is JsonPrimitive -> {
                when {
                    isString -> content
                    booleanOrNull != null -> booleanOrNull
                    doubleOrNull != null -> doubleOrNull
                    else -> content
                }
            }

            else -> {
                toString()
            } // 复合值 JSON 文本过界（quickjs-kt 集合不直接过界——SubmitScriptSupport 同口径）
        }

    private data class SensitiveResolution(
        val maskedKeys: Set<String>,
        val entries: List<MaskEntry>,
    )
}
