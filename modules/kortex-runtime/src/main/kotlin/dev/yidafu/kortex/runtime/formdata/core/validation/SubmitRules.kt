package dev.yidafu.kortex.runtime.formdata.core.validation

import dev.yidafu.kortex.runtime.api.PublishedSnapshot
import dev.yidafu.kortex.runtime.api.RowOpType
import dev.yidafu.kortex.runtime.api.SubmitPackage
import dev.yidafu.kortex.runtime.formdata.core.RuntimeErrorCodes
import dev.yidafu.kortex.script.BoundScriptEvaluator
import dev.yidafu.kortex.script.ScriptRejectException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull

/*
 * 九规则一文件一类（§4.3-25——order 与错误码承 M05 §4.2 提交校验链；行为基线原仓 SubmitRules）：
 * 10 视图权限装载 / 20 字段存在 / 30 截止锁 / 40 可编辑域 / 50 掩码剥离 / 70 必填 /
 * 80 业务校验脚本 / 90 篡改检测 / 100 行操作。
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
            if (isNullOrBlank(value)) {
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

    private fun isNullOrBlank(value: kotlinx.serialization.json.JsonElement?): Boolean =
        when (value) {
            null, JsonNull -> true
            is JsonPrimitive -> value.isString && value.content.isBlank()
            is JsonArray -> value.isEmpty()
            is JsonObject -> value.isEmpty()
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
        val variables = mergeForScript(state)
        snapshot.fields.forEach { field ->
            val script = scriptOf(field.extJson) ?: return@forEach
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

    private fun scriptOf(extJson: kotlinx.serialization.json.JsonElement?): String? =
        (extJson as? JsonObject)?.get(RuntimeScriptKeys.VALIDATE)?.let { (it as? JsonPrimitive)?.content }

    private fun mergeForScript(state: SubmitState): Map<String, Any?> {
        val merged = mutableMapOf<String, Any?>()
        state.currentTree.forEach { (key, value) -> merged[key] = value.toScriptValue() }
        state.mainValues.forEach { (key, value) -> merged[key] = value.toScriptValue() }
        return merged
    }

    private fun kotlinx.serialization.json.JsonElement.toScriptValue(): Any? =
        when (this) {
            JsonNull -> null
            is JsonPrimitive ->
                when {
                    isString -> content
                    booleanOrNull != null -> booleanOrNull
                    doubleOrNull != null -> doubleOrNull
                    else -> content
                }

            else -> toString()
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
            current is JsonNull && submitted is JsonNull -> true
            dataType == "date" || dataType == "datetime" ->
                (current as? JsonPrimitive)?.content?.trim() == (submitted as? JsonPrimitive)?.content?.trim()

            dataType == "integer" || dataType == "decimal" || dataType == "money" ->
                (current as? JsonPrimitive)?.content?.toDoubleOrNull() ==
                    (submitted as? JsonPrimitive)?.content?.toDoubleOrNull()

            current is JsonArray -> {
                val s = submitted as? JsonArray ?: return false
                current.size == s.size && current.toSet() == s.toSet()
            }

            else -> current == submitted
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
