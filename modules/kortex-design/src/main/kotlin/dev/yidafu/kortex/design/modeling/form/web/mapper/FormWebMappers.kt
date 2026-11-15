package dev.yidafu.kortex.design.modeling.form.web.mapper

import dev.yidafu.kortex.design.api.model.DataType
import dev.yidafu.kortex.design.api.model.FormDef
import dev.yidafu.kortex.design.api.model.FormDiffEntry
import dev.yidafu.kortex.design.api.model.FormDiffReport
import dev.yidafu.kortex.design.api.model.FormFieldBinding
import dev.yidafu.kortex.design.api.model.FormFieldRow
import dev.yidafu.kortex.design.api.model.FormReference
import dev.yidafu.kortex.design.api.model.FormVersionSummary
import dev.yidafu.kortex.design.api.model.FormWidget
import dev.yidafu.kortex.design.api.model.FormWidgetDetail
import dev.yidafu.kortex.design.api.model.PublishIssue
import dev.yidafu.kortex.design.api.model.PublishResult
import dev.yidafu.kortex.design.api.model.WidgetReference
import dev.yidafu.kortex.design.modeling.form.core.FormDefService
import dev.yidafu.kortex.design.modeling.form.core.FormPublishService
import dev.yidafu.kortex.design.modeling.form.core.FormReferenceAnalyzer
import dev.yidafu.kortex.design.modeling.form.core.FormVersionQueryService
import dev.yidafu.kortex.design.modeling.form.core.binding.FieldBindingService
import dev.yidafu.kortex.design.modeling.form.core.publish.PublishIssueValue
import dev.yidafu.kortex.design.modeling.form.core.spec.FieldSaveCmd
import dev.yidafu.kortex.design.modeling.form.domain.table.FieldBindingRow
import dev.yidafu.kortex.design.modeling.form.domain.table.FormDefRow
import dev.yidafu.kortex.design.modeling.form.domain.table.FormFieldRow as DomainFieldRow
import dev.yidafu.kortex.design.modeling.form.domain.table.FormWidgetRow
import java.time.OffsetDateTime
import kotlinx.datetime.Instant

/*
 * form 子域 Wire↔Domain 映射收口（架构规则 5/6：web/mapper 一层收编；Domain* 别名规则）。
 * 时间载体换算 = kotlinx Instant.fromEpochMilliseconds（AGENTS 技术栈定式——kotlinx-datetime 0.7+ 无 java 互转扩展）。
 */

private fun OffsetDateTime.toKotlinInstant(): Instant = Instant.fromEpochMilliseconds(toInstant().toEpochMilli())

fun FormDefRow.toWire(
    bizPrefix: String?,
    schemaReady: Boolean,
): FormDef =
    FormDef(
        formKey = formKey,
        name = name,
        status = FormDef.Status.valueOf(status.name),
        currentVersion = currentVersion,
        versionNo = versionNo,
        description = description,
        category = category,
        woTypeCode = woTypeCode,
        bizPrefix = bizPrefix,
        fieldsFinalized = fieldsFinalized,
        schemaReady = schemaReady,
        source = FormDef.Source.valueOf(source.name),
        processDefinition = null, // 流程绑定反查随流程域（去流程化 R1；A2 无供给面）
        updateTime = updateTime.toKotlinInstant(),
    )

fun DomainFieldRow.toWire(): FormFieldRow =
    FormFieldRow(
        fieldKey = fieldKey,
        label = label,
        dataType = dataType,
        widget = widget,
        parentFieldKey = parentFieldKey,
        required = requiredFlag,
        readonly = readonlyFlag,
        hidden = hiddenFlag,
        dictKey = dictKey,
        dictLeafOnly = dictLeafOnly,
        semanticRole = semanticRole,
        sensitiveLevel = sensitivityLevel,
        sortNo = sortNo,
        groupName = groupName,
        extJson = extJson,
        deprecated = deprecated,
    )

