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
import dev.yidafu.kortex.flow.core.kernel.FlowErrorCodes
import dev.yidafu.kortex.flow.core.kernel.ports.ServiceTaskExecutorPort
import dev.yidafu.kortex.flow.core.kernel.ports.ServiceTaskRequest
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.withClue
import io.kotest.core.spec.IsolationMode
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.booleans.shouldBeFalse
import io.kotest.matchers.shouldBe
import java.util.concurrent.atomic.AtomicInteger

class SpiHttpServiceTaskExecutorTest : FunSpec() {
    private val registry = SpiRegistry(PluginStateSource { true })
    private val executor: ServiceTaskExecutorPort = SpiHttpServiceTaskExecutor(registry)

    private val spiCalls = AtomicInteger()

    init {
        isolationMode = IsolationMode.InstancePerTest

        beforeTest {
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

        test("SPI requestMapping 形态非对象——失败且零调用（不耗重试）") {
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
            result.success.shouldBeFalse()
            (result.error!!.contains("JSON 对象")).shouldBe(true, "实际：${result.error}")
            withClue("确定性解析失败不得进入重试") { spiCalls.get() shouldBe 0 }
        }

        test("SPI requestMapping 非法 JSON——同样确定性失败") {
            val result = executor.execute(request(ServiceTaskIr(spiTypeKey = "test-echo", requestMapping = "{bad")))
            result.success.shouldBeFalse()
            (result.error!!.contains("requestMapping")).shouldBe(true, result.error!!)
            spiCalls.get() shouldBe 0
        }

        test("存量 HTTP 服务任务不得继续执行") {
            // 生产抛点 SpiHttpServiceTaskExecutor.kt:26（carrier == HTTP 前置拒，先于 executeSpi 的 try 捕获，
            // 故异常原样透出）：唯一码 FlowErrorCodes.OPERATION_NOT_ALLOWED(40950) + 唯一文案
            val ex =
                shouldThrow<KortexException> {
                    executor.execute(request(ServiceTaskIr(carrier = ServiceTaskCarrierIr.HTTP, url = "http://127.0.0.1:1/hook")))
                }
            ex.errorCode shouldBe FlowErrorCodes.OPERATION_NOT_ALLOWED
            ex.message shouldBe "存量 HTTP 服务任务须更换为安全载体后继续"
        }

        test("SPI requestMapping 对象形态——占位符替换后调用成功") {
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
            result.success.shouldBe(true, "实际：${result.error}")
            spiCalls.get() shouldBe 1
        }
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
