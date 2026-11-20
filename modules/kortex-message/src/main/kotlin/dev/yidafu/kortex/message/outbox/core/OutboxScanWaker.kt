package dev.yidafu.kortex.message.outbox.core

/** 扫描唤醒缝（入箱 afterCommit 即唤醒——信号丢失无损失，周期 tick 为延迟地板，§2.5-①）；实现 = infra 调度器 */
fun interface OutboxScanWaker {
    fun wakeUp()
}
