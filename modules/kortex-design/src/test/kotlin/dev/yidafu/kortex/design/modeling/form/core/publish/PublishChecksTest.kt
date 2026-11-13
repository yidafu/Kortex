package dev.yidafu.kortex.design.modeling.form.core.publish

import dev.yidafu.kortex.design.api.model.DriftStatus
import dev.yidafu.kortex.design.api.model.PgColumnType
import dev.yidafu.kortex.design.api.model.TableRole
import dev.yidafu.kortex.design.api.model.TableStatus
import dev.yidafu.kortex.design.modeling.form.core.snapshot.SnapshotBlock
import dev.yidafu.kortex.design.modeling.form.core.snapshot.SnapshotField
import dev.yidafu.kortex.design.modeling.form.domain.table.FieldBindingRow
import dev.yidafu.kortex.design.modeling.form.domain.table.FormDefRow
import dev.yidafu.kortex.design.modeling.form.domain.table.FormFieldRow
import dev.yidafu.kortex.design.modeling.form.domain.table.FormSource
import dev.yidafu.kortex.design.modeling.form.domain.table.FormStatus
import dev.yidafu.kortex.design.modeling.form.domain.table.FormWidgetRow
import dev.yidafu.kortex.design.modeling.form.domain.table.WidgetSource
import dev.yidafu.kortex.design.modeling.form.domain.table.WidgetStatus
import dev.yidafu.kortex.design.modeling.table.domain.table.ColumnDef
import dev.yidafu.kortex.design.modeling.table.domain.table.TableRegistryRow
import dev.yidafu.kortex.design.modeling.table.domain.table.TableStructure
import dev.yidafu.kortex.design.wotype.domain.table.WoTypeRow
import dev.yidafu.kortex.design.wotype.domain.table.WoTypeSource
import dev.yidafu.kortex.design.wotype.domain.table.WoTypeStatus
import java.time.OffsetDateTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** 发布校验链九条全分支（#6 字典随 C1、#9 脚本随 A3、#13 块归属随 C7 P6.3） */
class PublishChecksTest {
    private val now = OffsetDateTime.now()

    private fun def(woTypeCode: String? = "010203") =
        FormDefRow(1L, "f", "表单", null, null, woTypeCode, FormStatus.DRAFT, 0, false, false, FormSource.CUSTOM, 0, "t", now, "t", now)

    private fun field(
        key: String,
        dataType: String = "string",
        widget: String = "input",
        parent: String? = null,
        semanticRole: String? = null,
        groupName: String? = null,
        extJson: kotlinx.serialization.json.JsonElement? = null,
    ): FormFieldRow =
        FormFieldRow(
            1L,
            "f",
            key,
            parent,
            key,
            dataType,
            widget,
            false,
            false,
            false,
            null,
            true,
            semanticRole,
            "NONE",
            0,
            groupName,
            false,
            extJson,
            0,
            "t",
            now,
            "t",
            now,
        )

    private fun binding(
        fieldKey: String,
        tableName: String = "wo_x",
        columnName: String = "col",
    ): FieldBindingRow = FieldBindingRow(1L, "f", fieldKey, tableName, columnName)

    private fun registry(
        tableName: String = "wo_x",
        status: TableStatus = TableStatus.ACTIVE,
        drift: DriftStatus = DriftStatus.CONSISTENT,
        owner: String? = "f",
        columns: List<ColumnDef> = listOf(ColumnDef("col", PgColumnType.VARCHAR, length = 64)),
    ): TableRegistryRow =
        TableRegistryRow(
            1L,
            tableName,
            null,
            status,
            TableRole.MAIN,
            false,
            1,
            owner,
            TableStructure(columns),
            drift,
            null,
            0,
            "t",
            now,
            now,
        )

    private fun woType(
        level: Int = 3,
        prefix: String? = "ABCD",
        status: WoTypeStatus = WoTypeStatus.ENABLED,
    ): WoTypeRow = WoTypeRow(1L, "010203", "三类", level, "010200", 0, status, prefix, WoTypeSource.CUSTOM, 0, "t", now, "t", now)

