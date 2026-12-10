package dev.yidafu.kortex.design.modeling.table.core

import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.design.api.SchemaPlanChange
import dev.yidafu.kortex.design.api.model.PgColumnType
import dev.yidafu.kortex.design.api.model.TableRole
import dev.yidafu.kortex.design.modeling.table.domain.table.ColumnDef
import dev.yidafu.kortex.design.modeling.table.domain.table.IndexDef
import dev.yidafu.kortex.design.modeling.table.domain.table.TableStructure
import dev.yidafu.kortex.design.modeling.table.infra.ddl.DdlRenderer
import dev.yidafu.kortex.design.modeling.table.infra.seed.TableSeedCatalog
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.withClue
import io.kotest.core.spec.IsolationMode
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.types.shouldBeInstanceOf

/**
 * 业务族口径驱动建表语料单测（BusinessChainCorpusTest 同款先例：以大工单中心 62 码业务族
 * 为语料源反推，锚点挂业务族与裁定号，2026-11-14 批口径）。
 * 每张语料表 = 业务族字段全集的 DDL 投影，列选取规则：检索面 / 判重面 / 时限面字段独立成列
 * （幂等键独立成列不埋明细 JSON——全局口径 F-2；原始报文快照留痕 F-5），
 * 纯展示长尾字段归 raw_payload 快照与明细 JSON；工单公共字段（标题/状态/截止/部门/网格/处理人）
 * 归 kx_work_order 平台主表，扩展表不复制——R6 一表单族一表组。
 * 建表原语语义面（校验器 / diff 引擎 / 渲染器 / 相容矩阵本身的正误）归 TableValidatorTest /
 * StructureDifferTest / DdlRendererTest / CompatMatrixTest / CoverageGapsTest，
 * 本类只断言业务口径锚定的建表行为，与语义面互为表里。
 */

