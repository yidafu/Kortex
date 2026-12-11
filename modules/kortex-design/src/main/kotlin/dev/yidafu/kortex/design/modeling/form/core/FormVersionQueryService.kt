package dev.yidafu.kortex.design.modeling.form.core

import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.design.modeling.form.core.snapshot.SnapshotAssembler
import dev.yidafu.kortex.design.modeling.form.core.snapshot.SnapshotField
import dev.yidafu.kortex.design.modeling.form.domain.repository.FormDefRepository
import dev.yidafu.kortex.design.modeling.form.domain.repository.FormVersionRepository
import dev.yidafu.kortex.design.modeling.form.domain.table.FormVersionRow
import java.time.OffsetDateTime
import kotlinx.serialization.json.JsonElement
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

/*
 * 版本读面（表单域 FormVersionQueryService 读面子集；diff/结构投影随 C1，缓存随 C 批）：
 * publishedBy/publishedAt = 版本行 create_by/create_time 投影（原仓同款）。
 */

@Service
class FormVersionQueryService(
    private val defRepo: FormDefRepository,
    private val versionRepo: FormVersionRepository,
) {
    data class VersionSummary(
        val version: Int,
        val publishedBy: String,
        val publishedAt: OffsetDateTime,
        val fieldCount: Int?,
    )

    @Transactional(readOnly = true)
    fun listVersions(formKey: String): List<VersionSummary> {
        defRepo.findByKey(formKey) ?: throw KortexException(FormErrorCodes.FORM_DEF_NOT_FOUND, "表单不存在：$formKey")
        return versionRepo.listByFormKey(formKey).map(::summaryOf)
    }

    /** 快照 JSON（= SnapshotPayload.json——schema 交换形态；A2 直读不缓存）*/
    @Transactional(readOnly = true)
    fun getVersionSnapshot(
        formKey: String,
        version: String,
    ): JsonElement {
        defRepo.findByKey(formKey) ?: throw KortexException(FormErrorCodes.FORM_DEF_NOT_FOUND, "表单不存在：$formKey")
        val versionNo = version.toIntOrNull() ?: throw KortexException(FormErrorCodes.FORM_VERSION_NOT_FOUND, "表单版本不存在：$formKey#$version")
        return requireVersionRow(formKey, versionNo).let { row -> SnapshotAssembler.parse(row.snapshot).json }
    }

    internal fun requireVersionRow(
        formKey: String,
        version: Int,
    ): FormVersionRow =
        versionRepo.findByVersion(formKey, version)
            ?: throw KortexException(FormErrorCodes.FORM_VERSION_NOT_FOUND, "表单版本不存在：$formKey#$version")

    /** 版本对比条目（服务端结构化 diff——字段集增/删/改 + 属性级变更明细；wire FormDiffEntry 同构） */
    data class DiffEntry(
        val path: String,
        val change: String,
        val before: String?,
        val after: String?,
        val label: String? = null,
        val parentFieldKey: String? = null,
        val changes: List<DiffPropertyChange> = emptyList(),
    )

    /** 属性级变更（property = label/dataType/widget/...；before/after 为字符串投影，null = 缺省） */
    data class DiffPropertyChange(
        val property: String,
        val before: String?,
        val after: String?,
    )

    data class DiffReport(
        val entries: List<DiffEntry>,
    )

    /**
     * 版本对比（base/target 版本号字符串——与 getVersionSnapshot 同解析口径）：
     * 键集增删 + 公共键投影（label/dataType/widget/required/readonly/hidden/dictKey/semanticRole/
     * sensitivityLevel/sortNo/extJson 指纹）变更；before/after = 字段投影 JSON（wire 非字符串值序列化语义）。
     */
    @Transactional(readOnly = true)
    fun diff(
        formKey: String,
        base: String,
        target: String,
    ): DiffReport {
        defRepo.findByKey(formKey) ?: throw KortexException(FormErrorCodes.FORM_DEF_NOT_FOUND, "表单不存在：$formKey")
        val baseNo = requireVersionNumber(base)
        val targetNo = requireVersionNumber(target)
        val baseFields = snapshotFields(formKey, baseNo)
        val targetFields = snapshotFields(formKey, targetNo)
        return DiffReport(diffFieldMaps(baseFields, targetFields))
    }

    private fun snapshotFields(
        formKey: String,
        versionNo: Int,
    ): Map<String, SnapshotField> =
        SnapshotAssembler
            .fieldsOf(SnapshotAssembler.parse(requireVersionRow(formKey, versionNo).snapshot))
            .associateBy { it.fieldKey }

    private fun summaryOf(row: FormVersionRow): VersionSummary =
        VersionSummary(
            version = row.version,
            publishedBy = row.createBy,
            publishedAt = row.createTime,
            fieldCount =
                runCatching { SnapshotAssembler.fieldsOf(SnapshotAssembler.parse(row.snapshot)).size }.getOrNull(),
        )
}

