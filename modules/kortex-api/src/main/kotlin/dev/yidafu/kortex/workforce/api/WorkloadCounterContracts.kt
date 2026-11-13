package dev.yidafu.kortex.workforce.api

/*
 * 负载计数回写契约（Kortex2 新增端口，人员组织域核心设计 §2.4-4 既有裁定的签名具体化——原仓由
 * kortex-runtime 事件桥承载，K2 无 runtime → 端口化，早期仅测试/手动供给）。
 */

/**
 * 单人负载增量四件（全 int 增量）：signed 已签收主任务 / candidate 待签收候选 /
 * delegated 委托中 / subtask 协作子任务。username 键（D23）——person_id 反查在供给域内闭。
 */
data class PersonDelta(
    val username: String,
    val signed: Int,
    val candidate: Int,
    val delegated: Int,
    val subtask: Int,
) {
    /** 全零增量跳过（§2.4.6 applyDeltas 首步过滤） */
    val isEmpty: Boolean get() = signed == 0 && candidate == 0 && delegated == 0 && subtask == 0
}

/**
 * 负载计数回写端口（分派域/表单运行态计数回写消费）：尽力而为档——反查失败 warn 不抛、
 * 空增量跳过、逐人 REQUIRES_NEW 短事务；净误差由每日校准绝对值覆盖自愈（Job 后置 §6-6）。
 * in_flight 派生列写侧重算（weight = kortex.workforce.workload-candidate-weight 缺省 0.5）。
 */
interface WorkloadCounterApi {
    fun applyDeltas(deltas: List<PersonDelta>)
}