class WorkOrderTableCorpusTest :
    FunSpec({
        isolationMode = IsolationMode.InstancePerTest

        // ── 语料全族合法性 ──

        /** 五族语料投影全部通过表名与建模定义校验（42248 门在业务语料上零误伤） */
        test("语料全族通过表名与建模定义校验") {
            val corpus = WoFlowTables.all()
            withClue("五族语料齐备——缺族会让后续 DDL / diff 断言失去覆盖") {
                (corpus.keys.toSet()) shouldBe
                    (setOf(WoFlowTables.ALARM, WoFlowTables.JLJZ, WoFlowTables.YZ, WoFlowTables.EXC, WoFlowTables.HT))
            }
            corpus.forEach { (table, structure) ->
                withClue("语料表名合法：$table") { (runCatching { TableValidator.validateTableName(table) }.exceptionOrNull()).shouldBeNull() }
                withClue(
                    "语料建模定义合法：$table",
                ) { (runCatching { TableValidator.validateStructure(structure) }.exceptionOrNull()).shouldBeNull() }
            }
        }

        /**
         * 种子目录与告警族基线对齐（一网统管告警 60100）：
         * kx_work_order 平台主表只读登记（结构随平台迁移通道，建模器白名单外——表单域定案⑥）；
         * wo_alarm_record 种子是告警族演进的已执行基线——列与索引均为档对齐形子集（只增不删前置成立）。
         */
        test("种子目录与告警族基线对齐") {
            (TableSeedCatalog.seeds.size) shouldBe (2)
            val main = TableSeedCatalog.seeds.first { it.tableName == "kx_work_order" }
            (main.role) shouldBe (TableRole.MAIN)
            (main.platform) shouldBe true
            (main.structure.columns.isEmpty()) shouldBe true

            val alarmSeed = TableSeedCatalog.seeds.first { it.tableName == WoFlowTables.ALARM }
            (alarmSeed.platform) shouldBe false
            TableValidator.validateStructure(alarmSeed.structure)
            (
                alarmSeed.structure.indexes
                    .map { it.indexName }
                    .toSet()
            ) shouldBe setOf("uk_alarm_business_key", "idx_alarm_time", "idx_alarm_device")

            val alignedNames =
                WoFlowTables
                    .alarmAligned()
                    .columns
                    .map { it.columnName }
                    .toSet()
            alarmSeed.structure.columns.forEach { old ->
                (alignedNames) shouldContain (old.columnName)
                // seed 既有列在档对齐形中保持原 nullability（演进白名单：可空性不可变更）
                (WoFlowTables.alarmAligned().columnOf(old.columnName)?.nullable) shouldBe (old.nullable)
            }
        }

        // ── 60100 一网统管告警（机器建单代表 / 先导族） ──

        /**
         * 首建方案（一网统管告警 60100）：live 无表 → 单条 CREATE_TABLE 全列；
         * 平台 id 列注入 + 事件编号可空（报文可缺位）+ 站点 ID 必填（档必填）；
         * 双唯一键内联（business_key 工单编号 + event_no 推送级幂等键）；渲染白名单外零动词。
         */
        test("60100告警族首建方案与DDL渲染") {
            val changes =
                StructureDiffer.diff(
                    WoFlowTables.ALARM,
                    null,
                    TableRole.MAIN,
                    WoFlowTables.alarmFirstBuild(),
                    LiveStructure(exists = false),
                )
            val create =
                (changes.filterIsInstance<SchemaPlanChange.CreateTable>().single())
                    .shouldBeInstanceOf<SchemaPlanChange.CreateTable>()
            (create.columns.size) shouldBe (WoFlowTables.alarmFirstBuild().columns.size)
            (create.indexes.size) shouldBe (WoFlowTables.alarmFirstBuild().indexes.size)
            // 非唯一索引拆为独立 CREATE INDEX（CREATE TABLE 只内联 unique 具名约束）——
            // 首建方案逐条可执行，避免「索引没建出来 → 执行后比对缺索引 → 整案回滚」
            (changes.filterIsInstance<SchemaPlanChange.CreateIndex>().size) shouldBe
                WoFlowTables.alarmFirstBuild().indexes.count { !it.unique }

            val ddl = DdlRenderer.render(create)
            (ddl.startsWith("CREATE TABLE \"${WoFlowTables.ALARM}\" (")) shouldBe true
            (ddl) shouldContain ("id bigint GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY")
            // 站点 ID 档面必填 → NOT NULL；事件编号报文可缺位 → 可空 + 唯一索引承载判重
            (ddl) shouldContain ("\"alarm_point_id\" varchar(64) NOT NULL")
            (ddl) shouldContain ("\"event_no\" varchar(64)")
            (ddl.contains("\"event_no\" varchar(64) NOT NULL")) shouldBe false
            (ddl) shouldContain ("UNIQUE (\"business_key\")")
            (ddl) shouldContain ("UNIQUE (\"event_no\")")
            (ddl.contains("DROP ")) shouldBe false
            (ddl.contains("RENAME ")) shouldBe false
            (DdlRenderer.renderRollback(create)) shouldBe ("DROP TABLE IF EXISTS \"${WoFlowTables.ALARM}\"")
        }

        /**
         * seed 基线演进到档对齐形（60100 字段全集补齐）：全可空增列 + 增索引，
         * 零类型变更零删改（演进白名单只增——编辑期校验空 issues + diff 全 ADD_COLUMN/CREATE_INDEX）；
         * 渲染逐条落白名单四形态，新增列渲染不带 NOT NULL（M04 不回填）。
         */
        test("60100告警族seed到档对齐演进全可空增列") {
            val seed = TableSeedCatalog.seeds.first { it.tableName == WoFlowTables.ALARM }.structure
            val aligned = WoFlowTables.alarmAligned()
            (StructureDiffer.validateEvolution(seed, aligned).isEmpty()) shouldBe true

            val changes = StructureDiffer.diff(WoFlowTables.ALARM, null, TableRole.MAIN, aligned, toLive(seed))
            val added = changes.filterIsInstance<SchemaPlanChange.AddColumn>()
            (added.size) shouldBe (aligned.columns.size - seed.columns.size)
            added.forEach { col ->
                withClue("演进新增列须可空：${col.column.columnName}") { (col.column.nullable) shouldBe true }
                // 增列 DDL 不得含 NOT NULL——在已过滤的增列集上无条件判（原 `if (change is AddColumn)` 守卫不过即静默不判）
                withClue(col.column.columnName) { (DdlRenderer.render(col).contains("NOT NULL")) shouldBe false }
            }
            val createdIndexes = changes.filterIsInstance<SchemaPlanChange.CreateIndex>()
            (createdIndexes.map { it.index.indexName }) shouldBe (listOf("uk_alarm_event_no", "idx_alarm_point_time"))
            (changes.none { it is SchemaPlanChange.AlterColumnType }) shouldBe true

            changes.forEach { change ->
                val ddl = DdlRenderer.render(change)
                withClue(ddl) {
                    (ddl.startsWith("ALTER TABLE \"${WoFlowTables.ALARM}\" ADD COLUMN ") || ddl.startsWith("CREATE ")) shouldBe
                        true
                }
            }
        }

        /**
         * 合并键不建全表唯一索引（00- F-2 两层键）：推送级 = 事件编号独立列唯一；
         * 合并层 = 站点+指标+未完结含状态因子，状态相关键不可入唯一索引——由运行态判重承载，
         * DDL 面仅落非唯一检索索引（同站点告警历史列表页查询）。
         */
        test("60100合并键不建全表唯一索引") {
            val aligned = WoFlowTables.alarmAligned()
            (
                aligned.indexes
                    .filter { it.unique }
                    .map { it.indexName }
                    .toSet()
            ) shouldBe setOf("uk_alarm_business_key", "uk_alarm_event_no")
            (aligned.indexes.none { it.columns == listOf("alarm_point_id", "alarm_indicator") && it.unique }) shouldBe true
            (aligned.indexOn("alarm_point_id")) shouldBe
                IndexDef("idx_alarm_point_time", unique = false, columns = listOf("alarm_point_id", "alarm_time"))
        }

        // ── 90100 集中器报警（计漏 / 轮询拉取） ──

        /**
         * 幂等键独立列演进（计漏 90100 集中器报警 + 全局口径 F-2：
         * 第三方报警记录 id 独立列、不埋明细 JSON）：v1 判重靠明细 JSON 内业务键（缺陷形态）→
         * v2 补 third_alarm_id 可空列 + 唯一索引；可空 + PG 多 NULL 语义恰兼容回填期，
         * 一步 NOT NULL 的新增列形态被演进白名单拒绝（新增列不回填默认值）。
         */
        test("90100集中器报警幂等键独立列演进") {
            val v1 = WoFlowTables.jljzV1()
            val v2 = WoFlowTables.jljzAligned()
            (StructureDiffer.validateEvolution(v1, v2).isEmpty()) shouldBe true

            val changes = StructureDiffer.diff(WoFlowTables.JLJZ, null, TableRole.MAIN, v2, toLive(v1))
            (changes.take(6).map { it.shouldBeInstanceOf<SchemaPlanChange.AddColumn>().column.columnName }) shouldBe
                listOf("third_alarm_id", "third_work_no", "third_status", "third_dispatch_time", "area_name", "ltd_name")

            val uk = (changes[6]).shouldBeInstanceOf<SchemaPlanChange.CreateIndex>()
            (uk.index.indexName) shouldBe ("uk_jljz_third_alarm_id")
            (uk.index.unique) shouldBe true

            // 渲染白名单 + 增列可空（幂等键列回填期不收 NOT NULL——NOT NULL 收紧不在白名单）
            changes.forEach { change ->
                val ddl = DdlRenderer.render(change)
                withClue(ddl) {
                    (
                        ddl.startsWith("ALTER TABLE \"${WoFlowTables.JLJZ}\" ADD COLUMN ") ||
                            ddl.startsWith("CREATE UNIQUE INDEX ")
                    ) shouldBe
                        true
                }
            }
            // 增列 DDL 不得含 NOT NULL——在已过滤的增列集上无条件判（原 `if (change is AddColumn)` 守卫不过即静默不判）
            changes
                .filterIsInstance<SchemaPlanChange.AddColumn>()
                .forEach { withClue(it.column.columnName) { (DdlRenderer.render(it).contains("NOT NULL")) shouldBe false } }

            // NOT NULL 新增列被演进白名单拒绝（42248）
            val notNullAdd =
                WoFlowTables.jljzAligned().copy(
                    columns = v2.columns.map { if (it.columnName == "third_alarm_id") it.copy(nullable = false) else it },
                )
            val issues = StructureDiffer.validateEvolution(v1, notNullAdd)
            (issues.any { it.second.contains("须可空") }) shouldBe true
        }

        // ── 20100 营帐抄表（系统 API / 外部单号对账键） ──

        /**
         * 外部单号无损放大（营帐业务 20100 + 全局口径 A-1：外部单号独立列作对账键
         * 与幂等键 F-2；对账键长度升级 = 白名单内唯一可走的既有列变更）：varchar(64)→varchar(128)
         * 生成 ALTER_COL_TYPE，渲染 / 回滚精确文本；收窄在编辑期与 diff 期双重拒绝（42248 防御臂）。
         */
        test("20100营帐族外部单号无损放大与收窄拒绝") {
            val widened = WoFlowTables.yingzhangWidened()
            val changes = StructureDiffer.diff(WoFlowTables.YZ, null, TableRole.MAIN, widened, toLive(WoFlowTables.yingzhang()))
            val alter = (changes.single()).shouldBeInstanceOf<SchemaPlanChange.AlterColumnType>()
            (alter.columnName) shouldBe ("external_order_no")
            (alter.from.length) shouldBe (64)
            (alter.to.length) shouldBe (128)
            (DdlRenderer.render(alter)) shouldBe
                "ALTER TABLE \"${WoFlowTables.YZ}\" ALTER COLUMN \"external_order_no\" TYPE varchar(128)"
            (DdlRenderer.renderRollback(alter)) shouldBe
                "ALTER TABLE \"${WoFlowTables.YZ}\" ALTER COLUMN \"external_order_no\" TYPE varchar(64)"

            val narrowed = WoFlowTables.yingzhangNarrowed()
            (StructureDiffer.validateEvolution(WoFlowTables.yingzhang(), narrowed).any { it.second.contains("非无损放大") }) shouldBe true
            val ex =
                shouldThrow<KortexException> {
                    StructureDiffer.diff(
                        WoFlowTables.YZ,
                        null,
                        TableRole.MAIN,
                        narrowed,
                        toLive(WoFlowTables.yingzhang()),
                    )
                }
            (ex.errorCode.code) shouldBe (42248)
            (ex.message!!) shouldContain ("非无损放大")
        }

        /**
         * 首建方案（20100）：明细 JSON 必填（档必填——首建 NOT NULL 合法，用户号/表号/抄见数/金额
         * 长尾仍归 detail，检索面字段独立成列）；外部单号可空 + 唯一索引承载幂等（PG 多 NULL 兼容人工建单缺位）。
         */
        test("20100营帐族首建方案") {
            val structure = WoFlowTables.yingzhang()
            TableValidator.validateStructure(structure)
            val changes = StructureDiffer.diff(WoFlowTables.YZ, null, TableRole.MAIN, structure, LiveStructure(exists = false))
            val create =
                (changes.filterIsInstance<SchemaPlanChange.CreateTable>().single())
                    .shouldBeInstanceOf<SchemaPlanChange.CreateTable>()
            val ddl = DdlRenderer.render(create)
            (ddl) shouldContain ("\"detail\" jsonb NOT NULL")
            (ddl) shouldContain ("\"external_order_no\" varchar(64)")
            (ddl) shouldContain ("UNIQUE (\"external_order_no\")")
            (ddl) shouldContain ("\"read_value\" decimal(20,6)")
        }

        // ── 10100 异常上报（人工建单代表） ──

        /**
         * 首建方案（异常上报 10100）：定位必填（无定位拒收——geo_point→jsonb）；
         * 问题码/业务类型必填；问题描述与自由 JSON 长尾归 text/jsonb；两段审核结果为系统推导列（环节非前端提交）。
         */
        test("10100异常上报族首建方案") {
            val structure = WoFlowTables.exceptionReport()
            TableValidator.validateStructure(structure)
            val changes = StructureDiffer.diff(WoFlowTables.EXC, null, TableRole.MAIN, structure, LiveStructure(exists = false))
            val create =
                (changes.filterIsInstance<SchemaPlanChange.CreateTable>().single())
                    .shouldBeInstanceOf<SchemaPlanChange.CreateTable>()
            val ddl = DdlRenderer.render(create)
            (ddl) shouldContain ("\"location\" jsonb NOT NULL")
            (ddl) shouldContain ("\"question_type\" varchar(16) NOT NULL")
            (ddl) shouldContain ("\"question_desc\" text")
            (ddl) shouldContain ("\"application_photo\" jsonb")
            (ddl.contains("DROP ")) shouldBe false
        }

        // ── JYHT 经营合同（合同审批迁移参考档） ──

        /**
         * 首建方案（经营合同 JYHT）：biz_code 合同编号确认节点才写入、草稿恒 NULL →
         * 列须可空；biz_name 草稿也必填 → NOT NULL；签订日期 date（经营总览按此归月）；
         * 合同金额族 decimal(18,2)；biz_code 不建全表唯一索引——档唯一性仅对有效记录成立
         * （白名单无部分唯一索引，全表唯一会令草稿/作废单占号冲突，判重归应用层确认节点）。
         */
        test("JYHT合同族首建方案") {
            val structure = WoFlowTables.contract()
            TableValidator.validateStructure(structure)
            val changes = StructureDiffer.diff(WoFlowTables.HT, null, TableRole.MAIN, structure, LiveStructure(exists = false))
            val create =
                (changes.filterIsInstance<SchemaPlanChange.CreateTable>().single())
                    .shouldBeInstanceOf<SchemaPlanChange.CreateTable>()
            val ddl = DdlRenderer.render(create)
            (ddl) shouldContain ("\"biz_code\" varchar(64)")
            (ddl.contains("\"biz_code\" varchar(64) NOT NULL")) shouldBe false
            (ddl) shouldContain ("\"biz_name\" varchar(200) NOT NULL")
            (ddl) shouldContain ("\"signed_at\" date")
            (ddl) shouldContain ("\"amount\" decimal(18,2)")
            // 唯一性仅对有效记录成立 → 无 biz_code 全表唯一索引（白名单无部分唯一索引，判重归应用层确认节点）；
            // 签订日期落非唯一检索索引——CREATE INDEX 为独立变更，不在 CREATE TABLE 文本内
            (create.indexes.none { it.columns.contains("biz_code") && it.unique }) shouldBe true
            (
                create.indexes.any {
                    it.indexName == "idx_contract_signed_at" && !it.unique && it.columns == listOf("signed_at")
                }
            ) shouldBe true

            (ddl.contains("UNIQUE (\"biz_code\")")) shouldBe false
        }

        // ── 原系统字段名转换防呆 ──

        /**
         * 字段名沿用原系统名作转换锚点：camelCase 直落列名（workOrderId）被标识符
         * 规则拒绝（42248）→ 转 snake_case 通过；缩写 desc 撞 PG 保留字被拒 → 改 desc_text 通过
         * （标识符校验防呆 + 渲染器双引号引用兜底双防线，M04 SqlKeywords 单一出处）。
         */
        test("原系统camelCase与保留字字段名转换防呆") {
            val camel =
                WoFlowTables.exceptionReport().copy(
                    columns = WoFlowTables.exceptionReport().columns + ColumnDef("workOrderId", PgColumnType.VARCHAR, length = 64),
                )
            val camelEx = shouldThrow<KortexException> { TableValidator.validateStructure(camel) }
            (camelEx.errorCode.code) shouldBe (42248)
            (camelEx.issues!!.first { it.field == "columnName" }.message) shouldContain ("snake_case")

            (TableValidator.isReservedWord("desc")) shouldBe true
            val reserved =
                WoFlowTables.exceptionReport().copy(
                    columns = WoFlowTables.exceptionReport().columns + ColumnDef("desc", PgColumnType.TEXT),
                )
            val reservedEx = shouldThrow<KortexException> { TableValidator.validateStructure(reserved) }
            (reservedEx.errorCode.code) shouldBe (42248)
            (reservedEx.issues!!.first { it.field == "columnName" }.message) shouldContain ("保留字")

            TableValidator.validateStructure(
                WoFlowTables.exceptionReport().copy(
                    columns =
                        WoFlowTables.exceptionReport().columns + ColumnDef("desc_text", PgColumnType.TEXT),
                ),
            )
            TableValidator.validateStructure(
                WoFlowTables.exceptionReport().copy(
                    columns =
                        WoFlowTables.exceptionReport().columns + ColumnDef("work_order_id", PgColumnType.VARCHAR, length = 64),
                ),
            )
        }

        // ── 业务字段 ↔ PG 列类型相容矩阵 ──

        /**
         * 业务字段绑定核对（CompatMatrix 封闭集——绑定编辑器与发布校验同源）：告警时间 datetime→timestamptz、
         * 定位 geo_point→jsonb（GeoJSON 不引 PostGIS）、照片 attachment→jsonb、金额 money→decimal、
         * 抄见数 decimal→decimal、签订日期 date→date、处置结果 enum→varchar、描述 text→text；
         * 越绑拒（date 入 datetime 列 / money 入 bigint / enum 入 jsonb）；封闭集外 dataType 空集兜底。
         */
        test("业务字段与列类型相容矩阵核对") {
            (CompatMatrix.isCompatible("datetime", PgColumnType.TIMESTAMPTZ)) shouldBe true
            (CompatMatrix.isCompatible("datetime", PgColumnType.DATE)) shouldBe false
            (CompatMatrix.isCompatible("geo_point", PgColumnType.JSONB)) shouldBe true
            (CompatMatrix.isCompatible("geo_point", PgColumnType.VARCHAR)) shouldBe false
            (CompatMatrix.isCompatible("attachment", PgColumnType.JSONB)) shouldBe true
            (CompatMatrix.isCompatible("attachment", PgColumnType.VARCHAR)) shouldBe false
            (CompatMatrix.isCompatible("money", PgColumnType.DECIMAL)) shouldBe true
            (CompatMatrix.isCompatible("money", PgColumnType.BIGINT)) shouldBe false
            (CompatMatrix.isCompatible("decimal", PgColumnType.DECIMAL)) shouldBe true
            (CompatMatrix.isCompatible("date", PgColumnType.DATE)) shouldBe true
            (CompatMatrix.isCompatible("enum", PgColumnType.VARCHAR)) shouldBe true
            (CompatMatrix.isCompatible("enum", PgColumnType.JSONB)) shouldBe false
            (CompatMatrix.isCompatible("text", PgColumnType.TEXT)) shouldBe true
            (CompatMatrix.allowedTypesOf("no_such_data_type").isEmpty()) shouldBe true
            listOf("string", "text", "integer", "decimal", "money", "boolean", "date", "datetime", "enum", "attachment", "geo_point")
                .forEach { dataType -> (CompatMatrix.entries.keys) shouldContain (dataType) }
        }

        // ── 语料幂等 ──

        /** 档对齐形重 diff 空变更集（方案生成幂等——NO_CHANGE 短路，重复生成不产增量方案） */
        test("语料全族重diff空变更集") {
            WoFlowTables.all().forEach { (table, structure) ->
                val live = toLive(structure)
                withClue(table) { (StructureDiffer.diff(table, null, TableRole.MAIN, structure, live).isEmpty()) shouldBe true }
            }
        }
    })

