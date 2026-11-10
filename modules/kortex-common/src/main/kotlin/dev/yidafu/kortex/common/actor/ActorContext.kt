package dev.yidafu.kortex.common.actor

import dev.yidafu.kortex.common.api.ErrorCodes
import dev.yidafu.kortex.common.api.KortexException

/**
 * 请求级操作人上下文（虚拟线程承载 = ThreadLocal 每请求一线程，VT 模式下与请求同生命周期）。
 * 由 [dev.yidafu.kortex.common.web.ActorContextFilter] 从 X-Actor-Id 头装配，请求结束清理。
 *
 * 非请求线程（调度/发件箱消费/机器通道回调）不经过滤器——以 [set] 显式装配机器主体
 * （sys:*，R5）或按调用方身份透传。
 */
object ActorContext {
    private val holder = ThreadLocal<ActorSnapshot?>()

    /** 当前操作人；未装配 = null（匿名/系统内部路径） */
    fun get(): ActorSnapshot? = holder.get()

    /** 当前操作人；未装配即 40101（需要身份的端点用） */
    fun require(): ActorSnapshot = get() ?: throw KortexException(ErrorCodes.UNAUTHORIZED, "缺少操作人身份（X-Actor-Id）")

    fun set(actor: ActorSnapshot) {
        holder.set(actor)
    }

    fun clear() {
        holder.remove()
    }
}
