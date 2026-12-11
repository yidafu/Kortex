package dev.yidafu.kortex.design.modeling.form.core

import dev.yidafu.kortex.common.actor.ActorContext
import dev.yidafu.kortex.common.api.ErrorCodes
import dev.yidafu.kortex.common.api.FieldIssue
import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.common.json.KJson
import dev.yidafu.kortex.design.modeling.form.core.port.TableRegistryReadPort
import dev.yidafu.kortex.design.modeling.form.core.port.WoTypeQueryPort
import dev.yidafu.kortex.design.modeling.form.core.snapshot.BindingEntry
import dev.yidafu.kortex.design.modeling.form.core.snapshot.FieldNode
import dev.yidafu.kortex.design.modeling.form.core.snapshot.FormSnapshot
import dev.yidafu.kortex.design.modeling.form.core.snapshot.SnapshotField
import dev.yidafu.kortex.design.modeling.form.domain.repository.FieldBindingRepository
import dev.yidafu.kortex.design.modeling.form.domain.repository.FormDefRepository
import dev.yidafu.kortex.design.modeling.form.domain.repository.FormFieldRepository
import dev.yidafu.kortex.design.modeling.form.domain.repository.FormLayoutRepository
import dev.yidafu.kortex.design.modeling.form.domain.table.FormDefRow
import dev.yidafu.kortex.design.modeling.form.domain.table.FormFieldRow
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.Objects
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

/*
 * 表单交换面（表单域 FormVersionService 交换方法族 + M03 语义；C6 设计器消费批）：
 * 另存（copy）= 新 form_key 草稿——**不继承** wo_type 绑定 / 字段绑定 / 版本快照；
 * 导出（export）= 当前草稿结构化快照 JSON（R6 增补：固化携带绑定清单 + 每引用表结构版本号——
 *  快照二元锁定形态；R13 增补：块目录 blocks 同体携带）；导入（import）= 新 form_key 草稿
 * **剥离绑定与前缀语义**（绑定不继承、导入后重新绑定；bizPrefix 随重新绑定类型派生——woTypeCode 置空），
 * 布局与块目录随载荷落新键（R13-c 剥绑定不剥块）。
 */

/** 表单键 kebab-case（与 FormDefService.create 同一口径——2–64 位；纯函数双臂纯测直测） */
internal val FORM_EXCHANGE_KEY_PATTERN = Regex("^[a-z][a-z0-9]*(-[a-z0-9]+)*$")

/** 交换目标键校验（trim + 形态校验 + 抛 42201——copy/import 共用） */
internal fun requireExchangeKey(raw: String): String {
    val target = raw.trim()
    if (target.length !in 2..64 || !FORM_EXCHANGE_KEY_PATTERN.matches(target)) {
        throw KortexException(
            ErrorCodes.VALIDATION_FAILED,
            "表单键不合法（kebab-case，2-64 位）：$target",
            listOf(FieldIssue("formKey", "表单键不合法（kebab-case，2-64 位）")),
        )
    }
    return target
}

/** 交换载荷导入名提取（顶层可选 name 成员——非原语/空串/"null" 一律回落目标键） */
internal fun importNameOf(
    body: JsonElement,
    fallback: String,
): String {
    val element = (body as? JsonObject)?.get("name") as? JsonPrimitive ?: return fallback
    return element.content.takeIf { it.isNotBlank() && it != "null" } ?: fallback
}

/** 交换快照解码（失败 → 42279；纯函数直测双臂） */
internal fun decodeExchangePayload(body: JsonElement): FormSnapshot =
    runCatching { KJson.default.decodeFromJsonElement(FormSnapshot.serializer(), body.jsonObject) }
        .getOrElse {
            throw KortexException(
                FormErrorCodes.FORM_EXCHANGE_PAYLOAD_INVALID,
                "导入载荷不是合法 schema 快照（FormSnapshot 结构）",
            )
        }