/** 版本号解析（非数 → 40426；纯函数直测双臂） */
internal fun requireVersionNumber(version: String): Int =
    version.toIntOrNull() ?: throw KortexException(FormErrorCodes.FORM_VERSION_NOT_FOUND, "表单版本不存在：#$version")

/** 版本 diff 纯函数（键集增删 + 公共键投影变更；零仓储依赖——纯测直测面） */
internal fun diffFieldMaps(
    base: Map<String, SnapshotField>,
    target: Map<String, SnapshotField>,
): List<FormVersionQueryService.DiffEntry> {
    val entries = mutableListOf<FormVersionQueryService.DiffEntry>()
    for (key in (base.keys - target.keys).sorted()) {
        val field = base.getValue(key)
        entries.add(
            FormVersionQueryService.DiffEntry(
                path = key,
                change = "REMOVED",
                before = projectionOf(field),
                after = null,
                label = field.label,
                parentFieldKey = field.parentFieldKey,
            ),
        )
    }
    for (key in (target.keys - base.keys).sorted()) {
        val field = target.getValue(key)
        entries.add(
            FormVersionQueryService.DiffEntry(
                path = key,
                change = "ADDED",
                before = null,
                after = projectionOf(field),
                label = field.label,
                parentFieldKey = field.parentFieldKey,
            ),
        )
    }
    for (key in (base.keys intersect target.keys).sorted()) {
        val before = base.getValue(key)
        val after = target.getValue(key)
        val changes = propertyChangesOf(before, after)
        if (changes.isNotEmpty()) {
            entries.add(
                FormVersionQueryService.DiffEntry(
                    path = key,
                    change = "MODIFIED",
                    before = projectionOf(before),
                    after = projectionOf(after),
                    label = after.label,
                    parentFieldKey = after.parentFieldKey,
                    changes = changes,
                ),
            )
        }
    }
    return entries
}

/** 属性级差异（快照字段全属性；值 = 字符串投影，null = 缺省） */
private fun propertyChangesOf(
    before: SnapshotField,
    after: SnapshotField,
): List<FormVersionQueryService.DiffPropertyChange> {
    val afterValues = propertyValuesOf(after).toMap()
    return propertyValuesOf(before).mapNotNull { (property, beforeValue) ->
        val afterValue = afterValues[property]
        if (beforeValue == afterValue) {
            null
        } else {
            FormVersionQueryService.DiffPropertyChange(property, beforeValue, afterValue)
        }
    }
}

private fun propertyValuesOf(field: SnapshotField): List<Pair<String, String?>> =
    listOf(
        "label" to field.label,
        "parentFieldKey" to field.parentFieldKey,
        "dataType" to field.dataType,
        "widget" to field.widget,
        "required" to field.required.toString(),
        "readonly" to field.readonly.toString(),
        "hidden" to field.hidden.toString(),
        "dictKey" to field.dictKey,
        "semanticRole" to field.semanticRole,
        "sensitivityLevel" to field.sensitivityLevel,
        "sortNo" to field.sortNo.toString(),
        "groupName" to field.groupName,
        "span" to field.span.toString(),
        "extJson" to field.extJson?.toString(),
    )

private fun projectionOf(field: SnapshotField): String =
    listOfNotNull(
        field.label,
        field.dataType,
        field.widget,
        "required=${field.required}",
        "readonly=${field.readonly}",
        "hidden=${field.hidden}",
        field.dictKey?.let { "dict=$it" },
        field.semanticRole?.let { "semantic=$it" },
        "sensitivity=${field.sensitivityLevel}",
        "sortNo=${field.sortNo}",
    ).joinToString("|")
