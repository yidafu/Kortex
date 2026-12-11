package dev.yidafu.kortex.design.dict.core

import dev.yidafu.kortex.common.api.ErrorCodes
import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.design.dict.domain.repository.DictItemRepository
import dev.yidafu.kortex.design.dict.domain.repository.DictTypeRepository
import dev.yidafu.kortex.design.dict.domain.table.DictItemRow
import dev.yidafu.kortex.design.dict.domain.table.DictStatus
import dev.yidafu.kortex.design.dict.domain.table.DictStructure
import dev.yidafu.kortex.design.dict.domain.table.DictTypeRow
import java.time.OffsetDateTime
import java.time.ZoneOffset
import kotlinx.serialization.json.JsonElement
import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

/*
 * 字典管理服务（DictService 行为对齐）：
 * 树维护全内存判定（整字典加载，项数量级小）：FLAT 拒 parent 42231 / 防环 42232 / 超深 42233；
 * dict_key/structure/item_code/parent_code 创建后不可改（42230 structure 面）；
 * 无物理删除（启停制）；停用返回引用清单提示不阻断（kx_form_field.dict_key 聚合）。
 */

/** 类型创建载荷 */
data class DictTypeCreateCmd(
    val dictKey: String,
    val name: String,
    val structure: DictStructure,
    val description: String?,
)

/** 类型编辑载荷（structure 传值且与现值不同 → 42230） */
data class DictTypeUpdateCmd(
    val name: String?,
    val description: String?,
    val structure: DictStructure?,
    val expectedVersion: Long,
)

/** 项创建载荷 */
data class DictItemCreateCmd(
    val itemCode: String,
    val label: String,
    val parentCode: String?,
    val sortNo: Int?,
    val extJson: JsonElement?,
)

/** 项编辑载荷（label/sortNo/status/extJson 传值才覆写） */
data class DictItemUpdateCmd(
    val label: String?,
    val sortNo: Int?,
    val status: DictStatus?,
    val extJson: JsonElement?,
    val expectedVersion: Long,
)

