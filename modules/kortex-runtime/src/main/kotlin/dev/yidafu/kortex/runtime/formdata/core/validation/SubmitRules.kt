package dev.yidafu.kortex.runtime.formdata.core.validation

import dev.yidafu.kortex.runtime.api.FormDataWriteTrigger
import dev.yidafu.kortex.runtime.api.PublishedSnapshot
import dev.yidafu.kortex.runtime.api.RowOpType
import dev.yidafu.kortex.runtime.api.SubmitPackage
import dev.yidafu.kortex.runtime.formdata.core.RuntimeErrorCodes
import dev.yidafu.kortex.script.BoundScriptEvaluator
import dev.yidafu.kortex.script.ScriptEvaluationException
import dev.yidafu.kortex.script.ScriptRejectException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import org.slf4j.LoggerFactory

/*
 * 十一规则一文件一类（§4.3-25——order 与错误码承 M05 §4.2 提交校验链；行为基线原仓 SubmitRules；
 * P3.2 增 60 默认值填充 / 65 计算重算——三键求值链序 defaultValue → compute → validateScript，
 * 表单域核心设计 §4.7 E6 / §6 共享真相「脚本三键」）：
 * 10 视图权限装载 / 20 字段存在 / 30 截止锁 / 40 可编辑域 / 50 掩码剥离 / 60 默认值填充 /
 * 65 计算重算 / 70 必填 / 80 业务校验脚本 / 90 篡改检测 / 100 行操作。
 */

/** 10 视图权限装载（原 HANDLER_CHECK 换轨——§4.4） */
class ViewPermissionRule : SubmitRule {
    override val order = 10

    override fun validate(
        snapshot: PublishedSnapshot,
        pkg: SubmitPackage,
        state: SubmitState,
    ): SubmitVerdict {
        // 视图已由 PermissionSetProvider 装配进 state（SubmitValidator.validate 前置）；本规则
        // 承接换轨锚位：canSubmit = false 即拒（40302——越权提交面）
        if (!state.view.canSubmit) {
            return SubmitVerdict.Reject(dev.yidafu.kortex.common.api.ErrorCodes.FORBIDDEN, "当前视图不可提交本单")
        }
        return SubmitVerdict.Pass
    }
}

/** 20 字段存在（未知主字段 42291；未知子表容器同拒） */
class FieldExistenceRule : SubmitRule {
    override val order = 20

    override fun validate(
        snapshot: PublishedSnapshot,
        pkg: SubmitPackage,
        state: SubmitState,
    ): SubmitVerdict {
        val known = snapshot.fields.map { it.fieldKey }.toSet()
        val unknown = state.mainValues.keys.filter { it !in known }
        if (unknown.isNotEmpty()) {
            return SubmitVerdict.Reject(RuntimeErrorCodes.FIELD_EXISTENCE, "未知主字段：${unknown.joinToString(", ")}")
        }
        val containers =
            snapshot.fields
                .filter { it.dataType == "subtable" }
                .map { it.fieldKey }
                .toSet()
        val unknownContainer = state.subtableRows.keys.filter { it !in containers }
        if (unknownContainer.isNotEmpty()) {
            return SubmitVerdict.Reject(RuntimeErrorCodes.FIELD_EXISTENCE, "未知子表：${unknownContainer.joinToString(", ")}")
        }
        return SubmitVerdict.Pass
    }
}

/** 30 截止锁（deadline 字段表单侧改动硬拒 42293——唯一权威双写入口 = 创建提取 + 延期批准） */
class DeadlineLockRule : SubmitRule {
    override val order = 30

    override fun validate(
        snapshot: PublishedSnapshot,
        pkg: SubmitPackage,
        state: SubmitState,
    ): SubmitVerdict {
        if (state.trigger != dev.yidafu.kortex.runtime.api.FormDataWriteTrigger.UPDATE) return SubmitVerdict.Pass
        val deadlineFields = snapshot.fields.filter { it.semanticRole == "deadline" }.map { it.fieldKey }
        val touched = deadlineFields.filter { it in state.mainValues || it in state.clearedKeys }
        if (touched.isNotEmpty()) {
            return SubmitVerdict.Reject(RuntimeErrorCodes.DEADLINE_LOCK, "截止字段只读（$touched）——延期走 extensions 端点族")
        }
        return SubmitVerdict.Pass
    }
}