    private fun widgetRow(
        key: String,
        dataTypes: List<String> = listOf("string"),
    ): FormWidgetRow =
        FormWidgetRow(
            1L,
            key,
            key,
            null,
            null,
            null,
            0,
            dataTypes,
            null,
            null,
            null,
            null,
            WidgetSource.BUILTIN,
            null,
            WidgetStatus.ENABLED,
            0,
            "t",
            now,
            "t",
            now,
        )

    private fun ctx(
        def: FormDefRow = def(),
        rows: List<FormFieldRow> = listOf(field("a")),
        bindings: List<FieldBindingRow> = listOf(binding("a")),
        entries: List<TableRegistryRow> = listOf(registry()),
        woType: WoTypeRow? = woType(),
        launchable: Boolean = true,
        widgetLookup: (String) -> FormWidgetRow? = { widgetRow(it) },
        previous: List<SnapshotField>? = null,
        blocks: List<SnapshotBlock> = emptyList(),
    ) = PublishContext(def, rows, bindings, entries, woType, launchable, widgetLookup, previous, blocks)

    // ── #1 键合法 ──

    @Test
    fun `#1 合法通过与非法拦截`() {
        assertTrue(Check01Keys().check(ctx(rows = listOf(field("ok_key")))).isEmpty())
        val issues = Check01Keys().check(ctx(rows = listOf(field("Bad"))))
        assertEquals("1", issues.first().checkId)
        assertEquals("ERROR", issues.first().level)
    }

    // ── #2 不可变 ──

    @Test
    fun `#2 上版对照`() {
        val prev = listOf(SnapshotField("a", "a", "integer", "number-input"))
        assertTrue(
            Check02Immutability()
                .check(
                    ctx(rows = listOf(field("a", dataType = "integer", widget = "number-input")), previous = prev),
                ).isEmpty(),
        )
        val issues = Check02Immutability().check(ctx(rows = listOf(field("a")), previous = prev))
        assertEquals("已发布字段 dataType 不可变：a（integer → string）", issues.single().message)
        assertTrue(Check02Immutability().check(ctx(previous = null)).isEmpty())
    }

    // ── #3/#4 绑定与前缀 ──

    @Test
    fun `#3-4 四守卫与前缀缺失`() {
        assertEquals("4", Check03Binding().check(ctx(def = def(woTypeCode = null))).single().checkId)
        assertEquals("4", Check03Binding().check(ctx(woType = null)).single().checkId)
        assertEquals("4", Check03Binding().check(ctx(woType = woType(level = 1))).single().checkId)
        assertEquals("4", Check03Binding().check(ctx(launchable = false)).single().checkId)
        assertEquals("3", Check03Binding().check(ctx(woType = woType(prefix = null))).single().checkId)
        assertTrue(Check03Binding().check(ctx()).isEmpty())
    }

    // ── #5 组件兼容 ──

    @Test
    fun `#5 组件缺失与类型不兼容`() {
        assertEquals("5", Check05WidgetCompat().check(ctx(widgetLookup = { null })).first().checkId)
        assertEquals(
            "5",
            Check05WidgetCompat()
                .check(
                    ctx(rows = listOf(field("a", dataType = "datetime")), widgetLookup = {
                        widgetRow(it, listOf("string"))
                    }),
                ).first()
                .checkId,
        )
        assertTrue(Check05WidgetCompat().check(ctx()).isEmpty())
    }

    // ── #7 子表两层 ──

