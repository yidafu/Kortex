package dev.yidafu.kortex.runtime.formdata.core.query

import dev.yidafu.kortex.common.api.ErrorCodes
import dev.yidafu.kortex.common.api.FieldIssue
import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.runtime.api.FormSnapshotApi
import dev.yidafu.kortex.runtime.api.PublishedSnapshot
import dev.yidafu.kortex.runtime.formdata.infra.gateway.DataQueryGateway
import dev.yidafu.kortex.runtime.formdata.infra.gateway.MemberTableSchema
import dev.yidafu.kortex.runtime.formdata.infra.gateway.RowData
import dev.yidafu.kortex.runtime.formdata.infra.gateway.RowQueryPlan
import dev.yidafu.kortex.runtime.formdata.infra.gateway.TableGroupSchemaLoader
import dev.yidafu.kortex.workforce.api.OrgQueryApi
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

/*
 * 数据查询编排（工单工作台读面核心设计 §2-6 / §2-9 行查询管线 / §2-11-⑨⑩——resolveCtx 三判据 +
 * 列集拼装 + 熔断族前置 + Gateway 直调）：列集权威 = 发布快照绑定清单 ∩ 字段现态（R6 单源）+
 * 总表 JOIN 维度列 + ASSOC/MANAGED 快照列；行级参与视角三路下推（SYSTEM/机器主体不限）；
 * 模糊扫描 200k / 精确 COUNT 1M 深翻页顶替 + 首页恒精确。
 */

/** 行查询参数（web 层 DataRowsQueryRequest + page/size 同构 core 载体） */
data class DataRowQuery(
    val conditions: List<RowCondition>,
    val sorts: List<RowSort>,
    val deptCode: String?,
    val page: Int = 1,
    val size: Int = 20,
)

/** 列元数据 core 载体（wire DataSchemaColumn 投影源；label = i18n 键 dataQuery.fixed.*——BE 不内嵌中文） */
data class SchemaColumnData(
    val columnName: String,
    val fieldKey: String?,
    val label: String?,
    val dataType: String,
    val pgType: String?,
    val queryable: Boolean,
    val sortable: Boolean,
    val dictKey: String?,
)

/** 表 schema core 载体（wire DataSchema 投影源） */
data class DataSchemaData(
    val tableName: String,
    val tableType: String,
    val level: Int,
    val parentTable: String?,
    val formKey: String,
    val schemaVersion: Int,
    val columns: List<SchemaColumnData>,
)

/** 行页 core 载体（wire DataRowsPage 投影源；totalPages = size ≤0 恒 null 回潮①口径） */
data class RowsData(
    val rows: List<RowData>,
    val total: Long,
    val page: Int,
    val size: Int,
    val totalPages: Int?,
)

/** 行查询解析上下文（resolveCtx 三判据产物） */
private data class TableCtx(
    val snapshot: PublishedSnapshot,
    val member: MemberTableSchema,
    val tableType: String,
    val parentTable: String?,
    val level: Int,
)

