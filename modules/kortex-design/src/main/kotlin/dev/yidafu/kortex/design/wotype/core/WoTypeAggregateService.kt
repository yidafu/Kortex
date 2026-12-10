package dev.yidafu.kortex.design.wotype.core

import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.design.modeling.form.core.FormErrorCodes
import dev.yidafu.kortex.design.modeling.form.domain.repository.FormDefRepository
import dev.yidafu.kortex.design.wotype.domain.repository.WoTypeRepository
import dev.yidafu.kortex.design.wotype.domain.table.WoTypeRow
import dev.yidafu.kortex.design.wotype.domain.table.WoTypeStatus
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

/*
 * 工单类型聚合查询服务（M03 数据 / M11 聚合契约——/wo-types/tree·children·{code}/form）：
 * enabled 树 = 节点及祖先全启用（停用祖先子树整体不可见）；bound form = R10 表单单值绑定
 * （kx_form_def.wo_type_code UQ → 至多一条，未绑定为 null 形态）。
 */

/** 聚合树节点（children 嵌套；scope=full 含停用节点） */
data class WoTypeNodeDto(
    val typeCode: String,
    val name: String,
    val level: Int,
    val parentCode: String,
    val sortNo: Int,
    val enabled: Boolean,
    val prefix: String?,
    val children: List<WoTypeNodeDto>,
)

/** 绑定表单（R10 单值——至多一条；未绑定 null） */
data class WoTypeBoundFormDto(
    val formKey: String,
    val formName: String,
    val status: String,
)

@Service
class WoTypeAggregateService(
    private val repository: WoTypeRepository,
    private val adminService: WoTypeAdminService,
    private val formDefRepository: FormDefRepository,
) {
    /** 聚合树（scope=enabled / full） */
    @Transactional(readOnly = true)
    fun metaTree(scope: String): List<WoTypeNodeDto> {
        val rows =
            when (scope) {
                "full" -> adminService.tree("FULL", null, null)
                else -> adminService.tree("ENABLED", null, null)
            }
        return buildForest(rows)
    }

    /** 按父级懒加载（父不存在 = 空清单） */
    @Transactional(readOnly = true)
    fun children(parentCode: String): List<WoTypeNodeDto> = adminService.tree("LAZY", parentCode, null).map { it.toNode(emptyList()) }

    /** R10 绑定表单（单值；类型不存在 40422、未绑定 null） */
    @Transactional(readOnly = true)
    fun boundForm(typeCode: String): WoTypeBoundFormDto? {
        repository.findByCode(typeCode)
            ?: throw KortexException(FormErrorCodes.WOTYPE_NOT_FOUND, "工单类型不存在：$typeCode")
        return formDefRepository.findByWoTypeCode(typeCode)?.let { form ->
            WoTypeBoundFormDto(formKey = form.formKey, formName = form.name, status = form.status.name)
        }
    }

    // ------------------------------------------------------------------ 内部

    private fun buildForest(rows: List<WoTypeRow>): List<WoTypeNodeDto> {
        val byParent = rows.groupBy { it.parentCode }

        fun nodeOf(row: WoTypeRow): WoTypeNodeDto = row.toNode(byParent[row.typeCode].orEmpty().map { nodeOf(it) })
        return rows.filter { it.parentCode.isBlank() }.map { nodeOf(it) }
    }

    private fun WoTypeRow.toNode(children: List<WoTypeNodeDto>): WoTypeNodeDto =
        WoTypeNodeDto(
            typeCode = typeCode,
            name = name,
            level = level,
            parentCode = parentCode,
            sortNo = sortNo,
            enabled = status == WoTypeStatus.ENABLED,
            prefix = prefix,
            children = children,
        )
}