/** 40 可编辑域（严格拒 42292；非严格 Strip → droppedFields 显式差异报告——创建面同链） */
class EditableScopeRule : SubmitRule {
    override val order = 40

    override fun validate(
        snapshot: PublishedSnapshot,
        pkg: SubmitPackage,
        state: SubmitState,
    ): SubmitVerdict {
        if (state.view.editablePaths.isEmpty()) return SubmitVerdict.Pass // 空集 = 全可编辑（绿地缺省）
        val editable = state.view.editablePaths
        val violations = mutableListOf<String>()
        state.mainValues.keys.forEach { key -> if (key !in editable) violations.add(key) }
        state.subtableRows.forEach { (container, rows) ->
            rows.forEach { row -> row.cells.keys.forEach { col -> if ("$container.$col" !in editable) violations.add("$container.$col") } }
        }
        if (violations.isEmpty()) return SubmitVerdict.Pass
        return if (state.view.strictScope) {
            SubmitVerdict.Reject(RuntimeErrorCodes.EDITABLE_SCOPE, "只读字段提交：${violations.joinToString(", ")}")
        } else {
            SubmitVerdict.Strip(violations)
        }
    }
}

/** 50 掩码剥离（掩码值提交视同未修改——敏感级 fail-open；权威值缺失的必填伴生 42295） */
class MaskValueStripRule : SubmitRule {
    override val order = 50

    override fun validate(
        snapshot: PublishedSnapshot,
        pkg: SubmitPackage,
        state: SubmitState,
    ): SubmitVerdict {
        if (state.view.maskPolicy.isEmpty() && state.view.sensitiveFields.isEmpty()) return SubmitVerdict.Pass
        val maskedKeys = state.view.maskPolicy.keys + state.view.sensitiveFields
        val stripped = mutableListOf<String>()
        maskedKeys.forEach { key ->
            if (state.mainValues.containsKey(key)) {
                state.mainValues.remove(key)
                stripped.add(key)
            }
        }
        return if (stripped.isEmpty()) SubmitVerdict.Pass else SubmitVerdict.Strip(stripped)
    }
}

/**
 * 60 默认值填充（defaultValueScript——P3.2；仅创建面：空值字段〔未提交或空形态〕服务端求值填充，
 * 显式提交值不覆盖；求值拒绝/失败 = 保持空值 + WARN 不阻塞提交——原仓 DataSegmentBuilder
 * applyDefaultValueScripts 降级口径）。填充值即时回落 mainValues 供后序脚本级联引用
 * （与前端 initialValues 静态默认值兜底同序）。计算字段（semanticRole=computed 或携 computeScript）
 * 不填充——归步 65 权威重算，填了也会被覆写。
 */
class DefaultValueFillRule(
    private val evaluator: BoundScriptEvaluator,
) : SubmitRule {
    private val log = LoggerFactory.getLogger(DefaultValueFillRule::class.java)

    override val order = 60

    override fun validate(
        snapshot: PublishedSnapshot,
        pkg: SubmitPackage,
        state: SubmitState,
    ): SubmitVerdict {
        if (state.trigger != FormDataWriteTrigger.CREATE) return SubmitVerdict.Pass
        val variables = SubmitScriptSupport.mergeForScript(state)
        snapshot.fields.forEach { field ->
            if (field.parentFieldKey != null) return@forEach // 主字段面（子表列默认值随行装配——渲染面 P6.3）
            if (field.semanticRole == "computed") return@forEach
            val script = SubmitScriptSupport.scriptOf(field.extJson, RuntimeScriptKeys.DEFAULT_VALUE) ?: return@forEach
            if (SubmitScriptSupport.scriptOf(field.extJson, RuntimeScriptKeys.COMPUTE) != null) return@forEach
            if (!SubmitScriptSupport.isBlank(state.mainValues[field.fieldKey])) return@forEach
            try {
                val result = evaluator.evaluate(script, variables = variables + ("fieldKey" to field.fieldKey))
                if (result != null) {
                    state.mainValues[field.fieldKey] = SubmitScriptSupport.resultNode(result, field.dataType)
                    variables[field.fieldKey] = result // 级联：后序脚本可见先序填充值
                }
            } catch (ex: ScriptRejectException) {
                log.warn("默认值脚本拒绝降级（保持空值）field={} messageKey={} detail={}", field.fieldKey, ex.messageKey, ex.detail)
            } catch (ex: ScriptEvaluationException) {
                log.warn("默认值脚本失败降级（保持空值）field={}：{}", field.fieldKey, ex.message)
            }
        }
        return SubmitVerdict.Pass
    }
}

