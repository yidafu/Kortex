package dev.yidafu.kortex.design.modeling.form.core

import io.kotest.core.spec.IsolationMode
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** 布局块目录载体（R13 表单侧；C7 P6.3）：parse 容错解析 + saveLayout 形态守卫全分支 */

private fun block(
    key: String,
    title: String = "块-$key",
    sortNo: Int = 1,
): JsonElement =
    buildJsonObject {
        put("blockKey", key)
        put("title", title)
        put("sortNo", sortNo)
    }

private fun layout(blocks: List<JsonElement>?): JsonElement =
    if (blocks == null) {
        buildJsonObject { put("type", "container") }
    } else {
        buildJsonObject {
            put("type", "container")
            put("blocks", buildJsonArray { blocks.forEach { add(it) } })
        }
    }

class FormLayoutBlocksTest :
    FunSpec({
        isolationMode = IsolationMode.InstancePerTest

        // ── parse：发布 ctx 预载 / 快照装配同源 ──

        test("parse 无目录段与非对象布局降档空集") {
            LayoutBlocks.parse(null).shouldBeEmpty() // 布局缺失（从未保存）
            LayoutBlocks.parse(JsonPrimitive("legacy")).shouldBeEmpty() // 非对象布局
            LayoutBlocks.parse(layout(blocks = null)).shouldBeEmpty() // 对象布局无 blocks 键
            LayoutBlocks
                .parse(buildJsonObject { put("blocks", "oops") })
                .shouldBeEmpty() // blocks 非数组
        }

        test("parse 坏条目跳过与缺省回填") {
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
            parsed.map { it.blockKey } shouldBe listOf("b1", "b2", "b3")
            parsed[0].title shouldBe ""
            parsed[0].sortNo shouldBe 0
            parsed[1].title shouldBe "申请区"
            parsed[1].sortNo shouldBe 2
            parsed[2].sortNo shouldBe 0
        }

        // ── shapeIssues：saveLayout 形态守卫全分支 ──

        test("shape 无 blocks 键与合法目录放行") {
            LayoutBlocks.shapeIssues(layout(blocks = null)).shouldBeEmpty() // 无 blocks 键
            LayoutBlocks.shapeIssues(JsonPrimitive("legacy")).shouldBeEmpty() // 非对象布局不涉 blocks
            LayoutBlocks.shapeIssues(layout(blocks = emptyList())).shouldBeEmpty() // 空目录放行（发布 Check13 拦）
            LayoutBlocks.shapeIssues(layout(blocks = listOf(block("apply", title = "申请区")))).shouldBeEmpty()
            // sortNo 缺省（缺失臂 → 缺省 0 放行）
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
                ).shouldBeEmpty()
        }

        test("shape 非数组与超上限") {
            val notArray = LayoutBlocks.shapeIssues(buildJsonObject { put("blocks", 1) })
            notArray.single().message shouldBe "blocks 必须为对象数组"
            notArray.single().field shouldBe "layout.blocks"

            val overLimit = LayoutBlocks.shapeIssues(layout((1..LayoutBlocks.MAX_BLOCKS + 1).map { block("b$it") }))
            overLimit.single().message shouldBe "内容块数超上限（33 > 32）"
        }

        test("shape 条目族四分支") {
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
            issues.map { it.message } shouldBe
                listOf(
                    "内容块必须为对象",
                    "blockKey 必须为非空字符串",
                    "blockKey 必须为非空字符串",
                    "title 必须为非空字符串",
                    "sortNo 必须为整数（缺省 0）",
                )
            issues.all { it.field.startsWith("layout.blocks[") } shouldBe true
        }

        test("shape blockKey 重复拒") {
            val issues = LayoutBlocks.shapeIssues(layout(listOf(block("dup"), block("dup"))))
            issues.single().message shouldBe "blockKey 重复：dup"
        }

        test("parse columns 收窄与 spansOf 容错") {
            val parsed =
                LayoutBlocks.parse(
                    buildJsonObject {
                        put(
                            "blocks",
                            buildJsonArray {
                                add(
                                    buildJsonObject {
                                        put("blockKey", "b1")
                                        put("title", "两列")
                                        put("columns", 2)
                                    },
                                )
                                add(
                                    buildJsonObject {
                                        put("blockKey", "b2")
                                        put("title", "越界")
                                        put("columns", 9)
                                    },
                                )
                                add(
                                    buildJsonObject {
                                        put("blockKey", "b3")
                                        put("title", "非整")
                                        put("columns", "x")
                                    },
                                )
                            },
                        )
                    },
                )
            parsed.map { it.columns } shouldBe listOf(2, 3, 1)
            LayoutBlocks
                .spansOf(
                    buildJsonObject {
                        put(
                            "fieldSpans",
                            buildJsonObject {
                                put("a", 2)
                                put("b", 4)
                                put("c", "x")
                                put("d", buildJsonObject { put("nested", 1) })
                                put("e", 0)
                                put("", 1)
                            },
                        )
                    },
                ) shouldBe mapOf("a" to 2)
            LayoutBlocks.spansOf(null) shouldBe emptyMap()
            LayoutBlocks.spansOf(JsonPrimitive("x")) shouldBe emptyMap()
        }

        test("shape columns 与 fieldSpans 分支") {
            val issues =
                LayoutBlocks.shapeIssues(
                    buildJsonObject {
                        put(
                            "blocks",
                            buildJsonArray {
                                add(
                                    buildJsonObject {
                                        put("blockKey", "b1")
                                        put("title", "x")
                                        put("columns", 0)
                                    },
                                )
                            },
                        )
                        put(
                            "fieldSpans",
                            buildJsonObject {
                                put("a", 4)
                                put("b", "x")
                                put("c", 0)
                                put("d", buildJsonArray { add(JsonPrimitive(1)) })
                                put("", 1)
                            },
                        )
                    },
                )
            issues.map { it.message } shouldBe
                listOf(
                    "columns 必须为 1..3 的整数",
                    "跨列数必须为 1..3 的整数：a",
                    "跨列数必须为 1..3 的整数：b",
                    "跨列数必须为 1..3 的整数：c",
                    "跨列数必须为 1..3 的整数：d",
                    "fieldSpans 键必须为非空字段键",
                )
            LayoutBlocks
                .shapeIssues(buildJsonObject { put("fieldSpans", 1) })
                .single()
                .message shouldBe "fieldSpans 必须为对象"
            LayoutBlocks
                .shapeIssues(
                    buildJsonObject {
                        put(
                            "blocks",
                            buildJsonArray {
                                add(
                                    buildJsonObject {
                                        put("blockKey", "b1")
                                        put("title", "x")
                                        put("columns", "NaN")
                                    },
                                )
                                add(
                                    buildJsonObject {
                                        put("blockKey", "b2")
                                        put("title", "y")
                                        put("columns", 9)
                                    },
                                )
                            },
                        )
                    },
                ).map { it.message } shouldBe
                listOf("columns 必须为 1..3 的整数", "columns 必须为 1..3 的整数")
            LayoutBlocks
                .shapeIssues(
                    buildJsonObject {
                        put(
                            "blocks",
                            buildJsonArray {
                                add(
                                    buildJsonObject {
                                        put("blockKey", "b1")
                                        put("title", "x")
                                        put("columns", 3)
                                    },
                                )
                            },
                        )
                        put("fieldSpans", buildJsonObject { put("a", 2) })
                    },
                ).shouldBeEmpty()
        }
    })
