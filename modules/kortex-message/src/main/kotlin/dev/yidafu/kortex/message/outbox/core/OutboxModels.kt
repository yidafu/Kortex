package dev.yidafu.kortex.message.outbox.core

/*
 * outbox 匹配常量族与退避纯函数（消息通知域核心设计 §2.5.7 OutboxModels 行——常量起步内置
 * 不进 yaml，转配置随压测证据 §7-11）。
 */

object OutboxModels {
    /** 单批匹配（§2.5.1 匹配算法步骤 1——无锁预筛 + 逐事件短事务，批 100） */
    const val MATCH_BATCH = 100

    /** 匹配补偿上限（§2.5.5——≥8 保持 FAILED 终态不丢，failed Gauge 为告警面） */
    const val MATCH_RETRY_MAX = 8

    /** 退避基期（秒）×2^n 封顶 30min */
    const val BACKOFF_BASE_SECONDS = 60L
    const val BACKOFF_MAX_SECONDS = 1800L
    private const val BACKOFF_MAX_SHIFT = 5

    /** 无规则命中注记（§2.3.1 match_result 词表——活跃规则集空时的落库摘要） */
    const val NOTE_NO_RULE = "NO_RULE"

    /**
     * 指数退避（原仓 RuleMatcherService.kt:960-961 同式）：60s × 2^n（n≤5）封顶 30min；
     * 入参 = 该次失败前已有补偿计数（第 1 次失败 n=0 → 60s，序列 60/120/240/480/960/封顶 1800）。
     */
    fun backoffSeconds(retryCountBefore: Int): Long =
        (BACKOFF_BASE_SECONDS shl retryCountBefore.coerceAtMost(BACKOFF_MAX_SHIFT)).coerceAtMost(BACKOFF_MAX_SECONDS)
}
