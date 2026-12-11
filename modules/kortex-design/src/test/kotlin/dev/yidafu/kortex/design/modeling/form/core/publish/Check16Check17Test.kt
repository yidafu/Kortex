package dev.yidafu.kortex.design.modeling.form.core.publish

import dev.yidafu.kortex.design.api.model.DriftStatus
import dev.yidafu.kortex.design.api.model.PgColumnType
import dev.yidafu.kortex.design.api.model.TableRole
import dev.yidafu.kortex.design.api.model.TableStatus
import dev.yidafu.kortex.design.modeling.form.core.snapshot.SnapshotBlock
import dev.yidafu.kortex.design.modeling.form.domain.table.FieldBindingRow
import dev.yidafu.kortex.design.modeling.form.domain.table.FormDefRow
import dev.yidafu.kortex.design.modeling.form.domain.table.FormFieldRow
import dev.yidafu.kortex.design.modeling.form.domain.table.FormSource
import dev.yidafu.kortex.design.modeling.form.domain.table.FormStatus
import dev.yidafu.kortex.design.modeling.form.domain.table.FormTableGroupRow
import dev.yidafu.kortex.design.modeling.form.domain.table.FormWidgetRow
import dev.yidafu.kortex.design.modeling.form.domain.table.TableGroupRole
import dev.yidafu.kortex.design.modeling.form.domain.table.WidgetSource
import dev.yidafu.kortex.design.modeling.form.domain.table.WidgetStatus
import dev.yidafu.kortex.design.modeling.table.domain.table.ColumnDef
import dev.yidafu.kortex.design.modeling.table.domain.table.TableRegistryRow
import dev.yidafu.kortex.design.modeling.table.domain.table.TableStructure
import io.kotest.assertions.withClue
import io.kotest.core.spec.IsolationMode
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import java.time.OffsetDateTime

/*
 *  表组 / 块与来源列单测（R15-2——两条逐臂正负例；step 定位断言 2/3）。
 * 独立表单零回归口径：tableGroup 空 = 双检查跳过零 issue。
 */

