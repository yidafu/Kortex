package dev.yidafu.kortex.common.outbox

/**
 * 发件箱端口（N1 底座；全仓单 outbox 表归一裁定——各域事件一律经本端口入箱，不另建域级 outbox 表）。
 *
 * 语义：publish 随调用方事务入箱（**MANDATORY**——失败整体回滚；实现要求存在活动事务，
 * 无事务调用即 error 不降级）；afterCommit 尽力而为档（KEventBus/Notifier 面）随消息域批扩展。
 * 消费匹配/投递扫描随消息域 N3 批落码，本切片仅入箱（行状态 PENDING 堆积可观测）。
 */
interface OutboxPublisher {
    fun publish(event: KEvent)
}