// ── 语料表（各业务族字段全集的 DDL 投影） ──

private fun toLive(structure: TableStructure): LiveStructure =
    LiveStructure(
        exists = true,
        columns =
            structure.columns.map {
                LiveColumn(it.columnName, it.columnType, it.length, it.precision, it.scale, it.nullable)
            },
        indexes = structure.indexes.map { LiveIndex(it.indexName, it.unique, it.columns) },
    )

/** 五族语料投影（KDoc 挂业务档锚点；列选取规则见类头注——检索/判重/时限面独立成列，长尾归快照） */
private object WoFlowTables {
    const val ALARM = "wo_alarm_record"
    const val JLJZ = "wo_concentrator_alarm"
    const val YZ = "wo_meter_reading_task"
    const val EXC = "wo_exception_report"
    const val HT = "ht_contract_jyht"

    /**
     * 60100 对齐形（一网统管告警建单字段 + 环节操作字段）：
     * seed 基线 8 列保留原 nullability（演进白名单：可空性不可变更），档新增 10 列一律可空
     * （事件编号报文可缺位——档取否，唯一索引承载推送级幂等）；原始报文快照 + 免工单时段
     * （回传告警平台 F-1 序 1）+ 处置结果词表（六值）全承载。
     */
    fun alarmAligned(): TableStructure =
        TableStructure(
            columns =
                listOf(
                    // seed 既有列保留 seed 注释逐字（演进白名单：注释不可变更——档补充口径写进新增列）
                    ColumnDef("business_key", PgColumnType.VARCHAR, length = 64, nullable = false, comment = "业务号"),
                    ColumnDef("alarm_source", PgColumnType.VARCHAR, length = 64, nullable = false, comment = "告警源系统"),
                    ColumnDef("alarm_level", PgColumnType.VARCHAR, length = 32, nullable = false, comment = "告警等级"),
                    ColumnDef("alarm_time", PgColumnType.TIMESTAMPTZ, nullable = false, comment = "告警时间"),
                    ColumnDef("device_no", PgColumnType.VARCHAR, length = 64, nullable = false, comment = "设备编号"),
                    ColumnDef("occur_count", PgColumnType.INT, nullable = true, comment = "风暴合并条数"),
                    ColumnDef("raw_payload", PgColumnType.JSONB, nullable = true, comment = "原始告警报文"),
                    ColumnDef("handled_at", PgColumnType.TIMESTAMPTZ, nullable = true, comment = "处置完成时间"),
                    // 档新增列（seed 演进臂）：注释承载档口径——可空 + 唯一索引承载推送级幂等（PG 多 NULL 兼容缺位）
                    ColumnDef("event_no", PgColumnType.VARCHAR, length = 64, nullable = true, comment = "事件编号（推送级幂等键——F-2 两层键之一）"),
                    ColumnDef("alarm_point_id", PgColumnType.VARCHAR, length = 64, nullable = true, comment = "报警站点 ID"),
                    ColumnDef("alarm_point", PgColumnType.VARCHAR, length = 128, nullable = true, comment = "报警站点名"),
                    ColumnDef("alarm_indicator", PgColumnType.VARCHAR, length = 128, nullable = true, comment = "报警指标（合并判定键成员）"),
                    ColumnDef("alarm_end_time", PgColumnType.TIMESTAMPTZ, nullable = true, comment = "告警结束时间"),
                    ColumnDef("alarm_type", PgColumnType.VARCHAR, length = 32, nullable = true, comment = "报警类型（部门归属）"),
                    ColumnDef("station_object", PgColumnType.VARCHAR, length = 32, nullable = true, comment = "站点对象 原水/制水/供水"),
                    ColumnDef("handle_result", PgColumnType.VARCHAR, length = 32, nullable = true, comment = "处置结果（六值词表）"),
                    ColumnDef("ignore_start_time", PgColumnType.TIMESTAMPTZ, nullable = true, comment = "免工单起（同步告警平台暂停告警——F-1 序 1）"),
                    ColumnDef("ignore_end_time", PgColumnType.TIMESTAMPTZ, nullable = true, comment = "免工单止"),
                ),
            indexes =
                listOf(
                    IndexDef("uk_alarm_business_key", unique = true, columns = listOf("business_key")),
                    IndexDef("idx_alarm_time", unique = false, columns = listOf("alarm_time")),
                    IndexDef("idx_alarm_device", unique = false, columns = listOf("device_no", "alarm_time")),
                    IndexDef("uk_alarm_event_no", unique = true, columns = listOf("event_no")),
                    IndexDef("idx_alarm_point_time", unique = false, columns = listOf("alarm_point_id", "alarm_time")),
                ),
        )

