package dev.yidafu.kortex.design.modeling.form.core.flowform

import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.design.api.model.DriftStatus
import dev.yidafu.kortex.design.api.model.TableRole
import dev.yidafu.kortex.design.api.model.TableStatus
import dev.yidafu.kortex.design.modeling.form.core.port.TableRegistryReadPort
import dev.yidafu.kortex.design.modeling.form.core.snapshot.SnapshotBlock
import dev.yidafu.kortex.design.modeling.form.domain.table.FormDefRow
import dev.yidafu.kortex.design.modeling.form.domain.table.FormSource
import dev.yidafu.kortex.design.modeling.form.domain.table.FormStatus
import dev.yidafu.kortex.design.modeling.form.domain.table.FormTableGroupRow
import dev.yidafu.kortex.design.modeling.form.domain.table.TableGroupRole
import dev.yidafu.kortex.design.modeling.table.domain.table.TableRegistryRow
import dev.yidafu.kortex.design.modeling.table.domain.table.TableStructure
import dev.yidafu.kortex.flow.api.FlowFormAssetReadPort
import dev.yidafu.kortex.runtime.api.PublishConfigView
import java.time.OffsetDateTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/*
 * 裸服务单测（R15-1 聚合读——仓接口缝 fake 直构；事务面归 FlowFormReadIT 真库走查）：
 * 40439 双入口 / 空表单降级 / flow 端口在场装配 / 表组富化与悬空投影 / readiness 判据矩阵 /
 * status 两态投影。
 */

private val NOW: OffsetDateTime = OffsetDateTime.parse("2026-11-14T00:00:00Z")

private fun def(
    formKey: String = "ff_main",
    approvalKey: String? = null,
) = FormDefRow(
    id = 1L,
    formKey = formKey,
    name = "流程表单",
    category = null,
    description = null,
    woTypeCode = "20100",
    status = FormStatus.DRAFT,
    currentVersion = 0,
    fieldsFinalized = false,
    deleted = false,
    source = FormSource.CUSTOM,
    versionNo = 0,
    createBy = "unit",
    createTime = NOW,
    updateBy = "unit",
    updateTime = NOW,
    publishConfig = PublishConfigView(approvalKey = approvalKey),
)

private fun groupRow(
    tableName: String,
    role: TableGroupRole,
    sortNo: Int = 0,
) = FormTableGroupRow(
    id = 1L,
    formKey = "ff_main",
    tableName = tableName,
    role = role,
    parentTableName = if (role == TableGroupRole.SUB) "wo_main" else null,
    joinColumn = if (role == TableGroupRole.SUB) "business_key" else null,
    displayName = tableName,
    sortNo = sortNo,
    versionNo = 0,
    createBy = "unit",
    createTime = NOW,
    updateBy = "unit",
    updateTime = NOW,
)

private fun registryRow(
    tableName: String,
    status: TableStatus = TableStatus.ACTIVE,
    owner: String? = null,
    version: Int = 3,
) = TableRegistryRow(
    id = 1L,
    tableName = tableName,
    displayName = tableName,
    status = status,
    role = TableRole.MAIN,
    platform = false,
    currentStructureVersion = version,
    ownerFormKey = owner,
    structureDef = TableStructure(),
    driftStatus = DriftStatus.NOT_CHECKED,
    driftReport = null,
    versionNo = 0,
    createBy = "unit",
    createTime = NOW,
    updateTime = NOW,
)

/** 聚合源 fake（表组/布局/def 三读） */
private class FakeSource(
    private val def: FormDefRow?,
    private val layout: JsonObject = JsonObject(emptyMap()),
    private val group: List<FormTableGroupRow> = emptyList(),
) : FlowFormAssetSource {
    override fun findDef(formKey: String): FormDefRow? = def

    override fun layoutOf(formKey: String): JsonObject = layout

    override fun tableGroupRows(formKey: String): List<FormTableGroupRow> = group
}

/** flow 资产读端口 fake（release latest + 流程 XML） */
private class FakeFlowAssets(
    private val latest: Int? = null,
    private val xml: String? = null,
) : FlowFormAssetReadPort {
    override fun latestReleaseVersion(formKey: String): Int? = latest

    override fun processDraftXml(processDefKey: String): String? = xml
}

/** 注册中心读面 fake（ACTIVE 计数 + entriesOf） */
private class FakeRegistry(
    private val activeCount: Int = 0,
    private val entries: List<TableRegistryRow> = emptyList(),
) : TableRegistryReadPort {
    override fun entriesOf(tableNames: Collection<String>): List<TableRegistryRow> = entries.filter { it.tableName in tableNames }

    override fun countActiveTables(): Int = activeCount
}

class FlowFormReadServiceUnitTest {
    private fun service(
        source: FlowFormAssetSource,
        registry: TableRegistryReadPort = FakeRegistry(),
        flowAssets: FlowFormAssetReadPort? = null,
    ) = FlowFormReadService(source, registry, flowAssets)

    @Test
    fun `formKey 不存在——detail 与 table-group 双入口 40439`() {
        val svc = service(FakeSource(def = null))
        val exDetail = assertFailsWith<KortexException> { svc.getDetail("ghost") }
        assertEquals(40439, exDetail.errorCode.code)
        assertEquals("FLOW_FORM_NOT_FOUND", exDetail.errorCode.messageKey)
        val exGroup = assertFailsWith<KortexException> { svc.getTableGroup("ghost") }
        assertEquals(40439, exGroup.errorCode.code)
    }

