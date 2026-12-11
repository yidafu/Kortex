package dev.yidafu.kortex.design.wotype.core

import dev.yidafu.kortex.common.api.ErrorCode
import dev.yidafu.kortex.common.api.ErrorCodes
import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.design.wotype.domain.repository.WoTypeRepository
import dev.yidafu.kortex.design.wotype.domain.table.WoTypeRow
import dev.yidafu.kortex.design.wotype.domain.table.WoTypeSource
import dev.yidafu.kortex.design.wotype.domain.table.WoTypeStatus
import java.time.OffsetDateTime
import java.time.ZoneOffset
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.update
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

/*
 * 工单类型管理服务（F-M03-12-01 行为对齐）：
 * AABBCC 编码 42234 / 二三级前缀必填 42235 / 唯一（码·前缀·同父同名）42236；
 * 编码与前缀创建后不可改（更新面不含）；停用级联子树不可新发起（isLaunchable 祖先链判定）；
 * 无 BUILTIN seed（R10）——source 列承载资产来源筛选。
 */

object WoTypeErrorCodes {
    /** AABBCC 编码形态不符（段值 01–99） */
    val WOTYPE_CODE_INVALID = ErrorCode(42234, "WOTYPE_CODE_INVALID")

    /** 二/三级前缀必填（一级禁配） */
    val WOTYPE_PREFIX_REQUIRED = ErrorCode(42235, "WOTYPE_PREFIX_REQUIRED")

    /** 唯一性族：type_code / prefix / 同父同名（DB UQ 竞态面同码收口） */
    val WOTYPE_DUPLICATE = ErrorCode(42236, "WOTYPE_DUPLICATE")

    /** 工单类型节点不存在（模块化设计 §4.1：错误码随子域归位——原寄放在 form `FormErrorCodes`，码值不变） */
    val WOTYPE_NOT_FOUND = ErrorCode(40428, "WOTYPE_NOT_FOUND")
}

/** 类型创建载荷 */
data class WoTypeCreateCmd(
    val typeCode: String,
    val name: String,
    val parentCode: String?,
    val prefix: String?,
    val sortNo: Int?,
)

/** 类型编辑载荷（name/sortNo——编码与前缀不可改） */
data class WoTypeUpdateCmd(
    val name: String?,
    val sortNo: Int?,
    val expectedVersion: Long,
)

