package dev.yidafu.kortex.assembly.flow

import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.common.json.KJson
import dev.yidafu.kortex.common.spi.SpiRegistry
import dev.yidafu.kortex.common.spi.SpiTypeKeys
import dev.yidafu.kortex.flow.api.ReplaySafeServiceTaskInvoker
import dev.yidafu.kortex.flow.api.ServiceTaskInvokeContext
import dev.yidafu.kortex.flow.api.ServiceTaskInvokeResult
import dev.yidafu.kortex.flow.api.ServiceTaskInvoker
import dev.yidafu.kortex.flow.core.definition.ir.ServiceTaskCarrierIr
import dev.yidafu.kortex.flow.core.kernel.FlowErrorCodes
import dev.yidafu.kortex.flow.core.kernel.ports.ServiceTaskExecutorPort
import dev.yidafu.kortex.flow.core.kernel.ports.ServiceTaskRequest
import dev.yidafu.kortex.flow.core.kernel.ports.ServiceTaskResult
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.slf4j.LoggerFactory

/** 同步服务任务只执行 noop 和明确声明可重放、无不可回滚副作用的 SPI。 */
class SpiHttpServiceTaskExecutor(
    private val spiRegistry: SpiRegistry,
) : ServiceTaskExecutorPort {
    override fun execute(request: ServiceTaskRequest): ServiceTaskResult {
        if (request.config.carrier == ServiceTaskCarrierIr.HTTP) {
            throw KortexException(FlowErrorCodes.OPERATION_NOT_ALLOWED, "存量 HTTP 服务任务须更换为安全载体后继续")
        }
        val key = request.config.spiTypeKey
        val invoker = key?.let { spiRegistry.lookup<ServiceTaskInvoker>(SpiTypeKeys.SERVICE_TASK, it)?.implementation }
        if (key != ServiceTaskInvokeResult.BUILTIN_KEY && invoker !is ReplaySafeServiceTaskInvoker) {
            throw KortexException(FlowErrorCodes.OPERATION_NOT_ALLOWED, "同步 SPI 服务任务未声明可安全重放")
        }
        return try {
            executeSpi(request)
        } catch (ex: Exception) {
            log.warn("服务任务执行异常 node={}：{}", request.nodeKey, ex.message)
            ServiceTaskResult(false, error = ex.message ?: "service-task-error")
        }
    }

    // ------------------------------------------------------------ SPI 载体

    private fun executeSpi(request: ServiceTaskRequest): ServiceTaskResult {
        val key =
            request.config.spiTypeKey?.takeIf { it.isNotBlank() }
                ?: return ServiceTaskResult(false, error = "SPI 载体缺 spiTypeKey")
        if (key == ServiceTaskInvokeResult.BUILTIN_KEY) {
            return ServiceTaskResult.NOOP_SUCCESS
        }
        val invoker =
            spiRegistry.lookup<ServiceTaskInvoker>(SpiTypeKeys.SERVICE_TASK, key)?.implementation
                ?: return ServiceTaskResult(false, error = "SPI 键未备案（typeKey = ${SpiTypeKeys.SERVICE_TASK}）：$key")
        // inputs 在重试 lambda 外求值：requestMapping 解析是确定性计算——失败即终局结论，重试同输入无意义
        val inputs = resolvedInputs(request)
        val outputs =
            invokeWithRetries(request) {
                invoker
                    .invoke(
                        ServiceTaskInvokeContext(
                            defKey = request.defKey,
                            nodeKey = request.nodeKey,
                            instanceId = request.instanceId,
                            businessKey = request.businessKey,
                            startedBy = request.startedBy,
                            inputs = inputs,
                        ),
                    ).outputs
            }
        return outputs
            ?.let { ServiceTaskResult(true, outputs = it) }
            ?: ServiceTaskResult(false, error = "SPI 调用重试穷尽：$key")
    }

    // ------------------------------------------------------------ 映射

    /**
     * requestMapping JSON → 占位符字面量替换后的键值投影。
     * 确定性失败契约（评审 F5-a）：解析失败或形态非对象（数组/标量）即抛出 = 计失败且不耗重试
     * （调用点在重试 lambda 外）——静默归空会让空载荷计成功，请求侧丢失载荷不可接受。
     */
    private fun resolvedInputs(request: ServiceTaskRequest): Map<String, String> {
        val raw = request.config.requestMapping ?: return emptyMap()
        val obj =
            runCatching { KJson.default.parseToJsonElement(raw) }
                .getOrElse { throw IllegalStateException("requestMapping 非法 JSON（载荷键值载体）：${it.message}") }
        check(obj is JsonObject) { "requestMapping 须为 JSON 对象（载荷键值载体），实际 ${obj::class.simpleName}" }
        return obj.entries.associate { (key, value) ->
            key to
                substitute(
                    (value as? JsonPrimitive)?.content ?: value.toString(),
                    request,
                )
        }
    }

    private fun substitute(
        value: String,
        request: ServiceTaskRequest,
    ): String =
        PLACEHOLDER.replace(value) { match ->
            when (match.groupValues[1]) {
                "businessKey" -> request.businessKey
                "instanceId" -> request.instanceId
                "nodeKey" -> request.nodeKey
                "defKey" -> request.defKey
                else -> match.value
            }
        }

    /** 重试穷尽单点：attempts = retryCount + 1，逐次 warn；null = 穷尽 */
    private inline fun <T> invokeWithRetries(
        request: ServiceTaskRequest,
        action: () -> T,
    ): T? {
        val attempts = request.config.retryCount.coerceAtLeast(0) + 1
        repeat(attempts) { attempt ->
            try {
                return action()
            } catch (ex: Exception) {
                log.warn("服务任务失败（第 {}/{} 次）node={}：{}", attempt + 1, attempts, request.nodeKey, ex.message)
            }
        }
        return null
    }

    companion object {
        private val log = LoggerFactory.getLogger(SpiHttpServiceTaskExecutor::class.java)

        private val PLACEHOLDER = Regex("\\$\\{(businessKey|instanceId|nodeKey|defKey)\\}")
    }
}
