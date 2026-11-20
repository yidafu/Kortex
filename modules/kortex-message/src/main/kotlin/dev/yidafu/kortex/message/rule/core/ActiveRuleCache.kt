package dev.yidafu.kortex.message.rule.core

import dev.yidafu.kortex.message.infra.MessageAssetCache
import dev.yidafu.kortex.message.outbox.core.MessageClock
import dev.yidafu.kortex.message.rule.domain.repository.MsgRuleRepository
import dev.yidafu.kortex.message.rule.domain.table.MsgRuleRow
import dev.yidafu.kortex.message.rule.domain.table.MsgRuleTable
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Component

/*
 * 活跃规则缓存（消息通知域核心设计 §2.7 msgrule:active——「key="all" 全量装载 TTL 60s +
 * 变更失效」，不进任何发布快照；启停/编辑实时生效 ≤1 分钟语义的承载件）。
 * 坏行容错装载（§2.5.1——原仓 16 条 seed 坏行 → 411 条全 FAILED 事故的加固）：单行
 * recipient_rules/cc_rules JSON 解码失败只跳该行 + WARN（含 ruleKey 定位），不打崩整个缓存
 * ——行解码在缓存侧逐行 runCatching（仓层只供原始行）。
 * common DomainCache 横切件未落位期以 infra/MessageAssetCache 承载同语义。
 */

@Component
class ActiveRuleCache(
    repository: MsgRuleRepository,
    clock: MessageClock,
) {
    private val log = LoggerFactory.getLogger(ActiveRuleCache::class.java)

    private val cache =
        MessageAssetCache<List<MsgRuleRow>>(clock = clock) {
            repository.listActiveRows().mapNotNull { raw ->
                // ruleKey 列为投影必携平凡列恒可读（坏行失败面 = jsonb 载体解码）——定位日志用直读
                val ruleKey = raw[MsgRuleTable.ruleKey]
                runCatching {
                    MsgRuleRow.of(raw)
                }.onFailure { ex ->
                    log.warn("活跃规则装载坏行跳过 ruleKey={}（载体解码失败）", ruleKey, ex)
                }.getOrNull()
            }
        }

    /** 快照（装载序 = 匹配求值序——壳层顺序语义，§2.5.10①） */
    fun snapshot(): List<MsgRuleRow> = cache.get()

    /** 变更失效（RuleService 写路径同事务调用） */
    fun evict() = cache.evict()
}
