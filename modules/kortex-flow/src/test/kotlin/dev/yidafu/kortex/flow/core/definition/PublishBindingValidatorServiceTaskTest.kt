package dev.yidafu.kortex.flow.core.definition

import dev.yidafu.kortex.common.spi.PluginStateSource
import dev.yidafu.kortex.common.spi.SpiRegistry
import dev.yidafu.kortex.common.spi.SpiTypeKeys
import dev.yidafu.kortex.flow.api.FlowFormDirectoryPort
import dev.yidafu.kortex.flow.api.FormDirectoryRef
import dev.yidafu.kortex.flow.api.FormVersionStructure
import dev.yidafu.kortex.flow.api.ReplaySafeServiceTaskInvoker
import dev.yidafu.kortex.flow.api.ServiceTaskInvokeContext
import dev.yidafu.kortex.flow.api.ServiceTaskInvokeResult
import dev.yidafu.kortex.flow.core.definition.CompileIssueLevel
import dev.yidafu.kortex.flow.core.definition.ir.IrNode
import dev.yidafu.kortex.flow.core.definition.ir.NodeType
import dev.yidafu.kortex.flow.core.definition.ir.ProcessIr
import dev.yidafu.kortex.flow.core.definition.ir.ServiceTaskCarrierIr
import dev.yidafu.kortex.flow.core.definition.ir.ServiceTaskIr
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * T1 serviceTask 发布管线 SPI 键备案三态（V3_SERVICE_TASK_SPI_NOT_REGISTERED）：
 * 跨域目录存在性校验落发布管线的分工锚（静态值域在编译器——BpmnServiceTaskTest 面）。
 */
class PublishBindingValidatorServiceTaskTest {
    private val directory =
        object : FlowFormDirectoryPort {
            override fun resolve(formKey: String): FormDirectoryRef? = null

            override fun blocksOf(
                formKey: String,
                version: Int,
            ): List<String>? = null

            override fun structureOf(
                formKey: String,
                version: Int,
            ): FormVersionStructure? = null
        }

    private fun registry(): SpiRegistry = SpiRegistry(PluginStateSource { true })

    private fun irWithServiceTask(st: ServiceTaskIr?): ProcessIr =
        ProcessIr(
            ProcessIr.CURRENT_VERSION,
            "proc",
            nodes =
                listOf(
                    IrNode("start", NodeType.START),
                    IrNode("svc", NodeType.SERVICE_TASK).copy(serviceTask = st),
                    IrNode("end", NodeType.END),
                ),
            edges = emptyList(),
        )

    @Test
    fun `未备案 SPI 键 = ERROR 拦发布`() {
        val validator = PublishBindingValidator(directory, registry())
        val issues =
            validator.validate(
                irWithServiceTask(ServiceTaskIr(ServiceTaskCarrierIr.SPI, spiTypeKey = "notify-hook")),
            )
        val hit = issues.single { it.rule == "V3_SERVICE_TASK_SPI_NOT_REGISTERED" }
        assertEquals(CompileIssueLevel.ERROR.name, hit.level.name)
        assertEquals("svc", hit.elementId)
    }

    @Test
    fun `noop 内置键免备案直通`() {
        val validator = PublishBindingValidator(directory, registry())
        val issues =
            validator.validate(
                irWithServiceTask(ServiceTaskIr(ServiceTaskCarrierIr.SPI, spiTypeKey = ServiceTaskInvokeResult.BUILTIN_KEY)),
            )
        assertTrue(issues.none { it.rule == "V3_SERVICE_TASK_SPI_NOT_REGISTERED" })
    }

    @Test
    fun `已备案键直通`() {
        val spi = registry()
        spi.register(SpiTypeKeys.SERVICE_TASK, "notify-hook", ServiceTaskInvokerStub())
        val validator = PublishBindingValidator(directory, spi)
        val issues =
            validator.validate(
                irWithServiceTask(ServiceTaskIr(ServiceTaskCarrierIr.SPI, spiTypeKey = "notify-hook")),
            )
        assertTrue(issues.none { it.rule == "V3_SERVICE_TASK_SPI_NOT_REGISTERED" })
    }

    /** 注册实现占位（备案存在性校验只查注册表，不调用） */
    private class ServiceTaskInvokerStub : ReplaySafeServiceTaskInvoker {
        override fun invoke(ctx: ServiceTaskInvokeContext): ServiceTaskInvokeResult = ServiceTaskInvokeResult()
    }

    @Test
    fun `HTTP 载体不查 SPI 目录（spiTypeKey 在场亦跳过——carrier 短路臂）`() {
        val validator = PublishBindingValidator(directory, registry())
        val issues =
            validator.validate(
                irWithServiceTask(ServiceTaskIr(ServiceTaskCarrierIr.HTTP, spiTypeKey = "notify-hook", url = "http://hook.internal/x")),
            )
        assertTrue(issues.none { it.rule == "V3_SERVICE_TASK_SPI_NOT_REGISTERED" })
    }

    @Test
    fun `子流程 start 不参与发起绑定校验（parentKey 非空过滤臂）`() {
        val validator = PublishBindingValidator(directory, registry())
        val ir =
            ProcessIr(
                ProcessIr.CURRENT_VERSION,
                "proc",
                nodes =
                    listOf(
                        IrNode("start", NodeType.START),
                        IrNode("spStart", NodeType.START, parentKey = "sp"),
                        IrNode("end", NodeType.END),
                    ),
                edges = emptyList(),
            )
        val issues = validator.validate(ir)
        // 根 start 无绑定仍拦（V2_START_BINDING elementId = start）；子流程 start（parentKey 非空）不入列
        assertTrue(issues.none { it.rule == "V2_START_BINDING" && it.elementId == "spStart" }, "发起绑定只判根作用域 start")
        assertTrue(issues.any { it.rule == "V2_START_BINDING" && it.elementId == "start" })
    }

    @Test
    fun `SPI 缺键防御早退（compiler V3 拦截面外的纵深臂）`() {
        val validator = PublishBindingValidator(directory, registry())
        val issues =
            validator.validate(
                irWithServiceTask(ServiceTaskIr(ServiceTaskCarrierIr.SPI)),
            )
        assertTrue(issues.none { it.rule == "V3_SERVICE_TASK_SPI_NOT_REGISTERED" })
    }

    @Test
    fun `目录端口缺位降级跳过（内核单测面）`() {
        val validator = PublishBindingValidator(directory)
        val issues =
            validator.validate(
                irWithServiceTask(ServiceTaskIr(ServiceTaskCarrierIr.SPI, spiTypeKey = "notify-hook")),
            )
        assertTrue(issues.none { it.rule == "V3_SERVICE_TASK_SPI_NOT_REGISTERED" })
    }
}