class Check16Check17Test :
    FunSpec({
        isolationMode = IsolationMode.InstancePerTest

        val now = OffsetDateTime.now()

        fun def(formKey: String = "ff_a") =
            FormDefRow(1L, formKey, "表单", null, null, "20100", FormStatus.DRAFT, 0, false, false, FormSource.CUSTOM, 0, "t", now, "t", now)

        fun field(
            key: String,
            dataType: String = "string",
            parent: String? = null,
            groupName: String? = null,
        ): FormFieldRow =
            FormFieldRow(
                1L,
                "ff_a",
                key,
                parent,
                key,
                dataType,
                "input",
                false,
                false,
                false,
                null,
                true,
                null,
                "NONE",
                0,
                groupName,
                false,
                null,
                0,
                "t",
                now,
                "t",
                now,
            )

        fun binding(
            fieldKey: String,
            tableName: String,
            columnName: String = "col",
        ): FieldBindingRow = FieldBindingRow(1L, "ff_a", fieldKey, tableName, columnName)

        fun groupRow(
            tableName: String,
            role: TableGroupRole,
            parent: String? = null,
            join: String? = null,
            sortNo: Int = 0,
        ) = FormTableGroupRow(1L, "ff_a", tableName, role, parent, join, tableName, sortNo, 1, "t", now, "t", now)

        fun registry(
            tableName: String,
            status: TableStatus = TableStatus.ACTIVE,
            owner: String? = null,
            withBusinessKey: Boolean = true,
            columns: List<ColumnDef> =
                listOf(ColumnDef("business_key", PgColumnType.VARCHAR, length = 64), ColumnDef("col", PgColumnType.VARCHAR, length = 64)),
        ) = TableRegistryRow(
            1L,
            tableName,
            tableName,
            status,
            TableRole.MAIN,
            false,
            3,
            owner,
            TableStructure(if (withBusinessKey) columns else columns.filterNot { it.columnName == "business_key" }),
            DriftStatus.CONSISTENT,
            null,
            0,
            "t",
            now,
            now,
        )

        fun widgetRow(key: String): FormWidgetRow =
            FormWidgetRow(
                1L,
                key,
                key,
                null,
                null,
                null,
                0,
                listOf("string"),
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

        fun ctx(
            rows: List<FormFieldRow> = emptyList(),
            bindings: List<FieldBindingRow> = emptyList(),
            entries: List<TableRegistryRow> = emptyList(),
            blocks: List<SnapshotBlock> = emptyList(),
            tableGroup: List<FormTableGroupRow> = emptyList(),
        ) = PublishContext(
            def = def(),
            rows = rows,
            bindings = bindings,
            tableEntries = entries,
            woType = null,
            woTypeLaunchable = true,
            enabledWidget = { key -> widgetRow(key) },
            previousFields = null,
            blocks = blocks,
            tableGroup = tableGroup,
        )

        // ── #16 表组 ──
        test("#16 独立表单跳过——表组空零 issue（零回归口径）") {
            (Check16TableGroup().check(ctx()).isEmpty()) shouldBe true
        }
        test("#16 happy——主子表合法组零 issue（step=2 线形态）") {
            val group =
                listOf(
                    groupRow("wo_main", TableGroupRole.MAIN),
                    groupRow("wo_sub", TableGroupRole.SUB, parent = "wo_main", join = "business_key", sortNo = 1),
                )
            val entries = listOf(registry("wo_main"), registry("wo_sub", owner = "ff_a"))
            val issues = Check16TableGroup().check(ctx(entries = entries, tableGroup = group))
            (issues.isEmpty()) shouldBe true
            (Check16TableGroup().order) shouldBe (16)
            // 单 issue 线形态（借负例断 step/tableName 定位字段）
            val bad =
                Check16TableGroup().check(
                    ctx(
                        entries = entries,
                        tableGroup = listOf(groupRow("wo_main", TableGroupRole.MAIN), groupRow("wo_x", TableGroupRole.MAIN)),
                    ),
                )
            val issue = bad.first()
            (issue.checkId) shouldBe ("16")
            (issue.level) shouldBe ("ERROR")
            (issue.step) shouldBe ("2")
        }
        test("#16 主表缺失与多主表双臂") {
            val group0 = listOf(groupRow("wo_sub", TableGroupRole.SUB, parent = "wo_main", join = "business_key"))
            val entries = listOf(registry("wo_main"), registry("wo_sub"))
            (Check16TableGroup().check(ctx(entries = entries, tableGroup = group0)).any { it.message.contains("未指定主表") }) shouldBe true
            val group2 =
                listOf(
                    groupRow("wo_main", TableGroupRole.MAIN),
                    groupRow("wo_sub", TableGroupRole.MAIN, sortNo = 1),
                )
            val multi = Check16TableGroup().check(ctx(entries = entries, tableGroup = group2))
            (multi.any { it.message.contains("主表多于一张") }) shouldBe true
        }
        test("#16 悬空与非 ACTIVE 与重复三臂") {
            val entries = listOf(registry("wo_main"), registry("wo_draft", status = TableStatus.DRAFT))
            val dangling = Check16TableGroup().check(ctx(entries = entries, tableGroup = listOf(groupRow("wo_ghost", TableGroupRole.MAIN))))
            (dangling.single().message.contains("悬空")) shouldBe true
            (dangling.single().tableName) shouldBe ("wo_ghost")
            val inactive =
                Check16TableGroup().check(
                    ctx(entries = entries, tableGroup = listOf(groupRow("wo_draft", TableGroupRole.MAIN))),
                )
            (inactive.single().message.contains("非 ACTIVE")) shouldBe true
            val dup =
                Check16TableGroup().check(
                    ctx(
                        entries = listOf(registry("wo_main")),
                        tableGroup = listOf(groupRow("wo_main", TableGroupRole.MAIN), groupRow("wo_main", TableGroupRole.MAIN, sortNo = 1)),
                    ),
                )
            (dup.any { it.message.contains("重复表") }) shouldBe true
        }
        test("#16 跨族 owner 已锁定——四类全独占（裁定②，MANAGED 角色同拦）") {
            val entries = listOf(registry("wo_free"), registry("wo_locked", owner = "ff_other"))
            val issues =
                Check16TableGroup().check(
                    ctx(
                        entries = entries,
                        tableGroup =
                            listOf(
                                groupRow("wo_free", TableGroupRole.MAIN),
                                groupRow("wo_locked", TableGroupRole.MANAGED, sortNo = 1),
                            ),
                    ),
                )
            val issue = issues.first { it.message.contains("四类全独占") }
            // 本闸出诊断不出错误码：发布面 = 42271 携 checkId=16 明细（42249 属表组保存 / 绑定写面 /
            // 发布事务内竞态窗口，写进 issue 文案会把前端引到错的处置分支）
            (issue.message.contains("42249")) shouldBe false
            (issue.message.contains("独占定案点")) shouldBe true
            (issue.message.contains("ff_other")) shouldBe true
            (issue.tableName) shouldBe ("wo_locked")
        }
        test("#16 SUB 关系臂——缺声明与父表缺席与孙表") {
            val entries = listOf(registry("wo_main"), registry("wo_sub"))
            val missingJoin =
                Check16TableGroup().check(
                    ctx(
                        entries = entries,
                        tableGroup = listOf(groupRow("wo_main", TableGroupRole.MAIN), groupRow("wo_sub", TableGroupRole.SUB)),
                    ),
                )
            (missingJoin.any { it.message.contains("父表与 join 列") }) shouldBe true
            val parentAbsent =
                Check16TableGroup().check(
                    ctx(
                        entries = entries,
                        tableGroup =
                            listOf(
                                groupRow("wo_main", TableGroupRole.MAIN),
                                groupRow("wo_sub", TableGroupRole.SUB, parent = "wo_ghost", join = "business_key"),
                            ),
                    ),
                )
            (parentAbsent.any { it.message.contains("父表不在表组内") }) shouldBe true
            val grandchild =
                Check16TableGroup().check(
                    ctx(
                        entries = entries,
                        tableGroup =
                            listOf(
                                groupRow("wo_main", TableGroupRole.MAIN),
                                groupRow("wo_sub", TableGroupRole.SUB, parent = "wo_main", join = "business_key"),
                                groupRow("wo_grand", TableGroupRole.SUB, parent = "wo_sub", join = "business_key", sortNo = 2),
                            ),
                    ),
                )
            (grandchild.any { it.message.contains("层级超上限") }) shouldBe true
        }
        test("#16 SUB 父表缺席声明——parent 为空同样落声明臂（isNullOrBlank 空值臂）") {
            val entries = listOf(registry("wo_main"), registry("wo_sub"))
            val issues =
                Check16TableGroup().check(
                    ctx(
                        entries = entries,
                        tableGroup =
                            listOf(
                                groupRow("wo_main", TableGroupRole.MAIN),
                                groupRow("wo_sub", TableGroupRole.SUB, parent = null, join = "business_key"),
                            ),
                    ),
                )
            (issues.any { it.message.contains("父表与 join 列") }) shouldBe true
        }
        test("#16 父表悬空——joinIssue 静默返回臂（父表缺席已由独立 issue 承载）") {
            // parent 在表组内但注册中心查无 → joinIssue 早退不重复报
            val issues =
                Check16TableGroup().check(
                    ctx(
                        entries = listOf(registry("wo_sub")),
                        tableGroup =
                            listOf(
                                groupRow("wo_main", TableGroupRole.MAIN),
                                groupRow("wo_sub", TableGroupRole.SUB, parent = "wo_main", join = "business_key"),
                            ),
                    ),
                )
            (issues.any { it.message.contains("悬空") && it.tableName == "wo_main" }) shouldBe true
            withClue("实际 issues：$issues") { (issues.none { it.message.contains("join 列") }) shouldBe true }
        }
        test("#16 父表无 business_key 声明——join 相容按系统列缺省 varchar 参与判定") {
            val parent = registry("wo_nb", withBusinessKey = false, columns = listOf(ColumnDef("col", PgColumnType.VARCHAR, length = 64)))
            val entries = listOf(parent, registry("wo_sub"))
            val issues =
                Check16TableGroup().check(
                    ctx(
                        entries = entries,
                        tableGroup =
                            listOf(
                                groupRow("wo_nb", TableGroupRole.MAIN),
                                groupRow("wo_sub", TableGroupRole.SUB, parent = "wo_nb", join = "business_key"),
                            ),
                    ),
                )
            withClue("实际 issues：$issues") { (issues.isEmpty()) shouldBe true }
        }
        test("#16 join 列存在性与类型相容双臂") {
            val intSub =
                registry(
                    "wo_sub",
                    columns =
                        listOf(
                            ColumnDef("business_key", PgColumnType.VARCHAR, length = 64),
                            ColumnDef("link_id", PgColumnType.INT),
                        ),
                )
            val entries = listOf(registry("wo_main"), intSub)
            val missing =
                Check16TableGroup().check(
                    ctx(
                        entries = entries,
                        tableGroup =
                            listOf(
                                groupRow("wo_main", TableGroupRole.MAIN),
                                groupRow("wo_sub", TableGroupRole.SUB, parent = "wo_main", join = "nope"),
                            ),
                    ),
                )
            (missing.single().message.contains("join 列不存在")) shouldBe true
            val incompatible =
                Check16TableGroup().check(
                    ctx(
                        entries = entries,
                        tableGroup =
                            listOf(
                                groupRow("wo_main", TableGroupRole.MAIN),
                                groupRow("wo_sub", TableGroupRole.SUB, parent = "wo_main", join = "link_id"),
                            ),
                    ),
                )
            (incompatible.single().message.contains("不相容")) shouldBe true
        }
        test("#16 join 缺声明变体——父表在而 join null 与空白同落声明臂（内联 isNullOrBlank 探针族）") {
            val entries = listOf(registry("wo_main"), registry("wo_sub"))
            val nullJoin =
                Check16TableGroup().check(
                    ctx(
                        entries = entries,
                        tableGroup =
                            listOf(
                                groupRow("wo_main", TableGroupRole.MAIN),
                                groupRow("wo_sub", TableGroupRole.SUB, parent = "wo_main", join = null),
                            ),
                    ),
                )
            (nullJoin.any { it.message.contains("父表与 join 列") }) shouldBe true
            val blankJoin =
                Check16TableGroup().check(
                    ctx(
                        entries = entries,
                        tableGroup =
                            listOf(
                                groupRow("wo_main", TableGroupRole.MAIN),
                                groupRow("wo_sub", TableGroupRole.SUB, parent = "wo_main", join = " "),
                            ),
                    ),
                )
            (blankJoin.any { it.message.contains("父表与 join 列") }) shouldBe true
            val blankParent =
                Check16TableGroup().check(
                    ctx(
                        entries = entries,
                        tableGroup =
                            listOf(
                                groupRow("wo_main", TableGroupRole.MAIN),
                                groupRow("wo_sub", TableGroupRole.SUB, parent = " ", join = "business_key"),
                            ),
                    ),
                )
            (blankParent.any { it.message.contains("父表与 join 列") }) shouldBe true
        }
        test("#16 子表悬空——joinIssue 子注册查无臂（悬空主 issue 加 join 列不存在定位面双报）") {
            val issues =
                Check16TableGroup().check(
                    ctx(
                        entries = listOf(registry("wo_main")),
                        tableGroup =
                            listOf(
                                groupRow("wo_main", TableGroupRole.MAIN),
                                groupRow("wo_ghost_sub", TableGroupRole.SUB, parent = "wo_main", join = "business_key"),
                            ),
                    ),
                )
            (issues.any { it.message.contains("悬空") && it.tableName == "wo_ghost_sub" }) shouldBe true
            (issues.any { it.message.contains("join 列不存在") }) shouldBe true
        }

        // ── #17 块与字段来源列 ──
        test("#17 独立表单跳过——表组空零 issue（空目录阻断归 #13）") {
            (Check17BlockColumns().check(ctx()).isEmpty()) shouldBe true
        }
        test("#17 表组在场但块目录空——单 issue 拦截（step=3）") {
            val group = listOf(groupRow("wo_main", TableGroupRole.MAIN))
            val entries = listOf(registry("wo_main"))
            val issues = Check17BlockColumns().check(ctx(entries = entries, tableGroup = group))
            (Check17BlockColumns().order) shouldBe (17)
            (issues.size) shouldBe (1)
            (issues[0].checkId) shouldBe ("17")
            (issues[0].step) shouldBe ("3")
            (issues[0].message.contains("块目录为空")) shouldBe true
        }
        test("#12 平台字段 ORDER 根豁免——列存在性不按注册中心投影判（裁定①，白名单归 #17）") {
            val rows = listOf(field("title"), field("col"))
            val bindings =
                listOf(
                    binding("title", "kx_work_order", "title"),
                    binding("col", "wo_main"),
                )
            // entries 不含 kx_work_order（ORDER structure_def 不随本域维护）——豁免臂直接短路
            val issues = Check12Bindings().check(ctx(rows = rows, bindings = bindings, entries = listOf(registry("wo_main"))))
            withClue("实际 issues：$issues") { (issues.isEmpty()) shouldBe true }
        }
        test("#17 happy——平台字段绑白名单 + 业务列字段来源在表组 零 issue") {
            val group =
                listOf(
                    groupRow("wo_main", TableGroupRole.MAIN),
                    groupRow("wo_sub", TableGroupRole.SUB, parent = "wo_main", join = "business_key", sortNo = 1),
                )
            val entries = listOf(registry("wo_main"), registry("wo_sub"))
            val rows =
                listOf(
                    field("title", groupName = "basic"),
                    field("col", groupName = "basic"),
                    field("wo_sub", dataType = "subtable", groupName = "sub_wo_sub"),
                    field("wo_sub.col", parent = "wo_sub"),
                )
            val bindings =
                listOf(
                    binding("title", "kx_work_order", "title"),
                    binding("col", "wo_main"),
                    binding("wo_sub", "wo_sub", "business_key"),
                )
            val blocks = listOf(SnapshotBlock("basic", "基本信息", 0), SnapshotBlock("sub_wo_sub", "子表", 1))
            val issues =
                Check17BlockColumns().check(ctx(rows = rows, bindings = bindings, entries = entries, blocks = blocks, tableGroup = group))
            withClue("实际 issues：$issues") { (issues.isEmpty()) shouldBe true }
        }
        test("#17 声明行不参与来源面——主表/容器整表声明零 issue（不被报绑定悬空）") {
            val group =
                listOf(
                    groupRow("wo_main", TableGroupRole.MAIN),
                    groupRow("wo_sub", TableGroupRole.SUB, parent = "wo_main", join = "business_key", sortNo = 1),
                )
            val entries = listOf(registry("wo_main"), registry("wo_sub"))
            val rows =
                listOf(
                    field("col", groupName = "basic"),
                    field("wo_sub", dataType = "subtable", groupName = "sub_wo_sub"),
                    field("wo_sub.col", parent = "wo_sub"),
                )
            val bindings =
                listOf(
                    binding("", "wo_main", ""),
                    binding("wo_sub", "wo_sub", ""),
                    binding("col", "wo_main"),
                    binding("wo_sub.col", "wo_sub", "business_key"),
                )
            val blocks = listOf(SnapshotBlock("basic", "基本信息", 0), SnapshotBlock("sub_wo_sub", "子表", 1))
            val issues =
                Check17BlockColumns().check(ctx(rows = rows, bindings = bindings, entries = entries, blocks = blocks, tableGroup = group))
            withClue("实际 issues：$issues") { (issues.isEmpty()) shouldBe true }
        }
        test("#17 块无字段臂——空块单 issue") {
            val group = listOf(groupRow("wo_main", TableGroupRole.MAIN))
            val entries = listOf(registry("wo_main"))
            val blocks = listOf(SnapshotBlock("basic", "基本信息", 0), SnapshotBlock("ghost_block", "空块", 1))
            val rows = listOf(field("col", groupName = "basic"), field("ghost", groupName = "ghost_block", parent = "col"))
            // ghost_block 仅子表列（parentFieldKey 非空豁免计数）→ 块无字段
            val issues = Check17BlockColumns().check(ctx(rows = rows, entries = entries, blocks = blocks, tableGroup = group))
            (issues.any { it.message.contains("块无字段：ghost_block") }) shouldBe true
            (issues.first { it.message.contains("块无字段") }.blockKey) shouldBe ("ghost_block")
        }
        test("#17 子表容器臂——缺容器与容器归属块不在目录") {
            val group =
                listOf(
                    groupRow("wo_main", TableGroupRole.MAIN),
                    groupRow("wo_sub", TableGroupRole.SUB, parent = "wo_main", join = "business_key", sortNo = 1),
                )
            val entries = listOf(registry("wo_main"), registry("wo_sub"))
            // 缺容器：sub_wo_sub 块内无 subtable 容器字段
            val noContainer =
                Check17BlockColumns().check(
                    ctx(
                        rows = listOf(field("col", groupName = "basic")),
                        entries = entries,
                        blocks = listOf(SnapshotBlock("basic", "基本信息", 0), SnapshotBlock("sub_wo_sub", "子表", 1)),
                        tableGroup = group,
                    ),
                )
            (noContainer.any { it.message.contains("子表块缺容器字段") }) shouldBe true
            // 容器在（归属 sub_wo_sub 块）但该块不在目录 → 归属臂
            val orphanContainer =
                Check17BlockColumns().check(
                    ctx(
                        rows = listOf(field("wo_sub", dataType = "subtable", groupName = "sub_wo_sub")),
                        entries = entries,
                        blocks = listOf(SnapshotBlock("basic", "基本信息", 0)),
                        tableGroup = group,
                    ),
                )
            (orphanContainer.any { it.message.contains("容器归属块不在目录") }) shouldBe true
        }
        test("#17 悬空绑定与来源表不在表组与 ORDER 管控列三臂") {
            val group = listOf(groupRow("wo_main", TableGroupRole.MAIN))
            val entries = listOf(registry("wo_main"))
            val rows =
                listOf(
                    field("col", groupName = "basic"),
                    field("status_like", groupName = "basic"),
                )
            val bindings =
                listOf(
                    binding("ghost_field", "wo_main"), // 悬空 fieldKey（字段行不存在）
                    binding("col", "wo_elsewhere"), // 来源表不在表组
                    binding("status_like", "kx_work_order", "status"), // 管控列禁绑
                )
            val issues =
                Check17BlockColumns().check(
                    ctx(
                        rows = rows,
                        bindings = bindings,
                        entries = entries,
                        blocks = listOf(SnapshotBlock("basic", "基本信息", 0)),
                        tableGroup = group,
                    ),
                )
            (issues.any { it.message.contains("绑定悬空") && it.fieldKey == "ghost_field" }) shouldBe true
            (issues.any { it.message.contains("来源表不在表组内") && it.tableName == "wo_elsewhere" }) shouldBe true
            val governed = issues.first { it.message.contains("白名单") }
            (governed.message.contains("管控列禁绑")) shouldBe true
            (governed.tableName) shouldBe ("kx_work_order")
        }
        test("#17 强制全绑定定位臂——非子表字段未绑列产 issue（子表容器豁免）") {
            val group = listOf(groupRow("wo_main", TableGroupRole.MAIN))
            val entries = listOf(registry("wo_main"))
            val rows =
                listOf(
                    field("col", groupName = "basic"),
                    field("unbound", groupName = "basic"),
                    field("sub", dataType = "subtable", groupName = "basic"),
                )
            val issues =
                Check17BlockColumns().check(
                    ctx(
                        rows = rows,
                        bindings = listOf(binding("col", "wo_main"), binding("sub", "wo_main", "business_key")),
                        entries = entries,
                        blocks = listOf(SnapshotBlock("basic", "基本信息", 0)),
                        tableGroup = group,
                    ),
                )
            val unbound = issues.filter { it.message.contains("未绑定列") }
            (unbound.size) shouldBe (1)
            (unbound[0].fieldKey) shouldBe ("unbound")
        }
        test("#17 子表块键推导——sub_ 前缀同源（生成规则）") {
            (Check17BlockColumns.subBlockKeyOf("wo_item")) shouldBe ("sub_wo_item")
            (Check17BlockColumns.subBlockKeyOf("").take(4)) shouldBe ("sub_")
        }
    })
