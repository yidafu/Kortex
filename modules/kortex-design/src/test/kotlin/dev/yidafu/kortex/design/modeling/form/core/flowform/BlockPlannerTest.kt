package dev.yidafu.kortex.design.modeling.form.core.flowform

import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.design.api.model.DriftStatus
import dev.yidafu.kortex.design.api.model.PgColumnType
import dev.yidafu.kortex.design.api.model.TableRole
import dev.yidafu.kortex.design.api.model.TableStatus
import dev.yidafu.kortex.design.modeling.form.core.snapshot.SnapshotBlock
import dev.yidafu.kortex.design.modeling.form.domain.table.FormTableGroupRow
import dev.yidafu.kortex.design.modeling.form.domain.table.TableGroupRole
import dev.yidafu.kortex.design.modeling.table.domain.table.ColumnDef
import dev.yidafu.kortex.design.modeling.table.domain.table.TableRegistryRow
import dev.yidafu.kortex.design.modeling.table.domain.table.TableStructure
import java.time.OffsetDateTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

/*
 * 由列生成块计划器纯函数测（R15-2 B——§4.1 生成规则 + §4.3 键冲突消解逐臂）：
 * basic/子表块/平台字段/系统列排除/同名列跨表消解/幂等让位（既有键）/无主表防御臂/
 * 悬空注册投影跳过/块数上限 42201/列类型反向映射（相容矩阵唯一出处）。
 */

private val NOW: OffsetDateTime = OffsetDateTime.parse("2026-11-14T00:00:00Z")

private fun groupRow(
    tableName: String,
    role: TableGroupRole,
    sortNo: Int = 0,
    displayName: String? = null,
) = FormTableGroupRow(
    id = 1L,
    formKey = "ff_plan",
    tableName = tableName,
    role = role,
    parentTableName = if (role == TableGroupRole.SUB) "wo_main" else null,
    joinColumn = if (role == TableGroupRole.SUB) "business_key" else null,
    displayName = displayName ?: tableName,
    sortNo = sortNo,
    versionNo = 1,
    createBy = "unit",
    createTime = NOW,
    updateBy = "unit",
    updateTime = NOW,
)

private fun registry(
    tableName: String,
    columns: List<ColumnDef>,
) = TableRegistryRow(
    id = 1L,
    tableName = tableName,
    displayName = tableName,
    status = TableStatus.ACTIVE,
    role = TableRole.MAIN,
    platform = false,
    currentStructureVersion = 2,
    ownerFormKey = null,
    structureDef = TableStructure(columns),
    driftStatus = DriftStatus.NOT_CHECKED,
    driftReport = null,
    versionNo = 0,
    createBy = "unit",
    createTime = NOW,
    updateTime = NOW,
)

/** 系统列基座（§2.2 八件——生成面必须全排除） */
private fun withSystemColumns(business: List<ColumnDef>): List<ColumnDef> =
    listOf(
        ColumnDef("id", PgColumnType.BIGINT),
        ColumnDef("business_key", PgColumnType.VARCHAR, length = 64),
        ColumnDef("sort_no", PgColumnType.INT),
        ColumnDef("created_at", PgColumnType.TIMESTAMPTZ),
        ColumnDef("created_by", PgColumnType.VARCHAR, length = 64),
        ColumnDef("updated_at", PgColumnType.TIMESTAMPTZ),
        ColumnDef("updated_by", PgColumnType.VARCHAR, length = 64),
        ColumnDef("version_no", PgColumnType.BIGINT),
    ) + business

private fun plan(
    group: List<FormTableGroupRow>,
    registries: List<TableRegistryRow>,
    existing: Set<String> = emptySet(),
    existingSources: Set<String> = emptySet(),
): BlockGenerationPlan =
    BlockPlanner.plan(
        BlockPlanInput(
            group = group,
            registries = registries.associateBy { it.tableName },
            existingFieldKeys = existing,
            existingSources = existingSources,
            widgetOf = { dataType -> "w_$dataType" },
        ),
    )