/**
 * 65 计算字段重算（computeScript——P3.2；提交时服务端以合并上下文〔当前树 ∪ 提交集〕求值并
 * 覆写字段值，客户端提交值永不采信——qty=7 携 total=999 落库 999 的原仓根因收口面）。求值
 * 拒绝/失败 = 按域降级口径字段值 null + WARN 不炸管线（§4.13.2 契约②消费面映射：ScriptReject
 * 与 ScriptEvaluationException/超时同降级谱——40958 面告警留痕）。前序重算结果即时回落变量面
 * 供后序计算字段级联引用（原仓 ComputedRecalculator 同款）。
 */
class ComputeRecalcRule(
    private val evaluator: BoundScriptEvaluator,
) : SubmitRule {
    private val log = LoggerFactory.getLogger(ComputeRecalcRule::class.java)

    override val order = 65

    override fun validate(
        snapshot: PublishedSnapshot,
        pkg: SubmitPackage,
        state: SubmitState,
    ): SubmitVerdict {
        val variables = SubmitScriptSupport.mergeForScript(state)
        snapshot.fields.forEach { field ->
            if (field.parentFieldKey != null) return@forEach // 主字段面（子表列级联随渲染面 P6.3）
            val script = SubmitScriptSupport.scriptOf(field.extJson, RuntimeScriptKeys.COMPUTE) ?: return@forEach
            val result =
                try {
                    evaluator.evaluate(script, variables = variables + ("fieldKey" to field.fieldKey))
                } catch (ex: ScriptRejectException) {
                    log.warn("计算脚本拒绝降级（字段值 null）field={} messageKey={} detail={}", field.fieldKey, ex.messageKey, ex.detail)
                    null
                } catch (ex: ScriptEvaluationException) {
                    log.warn("计算脚本失败降级（字段值 null——40958 面）field={}：{}", field.fieldKey, ex.message)
                    null
                }
            state.mainValues[field.fieldKey] =
                if (result != null) SubmitScriptSupport.resultNode(result, field.dataType) else JsonNull
            if (result != null) variables[field.fieldKey] = result else variables.remove(field.fieldKey) // 级联：降级 = 后序脚本读 undefined（自然缺席语义）
        }
        return SubmitVerdict.Pass
    }
}

/** 70 必填（缺失 42294；掩码剥离后权威值缺失批注 42295——创建面全量/更新面合并判定） */
class RequiredFieldRule : SubmitRule {
    override val order = 70

    override fun validate(
        snapshot: PublishedSnapshot,
        pkg: SubmitPackage,
        state: SubmitState,
    ): SubmitVerdict {
        val merged = mergeCurrent(state)
        snapshot.fields.filter { it.required }.forEach { field ->
            val value = merged[field.fieldKey]
            if (SubmitScriptSupport.isBlank(value)) {
                if (state.trigger == dev.yidafu.kortex.runtime.api.FormDataWriteTrigger.CREATE) {
                    return SubmitVerdict.Reject(RuntimeErrorCodes.REQUIRED_FIELD, "必填缺失：${field.fieldKey}")
                }
                val authorityMissing =
                    state.view.maskPolicy.containsKey(field.fieldKey) || state.view.sensitiveFields.contains(field.fieldKey)
                return if (authorityMissing) {
                    SubmitVerdict.Reject(RuntimeErrorCodes.REQUIRED_AUTHORITY, "必填权威值缺失（掩码剥离后无值）：${field.fieldKey}")
                } else {
                    SubmitVerdict.Reject(RuntimeErrorCodes.REQUIRED_FIELD, "必填缺失：${field.fieldKey}")
                }
            }
        }
        return SubmitVerdict.Pass
    }