    /** 首建形态：站点 ID 为档面必填（推送入参必填）→ NOT NULL；事件编号仍可空（报文可缺位） */
    fun alarmFirstBuild(): TableStructure =
        WoFlowTables.alarmAligned().copy(
            columns =
                WoFlowTables.alarmAligned().columns.map {
                    if (it.columnName == "alarm_point_id") it.copy(nullable = false) else it
                },
        )

    /** 90100 v1（计漏集中器报警——缺陷形态：判重靠明细 JSON 内业务键，无独立幂等列）*/
    fun jljzV1(): TableStructure =
        TableStructure(
            columns =
                listOf(
                    ColumnDef("business_key", PgColumnType.VARCHAR, length = 64, nullable = false, comment = "工单编号（前缀 JLJZQ + 日期 + 6 位流水）"),
                    ColumnDef("alarm_snapshot", PgColumnType.JSONB, nullable = true, comment = "第三方报警对象快照（整块留存）"),
                ),
            indexes = listOf(IndexDef("uk_jljz_business_key", unique = true, columns = listOf("business_key"))),
        )

    /** 90100 档对齐形（建单字段）：第三方报警记录 id 独立列 + 唯一索引（F-2 幂等键，缺失不建单）*/
    fun jljzAligned(): TableStructure =
        WoFlowTables.jljzV1().copy(
            columns =
                WoFlowTables.jljzV1().columns +
                    listOf(
                        ColumnDef(
                            "third_alarm_id",
                            PgColumnType.VARCHAR,
                            length = 64,
                            nullable = true,
                            comment = "第三方报警记录 id（建单幂等键，独立列不埋明细——F-2）",
                        ),
                        ColumnDef(
                            "third_work_no",
                            PgColumnType.VARCHAR,
                            length = 64,
                            nullable = true,
                            comment = "第三方工单号（仅对账，不作本系统编号——A-1）",
                        ),
                        ColumnDef("third_status", PgColumnType.VARCHAR, length = 32, nullable = true, comment = "第三方报警状态（映射源）"),
                        ColumnDef(
                            "third_dispatch_time",
                            PgColumnType.TIMESTAMPTZ,
                            nullable = true,
                            comment = "第三方派单时间（截止 = 本时间 + 72h——D-1）",
                        ),
                        ColumnDef("area_name", PgColumnType.VARCHAR, length = 128, nullable = true, comment = "区域名（部门反查源）"),
                        ColumnDef("ltd_name", PgColumnType.VARCHAR, length = 128, nullable = true, comment = "公司名（部门反查源）"),
                    ),
            indexes =
                WoFlowTables.jljzV1().indexes +
                    IndexDef("uk_jljz_third_alarm_id", unique = true, columns = listOf("third_alarm_id")),
        )