class BlockPlannerTest {
    private val mainTable =
        registry(
            "wo_main",
            withSystemColumns(
                listOf(
                    ColumnDef("device_no", PgColumnType.VARCHAR, length = 64, comment = "设备编号"),
                    ColumnDef("occur_count", PgColumnType.INT),
                    ColumnDef("alarm_time", PgColumnType.TIMESTAMPTZ),
                ),
            ),
        )
    private val subTable =
        registry(
            "wo_sub",
            withSystemColumns(
                listOf(
                    ColumnDef("device_no", PgColumnType.VARCHAR, length = 64),
                    ColumnDef("raw_payload", PgColumnType.JSONB),
                ),
            ),
        )

    @Test
    fun `列类型反向映射——相容矩阵声明序首匹配（调色板 11 值全覆盖）`() {
        assertEquals("string", ColumnDataTypeMap.dataTypeOf(PgColumnType.VARCHAR))
        assertEquals("text", ColumnDataTypeMap.dataTypeOf(PgColumnType.TEXT))
        assertEquals("integer", ColumnDataTypeMap.dataTypeOf(PgColumnType.SMALLINT))
        assertEquals("integer", ColumnDataTypeMap.dataTypeOf(PgColumnType.INT))
        assertEquals("integer", ColumnDataTypeMap.dataTypeOf(PgColumnType.BIGINT))
        assertEquals("decimal", ColumnDataTypeMap.dataTypeOf(PgColumnType.DECIMAL))
        assertEquals("boolean", ColumnDataTypeMap.dataTypeOf(PgColumnType.BOOLEAN))
        assertEquals("date", ColumnDataTypeMap.dataTypeOf(PgColumnType.DATE))
        assertEquals("datetime", ColumnDataTypeMap.dataTypeOf(PgColumnType.TIMESTAMP))
        assertEquals("datetime", ColumnDataTypeMap.dataTypeOf(PgColumnType.TIMESTAMPTZ))
        assertEquals("enum_multi", ColumnDataTypeMap.dataTypeOf(PgColumnType.JSONB))
    }

    @Test
    fun `MAIN 生成——basic 块（标题基本信息，sortNo 随表组行）`() {
        val result = plan(listOf(groupRow("wo_main", TableGroupRole.MAIN, sortNo = 0)), listOf(mainTable))
        assertEquals(listOf(SnapshotBlock("basic", "基本信息", 0)), result.blocks)
    }

    @Test
    fun `平台字段族——六字段绑 ORDER 白名单列 + 只读投影（申请人-部门）`() {
        val result = plan(listOf(groupRow("wo_main", TableGroupRole.MAIN)), listOf(mainTable))
        val platformFields = result.fields.filter { f -> PLATFORM_FIELDS.any { it.fieldKey == f.fieldKey } }
        assertEquals(PLATFORM_FIELDS.size, platformFields.size)
        assertEquals(
            listOf("title", "description", "priority", "deadline_at", "started_by", "dept_code"),
            platformFields.map { it.fieldKey },
        )
        assertTrue(platformFields.filter { it.fieldKey == "started_by" || it.fieldKey == "dept_code" }.all { it.readonly })
        assertTrue(platformFields.first { it.fieldKey == "title" }.readonly.not())
        val orderBindings = result.bindings.filter { it.tableName == ORDER_TABLE }
        assertEquals(PLATFORM_FIELDS.size, orderBindings.size)
        assertTrue(orderBindings.all { isOrderWhitelisted(it.columnName) })
    }

