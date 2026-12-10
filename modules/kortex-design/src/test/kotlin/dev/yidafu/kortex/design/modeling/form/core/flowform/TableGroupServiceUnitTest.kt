package dev.yidafu.kortex.design.modeling.form.core.flowform

import dev.yidafu.kortex.common.actor.ActorContext
import dev.yidafu.kortex.common.actor.ActorSnapshot
import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.common.api.audit.NoOpAuditRecorder
import dev.yidafu.kortex.design.api.model.DriftStatus
import dev.yidafu.kortex.design.api.model.PgColumnType
import dev.yidafu.kortex.design.api.model.TableGroupSave
import dev.yidafu.kortex.design.api.model.TableGroupSaveTablesInner
import dev.yidafu.kortex.design.api.model.TableRole
import dev.yidafu.kortex.design.api.model.TableStatus
import dev.yidafu.kortex.design.modeling.form.core.port.TableRegistryReadPort
import dev.yidafu.kortex.design.modeling.form.domain.table.FormDefRow
import dev.yidafu.kortex.design.modeling.form.domain.table.FormSource
import dev.yidafu.kortex.design.modeling.form.domain.table.FormStatus
import dev.yidafu.kortex.design.modeling.form.domain.table.FormTableGroupRow
import dev.yidafu.kortex.design.modeling.form.domain.table.TableGroupRole
import dev.yidafu.kortex.design.modeling.table.domain.table.ColumnDef
import dev.yidafu.kortex.design.modeling.table.domain.table.TableRegistryRow
import dev.yidafu.kortex.design.modeling.table.domain.table.TableStructure
import dev.yidafu.kortex.runtime.api.PublishConfigView
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.IsolationMode
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import java.time.OffsetDateTime
import kotlinx.serialization.json.JsonObject

/*
 * 表组保存单测（R15-2 A——写缝 fake 直构；事务面归 FlowFormTableGroupIT 真库走查）：
 * 40439/40423/40902/42201 聚合族（角色/重复/主表恰一/SUB 关系/层级 ≤2/join 列/ACTIVE/平台拒入）/
 * 42249 保存期硬闸（裁定②四类全独占）/全量替换幂等重放/校验失败零写。
 */

private val NOW: OffsetDateTime = OffsetDateTime.parse("2026-11-14T00:00:00Z")

private fun def(
    formKey: String = "ff_save",
    status: FormStatus = FormStatus.DRAFT,
) = FormDefRow(
    id = 1L,
    formKey = formKey,
    name = "保存单测表单",
    category = null,
    description = null,
    woTypeCode = "20100",
    status = status,
    currentVersion = 0,
    fieldsFinalized = false,
    deleted = false,
    source = FormSource.CUSTOM,
    versionNo = 0,
    createBy = "unit",
    createTime = NOW,
    updateBy = "unit",
    updateTime = NOW,
    publishConfig = PublishConfigView(),
)

/** 业务表注册行（缺省带 business_key varchar(64) 系统列 + 业务列集；withBusinessKey = 系统列缺声明变体） */
private fun registry(
    tableName: String,
    columns: List<ColumnDef> = listOf(ColumnDef("device_no", PgColumnType.VARCHAR, length = 64)),
    status: TableStatus = TableStatus.ACTIVE,
    owner: String? = null,
    platform: Boolean = false,
    withBusinessKey: Boolean = true,
) = TableRegistryRow(
    id = 1L,
    tableName = tableName,
    displayName = tableName,
    status = status,
    role = TableRole.MAIN,
    platform = platform,
    currentStructureVersion = 3,
    ownerFormKey = owner,
    structureDef =
        TableStructure(
            columns =
                (listOf(ColumnDef("business_key", PgColumnType.VARCHAR, length = 64, nullable = false)) + columns)
                    .let { defs -> if (withBusinessKey) defs else defs.filterNot { it.columnName == "business_key" } },
        ),
    driftStatus = DriftStatus.NOT_CHECKED,
    driftReport = null,
    versionNo = 0,
    createBy = "unit",
    createTime = NOW,
    updateTime = NOW,
)

