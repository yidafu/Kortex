package dev.yidafu.kortex.design.modeling.form.core

import dev.yidafu.kortex.common.api.FieldIssue
import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.common.json.KJson
import dev.yidafu.kortex.design.modeling.form.core.snapshot.FieldNode
import dev.yidafu.kortex.design.modeling.form.core.snapshot.SnapshotBlock
import dev.yidafu.kortex.design.modeling.form.core.snapshot.SnapshotField
import dev.yidafu.kortex.design.modeling.form.core.spec.FieldSaveCmd
import dev.yidafu.kortex.design.modeling.form.domain.repository.FormDefRepository
import dev.yidafu.kortex.design.modeling.form.domain.table.FormFieldRow
import java.time.OffsetDateTime
import java.time.ZoneOffset
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

/*
 * 草稿预览 dry-run（服务端组装渲染包，不写任何表）：
 * 与本地预览的差异 = 服务端按发布同源树构建（FieldNode/块目录/跨列），并把保存前校验
 * （字段谓词族 + 布局形态）的字段级 issues 一并返回——renderPackage 恒下发，问题不阻断预览。
 * 只读事务；不做绑定/发布校验（预览渲染不消费绑定行）。
 */
data class FormPreviewCmd(
    val fields: List<FieldSaveCmd>,
    val layout: JsonElement?,
)

data class FormPreviewResultValue(
    val renderPackage: JsonElement,
    val issues: List<FieldIssue>,
)

@Service
class FormPreviewService(
    private val defRepo: FormDefRepository,
    private val fieldService: FormFieldService,
    private val layoutService: FormLayoutService,
) {
    @Transactional(readOnly = true)
    fun preview(
        formKey: String,
        cmd: FormPreviewCmd,
    ): FormPreviewResultValue {
        val def =
            defRepo.findByKey(formKey) ?: throw KortexException(FormErrorCodes.FORM_DEF_NOT_FOUND, "表单不存在：$formKey")
        val issues = mutableListOf<FieldIssue>()
        issues += previewIssuesOf { fieldService.validateFields(def, cmd.fields) }
        cmd.layout?.let { layout -> issues += previewIssuesOf { layoutService.validateLayout(layout) } }
        return FormPreviewResultValue(assemble(formKey, def.currentVersion, cmd), issues)
    }

    private fun assemble(
        formKey: String,
        currentVersion: Int,
        cmd: FormPreviewCmd,
    ): JsonElement {
        val now = OffsetDateTime.now(ZoneOffset.UTC)
        val rows = cmd.fields.map { it.toPreviewRow(formKey, now) }
        val fields = FieldNode.build(rows, LayoutBlocks.spansOf(cmd.layout))
        val blocks = LayoutBlocks.parse(cmd.layout)
        val fieldList = KJson.default.encodeToJsonElement(ListSerializer(SnapshotField.serializer()), fields)
        val blockList = KJson.default.encodeToJsonElement(ListSerializer(SnapshotBlock.serializer()), blocks)
        val paths = JsonArray(leafPaths(fields).map { JsonPrimitive(it) })
        return buildJsonObject {
            put(
                "bindingRef",
                buildJsonObject {
                    put("processDefKey", "designer-preview")
                    put("processVersion", 0)
                    put("nodeKey", "preview")
                },
            )
            put(
                "formRef",
                buildJsonObject {
                    put("formKey", formKey)
                    put("formVersion", currentVersion)
                    put("schemaVersion", 0)
                },
            )
            put(
                "nodeContext",
                buildJsonObject {
                    put("viewMode", "START")
                    put("isHandler", true)
                    put("displayFields", paths)
                    put("editableFields", paths)
                },
            )
            put(
                "form",
                buildJsonObject {
                    put("fields", fieldList)
                    put("blocks", blockList)
                },
            )
            put("data", buildJsonObject { put("main", buildJsonObject {}) })
        }
    }

    private fun FieldSaveCmd.toPreviewRow(
        formKey: String,
        now: OffsetDateTime,
    ): FormFieldRow =
        FormFieldRow(
            id = 0,
            formKey = formKey,
            fieldKey = fieldKey,
            parentFieldKey = parentFieldKey,
            label = label,
            dataType = dataType,
            widget = widget,
            requiredFlag = required,
            readonlyFlag = readonly,
            hiddenFlag = hidden,
            dictKey = dictKey,
            dictLeafOnly = dictLeafOnly,
            semanticRole = semanticRole,
            sensitivityLevel = sensitivityLevel,
            sortNo = sortNo,
            groupName = groupName,
            deprecated = false,
            extJson = extJson,
            versionNo = 0,
            createBy = "preview",
            createTime = now,
            updateBy = "preview",
            updateTime = now,
        )

    private fun leafPaths(
        fields: List<SnapshotField>,
        prefix: String = "",
    ): List<String> =
        fields.flatMap { field ->
            val path = if (prefix.isEmpty()) field.fieldKey else "$prefix.${field.fieldKey}"
            if (field.children.isEmpty()) listOf(path) else leafPaths(field.children, path)
        }
}

/** 预览校验异常 → 字段级 issues（无明细 = 空集；dry-run 不因单条谓词失败中断——纯函数直测） */
internal fun previewIssuesOf(block: () -> Unit): List<FieldIssue> =
    try {
        block()
        emptyList()
    } catch (ex: KortexException) {
        ex.issues.orEmpty()
    }
