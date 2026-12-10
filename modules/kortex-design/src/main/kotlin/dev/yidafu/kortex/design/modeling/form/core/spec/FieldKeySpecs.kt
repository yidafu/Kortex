package dev.yidafu.kortex.design.modeling.form.core.spec

import dev.yidafu.kortex.common.api.FieldIssue
import dev.yidafu.kortex.design.modeling.form.core.snapshot.SnapshotField
import dev.yidafu.kortex.design.modeling.form.domain.table.FormFieldRow
import dev.yidafu.kortex.design.modeling.table.core.CompatMatrix
import dev.yidafu.kortex.design.modeling.table.core.TableValidator
import kotlinx.serialization.json.JsonElement

/*
 * 字段键/标记规格谓词族（行为对齐原仓 FormDraftChecks）：
 * 草稿保存与发布校验 #1/#7/#10 双闸共用同一谓词——「草稿拦一次、发布兜底存量」。
 */

/** 保存/发布共用的字段编辑指令（web 层 Wire → Domain 映射目标） */
data class FieldSaveCmd(
    val fieldKey: String,
    val parentFieldKey: String?,
    val label: String,
    val dataType: String,
    val widget: String,
    val required: Boolean,
    val readonly: Boolean,
    val hidden: Boolean,
    val dictKey: String?,
    val dictLeafOnly: Boolean,
    val semanticRole: String?,
    val sensitivityLevel: String,
    val sortNo: Int,
    val groupName: String?,
    val extJson: JsonElement?,
)

object FieldKeySpecs {
    /** 段级正则：小写字母开头，[a-z0-9_]，段长 ≤64（行为对齐原仓 KEY_SEGMENT） */
    private val KEY_SEGMENT = Regex("^[a-z][a-z0-9_]{0,63}$")

    /** 子表列路径上限 = 三段 64×3 + 2 分隔点 */
    private const val PATH_MAX = 196

    /** 平台保留前缀（kx_ 段禁用，2026-10-16 裁定） */
    private const val PLATFORM_PREFIX = "kx_"

    const val DATA_TYPE_SUBTABLE = "subtable"
    const val DATA_TYPE_DATETIME = "datetime"
    const val SEMANTIC_ROLE_DEADLINE = "deadline"

    /**
     * 键合法性聚检（发布校验 #1 / 草稿保存双闸）：
     * 段级正则 · 路径 ≤196 · 行内唯一 · 末段保留字 · 平台前缀 · 子表列父字段存在性。
     */
    fun keyIssues(cmds: List<FieldSaveCmd>): List<FieldIssue> {
        val issues = mutableListOf<FieldIssue>()
        val seen = HashSet<String>()
        val keys = cmds.map { it.fieldKey }.toSet()
        for (cmd in cmds) {
            val key = cmd.fieldKey
            if (key.length > PATH_MAX) {
                issues += FieldIssue(key, "字段键路径超上限 ${PATH_MAX}：$key")
                continue
            }
            val segments = key.split('.')
            segments.forEachIndexed { idx, seg ->
                if (!KEY_SEGMENT.matches(seg)) {
                    issues += FieldIssue(key, "字段键第 ${idx + 1} 段不合法（小写字母开头，a-z0-9_，≤64 位）：$seg")
                }
                if (seg.startsWith(PLATFORM_PREFIX)) {
                    issues += FieldIssue(key, "字段键禁止平台保留前缀 ${PLATFORM_PREFIX}：$seg")
                }
            }
            val lastSegment = segments.last()
            if (TableValidator.isReservedWord(lastSegment)) {
                issues += FieldIssue(key, "字段键末段命中 PG 保留字：$lastSegment")
            }
            if (!seen.add(key)) {
                issues += FieldIssue(key, "字段键重复：$key")
            }
            val parent = cmd.parentFieldKey ?: continue
            if (parent !in keys) {
                issues += FieldIssue(key, "子表列父字段不存在：$parent")
            } else if (cmds.first { it.fieldKey == parent }.dataType != DATA_TYPE_SUBTABLE) {
                issues += FieldIssue(key, "仅子表字段可挂子列（父字段 $parent 非子表）")
            }
        }
        return issues
    }

