package dev.yidafu.kortex

import dev.yidafu.kortex.assembly.flow.SpiHttpServiceTaskExecutor
import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.common.spi.PluginStateSource
import dev.yidafu.kortex.common.spi.SpiRegistry
import dev.yidafu.kortex.common.spi.SpiTypeKeys
import dev.yidafu.kortex.flow.api.ReplaySafeServiceTaskInvoker
import dev.yidafu.kortex.flow.api.ServiceTaskInvokeContext
import dev.yidafu.kortex.flow.api.ServiceTaskInvokeResult
import dev.yidafu.kortex.flow.core.definition.ir.ServiceTaskCarrierIr
import dev.yidafu.kortex.flow.core.definition.ir.ServiceTaskIr
import dev.yidafu.kortex.flow.core.kernel.ports.ServiceTaskExecutorPort
import dev.yidafu.kortex.flow.core.kernel.ports.ServiceTaskRequest
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.*
import org.junit.jupiter.api.Assertions.assertEquals as junitEquals

class SpiHttpServiceTaskExecutorTest {
    private val registry = SpiRegistry(PluginStateSource { true })
    private val executor: ServiceTaskExecutorPort = SpiHttpServiceTaskExecutor(registry)

    private val spiCalls = AtomicInteger()

    @BeforeTest
    fun setUp() {
        spiCalls.set(0)
        registry.register(
            SpiTypeKeys.SERVICE_TASK,
            "test-echo",
            ReplaySafeServiceTaskInvoker { _: ServiceTaskInvokeContext ->
                spiCalls.incrementAndGet()
                ServiceTaskInvokeResult()
            },
        )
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
    fun `存量 HTTP 服务任务不得继续执行`() {
        assertFailsWith<KortexException> {
            executor.execute(request(ServiceTaskIr(carrier = ServiceTaskCarrierIr.HTTP, url = "http://127.0.0.1:1/hook")))
        }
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
