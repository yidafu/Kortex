package dev.yidafu.kortex.design.modeling.form.core

import dev.yidafu.kortex.design.modeling.form.core.snapshot.SnapshotAssembler
import dev.yidafu.kortex.design.modeling.form.core.snapshot.SnapshotField
import dev.yidafu.kortex.design.modeling.form.domain.repository.FormDefRepository
import dev.yidafu.kortex.design.modeling.form.domain.repository.FormFieldRepository
import dev.yidafu.kortex.design.modeling.form.domain.repository.FormVersionRepository
import dev.yidafu.kortex.design.modeling.form.domain.table.FormFieldRow
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

/*
 * 字段级引用分析（wire FormReference：formKey/formName/fieldKey/widget/state——P1 前仅表单侧维度，
 * 流程引用反查随流程域 api 落码聚合；M03 §4.9 治理面）：
 * 草稿现态扫描（非废弃行，state=DRAFT）+ 最新发布版快照扫描（state=PUBLISHED）双通道；
 * 五过滤维度至少给一——防无界全表扫。
 */

/** 过滤维度包（五维平铺参数收参对象——detekt LongParameterList 收口；纯测直测维度矩阵） */
internal data class RefFilter(
    val dictKey: String?,
    val dataType: String?,
    val fieldKey: String?,
    val widget: String?,
    val sensitiveLevel: String?,
) {
    /** 全空 = 无过滤维度（治理面拒绝防全表扫） */
    val isUnfiltered: Boolean
        get() = listOf(dictKey, dataType, fieldKey, widget, sensitiveLevel).all { it == null }

    fun matches(field: SnapshotField): Boolean =
        listOf(
            dictKey == null || field.dictKey == dictKey,
            dataType == null || field.dataType == dataType,
            fieldKey == null || field.fieldKey == fieldKey,
            widget == null || field.widget == widget,
            sensitiveLevel == null || field.sensitivityLevel == sensitiveLevel,
        ).all { it }
}

/** 分页全表扫描（页满推进 / 页半终止双臂——泛化纯函数纯测直测；SCAN_PAGE_SIZE 页大小由调用方传） */
internal fun <T> scanAllPages(
    pageSize: Int,
    fetch: (Int) -> List<T>,
    visit: (T) -> Unit,
) {
    var page = 1
    while (true) {
        val rows = fetch(page)
        if (rows.isEmpty()) break
        rows.forEach(visit)
        if (rows.size < pageSize) break
        page += 1
    }
}

@Service
class FormReferenceAnalyzer(
    private val defRepo: FormDefRepository,
    private val fieldRepo: FormFieldRepository,
    private val versionRepo: FormVersionRepository,
) {
    data class Reference(
        val formKey: String,
        val formName: String?,
        val fieldKey: String,
        val widget: String?,
        val state: String,
    )

    @Transactional(readOnly = true)
    fun references(
        dictKey: String?,
        dataType: String?,
        fieldKey: String?,
        widget: String?,
        sensitiveLevel: String?,
    ): List<Reference> {
        val filter = RefFilter(dictKey, dataType, fieldKey, widget, sensitiveLevel)
        if (filter.isUnfiltered) return emptyList()
        val out = mutableListOf<Reference>()
        scanAllPages(SCAN_PAGE_SIZE, { page -> defRepo.list(page, SCAN_PAGE_SIZE, null, null).first }) { def ->
            out += draftHits(def.formKey, def.name, filter)
            out += publishedHits(def.formKey, def.name, filter)
        }
        return out.distinctBy { Triple(it.formKey, it.fieldKey, it.state) }
    }

    private fun draftHits(
        formKey: String,
        formName: String,
        filter: RefFilter,
    ): List<Reference> =
        fieldRepo
            .listByFormKey(formKey, includeDeprecated = false)
            .filter { filter.matches(it.toSnapshotField()) }
            .map { Reference(formKey, formName, it.fieldKey, it.widget, STATE_DRAFT) }

    private fun publishedHits(
        formKey: String,
        formName: String,
        filter: RefFilter,
    ): List<Reference> {
        val latest = versionRepo.listByFormKey(formKey).maxByOrNull { it.version } ?: return emptyList()
        val fields =
            runCatching { SnapshotAssembler.fieldsOf(SnapshotAssembler.parse(latest.snapshot)) }.getOrDefault(emptyList())
        return fields
            .filter(filter::matches)
            .map { Reference(formKey, formName, it.fieldKey, it.widget, STATE_PUBLISHED) }
    }

    private fun FormFieldRow.toSnapshotField(): SnapshotField =
        SnapshotField(
            fieldKey = fieldKey,
            label = label,
            dataType = dataType,
            widget = widget,
            required = requiredFlag,
            readonly = readonlyFlag,
            hidden = hiddenFlag,
            parentFieldKey = parentFieldKey,
            dictKey = dictKey,
            dictLeafOnly = dictLeafOnly,
            semanticRole = semanticRole,
            sensitivityLevel = sensitivityLevel,
            sortNo = sortNo,
            groupName = groupName,
            extJson = extJson,
        )

    private companion object {
        const val SCAN_PAGE_SIZE = 200
        const val STATE_DRAFT = "DRAFT"
        const val STATE_PUBLISHED = "PUBLISHED"
    }
}
