package dev.yidafu.kortex.dispatch.config.domain.repository

import dev.yidafu.kortex.dispatch.config.domain.table.DispatchRuleRow
import dev.yidafu.kortex.dispatch.config.domain.table.DispatchRuleStatus
import java.time.OffsetDateTime

/*
 * 规则版本仓缝（R15-3——节点分派编译端口的最小读写面）：[DispatchRuleRepository] 实现；
 * 编译服务（config/core）经本接口消费仓——真实持久化语义由 Testcontainers IT 实证，编译编排臂
 * （指纹复用/版本推进/CAS 失败聚合）以 fake 直测位纯 JVM 收口（WorkloadCounterApi 算子缝先例）。
 */
interface DispatchRuleStore {
    /** 活动版本集（version 降序——firstOrNull 即当前最新版本行；读恒过滤逻辑删位） */
    fun listVersions(ruleKey: String): List<DispatchRuleRow>

    /** 全版本最大号（含逻辑删除行——§7-15 取号统计口径，删后重建不复用版本号） */
    fun maxVersionIncludingDeleted(ruleKey: String): Int

    /** 新版本行插入（一行一版本，D14/D47） */
    fun insert(row: DispatchRuleRow): Long

    /** 状态迁移 CAS（复用路径 enabled 词表驱动的生命周期同步；0 行 = 版本冲突——调用面收口） */
    fun casTransition(
        id: Long,
        expectedVersionNo: Long,
        newStatus: DispatchRuleStatus,
        actor: String,
        now: OffsetDateTime,
    ): Boolean
}