@Service
class FormExchangeService(
    private val defRepo: FormDefRepository,
    private val fieldRepo: FormFieldRepository,
    private val layoutRepo: FormLayoutRepository,
    private val bindingRepo: FieldBindingRepository,
    private val woTypePort: WoTypeQueryPort,
    private val tableRegistry: TableRegistryReadPort,
) {
    /** schemaVersion 交换格式版本（M03 快照骨架；R6 增补成员随 v1 同体携带）*/
    internal val schemaVersion = 1

    /** 查重含已废弃行——废弃 key 不复用（C-04） */
    @Transactional
    fun copy(formKey: String): FormDefRow {
        val actor = ActorContext.require().username
        val now = OffsetDateTime.now(ZoneOffset.UTC)
        val source = defRepo.findByKey(formKey) ?: throw KortexException(FormErrorCodes.FORM_DEF_NOT_FOUND, "表单不存在：$formKey")
        val targetKey = nextCopyKey(formKey)
        defRepo.insert(targetKey, copyName(source.name), source.category, source.description, woTypeCode = null, actor, now)
        fieldRepo.listByFormKey(formKey, includeDeprecated = true).forEach { row ->
            fieldRepo.insert(
                targetKey,
                row.fieldKey,
                row.parentFieldKey,
                row.label,
                row.dataType,
                row.widget,
                row.requiredFlag,
                row.readonlyFlag,
                row.hiddenFlag,
                row.dictKey,
                row.dictLeafOnly,
                row.semanticRole,
                row.sensitivityLevel,
                row.sortNo,
                row.groupName,
                row.extJson,
                actor,
                now,
            )
        }
        layoutRepo.findByKey(formKey)?.let { layoutRepo.insert(targetKey, it.layoutTree, actor, now) }
        return Objects.requireNonNull<FormDefRow>(defRepo.findByKey(targetKey))
    }

    /** 结构化快照导出（当前草稿现态；version 投影 = currentVersion，0 = 从未发布） */
    @Transactional(readOnly = true)
    fun export(formKey: String): JsonObject {
        val def = defRepo.findByKey(formKey) ?: throw KortexException(FormErrorCodes.FORM_DEF_NOT_FOUND, "表单不存在：$formKey")
        val rows = fieldRepo.listByFormKey(formKey, includeDeprecated = false)
        val layout = layoutRepo.findByKey(formKey)?.layoutTree
        val currentBindings = bindingRepo.listByFormKey(formKey)
        val bindings = currentBindings.filterNot { it.isDeclaration }.map { BindingEntry(it.fieldKey, it.tableName, it.columnName) }
        val declarations = currentBindings.filter { it.isDeclaration }.map { BindingEntry(it.fieldKey, it.tableName, it.columnName) }
        val tableVersions =
            tableRegistry
                .entriesOf(bindings.map { it.tableName }.toSet())
                .associate { it.tableName to it.currentStructureVersion }
        return KJson.default
            .encodeToJsonElement(
                FormSnapshot.serializer(),
                buildSnapshot(def, rows, layout, bindings, tableVersions, declarations),
            ).jsonObject
    }

    /**
     * 快照导入（新 form_key 草稿）：payload 剥离 = bindings/tableVersions 丢弃、woTypeCode/bizPrefix
     * 置空（绑定不继承、前缀随重新绑定派生）；字段树重建为草稿行（sortNo = 同级序）；
     * 布局（含块目录）随载荷落新键——R13-c 剥绑定不剥块（块目录缺失则导入表单不可发布，Check13 拦）。
     */
    @Transactional
    fun import(
        body: JsonElement,
        formKey: String?,
    ): FormDefRow {
        val actor = ActorContext.require().username
        val now = OffsetDateTime.now(ZoneOffset.UTC)
        val payload = decodeExchangePayload(body)
        val targetKey = requireExchangeKey(formKey ?: payload.formKey)
        // 查重含已废弃行——废弃 key 不复用（与 create 同口径）
        if (defRepo.findByKey(targetKey, includeDeleted = true) != null) {
            throw KortexException(
                ErrorCodes.VALIDATION_FAILED,
                "表单键已存在：$targetKey",
                listOf(FieldIssue("formKey", "表单键已存在")),
            )
        }
        defRepo.insert(targetKey, importNameOf(body, targetKey), category = null, description = null, woTypeCode = null, actor, now)
        insertFieldTree(targetKey, payload.fields, parentKey = null, actor, now)
        payload.layout?.let { layoutRepo.insert(targetKey, it, actor, now) }
        return Objects.requireNonNull<FormDefRow>(defRepo.findByKey(targetKey))
    }

    /** `{formKey}-copy` 起步避撞递增（截断 ≤64；键查重含已废弃行） */
    internal fun nextCopyKey(formKey: String): String {
        val base = "$formKey-copy".take(64)
        var candidate = base
        var n = 2
        while (defRepo.findByKey(candidate, includeDeleted = true) != null) {
            candidate = "$base-$n"
            n += 1
        }
        return candidate
    }

    private fun copyName(sourceName: String): String = "${sourceName}副本".take(120)

    private fun insertFieldTree(
        formKey: String,
        fields: List<SnapshotField>,
        parentKey: String?,
        actor: String,
        now: OffsetDateTime,
    ) {
        fields.forEachIndexed { index, field ->
            fieldRepo.insert(
                formKey,
                field.fieldKey,
                parentKey,
                field.label,
                field.dataType,
                field.widget,
                field.required,
                field.readonly,
                field.hidden,
                field.dictKey,
                field.dictLeafOnly,
                field.semanticRole,
                field.sensitivityLevel,
                field.sortNo.takeIf { it > 0 } ?: (index + 1),
                field.groupName,
                field.extJson,
                actor,
                now,
            )
            insertFieldTree(formKey, field.children, field.fieldKey, actor, now)
        }
    }

    @Suppress("LongParameterList") // 交换快照装配入参 = 快照成员逐项（参数对象只加解包噪音）
    private fun buildSnapshot(
        def: FormDefRow,
        rows: List<FormFieldRow>,
        layout: JsonElement?,
        bindings: List<BindingEntry>,
        tableVersions: Map<String, Int>,
        declarations: List<BindingEntry>,
    ): FormSnapshot =
        FormSnapshot(
            formKey = def.formKey,
            version = def.currentVersion,
            woTypeCode = def.woTypeCode,
            bizPrefix = def.woTypeCode?.let { woTypePort.get(it)?.prefix },
            schemaVersion = schemaVersion,
            fields = FieldNode.build(rows, LayoutBlocks.spansOf(layout)),
            layout = layout,
            blocks = LayoutBlocks.parse(layout), // R13-c：块目录随快照整体携带（交换面与发布装配同源解析）
            bindings = bindings,
            declarations = declarations,
            tableVersions = tableVersions,
        )
}