@Service
class DictAdminService(
    private val typeRepository: DictTypeRepository,
    private val itemRepository: DictItemRepository,
    private val referenceProbe: DictReferenceProbe,
    @Value("\${kortex.design.dict.max-depth:4}") private val maxDepth: Int,
) {
    // ------------------------------------------------------------------ 类型

    @Transactional
    fun createType(
        cmd: DictTypeCreateCmd,
        actor: String,
    ): DictTypeRow {
        if (!DICT_KEY_REGEX.matches(cmd.dictKey)) {
            throw KortexException(DictErrorCodes.DICT_PARENT_MISMATCH, "dict_key 形态不符（kebab-case）：${cmd.dictKey}")
        }
        if (typeRepository.findByKey(cmd.dictKey) != null) {
            throw KortexException(ErrorCodes.STATE_CONFLICT, "dict_key 已存在：${cmd.dictKey}")
        }
        val now = OffsetDateTime.now(ZoneOffset.UTC)
        typeRepository.insert(
            dictKey = cmd.dictKey,
            name = cmd.name,
            description = cmd.description,
            structure = cmd.structure,
            actor = actor,
            now = now,
        )
        return requireType(cmd.dictKey)
    }

    @Transactional
    fun updateType(
        dictKey: String,
        cmd: DictTypeUpdateCmd,
        actor: String,
    ): DictTypeRow {
        val existing = requireType(dictKey)
        if (cmd.structure != null && cmd.structure != existing.structure) {
            throw KortexException(DictErrorCodes.DICT_STRUCTURE_IMMUTABLE, "structure 创建后不可改（42230）")
        }
        val ok =
            typeRepository.updateMeta(dictKey, cmd.name, cmd.description, cmd.expectedVersion, actor, OffsetDateTime.now(ZoneOffset.UTC))
        if (!ok) throw KortexException(ErrorCodes.VERSION_CONFLICT, "字典类型版本冲突：$dictKey")
        return requireType(dictKey)
    }

    /** 停用返回引用清单提示不阻断（F-M03-11-01） */
    @Transactional
    fun changeTypeStatus(
        dictKey: String,
        target: DictStatus,
        expectedVersion: Long,
        actor: String,
    ): Pair<DictTypeRow, List<Pair<String, String>>> {
        val ok = typeRepository.updateStatus(dictKey, target, expectedVersion, actor, OffsetDateTime.now(ZoneOffset.UTC))
        if (!ok) throw KortexException(ErrorCodes.VERSION_CONFLICT, "字典类型版本冲突：$dictKey")
        return requireType(dictKey) to (if (target == DictStatus.DISABLED) referenceProbe.referencesOfDict(dictKey) else emptyList())
    }

    @Transactional(readOnly = true)
    fun getType(dictKey: String): DictTypeRow = requireType(dictKey)

    @Transactional(readOnly = true)
    fun listTypes(
        page: Int,
        size: Int,
        status: DictStatus?,
        structure: DictStructure?,
        keyword: String?,
    ): Pair<List<DictTypeRow>, Long> {
        val clampedPage = page.coerceAtLeast(1)
        val clampedSize = size.coerceIn(1, 200)
        return typeRepository.list(clampedPage, clampedSize, status, structure, keyword)
    }

    // ------------------------------------------------------------------ 项

    @Transactional
    fun createItem(
        dictKey: String,
        cmd: DictItemCreateCmd,
        actor: String,
    ): DictItemRow {
        val type = requireType(dictKey)
        val parentCode = normalizeParent(type.structure, cmd.parentCode)
        val items = itemRepository.listItems(dictKey, includeDisabled = true)
        validateParentShape(parentCode, items)
        validateDepth(type, parentCode, items, addedDepth = 1)
        if (items.any { it.itemCode == cmd.itemCode }) {
            throw KortexException(ErrorCodes.STATE_CONFLICT, "item_code 已存在：${cmd.itemCode}")
        }
        itemRepository.insert(
            dictKey = dictKey,
            itemCode = cmd.itemCode,
            label = cmd.label,
            parentCode = parentCode,
            sortNo = cmd.sortNo ?: 0,
            extJson = cmd.extJson,
            actor = actor,
            now = OffsetDateTime.now(ZoneOffset.UTC),
        )
        return requireItem(dictKey, cmd.itemCode)
    }

    @Transactional
    fun updateItem(
        dictKey: String,
        itemCode: String,
        cmd: DictItemUpdateCmd,
        actor: String,
    ): DictItemRow {
        requireType(dictKey)
        val existing = requireItem(dictKey, itemCode)
        val ok =
            itemRepository.update(
                id = existing.id,
                label = cmd.label,
                sortNo = cmd.sortNo,
                status = cmd.status,
                extJson = cmd.extJson,
                expectedVersion = cmd.expectedVersion,
                actor = actor,
                now = OffsetDateTime.now(ZoneOffset.UTC),
            )
        if (!ok) throw KortexException(ErrorCodes.VERSION_CONFLICT, "字典项版本冲突：$dictKey/$itemCode")
        return requireItem(dictKey, itemCode)
    }

    /** 子树重挂（防环 42232 + 超深 42233 + FLAT 拒绝 42231） */
    @Transactional
    fun moveItem(
        dictKey: String,
        itemCode: String,
        newParentCode: String,
        expectedVersion: Long,
        actor: String,
    ): DictItemRow {
        val type = requireType(dictKey)
        val existing = requireItem(dictKey, itemCode)
        val items = itemRepository.listItems(dictKey, includeDisabled = true)
        val parentCode = normalizeParent(type.structure, newParentCode)
        validateParentShape(parentCode, items)
        if (parentCode.isNotBlank() && parentCode == itemCode) {
            throw KortexException(DictErrorCodes.DICT_MOVE_CYCLE, "不可自挂：$itemCode")
        }
        // 防环：新父链上出现自身 = 成环（父链表驱动——树数据单父无重复访问）
        val parentOfCode = items.associate { it.itemCode to it.parentCode }
        if (parentChainContains(parentOfCode, parentCode, itemCode)) {
            throw KortexException(DictErrorCodes.DICT_MOVE_CYCLE, "移动成环：$itemCode → $newParentCode")
        }
        // 超深：新父深度 + 自身子树最大深度 ≤ maxDepth
        val subtreeDepth = subtreeMaxDepth(itemCode, items)
        validateDepth(type, parentCode, items, addedDepth = subtreeDepth)
        val ok = itemRepository.move(existing.id, parentCode, expectedVersion, actor, OffsetDateTime.now(ZoneOffset.UTC))
        if (!ok) throw KortexException(ErrorCodes.VERSION_CONFLICT, "字典项版本冲突：$dictKey/$itemCode")
        return requireItem(dictKey, itemCode)
    }

    @Transactional(readOnly = true)
    fun listItems(
        dictKey: String,
        includeDisabled: Boolean,
    ): List<DictItemRow> {
        requireType(dictKey)
        return itemRepository.listItems(dictKey, includeDisabled)
    }

    // ------------------------------------------------------------------ 内部

    private fun requireType(dictKey: String): DictTypeRow =
        typeRepository.findByKey(dictKey) ?: throw KortexException(DictErrorCodes.DICT_TYPE_NOT_FOUND, "字典类型不存在：$dictKey")

    private fun requireItem(
        dictKey: String,
        itemCode: String,
    ): DictItemRow =
        itemRepository.findItem(dictKey, itemCode)
            ?: throw KortexException(DictErrorCodes.DICT_ITEM_NOT_FOUND, "字典项不存在：$dictKey/$itemCode")

    private fun normalizeParent(
        structure: DictStructure,
        parentCode: String?,
    ): String =
        when {
            structure == DictStructure.FLAT && !parentCode.isNullOrBlank() -> {
                throw KortexException(DictErrorCodes.DICT_PARENT_MISMATCH, "FLAT 字典不可挂父级（42231）：$parentCode")
            }

            else -> {
                parentCode.orEmpty()
            }
        }

    private fun validateParentShape(
        parentCode: String,
        items: List<DictItemRow>,
    ) {
        if (parentCode.isNotBlank() && items.none { it.itemCode == parentCode }) {
            throw KortexException(DictErrorCodes.DICT_PARENT_MISMATCH, "父项不存在（42231）：$parentCode")
        }
    }

    /** addedDepth = 挂载子树自身深度（新增项 = 1；移动 = 子树最大深度） */
    private fun validateDepth(
        type: DictTypeRow,
        parentCode: String,
        items: List<DictItemRow>,
        addedDepth: Int,
    ) {
        if (type.structure != DictStructure.TREE) return
        val depth = parentChainDepth(items.associate { it.itemCode to it.parentCode }, parentCode)
        if (depth + addedDepth > maxDepth) {
            throw KortexException(DictErrorCodes.DICT_DEPTH_EXCEEDED, "树深超上限（$maxDepth）：$parentCode")
        }
    }

    private fun subtreeMaxDepth(
        rootCode: String,
        items: List<DictItemRow>,
    ): Int {
        val childrenBy = items.filter { it.parentCode.isNotBlank() }.groupBy { it.parentCode }
        var max = 1

        fun walk(
            code: String,
            depth: Int,
        ) {
            if (depth > max) max = depth
            childrenBy[code]?.forEach { walk(it.itemCode, depth + 1) }
        }
        walk(rootCode, 1)
        return max
    }

    companion object {
        /** dict_key 形态：kebab-case（原仓 DictService 口径） */
        val DICT_KEY_REGEX = Regex("^[a-z][a-z0-9]*(-[a-z0-9]+)*$")

        /** 父链深算（悬空码经缺省空串止链——防御位；单测直驱双臂） */
        internal fun parentChainDepth(
            parentOfCode: Map<String, String>,
            start: String,
        ): Int {
            val withDefault = parentOfCode.withDefault { "" }
            var depth = 0
            var cursor = start
            while (cursor.isNotBlank()) {
                depth++
                cursor = withDefault.getValue(cursor)
            }
            return depth
        }

        /** 父链包含判定（防环——悬空码止链同上） */
        internal fun parentChainContains(
            parentOfCode: Map<String, String>,
            start: String,
            target: String,
        ): Boolean {
            val withDefault = parentOfCode.withDefault { "" }
            var cursor = start
            while (cursor.isNotBlank()) {
                if (cursor == target) return true
                cursor = withDefault.getValue(cursor)
            }
            return false
        }
    }
}

/**
 * 字典引用探针（kx_form_field.dict_key → (formKey, fieldKey) 清单）。
 * 接口在消费方（dict）声明，实现在提供方（form 侧 `FormDictReferenceAdapter`）——dict ↛ form 反向 import
 * 归零的唯一缝（模块化设计 §4.1 / `DesignSubdomainDependencyTest`）。
 */
interface DictReferenceProbe {
    fun referencesOfDict(dictKey: String): List<Pair<String, String>>
}
