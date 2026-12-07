package dev.yidafu.kortex.assembly.flow

import dev.yidafu.kortex.common.json.KJson
import dev.yidafu.kortex.common.spi.SpiRegistry
import dev.yidafu.kortex.common.spi.SpiTypeKeys
import dev.yidafu.kortex.flow.api.ServiceTaskInvokeContext
import dev.yidafu.kortex.flow.api.ServiceTaskInvokeResult
import dev.yidafu.kortex.flow.api.ServiceTaskInvoker
import dev.yidafu.kortex.flow.core.definition.ir.ServiceTaskCarrierIr
import dev.yidafu.kortex.flow.core.definition.ir.ServiceTaskIr
import dev.yidafu.kortex.flow.core.kernel.ports.ServiceTaskExecutorPort
import dev.yidafu.kortex.flow.core.kernel.ports.ServiceTaskRequest
import dev.yidafu.kortex.flow.core.kernel.ports.ServiceTaskResult
import java.net.URI
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.slf4j.LoggerFactory
import org.springframework.http.MediaType
import org.springframework.http.client.SimpleClientHttpRequestFactory
import org.springframework.web.client.RestClient

/**
 * 服务任务同步直执执行器（T1 serviceTask——流程引擎核心设计 §2.3 卡，原仓 M11 §4.11 执行协议平移）：
 * - SPI 载体：SpiRegistry 路由（typeKey = service-task；noop = 内置空成功短路，非注册表条目）；
 * - HTTP 载体：RestClient，超时钳 100ms–5min（缺省 3000），非 2xx 与连接/超时异常同计失败；
 * - 重试：总尝试 = retryCount + 1，逐次 warn——重试语义全在执行器，端口只回结论；
 * - requestMapping：JSON 对象 → 值做 ${businessKey}/${instanceId}/${nodeKey}/${defKey} 字面量替换
 *   （零表达式引擎，原仓 D2 红线）；解析失败或形态非对象 = 确定性失败（重试 lambda 外求值——不耗重试，
 *   2026-12-06 评审 F5-a 对齐注释）；responseMapping：本批仅顶层字符串字段 ≤20 项透传投影，
 *   2xx 非 JSON / 空响应 = 空 outputs 不计失败（fire-and-forget webhook 常态，评审 F5-b 对齐注释）。
 * 纪律：不得回调流程命令（命令事务内同步执行——同事务重入）；外部副作用至少一次，幂等安全由载体声明。
 */
class SpiHttpServiceTaskExecutor(
    private val spiRegistry: SpiRegistry,
) : ServiceTaskExecutorPort {
    override fun execute(request: ServiceTaskRequest): ServiceTaskResult =
        try {
            when (request.config.carrier) {
                ServiceTaskCarrierIr.SPI -> executeSpi(request)
                ServiceTaskCarrierIr.HTTP -> executeHttp(request)
            }
        } catch (ex: Exception) {
            log.warn("服务任务执行异常 node={}：{}", request.nodeKey, ex.message)
            ServiceTaskResult(false, error = ex.message ?: "service-task-error")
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

    // ------------------------------------------------------------ HTTP 载体

    private fun executeHttp(request: ServiceTaskRequest): ServiceTaskResult {
        val url =
            request.config.url?.takeIf { it.isNotBlank() }
                ?: return ServiceTaskResult(false, error = "HTTP 载体缺 url")
        // 同 SPI——请求体映射确定性前置，解析失败不耗重试
        val body = requestBody(request)
        val outputs =
            invokeWithRetries(request) {
                invokeHttp(request.config, url, body)
            }
        return outputs
            ?.let { ServiceTaskResult(true, outputs = it) }
            ?: ServiceTaskResult(false, error = "HTTP 调用重试穷尽：$url")
    }

    /** 单次 HTTP 调用（超时钳制 + method 分派；非 2xx 经 RestClient retrieve 抛异常 = 同计失败） */
    private fun invokeHttp(
        config: ServiceTaskIr,
        url: String,
        body: String?,
    ): JsonObject {
        val timeoutMs = config.timeoutMs.coerceIn(MIN_TIMEOUT_MS, MAX_TIMEOUT_MS)
        val factory =
            SimpleClientHttpRequestFactory().apply {
                setConnectTimeout(timeoutMs)
                setReadTimeout(timeoutMs)
            }
        val client = RestClient.builder().requestFactory(factory).build()
        val method = config.method.trim().uppercase()
        val response =
            when (method) {
                "GET" ->
                    client
                        .get()
                        .uri(URI.create(url))
                        .retrieve()
                        .body(String::class.java)

                "PUT" ->
                    client
                        .put()
                        .uri(
                            URI.create(url),
                        ).contentType(MediaType.APPLICATION_JSON)
                        .body(body ?: "{}")
                        .retrieve()
                        .body(String::class.java)

                "DELETE" ->
                    client
                        .delete()
                        .uri(URI.create(url))
                        .retrieve()
                        .body(String::class.java)

                else ->
                    client
                        .post()
                        .uri(
                            URI.create(url),
                        ).contentType(MediaType.APPLICATION_JSON)
                        .body(body ?: "{}")
                        .retrieve()
                        .body(String::class.java)
            }
        return projectOutputs(response)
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

    /** 请求体：requestMapping 替换后的投影重建 JSON 对象（GET/DELETE 忽略） */
    private fun requestBody(request: ServiceTaskRequest): String? {
        val inputs = resolvedInputs(request)
        if (inputs.isEmpty()) return null
        return KJson.default.encodeToString(
            JsonObject.serializer(),
            JsonObject(inputs.mapValues { JsonPrimitive(it.value) }),
        )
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

    /**
     * 响应顶层字符串字段 ≤20 项投影（非字符串项丢弃）。
     * 2xx 即成功（评审 F5-b 对齐注释）：非 JSON / 空响应 = 空 outputs 不计失败——fire-and-forget
     * webhook 纯文本 200 是常态；此前 parseToJsonElement 抛错把 2xx 文本端点打成恒败 + 白耗重试。
     */
    private fun projectOutputs(response: String?): JsonObject {
        if (response.isNullOrBlank()) return JsonObject(emptyMap())
        val obj = runCatching { KJson.default.parseToJsonElement(response) }.getOrNull() as? JsonObject
        if (obj == null) return JsonObject(emptyMap())
        val projected =
            obj.entries
                .filter { it.value is JsonPrimitive && (it.value as JsonPrimitive).isString }
                .take(MAX_OUTPUT_ENTRIES)
                .associate { it.key to it.value }
        return JsonObject(projected)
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

        /** 超时钳制下界 / 上界（原仓 M11 §4.11：100ms–5min） */
        const val MIN_TIMEOUT_MS: Int = 100
        const val MAX_TIMEOUT_MS: Int = 300_000

        /** 响应投影上限（原仓 MAX_OUTPUT_ENTRIES） */
        const val MAX_OUTPUT_ENTRIES: Int = 20

        private val PLACEHOLDER = Regex("\\$\\{(businessKey|instanceId|nodeKey|defKey)\\}")
    }
}