@Service
class WoTypeAdminService(
    private val repository: WoTypeRepository,
) {
    @Transactional
    fun create(
        cmd: WoTypeCreateCmd,
        actor: String,
    ): WoTypeRow {
        val level = validateCode(cmd)
        validatePrefix(level, cmd)
        validateUniqueness(cmd)
        validateParentExists(level, cmd)
        repository.insert(
            WoTypeRepository.WoTypeInsert(
                typeCode = cmd.typeCode,
                name = cmd.name,
                level = level,
                parentCode = if (level == 1) "" else WoTypeCodes.parentOf(cmd.typeCode),
                sortNo = cmd.sortNo ?: 0,
                prefix = cmd.prefix,
                actor = actor,
                now = OffsetDateTime.now(ZoneOffset.UTC),
            ),
        )
        return requireNode(cmd.typeCode) // 读回失败 = 40428 既有覆盖臂
    }

    @Transactional
    fun update(
        typeCode: String,
        cmd: WoTypeUpdateCmd,
        actor: String,
    ): WoTypeRow {
        requireNode(typeCode)
        val ok =
            repository.update(
                WoTypeRepository.WoTypeEdit(typeCode, cmd.name, cmd.sortNo, cmd.expectedVersion, actor, OffsetDateTime.now(ZoneOffset.UTC)),
            )
        if (!ok) throw KortexException(ErrorCodes.VERSION_CONFLICT, "工单类型版本冲突：$typeCode")
        return requireNode(typeCode)
    }

    /** 停用/启用（无物理删除；停用级联子树不可新发起——isLaunchable 祖先链消费） */
    @Transactional
    fun changeStatus(
        typeCode: String,
        target: WoTypeStatus,
        expectedVersion: Long,
        actor: String,
    ): WoTypeRow {
        requireNode(typeCode)
        val ok = repository.updateStatus(typeCode, target, expectedVersion, actor, OffsetDateTime.now(ZoneOffset.UTC))
        if (!ok) throw KortexException(ErrorCodes.VERSION_CONFLICT, "工单类型版本冲突：$typeCode")
        return requireNode(typeCode)
    }

    /** 类型树清单（ENABLED 启用树 / FULL 全量 / LAZY 按父级懒加载；source 资产来源筛选） */
    @Transactional(readOnly = true)
    fun tree(
        mode: String,
        parentCode: String?,
        source: WoTypeSource?,
    ): List<WoTypeRow> {
        val rows = repository.listAll(source)
        return when (mode) {
            "FULL" -> {
                rows.sortedWith(compareBy({ it.level }, { it.sortNo }, { it.typeCode }))
            }

            "LAZY" -> {
                parentCode?.let { parent ->
                    rows.filter { it.parentCode == parent }.sortedWith(compareBy({ it.sortNo }, { it.typeCode }))
                } ?: rows.filter { it.level == 1 }.sortedWith(compareBy({ it.sortNo }, { it.typeCode }))
            }

            else -> { // ENABLED：节点及祖先全启用（停用祖先子树整体不可见）
                val enabled = rows.filter { it.status == WoTypeStatus.ENABLED }
                val byCode = enabled.associateBy { it.typeCode }
                enabled
                    .filter { row -> ancestryAllPresent(row, byCode) }
                    .sortedWith(compareBy({ it.level }, { it.sortNo }, { it.typeCode }))
            }
        }
    }

    @Transactional(readOnly = true)
    fun get(typeCode: String): WoTypeRow = requireNode(typeCode)

    // ------------------------------------------------------------------ 内部

    private fun validateCode(cmd: WoTypeCreateCmd): Int {
        val level =
            WoTypeCodes.levelOf(cmd.typeCode)
                ?: throw KortexException(WoTypeErrorCodes.WOTYPE_CODE_INVALID, "AABBCC 编码形态不符：${cmd.typeCode}")
        cmd.parentCode
            ?.takeIf { it.isNotBlank() }
            ?.let { declared ->
                if (declared != WoTypeCodes.parentOf(cmd.typeCode)) {
                    throw KortexException(WoTypeErrorCodes.WOTYPE_CODE_INVALID, "parentCode 与编码路径不符：$declared")
                }
            }
        return level
    }

    /** 前缀规则：一级禁配 / 二三级必填（42235） */
    private fun validatePrefix(
        level: Int,
        cmd: WoTypeCreateCmd,
    ) {
        if (level == 1 && cmd.prefix != null) {
            throw KortexException(WoTypeErrorCodes.WOTYPE_PREFIX_REQUIRED, "一级分类容器禁配前缀")
        }
        if (level >= 2 && cmd.prefix.isNullOrBlank()) {
            throw KortexException(WoTypeErrorCodes.WOTYPE_PREFIX_REQUIRED, "二/三级前缀必填")
        }
    }

    /** 唯一性：type_code / prefix / 同父同名（42236） */
    private fun validateUniqueness(cmd: WoTypeCreateCmd) {
        if (repository.findByCode(cmd.typeCode) != null) {
            throw KortexException(WoTypeErrorCodes.WOTYPE_DUPLICATE, "type_code 已存在：${cmd.typeCode}")
        }
        cmd.prefix?.let { prefix ->
            if (repository.findByPrefix(prefix) != null) {
                throw KortexException(WoTypeErrorCodes.WOTYPE_DUPLICATE, "前缀已占用：$prefix")
            }
        }
        if (repository.findByParentAndName(WoTypeCodes.parentOf(cmd.typeCode), cmd.name) != null) {
            throw KortexException(WoTypeErrorCodes.WOTYPE_DUPLICATE, "同父同名已存在：${cmd.name}")
        }
    }

    /** 父级存在性（二/三级）：父行缺失 = 42234 派生面（编码路径悬空） */
    private fun validateParentExists(
        level: Int,
        cmd: WoTypeCreateCmd,
    ) {
        if (level >= 2) {
            val parentCode = WoTypeCodes.parentOf(cmd.typeCode)
            repository.findByCode(parentCode)
                ?: throw KortexException(WoTypeErrorCodes.WOTYPE_CODE_INVALID, "父级节点不存在（路径悬空）：$parentCode")
        }
    }

    private fun requireNode(typeCode: String): WoTypeRow =
        repository.findByCode(typeCode)
            ?: throw KortexException(WoTypeErrorCodes.WOTYPE_NOT_FOUND, "工单类型不存在：$typeCode")

    /** 祖先链全启用且全在启用集内（编码即路径——至多两跳） */
    private fun ancestryAllPresent(
        row: WoTypeRow,
        enabledByCode: Map<String, WoTypeRow>,
    ): Boolean {
        var code = WoTypeCodes.parentOf(row.typeCode)
        while (code.isNotBlank()) {
            if (code !in enabledByCode) return false
            code = WoTypeCodes.parentOf(code)
        }
        return true
    }
}
