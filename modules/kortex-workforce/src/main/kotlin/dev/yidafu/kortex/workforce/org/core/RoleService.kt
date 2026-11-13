package dev.yidafu.kortex.workforce.org.core

import dev.yidafu.kortex.common.actor.ActorContext
import dev.yidafu.kortex.common.api.ErrorCodes
import dev.yidafu.kortex.common.api.FieldIssue
import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.workforce.org.domain.repository.RoleFilter
import dev.yidafu.kortex.workforce.org.domain.repository.RoleFilterOp
import dev.yidafu.kortex.workforce.org.domain.repository.RoleRepository
import dev.yidafu.kortex.workforce.org.domain.table.OrgStatus
import dev.yidafu.kortex.workforce.org.domain.table.RoleRow
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

/*
 * 角色应用服务（原仓 RoleService 行为对齐；人员组织域核心设计 §2.4.3/§2.5.1 #31-33）：
 * page/get/create/update + references 恒空集（消费域落码后聚合分派规则/节点绑定/SLA 升级目标——
 * 停用角色 = 引用清单提示不阻断，F-M01-08-01）。role_key UQ 创建后不可改（重复 42201）；
 * create 忽略 status 入参恒 ENABLED；update「有值才变更 status」（停用 ⇄ 启用可逆）；
 * 低频配置表无 version_no（§2.3.6）——整行更新无 CAS。
 * 变更 = workforce.role.changed 事件（notifier.roleChanged——role 缓存族失效触发源，§2.4-5 词表）。
 */
@Service
class RoleService(
    private val roleRepo: RoleRepository,
    private val notifier: WorkforceEventNotifier,
) {
    // ------------------------------------------------------------ 查询

    @Transactional(readOnly = true, rollbackFor = [Exception::class])
    fun page(query: RolePageQuery): Pair<List<RoleRow>, Long> = roleRepo.page(query.page, query.size, query.filters, query.sorts)

    @Transactional(readOnly = true, rollbackFor = [Exception::class])
    fun get(id: Long): RoleRow = requireRole(id)

    /** 引用反查（恒空集——原仓口径不变 §2.4.3；消费域落码后聚合） */
    @Transactional(readOnly = true, rollbackFor = [Exception::class])
    fun references(id: Long): RoleReferencesView {
        requireRole(id)
        return RoleReferencesView(references = emptyList())
    }

    // ------------------------------------------------------------ 写路径

    @Transactional(rollbackFor = [Exception::class])
    fun create(cmd: CreateRoleCommand): RoleRow {
        val roleKey = cmd.roleKey.trim()
        requireField(roleKey.isNotEmpty() && roleKey.length <= ROLE_KEY_MAX, "roleKey", "roleKey 必填且 ≤$ROLE_KEY_MAX")
        requireField(cmd.name.isNotBlank() && cmd.name.length <= ROLE_NAME_MAX, "name", "name 必填且 ≤$ROLE_NAME_MAX")
        requireDescription(cmd.description)
        if (roleRepo.findByKey(roleKey) != null) {
            throw fieldError("roleKey", "roleKey 已存在：$roleKey")
        }
        // create 忽略 status 入参——新角色恒 ENABLED（§2.5.1 #32 口径）
        val id = roleRepo.insert(roleKey, cmd.name.trim(), cmd.description?.trim(), currentActor())
        notifier.roleChanged("CREATED", id, roleKey)
        return requireRole(id)
    }

    @Transactional(rollbackFor = [Exception::class])
    fun update(
        id: Long,
        cmd: UpdateRoleCommand,
    ): RoleRow {
        val role = requireRole(id)
        requireField(cmd.name.isNotBlank() && cmd.name.length <= ROLE_NAME_MAX, "name", "name 必填且 ≤$ROLE_NAME_MAX")
        requireDescription(cmd.description)
        roleRepo.update(id, cmd.name.trim(), cmd.description?.trim(), currentActor())
        // update「有值才变更 status」：null = 不变更；同值幂等不重发事件语义（停用 ⇄ 启用可逆）
        if (cmd.status != null && cmd.status != role.status) {
            roleRepo.updateStatus(id, cmd.status, currentActor())
            notifier.roleChanged("STATUS_${cmd.status.name}", id, role.roleKey)
        } else {
            notifier.roleChanged("UPDATED", id, role.roleKey)
        }
        return requireRole(id)
    }

    // ------------------------------------------------------------ 内部

    private fun requireRole(id: Long): RoleRow = roleRepo.findById(id) ?: throw KortexException(ErrorCodes.NOT_FOUND, "角色不存在")

    private fun requireDescription(description: String?) {
        requireField(description == null || description.length <= ROLE_DESC_MAX, "description", "description ≤$ROLE_DESC_MAX")
    }

    private fun requireField(
        ok: Boolean,
        field: String,
        message: String,
    ) {
        if (!ok) throw fieldError(field, message)
    }

    private fun fieldError(
        field: String,
        message: String,
    ): KortexException = KortexException(ErrorCodes.VALIDATION_FAILED, message, listOf(FieldIssue(field, message)))

    private fun currentActor(): String = ActorContext.get()?.username ?: "system"

    companion object {
        const val ROLE_KEY_MAX = 64

        const val ROLE_NAME_MAX = 128

        const val ROLE_DESC_MAX = 512
    }
}

