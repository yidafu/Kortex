package dev.yidafu.kortex.design.wotype.core

import dev.yidafu.kortex.design.wotype.domain.repository.WoTypeRepository
import dev.yidafu.kortex.design.wotype.domain.table.WoTypeRow
import dev.yidafu.kortex.design.wotype.domain.table.WoTypeStatus
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

/*
 * 工单类型查询服务（A2 最小面 = WoTypeQueryPort 供给方；管理面 CRUD 随 C1）：
 * isLaunchable 组合谓词 = 节点存在 ∧ 限二/三级 ∧ 节点及祖先启用 ∧ 有 prefix（四条件逐项排除）。
 * 祖先链按 parentOf 前缀派生（编码即路径，链长 ≤2 收敛于一级——存储 parent_code 不参与判定，
 * 脏数据无环风险）。
 */

@Service
class WoTypeQueryService(
    private val repo: WoTypeRepository,
) {
    @Transactional(readOnly = true)
    fun get(typeCode: String): WoTypeRow? = repo.findByCode(typeCode)

    @Transactional(readOnly = true)
    fun isLaunchable(typeCode: String): Boolean {
        val node = repo.findByCode(typeCode) ?: return false
        return node.level >= 2 && node.prefix != null && ancestryEnabled(typeCode)
    }

    /** 节点及祖先启用（发布校验 #4 语义——prefix 独立于 #3 判定，不并入本谓词） */
    @Transactional(readOnly = true)
    fun ancestryEnabled(typeCode: String): Boolean {
        var node = repo.findByCode(typeCode) ?: return false
        var code = typeCode
        while (true) {
            if (node.status != WoTypeStatus.ENABLED) return false
            code = WoTypeCodes.parentOf(code)
            if (code.isBlank()) return true
            node = repo.findByCode(code) ?: return false
        }
    }
}
