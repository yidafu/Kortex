package dev.yidafu.kortex.design.modeling.form.core.flowform

import dev.yidafu.kortex.design.api.model.PgColumnType
import dev.yidafu.kortex.design.modeling.table.core.CompatMatrix

/*
 * 平台默认字段词表（R15-b §2.2 + 2026-11-14 用户裁定①——平台字段绑 kx_work_order 白名单列，
 * 不在业务表重复建列；basic 块自动带平台字段 + MAIN 非系统列，业务表只承载系统列 + 业务列）。
 *
 * 白名单列集 = R11 §4.9.1 主表基本信息列在 kx_work_order（V4 迁移）的实际在场子集：
 * 附件（attachments）「如有」——主表无此列，一期词表不含（列由平台迁移通道扩列后随本表增补）。
 * 管控列（status/handler/pool/时刻列等）禁绑 = 白名单封闭集的反向语义（Check17 唯一判据 =
 * ORDER 根绑定列 ∈ 白名单），不另立管控列黑名单双源。
 */

/** ORDER 根表名（表单域 §4.9.1——工单主表为平台资产，不进表组、不可建模器编辑） */
const val ORDER_TABLE = "kx_work_order"

/** 平台字段绑定的 ORDER 白名单列（封闭集——Check17 唯一判据；业务字段绑 ORDER 非白名单列同拦；private = 唯一出入口 isOrderWhitelisted） */
private val ORDER_WHITELIST_COLUMNS: Set<String> =
    setOf("title", "description", "priority", "deadline_at", "started_by", "dept_code")

fun isOrderWhitelisted(columnName: String): Boolean = columnName in ORDER_WHITELIST_COLUMNS

/** 平台默认字段定义（fieldKey 默认 = 来源列名；控件 = dataType 默认组件经 WidgetRegistryService 解析） */
data class PlatformFieldDef(
    val fieldKey: String,
    val label: String,
    val columnName: String,
    val dataType: String,
    val readonly: Boolean,
)

/** basic 块平台字段族（§2.2 表逐行——申请人/部门只读人员/组织；优先级 = enum 走 select 下拉） */
val PLATFORM_FIELDS: List<PlatformFieldDef> =
    listOf(
        PlatformFieldDef("title", "标题", "title", "string", false),
        PlatformFieldDef("description", "描述", "description", "text", false),
        PlatformFieldDef("priority", "优先级", "priority", "enum", false),
        PlatformFieldDef("deadline_at", "截止时间", "deadline_at", "datetime", false),
        PlatformFieldDef("started_by", "申请人", "started_by", "person", true),
        PlatformFieldDef("dept_code", "申请部门", "dept_code", "org", true),
    )

/** 系统列集（§2.2 新建表自动带——块生成默认隐藏可补入 = 不自动生成字段行，手动加入时默认隐藏） */
val TABLE_SYSTEM_COLUMNS: Set<String> =
    setOf("id", "business_key", "sort_no", "created_at", "created_by", "updated_at", "updated_by", "version_no")

/** MAIN 表基本块键（生成规则 §4.1——basic 块标题「基本信息」） */
const val BASIC_BLOCK_KEY = "basic"

/** 子表块键前缀（生成规则 §4.1——sub_<tableName>，标题 = 表显示名） */
const val SUB_BLOCK_PREFIX = "sub_"

/**
 * 列类型 → dataType 反向映射（相容矩阵唯一出处 = modeling.table CompatMatrix——声明序首匹配：
 * 遍历矩阵条目，首个允许该列类型的 dataType 即默认映射；VARCHAR→string / TEXT→text / BIGINT→integer /
 * TIMESTAMPTZ→datetime / JSONB→enum_multi 等由矩阵声明序确定，本文件零手写映射表）。
 */
object ColumnDataTypeMap {
    private val byColumnType: Map<PgColumnType, String> =
        buildMap {
            for ((dataType, types) in CompatMatrix.entries) {
                for (type in types) {
                    putIfAbsent(type, dataType)
                }
            }
        }

    /** 列类型默认 dataType（矩阵覆盖 11 值调色板全集——缺项 = 建模侧编程错误，fail-fast） */
    fun dataTypeOf(columnType: PgColumnType): String = byColumnType.getValue(columnType)
}