    /** 20100 抄表任务（营帐业务）：外部单号独立列（对账键 + 幂等键——A-1/F-2）*/
    fun yingzhang(): TableStructure =
        TableStructure(
            columns =
                listOf(
                    ColumnDef("business_key", PgColumnType.VARCHAR, length = 64, nullable = false, comment = "工单编号（中心取号——A-1）"),
                    ColumnDef(
                        "external_order_no",
                        PgColumnType.VARCHAR,
                        length = 64,
                        nullable = true,
                        comment = "外部任务单号（营帐侧对账键 + 幂等键——F-2）",
                    ),
                    ColumnDef("wo_sub_type", PgColumnType.VARCHAR, length = 32, nullable = true, comment = "子类型 20301/20302/20401/20402"),
                    ColumnDef("user_no", PgColumnType.VARCHAR, length = 64, nullable = true, comment = "用户号（检索面）"),
                    ColumnDef("meter_no", PgColumnType.VARCHAR, length = 64, nullable = true, comment = "表号（检索面）"),
                    ColumnDef("read_value", PgColumnType.DECIMAL, precision = 20, scale = 6, nullable = true, comment = "抄见数"),
                    ColumnDef("amount", PgColumnType.DECIMAL, precision = 18, scale = 2, nullable = true, comment = "金额"),
                    ColumnDef("photos", PgColumnType.JSONB, nullable = true, comment = "现场照片（attachment→jsonb）"),
                    ColumnDef("detail", PgColumnType.JSONB, nullable = false, comment = "工单详情（键无约定的原文镜像）"),
                ),
            indexes =
                listOf(
                    IndexDef("uk_meter_reading_business_key", unique = true, columns = listOf("business_key")),
                    IndexDef("uk_meter_reading_external_order", unique = true, columns = listOf("external_order_no")),
                ),
        )