    @Test
    fun `#7 子表嵌套三形态`() {
        assertEquals("7", Check07Subtable().check(ctx(rows = listOf(field("c", parent = "gone")))).first().checkId)
        assertEquals("7", Check07Subtable().check(ctx(rows = listOf(field("p"), field("c", parent = "p")))).first().checkId)
        assertEquals(
            "7",
            Check07Subtable()
                .check(
                    ctx(
                        rows =
                            listOf(
                                field("s", dataType = "subtable"),
                                field("s.c1", dataType = "subtable", parent = "s"),
                                field("s.c1.d", parent = "s.c1"),
                            ),
                    ),
                ).first()
                .checkId,
        )
        assertTrue(Check07Subtable().check(ctx(rows = listOf(field("s", dataType = "subtable"), field("s.c", parent = "s")))).isEmpty())
        assertTrue(Check07Subtable().check(ctx(rows = listOf(field("a")))).isEmpty())
    }

    // ── #8 条件引用 ──

    @Test
    fun `#8 条件引用存在性`() {
        val ext =
            buildJsonObject {
                put("requiredCondition", buildJsonObject { put("field", "b") })
            }
        assertTrue(Check08Conditions().check(ctx(rows = listOf(field("a", extJson = ext), field("b")))).isEmpty())
        val issues = Check08Conditions().check(ctx(rows = listOf(field("a", extJson = ext))))
        assertEquals("8", issues.single().checkId)
        assertTrue(issues.single().message.contains("条件引用字段不存在：b"))
        assertTrue(Check08Conditions().check(ctx(rows = listOf(field("a")))).isEmpty())
    }

    @Test
    fun `#8 结构形态族（数组与非字符串值与纯标量与嵌套对象）`() {
        // 数组成员 + fieldKey 引用（field 键为假、fieldKey 为真的短路侧）
        val arrayExt =
            buildJsonObject {
                put(
                    "conditions",
                    kotlinx.serialization.json.JsonArray(listOf(buildJsonObject { put("fieldKey", "gone") })),
                )
            }
        assertEquals(1, Check08Conditions().check(ctx(rows = listOf(field("a", extJson = arrayExt)))).size)
        // field 键非字符串值（数值）——不按引用收集，递归下钻到标量空集
        val numExt = buildJsonObject { put("linkage", buildJsonObject { put("field", 1) }) }
        assertTrue(Check08Conditions().check(ctx(rows = listOf(field("a", extJson = numExt)))).isEmpty())
        // 纯标量 ext（非对象——单字段键直接排除）
        assertTrue(
            Check08Conditions().check(ctx(rows = listOf(field("a", extJson = kotlinx.serialization.json.JsonPrimitive(1))))).isEmpty(),
        )
        // field 键值为对象（非原始类型）——is JsonPrimitive 假臂，下钻递归
        val objExt = buildJsonObject { put("linkage", buildJsonObject { put("field", buildJsonObject { put("field", "deep") }) }) }
        assertEquals(1, Check08Conditions().check(ctx(rows = listOf(field("a", extJson = objExt)))).size)
        // 深层嵌套对象引用 + 无关键（else 递归臂）
        val deepExt =
            buildJsonObject {
                put("linkage", buildJsonObject { put("target", buildJsonObject { put("field", "zzz") }) })
            }
        assertEquals(1, Check08Conditions().check(ctx(rows = listOf(field("a", extJson = deepExt)))).size)
    }

    // ── #10 截止标记 ──

    @Test
    fun `#10 截止标记兜底`() {
        assertEquals(
            "10",
            Check10Deadline().check(ctx(rows = listOf(field("dl", dataType = "string", semanticRole = "deadline")))).first().checkId,
        )
        assertTrue(Check10Deadline().check(ctx(rows = listOf(field("dl", dataType = "datetime", semanticRole = "deadline")))).isEmpty())
    }

    // ── #11 漂移闸 ──

    @Test
    fun `#11 漂移与状态`() {
        assertEquals("11", Check11SchemaDrift().check(ctx(entries = listOf(registry(status = TableStatus.DRAFT)))).first().checkId)
        val driftIssue = Check11SchemaDrift().check(ctx(entries = listOf(registry(drift = DriftStatus.NOT_CHECKED)))).first()
        assertTrue(driftIssue.message.contains("drift-check"))
        assertTrue(Check11SchemaDrift().check(ctx(entries = listOf(registry()))).isEmpty())
        assertTrue(Check11SchemaDrift().check(ctx(entries = emptyList())).isEmpty())
    }

