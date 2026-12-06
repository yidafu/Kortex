package dev.yidafu.kortex.design.modeling.form.core

import dev.yidafu.kortex.common.api.FieldIssue
import dev.yidafu.kortex.design.modeling.form.core.snapshot.SnapshotBlock
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/*
 * 布局块目录载体（R13 表单侧，表单域 §4.14.1；C7 P6.3 最小批）：
 * 块不独立成资产（R13-c）——目录平铺承载于 kx_form_layout.layout_tree jsonb 的 blocks 段
 * （`{blocks:[{blockKey,title,sortNo}]}`），随 form_version 快照（FormSnapshot.blocks）。
 * 双闸同源本文件：草稿拦一次（FormLayoutService.saveLayout 形态守卫）+ 发布兜底存量
 * （发布 ctx 预载 blocks → Check13 消费）；解析容错降档（无守卫的 legacy 存量行坏条目跳过），
 * 形态约束由 saveLayout 面保证。
 */

object LayoutBlocks {
    /** 块数上限（对齐 FormLayoutService 节点数上限的防滥用护栏口径） */
    const val MAX_BLOCKS = 32

    /** 目录段键（layout_tree 顶层） */
    private const val FIELD = "blocks"

    /** 目录解析（发布 ctx 预载 / 交换面导出快照同源；坏条目跳过不抛） */
    fun parse(layout: JsonElement?): List<SnapshotBlock> {
        val entries = (layout as? JsonObject)?.get(FIELD) as? JsonArray ?: return emptyList()
        return entries.mapNotNull { entry ->
            val obj = entry as? JsonObject ?: return@mapNotNull null
            val key = (obj["blockKey"] as? JsonPrimitive)?.content.orEmpty()
            if (key.isBlank()) return@mapNotNull null
            SnapshotBlock(
                blockKey = key,
                title = (obj["title"] as? JsonPrimitive)?.content.orEmpty(),
                sortNo = (obj["sortNo"] as? JsonPrimitive)?.content?.toIntOrNull() ?: 0,
            )
        }
    }

    /** saveLayout 形态守卫（42201 聚检——与节点数上限同款口径；空目录放行，发布 Check13 拦） */
    fun shapeIssues(layout: JsonElement): List<FieldIssue> {
        val blocks = (layout as? JsonObject)?.get(FIELD) ?: return emptyList()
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

                !seen.add(key) -> {
                    issues += FieldIssue(issuePath(index), "blockKey 重复：$key")
                }
            }
        }
        return issues
    }

    private fun issuePath(index: Int?): String = if (index == null) "layout.$FIELD" else "layout.$FIELD[$index]"
}
