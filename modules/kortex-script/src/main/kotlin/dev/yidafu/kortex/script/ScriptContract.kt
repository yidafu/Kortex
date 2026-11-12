package dev.yidafu.kortex.script

/*
 * E17 宿主函数库契约（表单域核心设计 §4.13.2 R12-b 裁定逐字承接口径）：
 * 实现不进发布快照——N/N-1 兼容义务归宿主（删函数/改签名须自证旧快照脚本兼容）；
 * 纯函数约定：禁副作用/禁系统时钟/禁随机数（快照脚本可复现前提）、禁 DB/网络直访
 * （求值 = IO 线程 runBlocking，Spring 事务 ThreadLocal 不传播——只读内存投影）。
 */

/** 宿主函数出参封闭集（契约①：数值唯一载体 Double；ID 类 Long 一律 Text；对象/数组唯一过界形态 = Json 文本） */
sealed interface HostResult {
    data class Num(
        val value: Double,
    ) : HostResult

    data class Text(
        val value: String,
    ) : HostResult

    data class Flag(
        val value: Boolean,
    ) : HostResult

    data object Null : HostResult

    data class Json(
        val text: String,
    ) : HostResult
}

/**
 * 命名纯函数注册单元：命名空间（缺省 "kx"；裸名全局不开放给贡献方——防撞脚本变量，注册期校验）
 * + 名 → 实现。arity 为声明面文档（JS 缺参 = undefined → 入参 null，运行期不强制）。
 */
class ScriptFunction(
    val namespace: String,
    val name: String,
    val arity: Int,
    val fn: (args: List<Any?>) -> HostResult,
) {
    companion object {
        const val DEFAULT_NAMESPACE = "kx"
    }
}

/** E17 SPI：实现发现 = Spring bean 收集 → ScriptFunctionRegistry 启动期注册进 SpiRegistry（typeKey 随 SpiTypeKeys 续编） */
fun interface ScriptFunctionContributor {
    fun functions(): List<ScriptFunction>
}