    @Test
    fun `业务列字段——系统列不生成 + dataType 映射 + comment 承 label + widget 解析`() {
        val result = plan(listOf(groupRow("wo_main", TableGroupRole.MAIN)), listOf(mainTable))
        val businessFields = result.fields.filter { f -> PLATFORM_FIELDS.none { it.fieldKey == f.fieldKey } }
        assertEquals(listOf("device_no", "occur_count", "alarm_time"), businessFields.map { it.fieldKey })
        assertEquals(listOf("设备编号", "occur_count", "alarm_time"), businessFields.map { it.label })
        assertEquals(listOf("string", "integer", "datetime"), businessFields.map { it.dataType })
        assertEquals("w_integer", businessFields[1].widget)
        assertTrue(businessFields.all { it.groupName == "basic" })
        assertTrue(businessFields.all { it.parentFieldKey == null })
        assertTrue(businessFields.none { TABLE_SYSTEM_COLUMNS.contains(it.fieldKey) })
    }

    @Test
    fun `SUB 生成——块 sub_表名 + 容器字段（subtable）+ 子列挂 parent`() {
        val result =
            plan(
                listOf(groupRow("wo_main", TableGroupRole.MAIN), groupRow("wo_sub", TableGroupRole.SUB, sortNo = 1, displayName = "明细")),
                listOf(mainTable, subTable),
            )
        assertEquals(2, result.blocks.size)
        assertEquals(SnapshotBlock("sub_wo_sub", "明细", 1), result.blocks[1])
        val container = result.fields.first { it.dataType == "subtable" }
        assertEquals("wo_sub", container.fieldKey) // 容器键默认 = 表名
        assertEquals("sub_wo_sub", container.groupName)
        assertEquals("w_subtable", container.widget)
        val children = result.fields.filter { it.parentFieldKey == "wo_sub" }
        // 跨表同名列冲突消解：device_no 被 MAIN 占用 → 子表列回退 <表名>_<列名>
        assertEquals(listOf("wo_sub_device_no", "raw_payload"), children.map { it.fieldKey })
        assertTrue(children.all { it.groupName == "sub_wo_sub" })
        val subBindings = result.bindings.filter { it.tableName == "wo_sub" }
        assertEquals(2, subBindings.size)
        assertTrue(subBindings.any { it.fieldKey == "wo_sub_device_no" && it.columnName == "device_no" })
    }

    @Test
    fun `幂等让位——既有键（含平台字段）不重复生成，冲突回退前缀`() {
        val result =
            plan(
                listOf(groupRow("wo_main", TableGroupRole.MAIN)),
                listOf(mainTable),
                existing = setOf("title", "device_no"),
            )
        val platformTitle = result.fields.first { it.label == "标题" }
        assertEquals("wo_title", platformTitle.fieldKey) // 平台字段冲突回退 wo_<键>
        val device = result.fields.first { it.label == "设备编号" }
        assertEquals("wo_main_device_no", device.fieldKey) // 业务列冲突回退 <表名>_<列名>
    }

    @Test
    fun `三重冲突——数字后缀递增确定性收敛`() {
        val result =
            plan(
                listOf(groupRow("wo_main", TableGroupRole.MAIN)),
                listOf(mainTable),
                existing = setOf("device_no", "wo_main_device_no"),
            )
        assertEquals("wo_main_device_no_2", result.fields.first { it.label == "设备编号" }.fieldKey)
    }

    @Test
    fun `同源幂等去重——既有绑定来源（表名点列名）跳过生成（重复保存零重复插）`() {
        val result =
            plan(
                listOf(groupRow("wo_main", TableGroupRole.MAIN)),
                listOf(mainTable),
                existing = setOf("title", "device_no"),
                existingSources = setOf("kx_work_order.title", "wo_main.device_no"),
            )
        assertTrue(result.fields.none { it.label == "标题" }) // 平台字段同源跳过
        assertTrue(result.fields.none { it.label == "设备编号" }) // 业务列同源跳过
        assertTrue(result.bindings.none { it.tableName == ORDER_TABLE && it.columnName == "title" })
        assertTrue(result.fields.any { it.label == "occur_count" }) // 其余列照常生成
    }