    private fun mergeCurrent(state: SubmitState): Map<String, kotlinx.serialization.json.JsonElement> {
        val current = state.currentTree
        return state.mainValues + current.entries.associate { (key, value) -> key to value }.filterKeys { it !in state.mainValues }
    }
}

/** 80 业务校验（validateScript 服务端权威拒 42296——P3.2 接入面） */
class BusinessValidationRule(
    private val evaluator: BoundScriptEvaluator,
) : SubmitRule {
    override val order = 80

    override fun validate(
        snapshot: PublishedSnapshot,
        pkg: SubmitPackage,
        state: SubmitState,
    ): SubmitVerdict {
        val variables = SubmitScriptSupport.mergeForScript(state)
        snapshot.fields.forEach { field ->
            val script = SubmitScriptSupport.scriptOf(field.extJson, RuntimeScriptKeys.VALIDATE) ?: return@forEach
            try {
                evaluator.evaluate(script, variables = variables + ("fieldKey" to field.fieldKey))
            } catch (ex: ScriptRejectException) {
                return SubmitVerdict.Reject(RuntimeErrorCodes.BUSINESS_VALIDATION, "校验拒绝（${field.fieldKey}）：${ex.messageKey} ${ex.detail}")
            } catch (ex: dev.yidafu.kortex.script.ScriptEvaluationException) {
                return SubmitVerdict.Reject(RuntimeErrorCodes.BUSINESS_VALIDATION, "校验脚本失败（${field.fieldKey}）：${ex.message}")
            }
        }
        return SubmitVerdict.Pass
    }
}

/** 90 篡改检测（仅更新严格模式 40311——按 dataType 规范化比对：ISO 时刻/数值标度/数组排序/trim） */
class TamperDetectRule : SubmitRule {
    override val order = 90

    override fun validate(
        snapshot: PublishedSnapshot,
        pkg: SubmitPackage,
        state: SubmitState,
    ): SubmitVerdict {
        if (state.trigger != dev.yidafu.kortex.runtime.api.FormDataWriteTrigger.UPDATE ||
            !state.view.strictTamperCheck
        ) {
            return SubmitVerdict.Pass
        }
        val fieldByKey = snapshot.fields.associateBy { it.fieldKey }
        state.mainValues.forEach { (key, submitted) ->
            val current = state.currentTree[key] ?: return@forEach
            val dataType = fieldByKey[key]?.dataType ?: return@forEach
            if (!normalizedEquals(dataType, current, submitted)) {
                return SubmitVerdict.Reject(RuntimeErrorCodes.TAMPER_DETECT, "篡改检测：$key 值与服务端不一致")
            }
        }
        return SubmitVerdict.Pass
    }

    internal fun normalizedEquals(
        dataType: String,
        current: kotlinx.serialization.json.JsonElement,
        submitted: kotlinx.serialization.json.JsonElement,
    ): Boolean =
        when {
            current is JsonNull && submitted is JsonNull -> {
                true
            }

            dataType == "date" || dataType == "datetime" -> {
                (current as? JsonPrimitive)?.content?.trim() == (submitted as? JsonPrimitive)?.content?.trim()
            }

            dataType == "integer" || dataType == "decimal" || dataType == "money" -> {
                (current as? JsonPrimitive)?.content?.toDoubleOrNull() ==
                    (submitted as? JsonPrimitive)?.content?.toDoubleOrNull()
            }

            current is JsonArray -> {
                val s = submitted as? JsonArray ?: return false
                current.size == s.size && current.toSet() == s.toSet()
            }

            else -> {
                current == submitted
            }
        }
}

