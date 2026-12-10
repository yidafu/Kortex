package dev.yidafu.kortex.sla.core
import java.security.MessageDigest
import java.time.OffsetDateTime
import kotlinx.serialization.json.JsonObject

/*
 * SLA 事件常量族 + 确定性 event_id 两式单点（事件词表；登记随消息域 MessageEvents 并集）：
 * ①② 催办/超期族 = sha256(businessKey|deadlineAtEpochMilli|eventType) 全长（DeadlineScanner.kt:193-202）；
 * ③ 越限族 = sha256("sla|key|eventType").take(32)（SlaScanScheduler.kt:483-491）。
 * 事件丢失按表聚合自愈（breach 权威口径 = 时钟行/执行表聚合）；词表只增不改。
 */
object SlaEvents {
    /** deadline 族：扫描① 段 markUrged 命中（CAS >0）逐行短事务内发射 */
    const val DEADLINE_URGE = "workorder.deadline.urge"

    /** deadline 族：扫描② 段 markOverdue 命中，同上 */
    const val DEADLINE_OVERDUE = "workorder.overdue"

    /** breach 族：扫描③ 段 markTtrEscalated 命中，同上 */
    const val TTR_BREACH = "sla.ttr.breach"

    /** breach 族：扫描④ 段 markEscalated 命中（S6 TTO——take(32) 式，key = taskId） */
    const val TTO_BREACH = "sla.tto.breach"

    /** breach 族：扫描⑤ 段 markResponseBreached 命中（R11 首响——提案名落码；MessageEvents 登记挂账消息域批）*/
    const val RESPONSE_BREACH = "sla.response.breach"

    /** escalation 族：EscalationActionExecutor REMIND/NOTIFY（含 repeat 窗口重发新行）动作事务内发射 */
    const val ESCALATION_TIER_FIRED = "escalation.tier.fired"

    /** urge 族：人工催办端点事务内（passed > 0 时；幂等锚 = 频控行窗口——频控即防重） */
    const val TASK_URGED = "task.urged"

    /** 催办/超期族 event_id（全長 sha256——同输入恒同 id，消费方幂等锚） */
    fun deadlineEventId(
        businessKey: String,
        deadlineAtEpochMilli: Long,
        eventType: String,
    ): String = sha256Hex("$businessKey|$deadlineAtEpochMilli|$eventType")

    /** 越限族 event_id（take(32) 式——key = businessKey，eventType 区分口径） */
    fun breachEventId(
        key: String,
        eventType: String,
    ): String = sha256Hex("sla|$key|$eventType").take(BREACH_ID_LENGTH)

    fun sha256Hex(input: String): String =
        MessageDigest
            .getInstance("SHA-256")
            .digest(input.toByteArray(Charsets.UTF_8))
            .joinToString("") { (it.toInt() and 0xFF).toString(16).padStart(2, '0') }

    private const val BREACH_ID_LENGTH = 32
}

/** SLA 事件出站载体（Spring 内存事件面——消费方经 @EventListener 接收；载荷携 businessKey + 时限值/口径字段） */
data class SlaEvent(
    val eventType: String,
    val eventId: String,
    val businessKey: String,
    val occurredAt: OffsetDateTime,
    /** 自由载荷（urge/overdue/breach 族字段投影；接收人载荷随 S3 UrgeRecipientPort） */
    val payload: JsonObject,
)

/** 事件出站单点（afterCommit 默认档；事务外调用直发尽力而为；outbox 升档随消息域 N1）*/
interface SlaEventPublisher {
    fun publish(event: SlaEvent)
}