    /**
     * dataType 封闭集校验（草稿保存前置，42201）：值须 ∈ CompatMatrix.entries 键集（20 值，单一真相）。
     * 保存期即拦，避免「存得进、绑列才报 42201 类型不相容」的滞后反馈（如误写 json / jsonb / 数字型别名）。
     */
    fun dataTypeIssues(cmds: List<FieldSaveCmd>): List<FieldIssue> =
        cmds
            .filter { it.dataType !in CompatMatrix.entries }
            .map {
                FieldIssue(
                    it.fieldKey,
                    "dataType 不在封闭集：${it.dataType}（合法值 ${CompatMatrix.entries.size} 种，如 string/text/enum/attachment/geo_point）",
                )
            }

    /** 截止时间标记规约（#10 / 草稿双闸，42246）：仅 datetime、每表单 ≤1 */
    fun deadlineIssues(cmds: List<FieldSaveCmd>): List<FieldIssue> {
        val issues = mutableListOf<FieldIssue>()
        val markers = cmds.filter { it.semanticRole == SEMANTIC_ROLE_DEADLINE }
        for (marker in markers) {
            if (marker.dataType != DATA_TYPE_DATETIME) {
                issues += FieldIssue(marker.fieldKey, "截止时间标记仅可挂 datetime 字段（当前 ${marker.dataType}）")
            }
        }
        if (markers.size > 1) {
            issues += FieldIssue(markers.first().fieldKey, "每表单至多一个截止时间标记（当前 ${markers.size} 个）")
        }
        return issues
    }

    /** 已发布 dataType 不可变（#2 兜底 / 草稿拦截）：返回 (fieldKey → 已发布类型) 冲突清单 */
    fun immutabilityConflicts(
        cmds: List<FieldSaveCmd>,
        publishedTypes: Map<String, String>,
    ): List<Pair<String, Pair<String, String>>> =
        cmds.mapNotNull { cmd ->
            val published = publishedTypes[cmd.fieldKey] ?: return@mapNotNull null
            if (published != cmd.dataType) cmd.fieldKey to (published to cmd.dataType) else null
        }

    /** 草稿现态行的指纹投影（hasDraftChanges 比对基元；含 ext_json——U3 口径） */
    data class FieldFingerprint(
        val fieldKey: String,
        val parentFieldKey: String?,
        val label: String,
        val dataType: String,
        val widget: String,
        val required: Boolean,
        val readonly: Boolean,
        val hidden: Boolean,
        val dictKey: String?,
        val semanticRole: String?,
        val sensitivityLevel: String,
        val sortNo: Int,
        val groupName: String?,
        val extJson: String?,
    )

    fun fingerprintOf(row: FormFieldRow): FieldFingerprint =
        FieldFingerprint(
            fieldKey = row.fieldKey,
            parentFieldKey = row.parentFieldKey,
            label = row.label,
            dataType = row.dataType,
            widget = row.widget,
            required = row.requiredFlag,
            readonly = row.readonlyFlag,
            hidden = row.hiddenFlag,
            dictKey = row.dictKey,
            semanticRole = row.semanticRole,
            sensitivityLevel = row.sensitivityLevel,
            sortNo = row.sortNo,
            groupName = row.groupName,
            extJson = row.extJson?.toString(),
        )

    /** 快照字段同投影（hasDraftChanges 与上版快照比对的同基元） */
    fun fingerprintOf(field: SnapshotField): FieldFingerprint =
        FieldFingerprint(
            fieldKey = field.fieldKey,
            parentFieldKey = field.parentFieldKey,
            label = field.label,
            dataType = field.dataType,
            widget = field.widget,
            required = field.required,
            readonly = field.readonly,
            hidden = field.hidden,
            dictKey = field.dictKey,
            semanticRole = field.semanticRole,
            sensitivityLevel = field.sensitivityLevel,
            sortNo = field.sortNo,
            groupName = field.groupName,
            extJson = field.extJson?.toString(),
        )
}

/** 行 → 保存指令（发布校验对草稿现态复用同一谓词族的桥接） */
fun FormFieldRow.toSaveCmd(): FieldSaveCmd =
    FieldSaveCmd(
        fieldKey = fieldKey,
        parentFieldKey = parentFieldKey,
        label = label,
        dataType = dataType,
        widget = widget,
        required = requiredFlag,
        readonly = readonlyFlag,
        hidden = hiddenFlag,
        dictKey = dictKey,
        dictLeafOnly = dictLeafOnly,
        semanticRole = semanticRole,
        sensitivityLevel = sensitivityLevel,
        sortNo = sortNo,
        groupName = groupName,
        extJson = extJson,
    )
