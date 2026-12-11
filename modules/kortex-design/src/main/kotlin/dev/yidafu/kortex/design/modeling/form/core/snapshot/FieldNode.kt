package dev.yidafu.kortex.design.modeling.form.core.snapshot

import dev.yidafu.kortex.design.modeling.form.domain.table.FormFieldRow

/*
 * 字段树 Composite（表单域 snapshot/FieldNode；行为承原仓 SnapshotFieldCodec）：
 * 行集 → 树组装（parent_field_key 逆操作）；两层上限由发布校验 #7 保证（构建方约定，
 * 孤儿行〔父键缺失〕平铺挂顶层不丢弃——容错不炸快照）。
 */

object FieldNode {
    /** 行集 → 树（顶层序 = sortNo, fieldKey；孤儿行〔父键不在行集内〕平铺挂顶层不丢弃） */
    fun build(
        rows: List<FormFieldRow>,
        spans: Map<String, Int> = emptyMap(),
    ): List<SnapshotField> {
        val sorted = rows.sortedWith(compareBy({ it.sortNo }, { it.fieldKey }))
        val keySet = rows.map { it.fieldKey }.toSet()
        val byParent = sorted.groupBy { it.parentFieldKey }
        val topLevel =
            (byParent[null].orEmpty() + sorted.filter { row -> row.parentFieldKey != null && row.parentFieldKey !in keySet })
                .sortedWith(compareBy({ it.sortNo }, { it.fieldKey }))
        return topLevel.map { it.toNode(byParent, spans) }
    }

    private fun FormFieldRow.toNode(
        childrenOf: Map<String?, List<FormFieldRow>>,
        spans: Map<String, Int>,
    ): SnapshotField =
        SnapshotField(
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
            span = spans[fieldKey] ?: 1,
            extJson = extJson,
            children = childrenOf[fieldKey].orEmpty().map { it.toNode(childrenOf, spans) },
        )

    /** 树 → 扁平行（深度优先；diff / 不可变校验 / 指纹比对共用） */
    fun flatten(fields: List<SnapshotField>): List<SnapshotField> = fields.flatMap { listOf(it) + flatten(it.children) }
}