private fun entry(
    tableName: String,
    role: String,
    parent: String? = null,
    join: String? = null,
    sortNo: Int = 0,
) = TableGroupSaveTablesInner(
    tableName = tableName,
    role = role,
    sortNo = sortNo,
    parentTableName = parent,
    joinColumn = join,
    displayName = tableName,
)

private fun save(
    versionNo: Long = 0,
    vararg entries: TableGroupSaveTablesInner,
) = TableGroupSave(tables = entries.toList(), versionNo = versionNo)

/** 草稿写缝 fake（行集内存态 + bump 计数——CAS/替换断言供源） */
private class FakeDraftStore : TableGroupDraftStore {
    val rows = mutableListOf<FormTableGroupRow>()
    var bumpCalls = 0
    var deleteCalls = 0
    var bumpReturn = true
    private var seq = 0L

    override fun listByFormKey(formKey: String): List<FormTableGroupRow> = rows.filter { it.formKey == formKey }

    override fun bumpVersion(
        formKey: String,
        expected: Long,
    ): Boolean {
        bumpCalls++
        return bumpReturn
    }

    override fun deleteByFormKey(formKey: String) {
        deleteCalls++
        rows.removeAll { it.formKey == formKey }
    }

    override fun insert(
        formKey: String,
        tableName: String,
        role: TableGroupRole,
        parentTableName: String?,
        joinColumn: String?,
        displayName: String?,
        sortNo: Int,
        versionNo: Long,
        actor: String,
        now: OffsetDateTime,
    ) {
        rows +=
            FormTableGroupRow(
                id = ++seq,
                formKey = formKey,
                tableName = tableName,
                role = role,
                parentTableName = parentTableName,
                joinColumn = joinColumn,
                displayName = displayName,
                sortNo = sortNo,
                versionNo = versionNo,
                createBy = actor,
                createTime = now,
                updateBy = actor,
                updateTime = now,
            )
    }
}

/** 块生成缝 fake（调用计数 + 入参快照——「保存后生成」编排断言供源） */
private class FakeGeneration : FlowFormBlockGeneration {
    var calls = 0
    var lastGroup: List<FormTableGroupRow>? = null

    override fun generateIfAbsent(
        formKey: String,
        group: List<FormTableGroupRow>,
        registries: Map<String, TableRegistryRow>,
        actor: String,
        now: OffsetDateTime,
    ) {
        calls++
        lastGroup = group
    }
}

