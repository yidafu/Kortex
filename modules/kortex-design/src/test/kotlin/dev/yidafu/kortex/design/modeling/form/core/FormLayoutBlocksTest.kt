package dev.yidafu.kortex.design.modeling.form.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** 布局块目录载体（R13 表单侧；C7 P6.3）：parse 容错解析 + saveLayout 形态守卫全分支 */
class FormLayoutBlocksTest {
    private fun block(
        key: String,
        title: String = "块-$key",
        sortNo: Int = 1,
    ): kotlinx.serialization.json.JsonElement =
        buildJsonObject {
            put("blockKey", key)
            put("title", title)
            put("sortNo", sortNo)
        }

    private fun layout(blocks: List<kotlinx.serialization.json.JsonElement>?): kotlinx.serialization.json.JsonElement =
        if (blocks == null) {
            buildJsonObject { put("type", "container") }
        } else {
            buildJsonObject {
                put("type", "container")
                put("blocks", buildJsonArray { blocks.forEach { add(it) } })
            }
        }

    // ── parse：发布 ctx 预载 / 快照装配同源 ──

    @Test
    fun `parse 无目录段与非对象布局降档空集`() {
        assertTrue(LayoutBlocks.parse(null).isEmpty()) // 布局缺失（从未保存）
        assertTrue(LayoutBlocks.parse(JsonPrimitive("legacy")).isEmpty()) // 非对象布局
        assertTrue(LayoutBlocks.parse(layout(blocks = null)).isEmpty()) // 对象布局无 blocks 键
        assertTrue(
            LayoutBlocks.parse(buildJsonObject { put("blocks", "oops") }).isEmpty(), // blocks 非数组
        )
    }

    @Test
    fun `parse 坏条目跳过与缺省回填`() {
        val parsed =
            LayoutBlocks.parse(
                layout(
                    listOf(
                        JsonPrimitive("not-an-object"), // 条目非对象 → 跳过
                        buildJsonObject { put("title", "无键") }, // blockKey 缺失 → 跳过
                        buildJsonObject { put("blockKey", "  ") }, // blockKey 空白 → 跳过
                        buildJsonObject { put("blockKey", "b1") }, // title/sortNo 缺省 → ""/0
                        buildJsonObject {
                            put("blockKey", "b2")
                            put("title", "申请区")
                            put("sortNo", 2)
                        },
                        buildJsonObject {
                            put("blockKey", "b3")
                            put("title", "降档")
                            put("sortNo", "abc") // sortNo 非整 → 0
                        },
                    ),
                ),
            )
        assertEquals(listOf("b1", "b2", "b3"), parsed.map { it.blockKey })
        assertEquals("", parsed[0].title)
        assertEquals(0, parsed[0].sortNo)
        assertEquals("申请区", parsed[1].title)
        assertEquals(2, parsed[1].sortNo)
        assertEquals(0, parsed[2].sortNo)
    }

    // ── shapeIssues：saveLayout 形态守卫全分支 ──

    @Test
    fun `shape 无 blocks 键与合法目录放行`() {
        assertTrue(LayoutBlocks.shapeIssues(layout(blocks = null)).isEmpty()) // 无 blocks 键
        assertTrue(LayoutBlocks.shapeIssues(JsonPrimitive("legacy")).isEmpty()) // 非对象布局不涉 blocks
        assertTrue(LayoutBlocks.shapeIssues(layout(blocks = emptyList())).isEmpty()) // 空目录放行（发布 Check13 拦）
        assertTrue(LayoutBlocks.shapeIssues(layout(blocks = listOf(block("apply", title = "申请区")))).isEmpty())
        // sortNo 缺省（缺失臂 → 缺省 0 放行）
        assertTrue(
            LayoutBlocks
                .shapeIssues(
                    layout(
                        listOf(
                            buildJsonObject {
                                put("blockKey", "nos")
                                put("title", "无序")
                            },
                        ),
                    ),
                ).isEmpty(),
        )
    }

    @Test
    fun `shape 非数组与超上限`() {
        val notArray = LayoutBlocks.shapeIssues(buildJsonObject { put("blocks", 1) })
        assertEquals("blocks 必须为对象数组", notArray.single().message)
        assertEquals("layout.blocks", notArray.single().field)

        val overLimit = LayoutBlocks.shapeIssues(layout((1..LayoutBlocks.MAX_BLOCKS + 1).map { block("b$it") }))
        assertEquals("内容块数超上限（33 > 32）", overLimit.single().message)
    }

    @Test
    fun `shape 条目族四分支`() {
        val issues =
            LayoutBlocks.shapeIssues(
                layout(
                    listOf(
                        JsonPrimitive(7), // 非对象
                        buildJsonObject { put("title", "缺键") }, // blockKey 缺失
                        block("", title = "空键"), // blockKey 空白
                        block("t1", title = " "), // title 空白
                        buildJsonObject {
                            // sortNot 非整
                            put("blockKey", "s1")
                            put("title", "序")
                            put("sortNo", 1.5)
                        },
                    ),
                ),
            )
        assertEquals(
            listOf(
                "内容块必须为对象",
                "blockKey 必须为非空字符串",
                "blockKey 必须为非空字符串",
                "title 必须为非空字符串",
                "sortNo 必须为整数（缺省 0）",
            ),
            issues.map { it.message },
        )
        assertTrue(issues.all { it.field.startsWith("layout.blocks[") })
    }

    @Test
    fun `shape blockKey 重复拒`() {
        val issues = LayoutBlocks.shapeIssues(layout(listOf(block("dup"), block("dup"))))
        assertEquals("blockKey 重复：dup", issues.single().message)
    }
}