@Service
class DataQueryService(
    private val snapshotApi: FormSnapshotApi,
    private val schemaLoader: TableGroupSchemaLoader,
    private val gateway: DataQueryGateway,
    @Autowired(required = false) private val orgQueryApi: OrgQueryApi? = null,
) {
    companion object {
        /** 平台表禁查前缀（kx_ 系统表族——resolveCtx 判据③；R6 后「未关联表单」= 平台表口径保留） */
        const val PLATFORM_TABLE_PREFIX = "kx_"

        /** 不可条件 dataType 家族（§1-2——ATTACHMENT/GEO_POINT/SUBTABLE 复合族仅展示） */
        private val NON_QUERYABLE =
            setOf("attachment", "geo_point", "geopoint", "subtable", "ext_json")

        /** JOIN 维度列伪类型（wo_ 别名 → 矩阵判定用物理类型——§2-11-⑨ 伪类型映射承接） */
        private val JOINED_COLUMN_TYPES =
            mapOf(
                "wo_business_key" to "character varying",
                "wo_doc_status" to "character varying",
                "wo_priority" to "character varying",
                "wo_deadline_at" to "timestamp with time zone",
                "wo_started_at" to "timestamp with time zone",
                "wo_started_by" to "character varying",
                "wo_handler_actor" to "character varying",
            )

        private val JOINED_LABELS =
            mapOf(
                "wo_business_key" to "dataQuery.fixed.businessKey",
                "wo_doc_status" to "dataQuery.fixed.docStatus",
                "wo_priority" to "dataQuery.fixed.priority",
                "wo_deadline_at" to "dataQuery.fixed.deadlineAt",
                "wo_started_at" to "dataQuery.fixed.startedAt",
                "wo_started_by" to "dataQuery.fixed.startedBy",
                "wo_handler_actor" to "dataQuery.fixed.handlerActor",
            )

        private val JOINED_DATA_TYPES =
            mapOf(
                "wo_business_key" to "string",
                "wo_doc_status" to "enum",
                "wo_priority" to "enum",
                "wo_deadline_at" to "datetime",
                "wo_started_at" to "datetime",
                "wo_started_by" to "string",
                "wo_handler_actor" to "string",
            )
    }

    // ------------------------------------------------------------ schema 面

    @Transactional(readOnly = true)
    fun schema(tableName: String): DataSchemaData {
        val ctx = resolveCtx(tableName)
        val columns = mutableListOf<SchemaColumnData>()
        bindingColumns(ctx).forEach { columns.add(it) }
        if (ctx.member.hasBusinessKeyColumn) {
            columns.add(
                SchemaColumnData("business_key", null, "dataQuery.fixed.businessKey", "string", "character varying", true, true, null),
            )
        }
        if (ctx.tableType == "SUB" && ctx.member.columnTypes.containsKey("row_no")) {
            columns.add(
                SchemaColumnData("row_no", null, "dataQuery.fixed.rowNo", "integer", "integer", true, true, null),
            )
        }
        if (ctx.member.hasBusinessKeyColumn) {
            DataQueryGateway.ORDER_JOINED_COLUMNS.forEach { (alias, _, _) ->
                columns.add(
                    SchemaColumnData(
                        columnName = alias,
                        fieldKey = null,
                        label = JOINED_LABELS[alias],
                        dataType = JOINED_DATA_TYPES.getValue(alias),
                        pgType = JOINED_COLUMN_TYPES.getValue(alias),
                        queryable = true,
                        sortable = true,
                        dictKey = null,
                    ),
                )
            }
        }
        return DataSchemaData(
            tableName = tableName,
            tableType = ctx.tableType,
            level = ctx.level,
            parentTable = ctx.parentTable,
            formKey = ctx.snapshot.formKey,
            schemaVersion = ctx.snapshot.version,
            columns = columns,
        )
    }

    // ------------------------------------------------------------ rows 面

    @Transactional(readOnly = true)
    fun rows(
        tableName: String,
        q: DataRowQuery,
        actor: String,
    ): RowsData {
        val ctx = resolveCtx(tableName)
        val viewer = participantViewer(actor)
        if (viewer != null && !ctx.member.hasBusinessKeyColumn) {
            // 无总表挂接边表 = 明确报错不放开（B4 裁定——参与视角无法自证即拒）
            throw KortexException(
                ErrorCodes.VALIDATION_FAILED,
                "表 $tableName 无 business_key 挂接边——行级参与视角不可用",
                listOf(FieldIssue("tableName", "无挂接边表")),
            )
        }
        val effectiveTypes = ctx.member.columnTypes + JOINED_COLUMN_TYPES
        DataQueryGuards.requireWellFormed(q.conditions, effectiveTypes)
        requireSortsWellFormed(ctx, q.sorts)
        val deptCodes = expandDept(q.deptCode)
        if (q.deptCode != null && deptCodes.isEmpty()) {
            return emptyPage(q) // 子树为空 = 恒空集不退化全表
        }
        val estimate = gateway.estimateRows(tableName)
        val fuzzy = q.conditions.any { DataQueryGuards.isFuzzy(it.op) }
        if (estimate != null && estimate > DataQueryLimits.FUZZY_SCAN_ROW_LIMIT && fuzzy) {
            throw KortexException(
                ErrorCodes.VALIDATION_FAILED,
                "模糊扫描熔断：估算 $estimate 行 > ${DataQueryLimits.FUZZY_SCAN_ROW_LIMIT}",
                listOf(FieldIssue("conditions", "模糊扫描熔断")),
            )
        }
        val page = q.page.coerceAtLeast(1)
        val plan =
            RowQueryPlan(
                tableName = tableName,
                tableType = ctx.tableType,
                parentTable = ctx.parentTable,
                columnTypes = ctx.member.columnTypes,
                hasBusinessKeyColumn = ctx.member.hasBusinessKeyColumn,
                hasRowNoColumn = ctx.member.columnTypes.containsKey("row_no"),
                projectionColumns = projectionColumnsOf(ctx),
                conditions = q.conditions,
                sorts = q.sorts,
                viewer = viewer,
                deptCodes = deptCodes,
                page = page,
                size = q.size,
            )
        // 精确 COUNT 1M：估算超限且深翻页 total 用估算顶替；首页恒精确（:2031-2042 显式近似位）
        val estimateSubstitution =
            estimate != null && estimate > DataQueryLimits.EXACT_COUNT_ROW_LIMIT && page > 1
        val total = if (estimateSubstitution) requireNotNull(estimate) else gateway.countRows(plan)
        val size = q.size
        val rowList =
            if (size <= 0) {
                emptyList() // size ≤0 = 分页关断（LIMIT 0；totalPages 恒 null——回潮①口径）
            } else {
                gateway.pageRows(plan)
            }
        return RowsData(
            rows = rowList,
            total = total,
            page = page,
            size = size,
            totalPages = if (size <= 0) null else ceilDiv(total, size.toLong()).toInt(),
        )
    }

    // ------------------------------------------------------------ resolveCtx 与视角

    /**
     * 表解析三判据（§2-6-1——登记 / 归档 / 平台表禁查 = 404 族）：平台表前缀直拒；表未登记 /
     * 已归档 / 未关联发布快照归并「快照反查 null」一闸（snapshotForTable 端口缺省 null——app 桥接挂账）。
     */
    private fun resolveCtx(tableName: String): TableCtx {
        if (tableName.startsWith(PLATFORM_TABLE_PREFIX)) {
            throw KortexException(ErrorCodes.NOT_FOUND, "平台表禁查：$tableName")
        }
        val snapshot =
            snapshotApi.snapshotForTable(tableName)
                ?: throw KortexException(ErrorCodes.NOT_FOUND, "表未登记或未关联发布快照：$tableName")
        val group = schemaLoader.load(snapshot)
        val member =
            group.memberOf(tableName)
                ?: throw KortexException(ErrorCodes.NOT_FOUND, "表不在发布快照绑定表组内：$tableName")
        val container =
            group.subtableOf.entries
                .firstOrNull { it.value == tableName }
                ?.key
        val tableType =
            when {
                !member.hasBusinessKeyColumn -> "MANAGED"

                // 裸表（无边成员表——无单据维度列，§2-6-2 FROM 裸表分支）
                tableName in group.mainTables -> "MAIN"

                container != null -> "SUB"

                else -> "ASSOC"
            }
        val parentTable = if (tableType == "SUB") group.mainTables.firstOrNull() else null
        return TableCtx(snapshot, member, tableType, parentTable, if (tableType == "SUB") 2 else 1)
    }

    /** 行级参与视角（§2-6-2——SYSTEM/机器主体 sys:* 不限；其余按 actor 三路下推；ADMIN 角色闸挂账） */
    internal fun participantViewer(actor: String): String? = if (actor == "SYSTEM" || actor.startsWith("sys:")) null else actor

    /** deptCode 子树展开（OrgQueryApi.listSubtree；>2000 = 42201 拒不静默截断——与列表面同一闸值） */
    internal fun expandDept(deptCode: String?): List<String> {
        if (deptCode == null) return emptyList()
        val port = orgQueryApi ?: return emptyList()
        val subtree = runCatching { port.listSubtree(deptCode) }.getOrNull() ?: return emptyList()
        val codes = subtree.map { it.orgKey }.distinct()
        if (codes.size > DataQueryLimits.MAX_DEPT_FILTER) {
            throw KortexException(
                ErrorCodes.VALIDATION_FAILED,
                "部门子树展开集超限：${codes.size} > ${DataQueryLimits.MAX_DEPT_FILTER}",
                listOf(FieldIssue("deptCode", "子树展开超限")),
            )
        }
        return codes
    }

    // ------------------------------------------------------------ 列集拼装（§2-11-⑨）

    /** 映射列（发布快照绑定清单 ∩ 字段现态——R6 单源；可排序列与可条件列按物理类型判定） */
    private fun bindingColumns(ctx: TableCtx): List<SchemaColumnData> {
        val bindingByField = ctx.snapshot.bindings.associateBy { it.fieldKey }
        val fieldByKey = ctx.snapshot.fields.associateBy { it.fieldKey }
        return ctx.snapshot.bindings
            .filter { it.tableName == ctx.member.table && fieldByKey.containsKey(it.fieldKey) }
            .mapNotNull { binding ->
                val field = fieldByKey.getValue(binding.fieldKey)
                val pgType = ctx.member.columnTypes[binding.columnName] ?: return@mapNotNull null
                SchemaColumnData(
                    columnName = binding.columnName,
                    fieldKey = field.fieldKey,
                    label = field.label,
                    dataType = field.dataType,
                    pgType = pgType,
                    queryable = field.dataType.lowercase() !in NON_QUERYABLE,
                    sortable = true, // ORDER BY 能力位（PG 任意列可排序——序关系条件能力由算子矩阵另闸，不混此位）
                    dictKey = field.dictKey,
                )
            }.sortedBy { bindingByField[it.fieldKey]?.columnName ?: it.columnName }
    }

    private fun projectionColumnsOf(ctx: TableCtx): List<String> {
        val cols = mutableListOf<String>()
        ctx.snapshot.bindings
            .filter { it.tableName == ctx.member.table }
            .forEach { if (ctx.member.columnTypes.containsKey(it.columnName) && it.columnName !in cols) cols.add(it.columnName) }
        if (ctx.member.hasBusinessKeyColumn && "business_key" !in cols) cols.add("business_key")
        return cols
    }

    private fun requireSortsWellFormed(
        ctx: TableCtx,
        sorts: List<RowSort>,
    ) {
        val whitelist = ctx.member.columnTypes.keys + (if (ctx.member.hasBusinessKeyColumn) DataQueryGateway.JOINED_ALIASES else emptySet())
        sorts.forEach { s ->
            if (s.field !in whitelist) {
                throw KortexException(
                    ErrorCodes.VALIDATION_FAILED,
                    "排序列越白名单：${s.field}",
                    listOf(FieldIssue(s.field, "白名单外列")),
                )
            }
        }
    }

    private fun emptyPage(q: DataRowQuery) = RowsData(emptyList(), 0, q.page.coerceAtLeast(1), q.size, null)

    private fun ceilDiv(
        total: Long,
        size: Long,
    ): Long = (total + size - 1) / size
}
