package dev.yidafu.kortex.design.dict.core

import dev.yidafu.kortex.common.api.ErrorCodes
import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.design.dict.domain.repository.DictItemRepository
import dev.yidafu.kortex.design.dict.domain.repository.DictTypeRepository
import dev.yidafu.kortex.design.dict.domain.table.DictItemRow
import dev.yidafu.kortex.design.dict.domain.table.DictStatus
import dev.yidafu.kortex.design.dict.domain.table.DictStructure
import dev.yidafu.kortex.design.dict.domain.table.DictTypeRow
import kotlinx.serialization.json.JsonElement
import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

/*
 * 字典聚合查询服务（M03 数据 / M11 聚合契约——design.yaml /dicts* 三查 + 批量第四查）：
 * 停用类型仍可查询（历史数据按码解析依赖）；tree 模式嵌套 children；children 按父级懒加载。
 */

/** 聚合节点（tree 模式 children 非空；flat/children 模式恒 null） */
data class DictItemNodeDto(
    val code: String,
    val label: String,
    val parentCode: String,
    val enabled: Boolean,
    val ext: JsonElement?,
    val children: List<DictItemNodeDto>?,
)

/** 四查法之四载荷 */
data class DictBatchQueryCmd(
    val dictKeys: List<String>,
    val includeDisabled: Boolean,
)

@Service
class DictQueryService(
    private val adminService: DictAdminService,
    private val typeRepository: DictTypeRepository,
    private val itemRepository: DictItemRepository,
    @Value("\${kortex.design.dict.max-depth:4}") private val maxDepth: Int,
) {
    /** 字典元数据（停用仍可查——历史数据按码解析依赖） */
    @Transactional(readOnly = true)
    fun meta(dictKey: String): Pair<DictTypeRow, Int> = adminService.getType(dictKey) to maxDepth

    /** 三查法：flat 平铺 / tree 嵌套 / children 按父级（FLAT 字典 children 退化为 parent 过滤） */
    @Transactional(readOnly = true)
    fun items(
        dictKey: String,
        mode: String,
        parentCode: String?,
        includeDisabled: Boolean,
    ): List<DictItemNodeDto> {
        val type = adminService.getType(dictKey)
        val rows = adminService.listItems(dictKey, includeDisabled)
        return when (mode) {
            "flat" -> {
                rows.map { it.toNode(null) }
            }

            "tree" -> {
                buildForest(rows)
            }

            "children" -> {
                // null 拒；空串 = FLAT 根哨兵合法
                if (parentCode == null) throw KortexException(ErrorCodes.VALIDATION_FAILED, "mode=children 必填 parentCode")
                if (type.structure == DictStructure.FLAT) {
                    rows.filter { it.parentCode == parentCode }.map { it.toNode(null) }
                } else {
                    val subtree = collectSubtree(parentCode, rows)
                    buildForest(rows.filter { it.itemCode in subtree })
                }
            }

            else -> {
                throw KortexException(ErrorCodes.VALIDATION_FAILED, "mode 取值非法：$mode")
            }
        }
    }

    /** 批量第四查：未知 dictKey 不报错、键值为空数组（渲染包预取契约）。
     * 仓直读不经服务嵌套代理——未知键 404 异常会把共享事务标记 rollback-only（runCatching
     * 吞不掉代理层标记），本事务内直查规避。 */
    @Transactional(readOnly = true)
    fun batch(cmd: DictBatchQueryCmd): Map<String, List<DictItemNodeDto>> =
        cmd.dictKeys
            .distinct()
            .associateWith { key ->
                if (typeRepository.findByKey(key) == null) {
                    emptyList()
                } else {
                    itemRepository.listItems(key, cmd.includeDisabled).map { it.toNode(null) }
                }
            }

    // ------------------------------------------------------------------ 内部

    private fun buildForest(rows: List<DictItemRow>): List<DictItemNodeDto> {
        val childrenBy = rows.filter { it.parentCode.isNotBlank() }.groupBy { it.parentCode }

        fun nodeOf(row: DictItemRow): DictItemNodeDto = row.toNode(childrenBy[row.itemCode].orEmpty().map { nodeOf(it) })
        return rows.filter { it.parentCode.isBlank() }.map { nodeOf(it) }
    }

    private fun collectSubtree(
        root: String,
        rows: List<DictItemRow>,
    ): Set<String> {
        val childrenBy = rows.filter { it.parentCode.isNotBlank() }.groupBy { it.parentCode }
        val subtree = mutableSetOf(root)

        fun visit(code: String) {
            childrenBy[code].orEmpty().forEach { child ->
                subtree += child.itemCode // 树数据单父——无重复访问，免守卫
                visit(child.itemCode)
            }
        }
        visit(root)
        return subtree
    }

    private fun DictItemRow.toNode(children: List<DictItemNodeDto>?): DictItemNodeDto =
        DictItemNodeDto(
            code = itemCode,
            label = label,
            parentCode = parentCode,
            enabled = status == DictStatus.ENABLED,
            ext = extJson,
            children = children,
        )
}
