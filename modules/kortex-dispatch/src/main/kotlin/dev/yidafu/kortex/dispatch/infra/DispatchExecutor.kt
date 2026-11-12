package dev.yidafu.kortex.dispatch.infra

import dev.yidafu.kortex.common.actor.ActorContext
import dev.yidafu.kortex.common.actor.ActorSnapshot
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import org.springframework.stereotype.Component

/*
 * VT per-task 执行器（§2.4-1：dispatch-worker 固定池 → 虚拟线程每任务；JEP 491 解除
 * synchronized pinning）。命令线程预算语义不变：Future.get(budget) + cancel(true) 由
 * DispatchFacade 消费。ContextCapture 显式装饰（Scoped Values 仍 preview 禁用）：Actor
 * 上下文随任务复制——worker 段决策留痕 actor 不丢（Trace 随信封透传，无 ThreadLocal 携带）。
 */

@Component
class DispatchExecutor : AutoCloseable {
    private val executor: ExecutorService = Executors.newVirtualThreadPerTaskExecutor()

    /** 提交管道段（Actor 上下文捕获装饰——submit 时快照，worker 线程内重放） */
    fun <T> submit(block: () -> T): Future<T> {
        val capturedActor: ActorSnapshot? = ActorContext.get()
        return executor.submit<T> {
            capturedActor?.let { ActorContext.set(it) }
            try {
                block()
            } finally {
                if (capturedActor != null) ActorContext.clear()
            }
        }
    }

    override fun close() {
        executor.shutdown()
        executor.awaitTermination(SHUTDOWN_GRACE_SECONDS, TimeUnit.SECONDS)
    }

    companion object {
        const val SHUTDOWN_GRACE_SECONDS = 5L
    }
}
