package dev.yidafu.kortex.design.modeling.form.core.flowform

import dev.yidafu.kortex.common.api.ErrorCodes
import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.design.modeling.form.core.LayoutBlocks
import dev.yidafu.kortex.design.modeling.form.core.snapshot.SnapshotBlock
import dev.yidafu.kortex.design.modeling.form.domain.table.FormTableGroupRow
import dev.yidafu.kortex.design.modeling.form.domain.table.TableGroupRole
import dev.yidafu.kortex.design.modeling.table.domain.table.TableRegistryRow

/*
 * 由列生成块计划器（R15 §4.1 生成规则的纯函数面——R15-2 B 交付）：
 * 输入 = 表组草稿行 + 注册中心现状 + 既有字段键集 + 控件解析函数；输出 = 块目录 + 字段行 + 绑定行计划。
 * 幂等语义 = 既有字段键（含废弃行——uk 含废弃）全数让位：计划只补新键，已存在键不重复生成。
 *
 * 生成规则（§4.1 表）：MAIN → basic 块（平台字段 + MAIN 非系统列）；每个 SUB → sub_<tableName> 块
 * （容器字段 + 子表非系统列，块形态 TABLE 默认由 table-editor 默认组件承载）；MANAGED/ASSOC 不生成；
 * 系统列不自动生成字段行（默认隐藏可补入——裁定①/§2.2）。
 * 键冲突消解（§4.3）：fieldKey 默认 = 列名，冲突时回退 <表名>_<列名>（平台字段回退 wo_<键>），
 * 仍冲突时数字后 suffix 递增——跨表同名 / 与平台字段同名 / 与既有行同名三源统一收敛。
 */

/** 计划字段行（FormSaveCmd 同构子集——生成面只产默认属性，11 卡精修走既有字段保存面） */
data class PlannedField(
    val fieldKey: String,
    val parentFieldKey: String?,
    val label: String,
    val dataType: String,
    val widget: String,
    val readonly: Boolean,
    val sortNo: Int,
    val groupName: String?,
)

/** 计划绑定行（fieldKey → 来源列） */
data class PlannedBinding(
    val fieldKey: String,
    val tableName: String,
    val columnName: String,
)

/** 生成计划（块目录 + 字段行 + 绑定行三件——generator 一次落库） */
data class BlockGenerationPlan(
    val blocks: List<SnapshotBlock>,
    val fields: List<PlannedField>,
    val bindings: List<PlannedBinding>,
)

/** 计划输入（group 已过保存校验——MAIN 恰 1；registries = 表名 → 注册行投影；既有键含废弃行） */
data class BlockPlanInput(
    val group: List<FormTableGroupRow>,
    val registries: Map<String, TableRegistryRow>,
    val existingFieldKeys: Set<String>,
    /** 既有绑定来源集（"表名.列名"——同源字段已存在 = 幂等跳过不重复生成，裁定①/§4.1 去重语义） */
    val existingSources: Set<String> = emptySet(),
    val widgetOf: (String) -> String,
)

