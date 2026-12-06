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
import dev.yidafu.kortex.workforce.org.domain.table.ProxyConfigRow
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

/** 人员详情聚合五面（组织关系/组织/角色/技能/代理——§2.5.1 #20；角色/代理随 C3 W3 落地回填） */
data class PersonDetail(
    val person: PersonRow,
    val orgRelations: List<OrgRelationView>,
    val orgs: List<OrgUnitRow>,
    val roleIds: List<Long>,
    val skills: List<PersonSkillRow>,
    val proxies: List<ProxyConfigRow>,
)

data class OrgRelationView(
    val id: Long,
    val personId: Long,
    val orgId: Long,
    val relType: PersonOrgRelType,
)

/** 批量画像视图（onDuty/workload 供给缺位期 null——RosterViewApi 随排班域接管；workload 随 C3 W4 装配批回填位） */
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
    val roleNames: List<String>,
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

        /** DSL：sort = `field,asc;field,desc`；filter = `field:eq|contains:v;…`（白名单外 42201 字段级——骨架/排序段/段头单源 PageQueryParsing） */
        fun parse(
            page: Int,
            size: Int,
            sort: String?,
            filter: String?,
        ): PersonPageQuery {
            val issues = mutableListOf<Pair<String, String>>()
            val sorts = PageQueryParsing.sorts(sort, SORTABLE, issues)
            val filters =
                filter
                    ?.takeIf { it.isNotBlank() }
                    ?.split(';')
                    ?.mapIndexedNotNull { index, segment -> parseFilter(segment.trim(), index, issues) }
                    .orEmpty()
            PageQueryParsing.reject(issues, "人员列表参数校验失败")
            return PersonPageQuery(page.coerceAtLeast(1), size.coerceIn(1, MAX_PAGE_SIZE), sorts, filters)
        }

        private fun parseFilter(
            segment: String,
            index: Int,
            issues: PageQueryIssues,
        ): PersonFilter? {
            val (field, op, value) =
                PageQueryParsing.filterHeader(segment, index, FILTERABLE, "过滤值缺失", issues) ?: return null
            val parsedOp =
                when (op) {
                    "eq" -> {
                        PersonFilterOp.EQ
                    }

                    "contains" -> {
                        PersonFilterOp.CONTAINS
                    }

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
