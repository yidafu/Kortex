package dev.yidafu.kortex.runtime.formdata.core.query

import dev.yidafu.kortex.runtime.formdata.domain.table.WorkOrderTable
import java.time.OffsetDateTime
import org.jetbrains.exposed.v1.core.Op
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.between
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.greaterEq
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.core.isNotNull
import org.jetbrains.exposed.v1.core.less
import org.jetbrains.exposed.v1.core.lessEq
import org.jetbrains.exposed.v1.core.like
import org.jetbrains.exposed.v1.core.notInList
import org.jetbrains.exposed.v1.core.or

/*
 * 列表谓词装配（工单工作台读面核心设计 §2-11-① 装配序单点——纯函数，WB1 纯 JVM 单测对象）：
 * 全部主表列下推（R4 列集 §4.9.1 单表零动态 JOIN）；scope 可见域谓词由 service 解析后并入
 * （VisibilityService 角色闸单点 40302）；禁止后过滤（表单域 §4.11.8）。
 */

/** 列表谓词装配序单点（§2-11-①——scope → 等值族 → 类型双列路由 → dept 子树 → 状态 → deadline 三档 → 发起窗 → keyword） */
object ListPredicates {
    /** UPCOMING 窗口长度（SLA 域 §2.5.1 投影带同值硬编码契约——24h） */
    const val UPCOMING_WINDOW_HOURS: Long = 24

    /** 终态集（deadlineFilter 出参语义锚——wire overdue「已过且非终态」同源） */
    val TERMINAL_STATUSES = listOf("CLOSED", "CANCELLED")

    fun of(
        q: DocumentListQuery,
        scopeOp: Op<Boolean>,
        deptExpansion: List<String>,
        breachedKeys: Set<String>?,
    ): Op<Boolean> {
        val parts = mutableListOf(scopeOp)
        q.handlerActor?.let { parts += WorkOrderTable.handlerActor eq it }
        q.poolKey?.let { parts += WorkOrderTable.poolKey eq it }
        q.formKey?.let { parts += WorkOrderTable.formKey eq it }
        typePredicate(q.woTypeCode, q.woTypeSubCode)?.let { parts += it }
        if (q.deptCode != null) {
            // 子树为空 = 恒空集不退化全表（§2-3-1 deptCode 行；展开 >2000 上游 42201 已拒）
            parts +=
                if (deptExpansion.isEmpty()) {
                    Op.FALSE
                } else {
                    WorkOrderTable.deptCode inList deptExpansion
                }
        }
        q.docStatus?.let { parts += WorkOrderTable.status eq it }
        deadlinePredicate(q, breachedKeys)?.let { parts += it }
        if (q.startedByMine) parts += WorkOrderTable.startedBy eq q.actor
        q.startedFrom?.let { parts += WorkOrderTable.startedAt greaterEq it }
        q.startedTo?.let { parts += WorkOrderTable.startedAt lessEq it }
        keywordPredicate(q.keyword)?.let { parts += it }
        return parts.reduce { acc, op -> acc and op }
    }

    /**
     * 类型双列形态路由（§2-11-②——原仓 filterByTypeAndDept 逐字承接）：
     * 携 subCode → wo_type_sub_code 等值（携带时优先；woTypeCode 同携则双列收窄）；
     * 仅 code：一级（AA0000）→ 前缀闭区间 [AA0000, AA9999] / 二级（AABB00）→ wo_type_code 等值 /
     * 其余（三级 AABBCC 形）→ 双列 OR 直判（code 落主列或子列）。
     */
    fun typePredicate(
        woTypeCode: String?,
        woTypeSubCode: String?,
    ): Op<Boolean>? {
        if (woTypeSubCode != null) {
            val sub = WorkOrderTable.woTypeSubCode eq woTypeSubCode
            return if (woTypeCode == null) sub else sub and (WorkOrderTable.woTypeCode eq woTypeCode)
        }
        val code = woTypeCode ?: return null
        val isOneLevel = code.length == 6 && code.take(2) + "0000" == code
        val isTwoLevel = code.length == 6 && code.take(4) + "00" == code
        return when {
            isOneLevel -> WorkOrderTable.woTypeCode.between(code.take(2) + "0000", code.take(2) + "9999")
            isTwoLevel -> WorkOrderTable.woTypeCode eq code
            else -> (WorkOrderTable.woTypeCode eq code) or (WorkOrderTable.woTypeSubCode eq code)
        }
    }

    /** keyword 两路（§2-3-1——business_key 等值 ∨ title 左前缀；LIKE 特殊字符转义防注） */
    fun keywordPredicate(keyword: String?): Op<Boolean>? {
        if (keyword.isNullOrBlank()) return null
        val prefix = escapeLike(keyword) + "%"
        return (WorkOrderTable.businessKey eq keyword) or (WorkOrderTable.title like prefix)
    }

    /**
     * deadlineFilter 三档（§2-11-③）：UPCOMING 纯主表窗口（[now, now+24h) 含等端）/ OVERDUE 主表直判 /
     * BREACHED = 投影键集 IN（null = 端口缺位降级空集、empty = 空集短路——slaDegraded 标记由 service 承载）。
     */
    fun deadlinePredicate(
        q: DocumentListQuery,
        breachedKeys: Set<String>?,
    ): Op<Boolean>? =
        when (q.deadlineFilter) {
            "UPCOMING" -> {
                val upper = q.now.plusHours(UPCOMING_WINDOW_HOURS)
                (WorkOrderTable.deadlineAt.isNotNull()) and
                    (WorkOrderTable.deadlineAt greaterEq q.now) and
                    (WorkOrderTable.deadlineAt less upper)
            }

            "OVERDUE" -> {
                // 与 isOverdue 同口径：终态单即使截止已过也不进超期列表（原实现漏排终态，列表与旗标互相矛盾）
                (WorkOrderTable.deadlineAt.isNotNull()) and
                    (WorkOrderTable.deadlineAt less q.now) and
                    (WorkOrderTable.status notInList TERMINAL_STATUSES)
            }

            "BREACHED" -> {
                if (breachedKeys.isNullOrEmpty()) {
                    Op.FALSE
                } else {
                    WorkOrderTable.businessKey inList breachedKeys.toList()
                }
            }

            else -> {
                null
            }
        }

    /** LIKE 通配转义（\ % _ 三字符——列表 keyword 前缀路径同闸；Gateway 面另带 ESCAPE 声明） */
    internal fun escapeLike(value: String): String = value.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_")

    /** 主表直判超期（mark 降级臂与 wire overdue 旗标共用——谓词单源 §2-3；[now] 注入测试固定时刻） */
    fun isOverdue(
        deadlineAt: OffsetDateTime?,
        status: String,
        now: OffsetDateTime,
    ): Boolean = deadlineAt != null && deadlineAt.isBefore(now) && status !in TERMINAL_STATUSES
}