    @Test
    fun `空表单降级——flow 端口缺位读恒空 + readiness ①②③ false + status DRAFT`() {
        val svc = service(FakeSource(def = def()), FakeRegistry(activeCount = 0), flowAssets = null)
        val agg = svc.getDetail("ff_main")
        assertNull(agg.latestReleaseVersion)
        assertNull(agg.processDefKey)
        assertNull(agg.processDraft)
        assertTrue(agg.tableGroup.isEmpty())
        assertTrue(agg.blocks.isEmpty())
        assertEquals("DRAFT", FlowFormReadService.statusOf(agg.latestReleaseVersion))
        val steps = agg.readiness
        assertEquals(7, steps.size)
        assertEquals(listOf(false, false, false, false, false, false, false), steps.map { it.ready })
        assertTrue(steps[0].reason.contains("ACTIVE"))
        assertTrue(steps[1].reason.contains("表组为空"))
        assertTrue(steps[2].reason.contains("块目录为空"))
        assertTrue(steps[3].reason == FlowFormReadService.REASON_STEP4)
        assertTrue(steps[6].reason == FlowFormReadService.REASON_STEP7)
        // table-group 入口同面（空数组短路分支）
        assertTrue(svc.getTableGroup("ff_main").isEmpty())
    }

    @Test
    fun `flow 端口在场——latest version + processDraft 投影 + status PUBLISHED + ①②③ true`() {
        val layout =
            buildJsonObject {
                putJsonObject("root") { put("kind", "div") }
                put(
                    "blocks",
                    buildJsonArray {
                        add(
                            buildJsonObject {
                                put("blockKey", "basic")
                                put("title", "基本信息")
                                put("sortNo", 0)
                            },
                        )
                    },
                )
            }
        val source =
            FakeSource(def = def(approvalKey = "std-approval"), layout = layout, group = listOf(groupRow("wo_main", TableGroupRole.MAIN)))
        val svc =
            service(
                source,
                FakeRegistry(activeCount = 2, entries = listOf(registryRow("wo_main", owner = "ff_main"))),
                flowAssets = FakeFlowAssets(latest = 3, xml = "<bpmn/>"),
            )
        val agg = svc.getDetail("ff_main")
        assertEquals(3, agg.latestReleaseVersion)
        assertEquals("std-approval", agg.processDefKey)
        assertEquals("<bpmn/>", agg.processDraft)
        assertEquals("PUBLISHED", FlowFormReadService.statusOf(agg.latestReleaseVersion))
        assertEquals(listOf(true, true, true, false, false, false, false), agg.readiness.map { it.ready })
        assertEquals(
            listOf(
                "",
                "",
                "",
                FlowFormReadService.REASON_STEP4,
                FlowFormReadService.REASON_STEP5,
                FlowFormReadService.REASON_STEP6,
                FlowFormReadService.REASON_STEP7,
            ),
            agg.readiness.map { it.reason },
        )
        assertEquals(listOf(SnapshotBlock("basic", "基本信息", 0)), agg.blocks)
    }

    @Test
    fun `流程已绑但 flow 端口缺位——processDraft 空防降级 null`() {
        val source = FakeSource(def = def(approvalKey = "std-approval"), group = listOf(groupRow("wo_main", TableGroupRole.MAIN)))
        val svc = service(source, FakeRegistry(activeCount = 1), flowAssets = null)
        val agg = svc.getDetail("ff_main")
        assertEquals("std-approval", agg.processDefKey)
        assertNull(agg.processDraft)
    }

    @Test
    fun `表组投影——registry 富化 ACTIVE owner 版本 与悬空缺位`() {
        val source =
            FakeSource(
                def = def(),
                group =
                    listOf(
                        groupRow("wo_main", TableGroupRole.MAIN, sortNo = 0),
                        groupRow("wo_main_item", TableGroupRole.SUB, sortNo = 1),
                        groupRow("dangling", TableGroupRole.ASSOC, sortNo = 2),
                    ),
            )
        val svc =
            service(
                source,
                FakeRegistry(activeCount = 2, entries = listOf(registryRow("wo_main", owner = "ff_main", version = 5))),
            )
        val entries = svc.getTableGroup("ff_main")
        assertEquals(3, entries.size)
        val main = entries[0]
        assertEquals("wo_main", main.row.tableName)
        assertEquals(TableStatus.ACTIVE, main.registry?.status)
        assertEquals("ff_main", main.registry?.ownerFormKey)
        assertEquals(5, main.registry?.currentStructureVersion)
        val sub = entries[1]
        assertEquals("wo_main_item", sub.row.tableName)
        assertEquals("wo_main", sub.row.parentTableName)
        assertEquals("business_key", sub.row.joinColumn)
        assertNull(entries[2].registry)
    }

    @Test
    fun `readiness 判据矩阵——主表缺失与多主表原因分臂`() {
        val zeroMain = FlowFormReadService.readinessOf(activeTables = 2, mainCount = 0, groupSize = 2, blocksCount = 1)
        assertTrue(zeroMain[0].ready)
        assertTrue(zeroMain[1].reason.contains("未指定主表"))
        val multiMain = FlowFormReadService.readinessOf(activeTables = 2, mainCount = 2, groupSize = 2, blocksCount = 1)
        assertTrue(multiMain[1].reason.contains("主表多于一张"))
        assertEquals(7, multiMain.size)
    }

    @Test
    fun `mainCountOf——仅 MAIN 计数 + status 两态投影`() {
        val entries =
            listOf(
                GroupEntryProjection(groupRow("a", TableGroupRole.MAIN), null),
                GroupEntryProjection(groupRow("b", TableGroupRole.SUB), null),
                GroupEntryProjection(groupRow("c", TableGroupRole.MANAGED), null),
            )
        assertEquals(1, FlowFormReadService.mainCountOf(entries))
        assertEquals("DRAFT", FlowFormReadService.statusOf(null))
        assertEquals("PUBLISHED", FlowFormReadService.statusOf(1))
    }
}