fun FormFieldRow.toCmd(): FieldSaveCmd =
    FieldSaveCmd(
        fieldKey = fieldKey,
        parentFieldKey = parentFieldKey,
        label = label,
        dataType = dataType,
        widget = widget,
        required = required ?: false,
        readonly = readonly ?: false,
        hidden = hidden ?: false,
        dictKey = dictKey,
        dictLeafOnly = dictLeafOnly ?: true,
        semanticRole = semanticRole,
        sensitivityLevel = sensitiveLevel ?: "NONE",
        sortNo = sortNo ?: 0,
        groupName = groupName,
        extJson = extJson,
    )

fun FormVersionQueryService.VersionSummary.toWire(): FormVersionSummary =
    FormVersionSummary(
        version = version,
        status = null,
        publishedBy = publishedBy,
        publishedAt = publishedAt.toKotlinInstant(),
        fieldCount = fieldCount,
        remark = null,
    )

fun PublishIssueValue.toWire(): PublishIssue =
    PublishIssue(
        checkId = checkId,
        level =
            if (level == "WARN") {
                PublishIssue.Level.WARN
            } else {
                PublishIssue.Level.ERROR
            },
        message = message,
        fieldKey = fieldKey,
        nodeKey = nodeKey,
    )

fun FormPublishService.PublishResultValue.toWire(): PublishResult =
    PublishResult(
        published = published,
        issues = issues.map { it.toWire() },
        version = version,
    )

fun FieldBindingRow.toWire(): FormFieldBinding = FormFieldBinding(fieldKey, tableName, columnName)

fun FormVersionQueryService.DiffEntry.toWire(): FormDiffEntry = FormDiffEntry(path, FormDiffEntry.Change.forValue(change), before, after)

fun FormVersionQueryService.DiffReport.toWire(): FormDiffReport = FormDiffReport(propertyEntries = entries.map { it.toWire() })

fun FormReferenceAnalyzer.Reference.toWire(): FormReference = FormReference(formKey, fieldKey, state, formName, widget)

fun FormFieldBinding.toCmd(): FieldBindingService.BindingCmd = FieldBindingService.BindingCmd(fieldKey, tableName, columnName)

private fun List<String>.toWireDataTypes(): List<DataType> = map { DataType.forValue(it) }

fun FormWidgetRow.toWire(): FormWidget =
    FormWidget(
        id = id,
        widgetKey = widgetKey,
        name = name,
        dataTypes = dataTypes.toWireDataTypes(),
        source = FormWidget.Source.valueOf(source.name),
        status = FormWidget.Status.valueOf(status.name),
        versionNo = versionNo,
        description = description,
        icon = icon,
        category = category,
        sortNo = sortNo,
        defaultFor = defaultFor?.toWireDataTypes(),
        dictStructure = dictStructure?.let { FormWidget.DictStructure.valueOf(it) },
        renderer = renderer,
        pluginId = pluginId,
    )

fun FormWidgetRow.toDetail(references: List<Pair<String, String>>): FormWidgetDetail =
    FormWidgetDetail(
        id = id,
        widgetKey = widgetKey,
        name = name,
        dataTypes = dataTypes.toWireDataTypes(),
        source = FormWidgetDetail.Source.valueOf(source.name),
        status = FormWidgetDetail.Status.valueOf(status.name),
        versionNo = versionNo,
        referenceCount = references.size.toLong(),
        references = references.map { (formKey, fieldKey) -> WidgetReference(formKey = formKey, fieldKey = fieldKey) },
        description = description,
        icon = icon,
        category = category,
        sortNo = sortNo,
        defaultFor = defaultFor?.toWireDataTypes(),
        dictStructure = dictStructure?.let { FormWidgetDetail.DictStructure.valueOf(it) },
        configSchema = configSchema,
        renderer = renderer,
        pluginId = pluginId,
    )

/** 详情投影便捷映射（bizPrefix/schemaReady 供给方 = FormDefService.getDetail） */
fun FormDefService.FormDetailView.toWire(): FormDef = row.toWire(bizPrefix, schemaReady)