    @Test
    fun `displayName 缺省——块标题与容器 label 回落表名（null 回退臂）`() {
        val anonymousSub = groupRow("wo_sub", TableGroupRole.SUB, sortNo = 1).copy(displayName = null)
        val result = plan(listOf(groupRow("wo_main", TableGroupRole.MAIN), anonymousSub), listOf(subTable))
        assertEquals("wo_sub", result.blocks[1].title)
        assertEquals("wo_sub", result.fields.first { it.dataType == "subtable" }.label)
    }

    @Test
    fun `MANAGED 与 ASSOC 不生成块——仅 basic 承载（§4-1 生成规则）`() {
        val result =
            plan(
                listOf(
                    groupRow("wo_main", TableGroupRole.MAIN),
                    groupRow("wo_ledger", TableGroupRole.ASSOC, sortNo = 2),
                    groupRow("wo_remote", TableGroupRole.MANAGED, sortNo = 3),
                ),
                listOf(mainTable),
            )
        assertEquals(1, result.blocks.size)
        assertEquals("basic", result.blocks[0].blockKey)
    }

    @Test
    fun `无主表防御臂——无 basic 无平台字段，子表块仍生成`() {
        val result = plan(listOf(groupRow("wo_sub", TableGroupRole.SUB)), listOf(subTable))
        assertEquals(listOf("sub_wo_sub"), result.blocks.map { it.blockKey })
        assertTrue(result.fields.none { f -> PLATFORM_FIELDS.any { it.fieldKey == f.fieldKey } })
        assertEquals(1, result.fields.count { it.dataType == "subtable" })
    }

    @Test
    fun `悬空注册投影跳过——块仍在、列字段零生成（保存校验 40423 前置拦）`() {
        val result = plan(listOf(groupRow("wo_main", TableGroupRole.MAIN)), listOf(mainTable.copy(tableName = "other")))
        assertEquals(1, result.blocks.size)
        // fields 仅平台字段族（业务列来源表查无 → 列字段零生成）
        assertTrue(result.fields.all { f -> PLATFORM_FIELDS.any { it.fieldKey == f.fieldKey } })
    }

    @Test
    fun `块数上限——basic 加 32 子表块超限拒（42201，MAX_BLOCKS 同源守卫）`() {
        val subRows = (1..32).map { i -> groupRow("wo_sub_$i", TableGroupRole.SUB, sortNo = i) }
        val subTables = (1..32).map { i -> registry("wo_sub_$i", withSystemColumns(emptyList())) }
        val ex =
            assertFailsWith<KortexException> {
                plan(listOf(groupRow("wo_main", TableGroupRole.MAIN)) + subRows, listOf(mainTable) + subTables)
            }
        assertEquals(42201, ex.errorCode.code)
    }

    @Test
    fun `块数上限边界——basic 加 31 子表块恰满通过`() {
        val subRows = (1..31).map { i -> groupRow("wo_sub_$i", TableGroupRole.SUB, sortNo = i) }
        val subTables = (1..31).map { i -> registry("wo_sub_$i", withSystemColumns(emptyList())) }
        val result = plan(listOf(groupRow("wo_main", TableGroupRole.MAIN)) + subRows, listOf(mainTable) + subTables)
        assertEquals(32, result.blocks.size)
    }

    @Test
    fun `平台字段词表——附件无主表列不入词表（§2-2 如有语义）`() {
        assertNull(PLATFORM_FIELDS.firstOrNull { it.columnName == "attachments" })
        assertEquals(6, PLATFORM_FIELDS.size)
        assertTrue(PLATFORM_FIELDS.all { isOrderWhitelisted(it.columnName) })
        // 白名单封闭集即管控列禁绑判据（§4.3 反向语义）
        assertTrue(!isOrderWhitelisted("status"))
        assertTrue(!isOrderWhitelisted("handler_actor"))
        assertTrue(!isOrderWhitelisted("pool_key"))
    }
}