/** 100 行操作（子表行操作非法 40312——逐级 add/delete/edit/import/primarySwitch 开关校验） */
class RowOperationRule : SubmitRule {
    override val order = 100

    override fun validate(
        snapshot: PublishedSnapshot,
        pkg: SubmitPackage,
        state: SubmitState,
    ): SubmitVerdict {
        state.rowOperations.forEach { request ->
            val allowed = state.view.rowOperationFlags[request.subtableKey]
            if (allowed != null && request.op !in allowed) {
                return SubmitVerdict.Reject(RuntimeErrorCodes.ROW_OPERATION, "行操作未开放：${request.subtableKey} × ${request.op}")
            }
            if (request.op == RowOpType.DELETE && request.rowIds.isEmpty()) {
                return SubmitVerdict.Reject(RuntimeErrorCodes.ROW_OPERATION, "DELETE 行操作须携带行集：${request.subtableKey}")
            }
        }
        return SubmitVerdict.Pass
    }
}

/**
 * 三键求值支撑（P3.2——脚本键取用 / ctx 合并投影 / 空值判定 / 结果归一，60/65/80 三规则共用、
 * 形态单源：三键上下文 = mergeForScript 同一投影——键序统一即此）。行为基线 = 原仓
 * SubmitRuleSupport（scriptResultNode/textProjection）+ DataSegmentBuilder（isBlank 判定）。
 */
internal object SubmitScriptSupport {
    /** 取脚本源码（extJson 内键非字符串或空白 = 无脚本——与设计态 FormScriptKeys.scriptOf 同语义） */
    fun scriptOf(
        extJson: JsonElement?,
        key: String,
    ): String? = (extJson as? JsonObject)?.get(key)?.let { (it as? JsonPrimitive)?.content }?.takeIf { it.isNotBlank() }

    /**
     * ctx 合并投影（当前树底 + 提交集覆写——原仓 mergedMain「权威 ∪ 提交」同构）：JsonElement →
     * JS 字面量（null/布尔/数值/文本；复合值 JSON 文本——quickjs-kt 集合不直接过界平台钉先例）。
     * 返回可变映射：级联规则（60/65）求值后即时回落先序结果供后序脚本引用。
     */
    fun mergeForScript(state: SubmitState): MutableMap<String, Any?> {
        val merged = mutableMapOf<String, Any?>()
        state.currentTree.forEach { (key, value) -> merged[key] = value.toScriptValue() }
        state.mainValues.forEach { (key, value) -> merged[key] = value.toScriptValue() }
        return merged
    }

    /** 空值判定（null / JsonNull / 空白串 / 空数组 / 空对象——必填缺失与默认值填充同语义） */
    fun isBlank(value: JsonElement?): Boolean =
        when (value) {
            null, JsonNull -> true
            is JsonPrimitive -> value.isString && value.content.isBlank()
            is JsonArray -> value.isEmpty()
            is JsonObject -> value.isEmpty()
        }

    /**
     * 脚本返回值 → 提交值节点（按 dataType 归一——原仓 scriptResultNode 同口径：脚本给的是 JS
     * 原始值，直落节点会让整数变 Double 串、布尔变 "true" 文本；非法文本原样出串不造默认值）。
     * quickjs-kt 返回值域 = null/Double/Boolean/String（契约①），复合值不直接过界故无数组臂。
     */
    fun resultNode(
        value: Any,
        dataType: String,
    ): JsonElement {
        val text = value.toString().trim()
        return when (dataType) {
            "integer" -> {
                text.toLongOrNull()?.let { JsonPrimitive(it) } ?: JsonPrimitive(text)
            }

            "decimal", "money" -> {
                text.toBigDecimalOrNull()?.let { JsonPrimitive(it) } ?: JsonPrimitive(text)
            }

            "boolean" -> {
                when (text.lowercase()) {
                    "true" -> JsonPrimitive(true)
                    "false" -> JsonPrimitive(false)
                    else -> JsonPrimitive(text)
                }
            }

            else -> {
                JsonPrimitive(text)
            }
        }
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
            }
        }
}
