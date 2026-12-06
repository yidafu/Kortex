package dev.yidafu.kortex

import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.common.spi.SpiRegistry
import dev.yidafu.kortex.common.spi.SpiTypeKeys
import dev.yidafu.kortex.flow.api.ServiceTaskInvokeContext
import dev.yidafu.kortex.flow.api.ServiceTaskInvokeResult
import dev.yidafu.kortex.flow.compiler.BpmnCompiler
import dev.yidafu.kortex.flow.core.definition.FlowDefinitionService
import dev.yidafu.kortex.flow.core.kernel.TaskState
import dev.yidafu.kortex.flow.core.kernel.command.CommandDispatcher
import dev.yidafu.kortex.flow.core.kernel.command.FlowCommand
import dev.yidafu.kortex.flow.infra.ExposedExecutionStore
import javax.sql.DataSource
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.fail
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.web.server.LocalServerPort
import org.springframework.boot.testcontainers.service.connection.ServiceConnection
import org.testcontainers.containers.PostgreSQLContainer
import org.testcontainers.junit.jupiter.Container
import org.testcontainers.junit.jupiter.Testcontainers

/**
 * T1 serviceTask 同步直执全链 IT（流程引擎核心设计 §2.3 serviceTask 卡——原仓
 * ServiceTaskExecutionIntegrationTest 锚点平移）：noop SPI 推进 / HTTP 失败 CONTINUE 不阻塞 /
 * SPI 键未备案发布拦 42271 / 已备案键发布直通。
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = ["kortex.crypto.key=it-crypto-key-0123456789abcdef"],
)
@Testcontainers
class ServiceTaskExecutionIT {
    companion object {
        @Container
        @ServiceConnection
        val postgres: PostgreSQLContainer<*> = PostgreSQLContainer("postgres:19-alpine")

        /** 最小 DI 齐备 BPMN（start→svc→task→end；svcExt = kortex:serviceTask 属性族原文） */
        private fun serviceProcessXml(
            defKey: String,
            svcExt: String,
        ): String =
            """<?xml version="1.0" encoding="UTF-8"?>
<bpmn:definitions xmlns:bpmn="http://www.omg.org/spec/BPMN/20100524/MODEL"
  xmlns:bpmndi="http://www.omg.org/spec/BPMN/20100524/DI" xmlns:kortex="http://kortex.dev/bpmn"
  targetNamespace="http://kortex.dev/k2">
<bpmn:process id="$defKey" isExecutable="true">
<bpmn:startEvent id="s"><bpmn:extensionElements><kortex:formBinding formKey="it-form"/></bpmn:extensionElements></bpmn:startEvent>
<bpmn:serviceTask id="svc"><bpmn:extensionElements>$svcExt</bpmn:extensionElements></bpmn:serviceTask>
<bpmn:userTask id="t"><bpmn:extensionElements><kortex:assignee fixedUsers="it-alice"/></bpmn:extensionElements></bpmn:userTask>
<bpmn:endEvent id="e"/>
<bpmn:sequenceFlow id="f1" sourceRef="s" targetRef="svc"/>
<bpmn:sequenceFlow id="f2" sourceRef="svc" targetRef="t"/>
<bpmn:sequenceFlow id="f3" sourceRef="t" targetRef="e"/>
</bpmn:process>
<bpmndi:BPMNDiagram id="dg1"><bpmndi:BPMNPlane id="pl1" bpmnElement="$defKey">
<bpmndi:BPMNShape id="sh_s" bpmnElement="s"/><bpmndi:BPMNShape id="sh_svc" bpmnElement="svc"/>
<bpmndi:BPMNShape id="sh_t" bpmnElement="t"/><bpmndi:BPMNShape id="sh_e" bpmnElement="e"/>
<bpmndi:BPMNEdge id="ed_f1" bpmnElement="f1"/><bpmndi:BPMNEdge id="ed_f2" bpmnElement="f2"/>
<bpmndi:BPMNEdge id="ed_f3" bpmnElement="f3"/>
</bpmndi:BPMNPlane></bpmndi:BPMNDiagram>
</bpmn:definitions>"""
    }

    @Autowired
    lateinit var dataSource: DataSource

    @Autowired
    lateinit var definitionService: FlowDefinitionService

    @Autowired
    lateinit var dispatcher: CommandDispatcher

    @Autowired
    lateinit var store: ExposedExecutionStore

    @Autowired
    lateinit var spiRegistry: SpiRegistry

    @LocalServerPort
    var port: Int = 0

    /** 表单行种子（V2_FORM_MISSING 拦截面——存在即可，未发布走 V2_FORM_NOT_PUBLISHED WARNING 不拦） */
    private fun seedForm() {
        dataSource.connection.use { conn ->
            conn.createStatement().use { stmt ->
                stmt.execute(
                    "INSERT INTO kx_form_def (form_key, name, status, create_by, create_time, update_by, update_time) " +
                        "VALUES ('it-form', 'IT 表单', 'PUBLISHED', 'sys:it', now(), 'sys:it', now()) " +
                        "ON CONFLICT (form_key) DO NOTHING",
                )
            }
        }
    }

    private fun publish(
        defKey: String,
        xml: String,
    ): Int {
        definitionService.createDefinition(defKey, defKey, actor = "sys:it")
        return definitionService.publish(defKey, xml, BpmnCompiler.COMPILER_VERSION, "sys:it").version
    }

    private fun outboxCount(eventType: String): Int =
        dataSource.connection.use { conn ->
            conn
                .createStatement()
                .executeQuery("SELECT count(*) FROM kx_outbox_event WHERE event_type = '$eventType'")
                .use { rs ->
                    rs.next()
                    rs.getInt(1)
                }
        }

    @Autowired
    lateinit var serviceTaskExecutor: dev.yidafu.kortex.flow.core.kernel.ports.ServiceTaskExecutorPort

    @Test
    fun `装配换真——执行器为 SPI·HTTP 适配器（KernelDeps noop 缺省让位）`() {
        assertTrue(serviceTaskExecutor is dev.yidafu.kortex.assembly.flow.SpiHttpServiceTaskExecutor)
    }

    @Test
    fun `noop SPI 推进——服务任务瞬态穿越停靠下游并留痕出箱`() {
        seedForm()
        val defKey = "it-svc-noop"
        publish(defKey, serviceProcessXml(defKey, "<kortex:serviceTask carrier=\"SPI\" spiTypeKey=\"noop\"/>"))
        val bk = "IT-SVC-1"
        dispatcher.dispatch(FlowCommand.Start(bk, defKey, "sys:it", "it-svc-1"))

        val snapshot = transaction { store.loadInstance(bk) } ?: fail("实例缺失：$bk")
        val task = snapshot.tasks.single()
        assertEquals("t", task.nodeKey, "服务任务瞬态穿越后停靠下游 userTask")
        assertEquals(TaskState.CREATED, task.state)
        assertEquals(1, outboxCount("flow.service.executed"), "flow.service.executed 事务尾出箱留痕")
    }

    @Test
    fun `HTTP 失败 CONTINUE 不阻塞——重试穷尽沿默认出线停靠下游`() {
        seedForm()
        val defKey = "it-svc-http"
        publish(
            defKey,
            serviceProcessXml(
                defKey,
                "<kortex:serviceTask carrier=\"HTTP\" url=\"http://127.0.0.1:1/hook\" timeoutMs=\"100\" retryCount=\"1\" failureMode=\"CONTINUE\"/>",
            ),
        )
        val bk = "IT-SVC-2"
        dispatcher.dispatch(FlowCommand.Start(bk, defKey, "sys:it", "it-svc-2"))

        val snapshot = transaction { store.loadInstance(bk) } ?: fail("实例缺失：$bk")
        assertEquals("t", snapshot.tasks.single().nodeKey, "CONTINUE = 失败告警走默认出线不阻塞")
        assertTrue(outboxCount("flow.service.executed") >= 2)
    }

    @Test
    fun `SPI 键未备案发布拦 42271`() {
        seedForm()
        val defKey = "it-svc-ghost"
        definitionService.createDefinition(defKey, defKey, actor = "sys:it")
        try {
            definitionService.publish(
                defKey,
                serviceProcessXml(defKey, "<kortex:serviceTask carrier=\"SPI\" spiTypeKey=\"ghost-hook\"/>"),
                BpmnCompiler.COMPILER_VERSION,
                "sys:it",
            )
            fail("未备案键应拦发布")
        } catch (ex: KortexException) {
            assertEquals(42271, ex.errorCode.code)
        }
    }

    @Test
    fun `已备案键发布直通并执行`() {
        seedForm()
        spiRegistry.register(SpiTypeKeys.SERVICE_TASK, "it-echo", EchoInvoker())
        val defKey = "it-svc-registered"
        publish(defKey, serviceProcessXml(defKey, "<kortex:serviceTask carrier=\"SPI\" spiTypeKey=\"it-echo\"/>"))
        val bk = "IT-SVC-3"
        dispatcher.dispatch(FlowCommand.Start(bk, defKey, "sys:it", "it-svc-3"))
        val snapshot = transaction { store.loadInstance(bk) } ?: fail("实例缺失：$bk")
        assertEquals("t", snapshot.tasks.single().nodeKey)
    }

    /** IT 专用调用方（outputs 透传投影锚） */
    private class EchoInvoker : dev.yidafu.kortex.flow.api.ServiceTaskInvoker {
        override fun invoke(ctx: ServiceTaskInvokeContext): ServiceTaskInvokeResult =
            ServiceTaskInvokeResult(
                outputs =
                    kotlinx.serialization.json.buildJsonObject {
                        put("echo", kotlinx.serialization.json.JsonPrimitive(ctx.businessKey))
                    },
            )
    }
}
