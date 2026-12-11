package dev.yidafu.kortex.design.modeling.form.core

import dev.yidafu.kortex.common.api.FieldIssue
import dev.yidafu.kortex.design.modeling.form.core.snapshot.SnapshotBlock
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/*
 * 布局块目录载体（R13 表单侧；C7 P6.3 最小批 + 栅格批）：
 * 块不独立成资产（R13-c）——目录平铺承载于 kx_form_layout.layout_tree jsonb 的 blocks 段
 * （`{blocks:[{blockKey,title,sortNo,columns}], fieldSpans:{fieldKey:span}}`），
 * 随 form_version 快照（FormSnapshot.blocks / fields.span）。
 * 双闸同源本文件：草稿拦一次（FormLayoutService.saveLayout 形态守卫）+ 发布兜底存量
 * （发布 ctx 预载 blocks → Check13 消费）；解析容错降档（无守卫的 legacy 存量行坏条目跳过），
 * 形态约束由 saveLayout 面保证。
 */

object LayoutBlocks {
    /** 块数上限（对齐 FormLayoutService 节点数上限的防滥用护栏口径） */
    const val MAX_BLOCKS = 32

    /** 栅格列数上限（1/2/3；跨列 span 同域） */
    const val MAX_COLUMNS = 3

    /** 目录段键（layout_tree 顶层） */
    private const val FIELD = "blocks"

    /** 跨列段键（layout_tree 顶层：fieldKey → span） */
    private const val SPANS = "fieldSpans"

    /** 目录解析（发布 ctx 预载 / 交换面导出快照同源；坏条目跳过不抛） */
    fun parse(layout: JsonElement?): List<SnapshotBlock> {
        val entries = (layout as? JsonObject)?.get(FIELD) as? JsonArray ?: return emptyList()
        return entries.mapNotNull { entry ->
            val obj = entry as? JsonObject ?: return@mapNotNull null
            val key = (obj["blockKey"] as? JsonPrimitive)?.content.orEmpty()
            if (key.isBlank()) return@mapNotNull null
            val columns = (obj["columns"] as? JsonPrimitive)?.content?.toIntOrNull()?.coerceIn(1, MAX_COLUMNS) ?: 1
            SnapshotBlock(
                blockKey = key,
                title = (obj["title"] as? JsonPrimitive)?.content.orEmpty(),
                sortNo = (obj["sortNo"] as? JsonPrimitive)?.content?.toIntOrNull() ?: 0,
                columns = columns,
            )
        }
    }

    /** 跨列段解析（字段键 → span；非法条目跳过，渲染端按块列数再收窄） */
    fun spansOf(layout: JsonElement?): Map<String, Int> {
        val spans = (layout as? JsonObject)?.get(SPANS) as? JsonObject ?: return emptyMap()
        return spans
            .mapNotNull { (key, value) ->
                val span = (value as? JsonPrimitive)?.content?.toIntOrNull() ?: return@mapNotNull null
                if (key.isBlank() || !isValidSpan(span)) return@mapNotNull null
                key to span
            }.toMap()
    }

    /** saveLayout 形态守卫（42201 聚检——与节点数上限同款口径；空目录放行，发布 Check13 拦） */
    fun shapeIssues(layout: JsonElement): List<FieldIssue> {
        val obj = layout as? JsonObject
        val blocks = obj?.get(FIELD)
        val issues = mutableListOf<FieldIssue>()
        if (blocks != null) {
            issues += blockIssues(blocks)
        }
        issues += spanIssues(obj?.get(SPANS))
        return issues
    }

    private fun blockIssues(blocks: JsonElement): List<FieldIssue> {
        val entries =
            blocks as? JsonArray
                ?: return listOf(FieldIssue(issuePath(null), "blocks 必须为对象数组"))
        if (entries.size > MAX_BLOCKS) {
            return listOf(FieldIssue(issuePath(null), "内容块数超上限（${entries.size} > $MAX_BLOCKS）"))
        }
        val issues = mutableListOf<FieldIssue>()
        val seen = HashSet<String>()
        entries.forEachIndexed { index, entry ->
            val obj = entry as? JsonObject
            val key = (obj?.get("blockKey") as? JsonPrimitive)?.content.orEmpty()
            val title = (obj?.get("title") as? JsonPrimitive)?.content.orEmpty()
            val sortNo = obj?.get("sortNo") as? JsonPrimitive
            val columns = obj?.get("columns") as? JsonPrimitive
            val columnsValue = columns?.content?.toIntOrNull()
            when {
                obj == null -> {
                    issues += FieldIssue(issuePath(index), "内容块必须为对象")
                }

                key.isBlank() -> {
                    issues += FieldIssue(issuePath(index), "blockKey 必须为非空字符串")
                }

                title.isBlank() -> {
                    issues += FieldIssue(issuePath(index), "title 必须为非空字符串")
                }

                sortNo != null && sortNo.content.toIntOrNull() == null -> {
                    issues += FieldIssue(issuePath(index), "sortNo 必须为整数（缺省 0）")
                }

                columns != null && (columnsValue == null || columnsValue < 1 || columnsValue > MAX_COLUMNS) -> {
                    issues += FieldIssue(issuePath(index), "columns 必须为 1..$MAX_COLUMNS 的整数")
                }

                !seen.add(key) -> {
                    issues += FieldIssue(issuePath(index), "blockKey 重复：$key")
                }
            }
        }
        return issues
    }

    private fun spanIssues(spans: JsonElement?): List<FieldIssue> {
        if (spans == null) return emptyList()
        val obj = spans as? JsonObject ?: return listOf(FieldIssue(issuePath(null, SPANS), "fieldSpans 必须为对象"))
        return obj.mapNotNull { (key, value) ->
            val span = (value as? JsonPrimitive)?.content?.toIntOrNull()
            when {
                key.isBlank() -> FieldIssue(issuePath(null, SPANS), "fieldSpans 键必须为非空字段键")
                span == null || span < 1 || span > MAX_COLUMNS -> {
                    FieldIssue(issuePath(null, SPANS), "跨列数必须为 1..$MAX_COLUMNS 的整数：$key")
                }

                else -> null
            }
        }
    }

    private fun isValidSpan(span: Int): Boolean = span >= 1 && span <= MAX_COLUMNS

    private fun issuePath(
        index: Int?,
        field: String = FIELD,
    ): String = if (index == null) "layout.$field" else "layout.$field[$index]"
}