    /** 对账键长度升级形态（无损放大白名单内唯一可走的既有列变更） */
    fun yingzhangWidened(): TableStructure =
        WoFlowTables.yingzhang().copy(
            columns =
                WoFlowTables.yingzhang().columns.map {
                    if (it.columnName == "external_order_no") it.copy(length = 128) else it
                },
        )

    /** 收窄形态（白名单外——编辑期与 diff 期双重拒绝的语料负例） */
    fun yingzhangNarrowed(): TableStructure =
        WoFlowTables.yingzhang().copy(
            columns =
                WoFlowTables.yingzhang().columns.map {
                    if (it.columnName == "external_order_no") it.copy(length = 32) else it
                },
        )

    /** 10100 异常上报：人工建单代表，定位必填（无定位拒收）*/
    fun exceptionReport(): TableStructure =
        TableStructure(
            columns =
                listOf(
                    ColumnDef("business_key", PgColumnType.VARCHAR, length = 64, nullable = false, comment = "工单编号（中心取号——A-1）"),
                    ColumnDef("biz_type", PgColumnType.VARCHAR, length = 32, nullable = false, comment = "业务类型（10100–11000 十码）"),
                    ColumnDef("question_type", PgColumnType.VARCHAR, length = 16, nullable = false, comment = "问题类型（5 位问题码，长度不足拒收）"),
                    ColumnDef("question_desc", PgColumnType.TEXT, nullable = true, comment = "问题描述"),
                    ColumnDef("question_address", PgColumnType.VARCHAR, length = 256, nullable = true, comment = "问题地址"),
                    ColumnDef("location", PgColumnType.JSONB, nullable = false, comment = "定位（含经纬度或坐标串——无定位拒收；geo_point→jsonb）"),
                    ColumnDef("application_photo", PgColumnType.JSONB, nullable = true, comment = "申请照片（attachment→jsonb）"),
                    ColumnDef(
                        "commit_review_result",
                        PgColumnType.VARCHAR,
                        length = 32,
                        nullable = true,
                        comment = "上报审核结果（系统推导——环节非前端提交）",
                    ),
                    ColumnDef("handle_review_result", PgColumnType.VARCHAR, length = 32, nullable = true, comment = "处理审核结果（系统推导）"),
                    ColumnDef("report_extra", PgColumnType.JSONB, nullable = true, comment = "上报附加信息（含户号 clientId）"),
                    ColumnDef("question_detail", PgColumnType.JSONB, nullable = true, comment = "问题详情（自由 JSON 透传）"),
                ),
            indexes = listOf(IndexDef("idx_exception_biz_question", unique = false, columns = listOf("biz_type", "question_type"))),
        )