object BlockPlanner {
    /** 生成计划（纯函数；块数超上限 42201——LayoutBlocks.MAX_BLOCKS 同源守卫） */
    fun plan(input: BlockPlanInput): BlockGenerationPlan {
        val main = input.group.firstOrNull { it.role == TableGroupRole.MAIN }
        val subs = input.group.filter { it.role == TableGroupRole.SUB }.sortedBy { it.sortNo }
        val taken = input.existingFieldKeys.toMutableSet()
        val blocks = mutableListOf<SnapshotBlock>()
        val fields = mutableListOf<PlannedField>()
        val bindings = mutableListOf<PlannedBinding>()
        var sortNo = 0

        if (main != null) {
            blocks += SnapshotBlock(BASIC_BLOCK_KEY, "基本信息", main.sortNo)
            for (pf in PLATFORM_FIELDS) {
                if (sourceKey(ORDER_TABLE, pf.columnName) in input.existingSources) continue // 同源幂等跳过
                val key = reserve(pf.fieldKey, "wo_${pf.fieldKey}", taken)
                fields +=
                    PlannedField(
                        fieldKey = key,
                        parentFieldKey = null,
                        label = pf.label,
                        dataType = pf.dataType,
                        widget = input.widgetOf(pf.dataType),
                        readonly = pf.readonly,
                        sortNo = sortNo++,
                        groupName = BASIC_BLOCK_KEY,
                    )
                bindings += PlannedBinding(key, ORDER_TABLE, pf.columnName)
            }
            sortNo = appendColumnFields(input, main.tableName, BASIC_BLOCK_KEY, taken, fields, bindings, sortNo)
        }
        for (sub in subs) {
            val blockKey = "$SUB_BLOCK_PREFIX${sub.tableName}"
            blocks += SnapshotBlock(blockKey, sub.displayName ?: sub.tableName, sub.sortNo)
            val containerKey = reserve(sub.tableName, "$blockKey", taken)
            fields +=
                PlannedField(
                    fieldKey = containerKey,
                    parentFieldKey = null,
                    label = sub.displayName ?: sub.tableName,
                    dataType = "subtable",
                    widget = input.widgetOf("subtable"),
                    readonly = false,
                    sortNo = sortNo++,
                    groupName = blockKey,
                )
            sortNo = appendColumnFields(input, sub.tableName, blockKey, taken, fields, bindings, sortNo, containerKey)
        }
        if (blocks.size > LayoutBlocks.MAX_BLOCKS) {
            throw KortexException(
                ErrorCodes.VALIDATION_FAILED,
                "生成块数超上限（${blocks.size} > ${LayoutBlocks.MAX_BLOCKS}）——请精简表组子表数量",
            )
        }
        return BlockGenerationPlan(blocks, fields, bindings)
    }

    /** 列 → 字段行追加（非系统列；label = 列 comment 缺省列名；dataType 由相容矩阵反向映射），返回下一 sortNo */
    @Suppress("LongParameterList") // 内部累加器签名 = 纯函数面参数平铺（收参数对象只加解包噪音——仓签名同款口径）
    private fun appendColumnFields(
        input: BlockPlanInput,
        tableName: String,
        groupName: String,
        taken: MutableSet<String>,
        fields: MutableList<PlannedField>,
        bindings: MutableList<PlannedBinding>,
        sortNo: Int,
        parentFieldKey: String? = null,
    ): Int {
        val entry = input.registries[tableName] ?: return sortNo // 悬空引用防御臂——保存校验已拦 40423，此处静默跳过
        var next = sortNo
        for (column in entry.structureDef.columns) {
            if (column.columnName in TABLE_SYSTEM_COLUMNS) continue
            if (sourceKey(tableName, column.columnName) in input.existingSources) continue // 同源幂等跳过
            val key = reserve(column.columnName, "${tableName}_${column.columnName}", taken)
            val dataType = ColumnDataTypeMap.dataTypeOf(column.columnType)
            fields +=
                PlannedField(
                    fieldKey = key,
                    parentFieldKey = parentFieldKey,
                    label = column.comment ?: column.columnName,
                    dataType = dataType,
                    widget = input.widgetOf(dataType),
                    readonly = false,
                    sortNo = next++,
                    groupName = groupName,
                )
            bindings += PlannedBinding(key, tableName, column.columnName)
        }
        return next
    }

    /** 键让位：首选键空闲即取；冲突回退 fallback；仍冲突数字后缀递增（确定性收敛，可单测穷举） */
    private fun reserve(
        preferred: String,
        fallback: String,
        taken: MutableSet<String>,
    ): String {
        if (taken.add(preferred)) return preferred
        var candidate = fallback
        var n = 2
        while (!taken.add(candidate)) {
            candidate = "${fallback}_$n"
            n++
        }
        return candidate
    }

    /** 绑定来源键（表名.列名——同源去重投影基元） */
    private fun sourceKey(
        tableName: String,
        columnName: String,
    ): String = "$tableName.$columnName"
}