class TableGroupServiceUnitTest :
    FunSpec({
        isolationMode = IsolationMode.InstancePerTest

        val store = FakeDraftStore()
        val generation = FakeGeneration()

        beforeTest {
            ActorContext.set(ActorSnapshot(username = "unit"))
        }

        afterTest {
            ActorContext.clear()
        }

        fun registryPort(entries: List<TableRegistryRow>): TableRegistryReadPort =
            object : TableRegistryReadPort {
                override fun entriesOf(tableNames: Collection<String>): List<TableRegistryRow> =
                    entries.filter { it.tableName in tableNames }

                override fun countActiveTables(): Int = 0
            }

        fun service(entries: List<TableRegistryRow>): TableGroupService =
            TableGroupService(
                assets =
                    object : FlowFormAssetSource {
                        override fun findDef(formKey: String): FormDefRow? = def(formKey).takeIf { formKey == "ff_save" }

                        override fun layoutOf(formKey: String): JsonObject = JsonObject(emptyMap())

                        override fun tableGroupRows(formKey: String): List<FormTableGroupRow> = store.listByFormKey(formKey)
                    },
                tableRegistry = registryPort(entries),
                draftStore = store,
                blockGeneration = generation,
                audit = NoOpAuditRecorder,
            )

        /** 契约面（判定用）：ff_save + 主子表合法组 */
        val registries =
            listOf(
                registry("wo_main", columns = listOf(ColumnDef("device_no", PgColumnType.VARCHAR, length = 64))),
                registry("wo_sub", columns = listOf(ColumnDef("device_no", PgColumnType.VARCHAR, length = 64))),
            )
        test("happy path——主子表保存落行 bump 版本 +1 并触发生成") {
            val svc = service(registries)
            val view =
                svc.save(
                    "ff_save",
                    save(
                        0,
                        entry("wo_main", "MAIN", sortNo = 0),
                        entry("wo_sub", "SUB", parent = "wo_main", join = "business_key", sortNo = 1),
                    ),
                )
            (view.size) shouldBe (2)
            (view[0].row.role.name) shouldBe ("MAIN")
            (view[0].row.versionNo) shouldBe (1L)
            (store.bumpCalls) shouldBe (0) // 首存（空表组）无行可 bump——CAS 走「载荷版本 == 基线 0」判
            (store.deleteCalls) shouldBe (1)
            (generation.calls) shouldBe (1)
            (generation.lastGroup?.size) shouldBe (2)
            // 跨族投影富化：registry owner 空 → ownerFormKey null
            (view[0].registry?.ownerFormKey) shouldBe (null)
        }
        test("全量替换幂等重放——正确版本重存删旧插新版本再 +1") {
            val svc = service(registries)
            svc.save("ff_save", save(0, entry("wo_main", "MAIN")))
            svc.save("ff_save", save(1, entry("wo_main", "MAIN"), entry("wo_sub", "SUB", parent = "wo_main", join = "business_key")))
            (store.rows.size) shouldBe (2)
            (store.rows[0].versionNo) shouldBe (2L)
            (store.bumpCalls) shouldBe (1) // 第二次有既有行 → bump 臂
            (generation.calls) shouldBe (2)
        }
        test("CAS 失配——既有行版本与载荷不符 40902 且零写") {
            val svc = service(registries)
            svc.save("ff_save", save(0, entry("wo_main", "MAIN")))
            val before = store.rows.toList()
            val ex = shouldThrow<KortexException> { svc.save("ff_save", save(0, entry("wo_main", "MAIN"))) }
            (ex.errorCode.code) shouldBe (40902)
            (store.rows) shouldBe (before)
            (generation.calls) shouldBe (1) // 仅首次保存触发生成
        }
        test("首存携带非 0 版本——40902（空表组基线 0）") {
            val svc = service(registries)
            val ex = shouldThrow<KortexException> { svc.save("ff_save", save(3, entry("wo_main", "MAIN"))) }
            (ex.errorCode.code) shouldBe (40902)
        }
        test("formKey 权威查无——40439") {
            val svc = service(registries)
            val ex = shouldThrow<KortexException> { svc.save("ghost", save(0, entry("wo_main", "MAIN"))) }
            (ex.errorCode.code) shouldBe (40439)
        }
        test("表悬空——40423 立即拒绝") {
            val svc = service(registries)
            val ex = shouldThrow<KortexException> { svc.save("ff_save", save(0, entry("wo_ghost", "MAIN"))) }
            (ex.errorCode.code) shouldBe (40423)
        }
        test("角色非法——42201 聚合（封闭集 MAIN-SUB-MANAGED-ASSOC 外）") {
            val svc = service(registries)
            val ex =
                shouldThrow<KortexException> {
                    svc.save("ff_save", save(0, entry("wo_main", "OWNER")))
                }
            (ex.errorCode.code) shouldBe (42201)
            (ex.issues!!.any { it.message.contains("角色非法") }) shouldBe true
        }
        test("主表缺失与多主表——双臂 42201") {
            val svc = service(registries)
            val zero =
                shouldThrow<KortexException> {
                    svc.save(
                        "ff_save",
                        save(0, entry("wo_sub", "SUB", parent = "wo_main", join = "business_key")),
                    )
                }
            (zero.errorCode.code) shouldBe (42201)
            (zero.issues!!.any { it.message.contains("未指定主表") }) shouldBe true
            val multi =
                shouldThrow<KortexException> {
                    svc.save("ff_save", save(0, entry("wo_main", "MAIN"), entry("wo_sub", "MAIN")))
                }
            (multi.errorCode.code) shouldBe (42201)
            (multi.issues!!.any { it.message.contains("主表多于一张") }) shouldBe true
        }
        test("重复表——42201") {
            val svc = service(registries)
            val ex =
                shouldThrow<KortexException> {
                    svc.save(
                        "ff_save",
                        save(0, entry("wo_main", "MAIN"), entry("wo_main", "SUB", parent = "wo_main", join = "business_key")),
                    )
                }
            (ex.errorCode.code) shouldBe (42201)
            (ex.issues!!.any { it.message.contains("重复表") }) shouldBe true
        }
        test("SUB 缺 join 声明——42201") {
            val svc = service(registries)
            val ex =
                shouldThrow<KortexException> {
                    svc.save(
                        "ff_save",
                        save(0, entry("wo_main", "MAIN"), entry("wo_sub", "SUB", parent = "wo_main")),
                    )
                }
            (ex.errorCode.code) shouldBe (42201)
            (ex.issues!!.any { it.message.contains("父表与 join 列") }) shouldBe true
        }
        test("SUB 父表不在表组——42201") {
            val svc = service(registries)
            val ex =
                shouldThrow<KortexException> {
                    svc.save(
                        "ff_save",
                        save(0, entry("wo_main", "MAIN"), entry("wo_sub", "SUB", parent = "wo_elsewhere", join = "business_key")),
                    )
                }
            (ex.errorCode.code) shouldBe (42201)
            (ex.issues!!.any { it.message.contains("父表不在本次提交的表组内") }) shouldBe true
        }
        test("层级超上限——孙表父级非 MAIN 拒（D40 两层）") {
            val svc = service(registries + registry("wo_grand"))
            val ex =
                shouldThrow<KortexException> {
                    svc.save(
                        "ff_save",
                        save(
                            0,
                            entry("wo_main", "MAIN"),
                            entry("wo_sub", "SUB", parent = "wo_main", join = "business_key"),
                            entry("wo_grand", "SUB", parent = "wo_sub", join = "business_key"),
                        ),
                    )
                }
            (ex.errorCode.code) shouldBe (42201)
            (ex.issues!!.any { it.message.contains("层级超上限") }) shouldBe true
        }
        test("join 列不存在——42201") {
            val svc = service(registries)
            val ex =
                shouldThrow<KortexException> {
                    svc.save("ff_save", save(0, entry("wo_main", "MAIN"), entry("wo_sub", "SUB", parent = "wo_main", join = "nope")))
                }
            // join 缺列抛点 = TableGroupService.kt:244；载体投影另见「issue 载体投影」用例
            (ex.errorCode.code) shouldBe (42201)
            (ex.issues!!.any { it.message.contains("join 列不存在") }) shouldBe true
        }
        test("join 列类型不相容——INT 列拒（business_key varchar 语义 string 族）") {
            val intSub =
                registry("wo_sub", columns = listOf(ColumnDef("link_id", PgColumnType.INT)))
            val svc = service(listOf(registries[0], intSub))
            val ex =
                shouldThrow<KortexException> {
                    svc.save("ff_save", save(0, entry("wo_main", "MAIN"), entry("wo_sub", "SUB", parent = "wo_main", join = "link_id")))
                }
            (ex.errorCode.code) shouldBe (42201)
            (ex.issues!!.any { it.message.contains("不相容") }) shouldBe true
        }
        test("表非 ACTIVE——42201（停用与草稿表禁选入）") {
            val draftTable = registry("wo_draft", status = TableStatus.DRAFT)
            val svc = service(listOf(registries[0], draftTable))
            val ex =
                shouldThrow<KortexException> {
                    svc.save("ff_save", save(0, entry("wo_main", "MAIN"), entry("wo_draft", "ASSOC")))
                }
            (ex.errorCode.code) shouldBe (42201)
            (ex.issues!!.any { it.message.contains("非 ACTIVE") }) shouldBe true
        }
        test("平台资产表拒入表组——42201（ORDER 恒 kx_work_order）") {
            val orderTable = registry("kx_work_order", platform = true)
            val svc = service(listOf(registries[0], orderTable))
            val ex =
                shouldThrow<KortexException> {
                    svc.save("ff_save", save(0, entry("wo_main", "MAIN"), entry("kx_work_order", "MANAGED")))
                }
            (ex.errorCode.code) shouldBe (42201)
            (ex.issues!!.any { it.message.contains("平台资产表") }) shouldBe true
        }
        test("跨族占用保存期硬闸——他族锁定 42249 四类全独占（裁定②）") {
            val occupied = registry("wo_locked", owner = "ff_other")
            val svc = service(listOf(registries[0], occupied))
            // MANAGED 角色同拦——共享豁免已被裁定②覆盖（MAIN 恰 1 形态由自由表承载）
            val ex =
                shouldThrow<KortexException> {
                    svc.save("ff_save", save(0, entry("wo_main", "MAIN"), entry("wo_locked", "MANAGED")))
                }
            (ex.errorCode.code) shouldBe (42249)
            (ex.message!!.contains("四类全独占")) shouldBe true
        }
        test("同 form 已持锁重存——幂等通过（owner 非空但等于本 form）") {
            val held = registry("wo_mine", owner = "ff_save")
            val svc = service(listOf(held))
            val view = svc.save("ff_save", save(0, entry("wo_mine", "MAIN")))
            (view.size) shouldBe (1)
        }
        test("bump CAS 0 行兜底——40902（并发抢先臂）") {
            val svc = service(registries)
            svc.save("ff_save", save(0, entry("wo_main", "MAIN")))
            store.bumpReturn = false
            val ex = shouldThrow<KortexException> { svc.save("ff_save", save(1, entry("wo_main", "MAIN"))) }
            (ex.errorCode.code) shouldBe (40902)
        }
        test("sortNo 缺省——载荷 null 按提交序号落行（契约 optional 缺省臂）") {
            val svc = service(registries)
            val cmdMain = TableGroupSaveTablesInner(tableName = "wo_main", role = "MAIN", sortNo = null, displayName = "主")
            val cmdSub =
                TableGroupSaveTablesInner(
                    tableName = "wo_sub",
                    role = "SUB",
                    sortNo = null,
                    parentTableName = "wo_main",
                    joinColumn = "business_key",
                    displayName = null,
                )
            svc.save("ff_save", TableGroupSave(tables = listOf(cmdMain, cmdSub), versionNo = 0))
            (store.rows[0].sortNo) shouldBe (0)
            (store.rows[1].sortNo) shouldBe (1)
        }
        test("SUB 父表空串——isNullOrBlank 空串臂（非 null 空白同落声明臂）") {
            val svc = service(registries)
            val ex =
                shouldThrow<KortexException> {
                    svc.save("ff_save", save(0, entry("wo_main", "MAIN"), entry("wo_sub", "SUB", parent = "", join = "business_key")))
                }
            (ex.errorCode.code) shouldBe (42201)
            (ex.issues!!.any { it.message.contains("父表与 join 列") }) shouldBe true
            val ex2 =
                shouldThrow<KortexException> {
                    svc.save("ff_save", save(0, entry("wo_main", "MAIN"), entry("wo_sub", "SUB", parent = "wo_main", join = " ")))
                }
            (ex2.errorCode.code) shouldBe (42201)
            (ex2.issues!!.any { it.message.contains("父表与 join 列") }) shouldBe true
        }
        test("父表无 business_key 声明——join 相容按系统列缺省 varchar 参与判定") {
            val parent = registry("wo_nb", columns = listOf(ColumnDef("col", PgColumnType.VARCHAR, length = 64)), withBusinessKey = false)
            val svc = service(listOf(parent, registries[1]))
            val view =
                svc.save(
                    "ff_save",
                    save(0, entry("wo_nb", "MAIN"), entry("wo_sub", "SUB", parent = "wo_nb", join = "business_key")),
                )
            (view.size) shouldBe (2) // 相容通过零 issue
        }
        test("issue 载体投影——FieldIssue field = 表名（42201 data 面）") {
            val svc = service(registries)
            val ex =
                shouldThrow<KortexException> {
                    svc.save("ff_save", save(0, entry("wo_main", "MAIN"), entry("wo_sub", "SUB", parent = "wo_main", join = "nope")))
                }
            // 形态聚检唯一抛点 = TableGroupService.kt:116 VALIDATION_FAILED（42201）
            (ex.errorCode.code) shouldBe (42201)
            // 本次载荷只命中 join 缺列一臂 → single 钉「零附带 issue」（TableGroupService.kt:244）
            val issue = ex.issues!!.single()
            (issue.field) shouldBe ("wo_sub")
            (issue.message) shouldBe ("join 列不存在（子表结构）：wo_sub.nope")
        }
    })