    /** JYHT 经营合同列清单：迁移参考形投影 */
    fun contract(): TableStructure =
        TableStructure(
            columns =
                listOf(
                    ColumnDef(
                        "biz_code",
                        PgColumnType.VARCHAR,
                        length = 64,
                        nullable = true,
                        comment = "合同编号（HSKJ-JYHT-yyyy-nnn，确认节点才写入——草稿恒 NULL）",
                    ),
                    ColumnDef("biz_name", PgColumnType.VARCHAR, length = 200, nullable = false, comment = "合同名称（草稿也必填）"),
                    ColumnDef("contract_kind", PgColumnType.VARCHAR, length = 16, nullable = false, comment = "合同种类（本流程固定 OPERATION）"),
                    ColumnDef("proj_type", PgColumnType.VARCHAR, length = 32, nullable = true, comment = "项目类型（字典 PROJ_TYPE）"),
                    ColumnDef("department_id", PgColumnType.BIGINT, nullable = true, comment = "归属部门"),
                    ColumnDef("department_name", PgColumnType.VARCHAR, length = 32, nullable = true, comment = "部门名（冗余，总览回写兜底）"),
                    ColumnDef("amount", PgColumnType.DECIMAL, precision = 18, scale = 2, nullable = true, comment = "合同金额"),
                    ColumnDef("after_tax_amount", PgColumnType.DECIMAL, precision = 18, scale = 2, nullable = true, comment = "税后金额"),
                    ColumnDef("quality_guarantee", PgColumnType.DECIMAL, precision = 18, scale = 2, nullable = true, comment = "质保金"),
                    ColumnDef("tax_note", PgColumnType.VARCHAR, length = 500, nullable = true, comment = "税率说明"),
                    ColumnDef("counterparty_name", PgColumnType.VARCHAR, length = 200, nullable = true, comment = "对方单位"),
                    ColumnDef("contact_name", PgColumnType.VARCHAR, length = 100, nullable = true, comment = "对方联系人"),
                    ColumnDef("contact_phone", PgColumnType.VARCHAR, length = 20, nullable = true, comment = "对方联系电话"),
                    ColumnDef("content", PgColumnType.TEXT, nullable = true, comment = "合同主要内容"),
                    ColumnDef("signed_at", PgColumnType.DATE, nullable = true, comment = "签订日期（经营总览按此归月）"),
                ),
            indexes = listOf(IndexDef("idx_contract_signed_at", unique = false, columns = listOf("signed_at"))),
        )

    /** 全族语料（首建口径；演进口径的告警族用 [alarmAligned]、集中器族用 [jljzAligned] 显式取） */
    fun all(): Map<String, TableStructure> =
        linkedMapOf(
            ALARM to alarmFirstBuild(),
            JLJZ to jljzAligned(),
            YZ to yingzhang(),
            EXC to exceptionReport(),
            HT to contract(),
        )
}