/** 角色新增命令（status 不入——create 恒 ENABLED，§2.5.1 #32） */
data class CreateRoleCommand(
    val roleKey: String,
    val name: String,
    val description: String?,
)

/** 角色编辑命令（status null = 不变更——「有值才变更」，§2.5.1 #33） */
data class UpdateRoleCommand(
    val name: String,
    val description: String?,
    val status: OrgStatus?,
)

/** 角色引用清单（一期恒空集——消费域落码后聚合分派规则 roleKeys / 节点绑定 / SLA 升级目标，§2.4.3） */
data class RoleReferencesView(
    val references: List<RoleReferenceItem>,
)

/** 角色引用单项（消费域接入后的占位形态：domain/type/key/name 四元组，契约 RoleReference 同构） */
data class RoleReferenceItem(
    val domain: String,
    val type: String,
    val key: String,
    val name: String,
)

/** 角色分页查询（filter/sort DSL 字符串 → 域内解析形态；白名单 name/status + name/status/createTime） */
data class RolePageQuery(
    val page: Int,
    val size: Int,
    val sorts: List<Pair<String, Boolean>>,
    val filters: List<RoleFilter>,
) {
    companion object {
        const val MAX_PAGE_SIZE = 200
        private val FILTERABLE = setOf("name", "status")
        private val SORTABLE = setOf("name", "status", "createTime")

        /** DSL：sort = `field,asc;field,desc`；filter = `field:eq|contains:v;…`（白名单外 42201 字段级——#31） */
        fun parse(
            page: Int,
            size: Int,
            sort: String?,
            filter: String?,
        ): RolePageQuery {
            val issues = mutableListOf<Pair<String, String>>()
            val sorts =
                sort
                    ?.takeIf { it.isNotBlank() }
                    ?.split(';')
                    ?.mapIndexedNotNull { index, segment -> parseSort(segment.trim(), index, issues) }
                    .orEmpty()
            val filters =
                filter
                    ?.takeIf { it.isNotBlank() }
                    ?.split(';')
                    ?.mapIndexedNotNull { index, segment -> parseFilter(segment.trim(), index, issues) }
                    .orEmpty()
            if (issues.isNotEmpty()) {
                throw KortexException(
                    ErrorCodes.VALIDATION_FAILED,
                    "角色列表参数校验失败",
                    issues.map { FieldIssue(it.first, it.second) },
                )
            }
            return RolePageQuery(page.coerceAtLeast(1), size.coerceIn(1, MAX_PAGE_SIZE), sorts, filters)
        }

        private fun parseSort(
            segment: String,
            index: Int,
            issues: MutableList<Pair<String, String>>,
        ): Pair<String, Boolean>? {
            // split 产物首元素恒非缺——substringBefore/After 收口安全调用链的死臂（PersonPageQuery 同款口径）
            val field = segment.substringBefore(',').trim()
            if (field.isEmpty() || field !in SORTABLE) {
                issues += "sort" to "不可排序字段：$field（第 ${index + 1} 段）"
                return null
            }
            val direction = segment.substringAfter(',', "asc").trim().lowercase()
            if (direction != "asc" && direction != "desc") {
                issues += "sort" to "排序方向仅支持 asc/desc：$direction（第 ${index + 1} 段）"
                return null
            }
            return field to (direction == "asc")
        }

        private fun parseFilter(
            segment: String,
            index: Int,
            issues: MutableList<Pair<String, String>>,
        ): RoleFilter? {
            val parts = segment.split(':', limit = 3)
            // split 产物恒非空首元素——显式 size 判界（内联 getOrNull 探针无源行归因，K2 口径禁用）
            val field = parts[0].trim()
            val op = if (parts.size > 1) parts[1].trim().lowercase() else null
            val value = if (parts.size > 2) parts[2].trim() else null
            if (field.isEmpty() || field !in FILTERABLE) {
                issues += "filter" to "不可过滤字段：$field（第 ${index + 1} 段）"
                return null
            }
            if (value.isNullOrEmpty()) {
                issues += "filter" to "过滤值不可为空：$field（第 ${index + 1} 段）"
                return null
            }
            return when (op) {
                "eq" -> RoleFilter(field, RoleFilterOp.EQ, value)
                "contains" -> RoleFilter(field, RoleFilterOp.CONTAINS, value)
                else -> {
                    issues += "filter" to "过滤操作符仅支持 eq/contains（第 ${index + 1} 段）"
                    null
                }
            }
        }
    }
}
