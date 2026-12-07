package dev.yidafu.kortex

import com.sun.net.httpserver.HttpServer
import dev.yidafu.kortex.assembly.flow.SpiHttpServiceTaskExecutor
import dev.yidafu.kortex.common.spi.PluginStateSource
import dev.yidafu.kortex.common.spi.SpiRegistry
import dev.yidafu.kortex.common.spi.SpiTypeKeys
import dev.yidafu.kortex.flow.api.ServiceTaskInvokeContext
import dev.yidafu.kortex.flow.api.ServiceTaskInvokeResult
import dev.yidafu.kortex.flow.api.ServiceTaskInvoker
import dev.yidafu.kortex.flow.core.definition.ir.ServiceTaskCarrierIr
import dev.yidafu.kortex.flow.core.definition.ir.ServiceTaskIr
import dev.yidafu.kortex.flow.core.kernel.ports.ServiceTaskExecutorPort
import dev.yidafu.kortex.flow.core.kernel.ports.ServiceTaskRequest
import java.net.InetSocketAddress
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.*
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals as junitEquals

/*
 * 服务任务执行器纯 JVM 单测（评审 F5 确定性失败 / 2xx 形态矩阵）：
 * - requestMapping 形态非对象 = 确定性失败且不耗重试（重试 lambda 外求值——invoker 零调用）；
 * - 2xx 非 JSON / 空响应 = 成功 + 空 outputs（fire-and-forget webhook 常态）；
 * - 2xx JSON 顶层非字符串字段丢弃投影。
 * HTTP 面用 JDK HttpServer 环回（无 Testcontainers——本类无 Spring/DB 依赖）。
 */
class SpiHttpServiceTaskExecutorTest {
    private val registry = SpiRegistry(PluginStateSource { true })
    private val executor: ServiceTaskExecutorPort = SpiHttpServiceTaskExecutor(registry)

    private val spiCalls = AtomicInteger()
    private var server: HttpServer? = null
    private var port: Int = 0

    @BeforeTest
    fun setUp() {
        spiCalls.set(0)
        registry.register(
            SpiTypeKeys.SERVICE_TASK,
            "test-echo",
            ServiceTaskInvoker { _: ServiceTaskInvokeContext ->
                spiCalls.incrementAndGet()
                ServiceTaskInvokeResult()
            },
        )
        val srv = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        srv.createContext("/plain") { ex ->
            ex.sendResponseHeaders(200, 2)
            ex.responseBody.use { it.write("ok".toByteArray()) }
        }
        srv.createContext("/blank") { ex ->
            ex.sendResponseHeaders(200, -1)
            ex.close()
        }
        srv.createContext("/json") { ex ->
            val body = """{"status":"done","count":3,"nested":{"a":1},"flag":true}"""
            ex.responseHeaders.add("Content-Type", "application/json")
            ex.sendResponseHeaders(200, body.toByteArray().size.toLong())
            ex.responseBody.use { it.write(body.toByteArray()) }
        }
        srv.start()
        server = srv
        port = srv.address.port
    }

    @AfterTest
    fun tearDown() {
        server?.stop(0)
    }

    // ------------------------------------------------------------ F5-a requestMapping 确定性失败

    @Test
    fun `SPI requestMapping 形态非对象——失败且零调用（不耗重试）`() {
        val result =
            executor.execute(
                request(
                    ServiceTaskIr(
                        carrier = ServiceTaskCarrierIr.SPI,
                        spiTypeKey = "test-echo",
                        retryCount = 3,
                        requestMapping = "[1,2]",
                    ),
                ),
            )
        assertFalse(result.success)
        assertTrue(result.error!!.contains("JSON 对象"), "实际：${result.error}")
        junitEquals(0, spiCalls.get(), "确定性解析失败不得进入重试")
    }

    @Test
    fun `SPI requestMapping 非法 JSON——同样确定性失败`() {
        val result = executor.execute(request(ServiceTaskIr(spiTypeKey = "test-echo", requestMapping = "{bad")))
        assertFalse(result.success)
        assertTrue(result.error!!.contains("requestMapping"), result.error)
        junitEquals(0, spiCalls.get())
    }

    @Test
    fun `HTTP requestMapping 形态非对象——失败且不发请求`() {
        val result =
            executor.execute(
                request(
                    ServiceTaskIr(
                        carrier = ServiceTaskCarrierIr.HTTP,
                        url = "http://127.0.0.1:$port/plain",
                        requestMapping = "\"scalar\"",
                    ),
                ),
            )
        assertFalse(result.success)
        assertTrue(result.error!!.contains("JSON 对象"), result.error)
    }

    @Test
    fun `SPI requestMapping 对象形态——占位符替换后调用成功`() {
        val result =
            executor.execute(
                request(
                    ServiceTaskIr(
                        carrier = ServiceTaskCarrierIr.SPI,
                        spiTypeKey = "test-echo",
                        requestMapping = """{"k":"${'$'}{businessKey}/${'$'}{nodeKey}"}""",
                    ),
                ),
            )
        assertTrue(result.success, "实际：${result.error}")
        junitEquals(1, spiCalls.get())
    }

    // ------------------------------------------------------------ F5-b 2xx 响应形态矩阵

    @Test
    fun `HTTP 2xx 纯文本——成功且空 outputs（fire-and-forget 常态）`() {
        val result =
            executor.execute(
                request(
                    ServiceTaskIr(
                        carrier = ServiceTaskCarrierIr.HTTP,
                        url = "http://127.0.0.1:$port/plain",
                    ),
                ),
            )
        assertTrue(result.success, "实际：${result.error}")
        assertTrue(result.outputs.isEmpty())
    }

    @Test
    fun `HTTP 2xx 空响应体——成功且空 outputs`() {
        val result =
            executor.execute(
                request(
                    ServiceTaskIr(
                        carrier = ServiceTaskCarrierIr.HTTP,
                        url = "http://127.0.0.1:$port/blank",
                    ),
                ),
            )
        assertTrue(result.success, "实际：${result.error}")
        assertTrue(result.outputs.isEmpty())
    }

    @Test
    fun `HTTP 2xx JSON——顶层字符串字段投影，非字符串丢弃`() {
        val result =
            executor.execute(
                request(
                    ServiceTaskIr(
                        carrier = ServiceTaskCarrierIr.HTTP,
                        url = "http://127.0.0.1:$port/json",
                    ),
                ),
            )
        assertTrue(result.success, "实际：${result.error}")
        val obj = result.outputs.jsonObject
        assertEquals("done", obj["status"]!!.jsonPrimitive.content)
        assertEquals(1, obj.size, "count(数字)/nested(对象)/flag(布尔) 全部丢弃，仅留字符串项 status")
    }

    // ------------------------------------------------------------ 夹具

    private fun request(config: ServiceTaskIr): ServiceTaskRequest =
        ServiceTaskRequest(
            defKey = "proc-t1",
            processVersion = 1,
            nodeKey = "svc",
            instanceId = "inst-1",
            businessKey = "BK-1",
            startedBy = "alice",
            config = config,
        )
}
