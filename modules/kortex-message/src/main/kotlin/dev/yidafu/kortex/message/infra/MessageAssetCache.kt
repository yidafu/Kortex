package dev.yidafu.kortex.message.infra

import dev.yidafu.kortex.message.outbox.core.MessageClock

/*
 * 域内资产 TTL 缓存（消息通知域核心设计 §2.7——DomainCache 分派域定式口径：「TTL≤60s 硬顶 +
 * 变更/启停同事务失效」；common 横切件未落位期以本组件承载同语义，横切批落位后换轨）。
 * 读路径 volatile 快照 + TTL 复用；写路径服务层同事务 evict（失效后首读重装载——「规则/渠道变更
 * ≤1 分钟生效」语义下，并发读回装旧值的窗口以 TTL 硬顶兜底）。
 */
class MessageAssetCache<V : Any>(
    private val ttlMillis: Long = DEFAULT_TTL_MILLIS,
    private val clock: MessageClock,
    private val loader: () -> V,
) {
    @Volatile
    private var entry: Pair<Long, V>? = null

    /** 读快照（TTL 内复用，过期重装载；装载异常原样上抛——调用方决定容错面） */
    fun get(): V {
        val cached = entry
        val now = clock.now().toInstant().toEpochMilli()
        if (cached != null && now - cached.first < ttlMillis) return cached.second
        synchronized(this) {
            entry?.let { (at, value) -> if (now - at < ttlMillis) return value }
            val value = loader()
            entry = now to value
            return value
        }
    }

    /** 变更失效（写路径同事务调用——双检后清空，失效后首读重装载） */
    fun evict() {
        synchronized(this) { entry = null }
    }

    companion object {
        /** TTL 硬顶（§2.7——「≤1 分钟生效」语义） */
        const val DEFAULT_TTL_MILLIS = 60_000L
    }
}
