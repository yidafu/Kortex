package dev.yidafu.kortex.message.api

/*
 * 发件箱端口（入箱唯一入口——消息通知域核心设计 §2.1 供给契约 / §2.5.7 端口表；物理落
 * kortex-api message.api，实现 = 消息域 outbox/core/OutboxPublisherImpl）。
 *
 * 铁律 F-M10-05-01（MANDATORY 同事务）：publish 必须在调用方业务事务内执行——事件行与业务写
 * 同事务原子提交/回滚（业务回滚 → 事件行零残留）；无事务上下文调用 = 调用面配错（配置错非数据错），
 * 实现侧 error 不降级。规则匹配/接收人/渲染/渠道 IO 全在事务外——消息永不阻塞流程。
 *
 * 幂等第一层：event_id UQ insertIgnore——同 eventId 重发布整体 no-op（零扇出零唤醒）。
 * 消费方 = 表单运行态 / 分派域 DispatchEventPublisher / SLA SlaEventPublisher / 人员组织域
 * 四域 Publisher 的 outbox 升档面（端口不变实现切换，§3.1）；流程域 EventPublisherPort
 * 同底座（流程引擎核心设计 §2.5.5 端口表——只引用不重定义）。
 */
interface OutboxPublisher {
    /** MANDATORY 加入调用方事务单 INSERT（无活动事务即 error；afterCommit wakeUp 入箱即唤醒） */
    fun publish(event: KEvent)
}
