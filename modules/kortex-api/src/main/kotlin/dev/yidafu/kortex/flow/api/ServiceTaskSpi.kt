package dev.yidafu.kortex.flow.api

import kotlinx.serialization.json.JsonObject

/**
 * 服务任务 SPI 载体契约（原仓 M11 §4.11 ServiceTaskInvoker 平移——typeKey = service-task，
 * SpiTypeKeys.SERVICE_TASK）：
 * - 实现经 SpiRegistry 注册（键 = spiTypeKey；可用实现清单 = noop ∪ 注册表启用条目）；
 * - 调用发生在流程命令事务内（同步直执）——实现不得回调流程命令（同事务重入）；
 * - 同步只接受 [ReplaySafeServiceTaskInvoker]：短操作，无不可回滚的外部副作用。
 */
fun interface ServiceTaskInvoker {
    fun invoke(ctx: ServiceTaskInvokeContext): ServiceTaskInvokeResult
}

/** Implement only for bounded operations that may be safely called again after transaction rollback. */
fun interface ReplaySafeServiceTaskInvoker : ServiceTaskInvoker

/** 调用上下文（requestMapping 字面量占位符已由执行器替换完成——零表达式纪律，原仓 D2） */
data class ServiceTaskInvokeContext(
    val defKey: String,
    val nodeKey: String,
    val instanceId: String,
    val businessKey: String,
    val startedBy: String?,
    /** requestMapping 字面量替换后的键值投影 */
    val inputs: Map<String, String>,
)

/** 调用结果（outputs = 顶层字符串字段 ≤20 项透传投影——映射求值写回挂账） */
data class ServiceTaskInvokeResult(
    val outputs: JsonObject = JsonObject(emptyMap()),
) {
    companion object {
        /** 内置 noop 键（非注册表条目——执行器内置空成功短路，联调与回归锚点） */
        const val BUILTIN_KEY: String = "noop"
    }
}