    // ── #12 绑定完备性 ──

    @Test
    fun `#12 五类拦截与豁免`() {
        assertEquals("12", Check12Bindings().check(ctx(bindings = emptyList())).first().checkId) // 未绑定
        assertEquals("12", Check12Bindings().check(ctx(entries = emptyList())).first().checkId) // 表未注册
        assertEquals("12", Check12Bindings().check(ctx(entries = listOf(registry(status = TableStatus.DRAFT)))).first().checkId) // 非 ACTIVE
        assertEquals("12", Check12Bindings().check(ctx(entries = listOf(registry(owner = "other")))).first().checkId) // 跨 form_key
        assertEquals(
            "12",
            Check12Bindings().check(ctx(entries = listOf(registry(columns = listOf(ColumnDef("zzz", PgColumnType.TEXT)))))).first().checkId,
        ) // 列不存在
        assertEquals(
            "12",
            Check12Bindings().check(ctx(rows = listOf(field("a", dataType = "datetime")), entries = listOf(registry()))).first().checkId,
        ) // 类型不相容
        // subtable 字段豁免列绑定（整表绑定随绑定编辑器批定案）——其余绑定齐备即整体通过
        assertTrue(Check12Bindings().check(ctx(rows = listOf(field("a"), field("sub", dataType = "subtable")))).isEmpty())
    }

    // ── #13 块归属（R13 表单侧三条；C7 P6.3）──

    @Test
    fun `#13 空目录与未归属与引用不存在`() {
        // 目录空（layout 无 blocks 段或空数组 → ctx.blocks 空）→ 单 issue 短路
        val empty = Check13Blocks().check(ctx())
        assertEquals("13", empty.single().checkId)
        assertEquals("表单未定义内容块", empty.single().message)
        // 根级字段无 groupName → 未归属
        val unassigned = Check13Blocks().check(ctx(blocks = listOf(SnapshotBlock("main", "主区", 1))))
        assertEquals("字段未归属内容块：a", unassigned.single().message)
        assertEquals("a", unassigned.single().fieldKey)
        // groupName 不在目录 → 引用不存在
        val unknown =
            Check13Blocks().check(
                ctx(blocks = listOf(SnapshotBlock("main", "主区", 1)), rows = listOf(field("a", groupName = "ghost"))),
            )
        assertEquals("字段引用块不存在：a → ghost", unknown.single().message)
        assertEquals("a", unknown.single().fieldKey)
    }

    @Test
    fun `#13 归属齐备与子表容器整块`() {
        val blocks = listOf(SnapshotBlock("apply", "申请区", 1), SnapshotBlock("items", "明细区", 2))
        // 根级字段（主表叶子 + subtable 容器）全归属 → 通过
        assertTrue(
            Check13Blocks()
                .check(
                    ctx(
                        blocks = blocks,
                        rows = listOf(field("a", groupName = "apply"), field("sub", dataType = "subtable", groupName = "items")),
                    ),
                ).isEmpty(),
        )
        // 子表列随容器整块归属（R13-d）：叶子无 groupName 不拦、有 groupName（悬空亦然）不单独校验
        assertTrue(
            Check13Blocks()
                .check(
                    ctx(
                        blocks = blocks,
                        rows =
                            listOf(
                                field("sub", dataType = "subtable", groupName = "items"),
                                field("sub.c", parent = "sub"),
                                field("sub.d", parent = "sub", groupName = "gone"),
                            ),
                    ),
                ).isEmpty(),
        )
    }

    @Test
    fun `issue 线形态`() {
        val issue = Check01Keys().check(ctx(rows = listOf(field("Bad")))).first()
        assertEquals("Bad", issue.fieldKey)
        assertEquals("ERROR", issue.level)
    }
}
