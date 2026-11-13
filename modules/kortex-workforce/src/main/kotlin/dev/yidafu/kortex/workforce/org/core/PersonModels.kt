package dev.yidafu.kortex.workforce.org.core

import dev.yidafu.kortex.common.api.ErrorCodes
import dev.yidafu.kortex.common.api.FieldIssue
import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.workforce.org.domain.repository.PersonFilter
import dev.yidafu.kortex.workforce.org.domain.repository.PersonFilterOp
import dev.yidafu.kortex.workforce.org.domain.table.OrgUnitRow
import dev.yidafu.kortex.workforce.org.domain.table.PersonOrgRelType
import dev.yidafu.kortex.workforce.org.domain.table.PersonRow
import dev.yidafu.kortex.workforce.org.domain.table.PersonSkillRow
import dev.yidafu.kortex.workforce.org.domain.table.PersonStatus
import kotlinx.serialization.json.JsonElement

/*
 * person 子域命令与视图载体（§2.4.5 文件树 PersonModels 面）。
 */

data class CreatePersonCommand(
    val username: String,
    val employeeNo: String?,
    val name: String,
    val superiorId: Long?,
    val homeRegionKey: String?,
    val serviceRegionKeys: List<String>,
    val mobile: String?,
    val email: String?,
    val extJson: JsonElement?,
)

data class UpdatePersonCommand(
    val employeeNo: String?,
    val name: String,
    val superiorId: Long?,
    val homeRegionKey: String?,
    val serviceRegionKeys: List<String>,
    val mobile: String?,
    val email: String?,
    val extJson: JsonElement?,
    val version: Long,
)

data class PersonStatusChangeCommand(
    val status: PersonStatus,
    val version: Long,
)

/** 状态机守卫判定（纯函数三态——服务层翻译为 40901 同文案） */
internal enum class StatusTransitionCheck { OK, SAME_STATE, TERMINAL_SOURCE }

/**
 * 人员状态机迁移守卫纯函数（§2.4.2 迁移表——W2 单测九格逐格位）：
 * 同态迁移 → SAME_STATE；RESIGNED 终态源 → TERMINAL_SOURCE（离职不可逆）；
 * 其余（ACTIVE⇄LEAVE、ACTIVE/LEAVE→RESIGNED）OK。
 */
internal fun checkStatusTransition(
    current: PersonStatus,
    target: PersonStatus,
): StatusTransitionCheck =
    when {
        current == target -> StatusTransitionCheck.SAME_STATE
        current == PersonStatus.RESIGNED -> StatusTransitionCheck.TERMINAL_SOURCE
        else -> StatusTransitionCheck.OK
    }

data class PersonSkillView(
    val skillKey: String,
    val level: Int,
)

/** 人员详情聚合五面（角色/代理 W3/W4 落地前恒空集——§2.5.1 #20 注记） */
data class PersonDetail(
    val person: PersonRow,
    val orgRelations: List<OrgRelationView>,
    val orgs: List<OrgUnitRow>,
    val roleIds: List<Long>,
    val skills: List<PersonSkillRow>,
    val proxies: List<ProxyConfigView>,
)

data class OrgRelationView(
    val id: Long,
    val personId: Long,
    val orgId: Long,
    val relType: PersonOrgRelType,
)

/** 代理配置视图（W3 前缺位占位——详情聚合面契约位保留，恒空集） */
data class ProxyConfigView(
    val id: Long,
    val personId: Long,
    val proxyPersonId: Long,
    val startAt: String,
    val endAt: String?,
    val reason: String?,
)

/** 批量画像视图（onDuty/workload 供给缺位期 null——RosterViewApi/WorkloadApi 随 W4/排班域接管） */
data class PersonProfileView(
    val personId: Long,
    val username: String,
    val name: String,
    val status: PersonStatus,
    val employeeNo: String?,
    val primaryOrgId: Long?,
    val concurrentOrgIds: List<Long>,
    val roleIds: List<Long>,
    val roleKeys: List<String>,
    val skills: List<PersonSkillView>,
    val homeRegionKey: String?,
    val serviceRegionKeys: List<String>,
)

/** 人员分页查询（filter/sort DSL 字符串 → 域内解析形态；白名单校验在解析器） */
data class PersonPageQuery(
    val page: Int,
    val size: Int,
    val sorts: List<Pair<String, Boolean>>,
    val filters: List<PersonFilter>,
) {
    companion object {
        const val DEFAULT_PAGE_SIZE = 20
        const val MAX_PAGE_SIZE = 200
        private val FILTERABLE = setOf("name", "status", "employeeNo", "username", "orgId")
        private val SORTABLE = setOf("name", "status", "employeeNo", "createTime")

        /** DSL：sort = `field,asc;field,desc`；filter = `field:eq|contains:v;…`（白名单外 42201 字段级） */
        fun parse(
            page: Int,
            size: Int,
            sort: String?,
            filter: String?,
        ): PersonPageQuery {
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
                    "人员列表参数校验失败",
                    issues.map { FieldIssue(it.first, it.second) },
                )
            }
            return PersonPageQuery(page.coerceAtLeast(1), size.coerceIn(1, MAX_PAGE_SIZE), sorts, filters)
        }

        private fun parseSort(
            segment: String,
            index: Int,
            issues: MutableList<Pair<String, String>>,
        ): Pair<String, Boolean>? {
            // split 产物首元素恒非缺——substringBefore/After 收口安全调用链的死臂；缺方向段回落 asc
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
        ): PersonFilter? {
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
                issues += "filter" to "过滤值缺失：$field（第 ${index + 1} 段）"
                return null
            }
            val parsedOp =
                when (op) {
                    "eq" -> PersonFilterOp.EQ
                    "contains" -> PersonFilterOp.CONTAINS
                    else -> {
                        issues += "filter" to "人员列表不支持该过滤算子：$op（第 ${index + 1} 段，仅 eq/contains；orgId 仅 eq）"
                        null
                    }
                } ?: return null
            if (field == "orgId" && parsedOp != PersonFilterOp.EQ) {
                issues += "filter" to "orgId 仅支持 eq：$segment（第 ${index + 1} 段）"
                return null
            }
            return PersonFilter(field, parsedOp, value)
        }
    }
}
