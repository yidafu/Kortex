package dev.yidafu.kortex.flow.compiler

import dev.yidafu.kortex.flow.core.definition.ir.NodeType
import dev.yidafu.kortex.flow.core.definition.ir.ServiceTaskCarrierIr
import dev.yidafu.kortex.flow.core.definition.ir.ServiceTaskFailureModeIr
import dev.yidafu.kortex.flow.core.definition.ir.ServiceTaskIr
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** T1 serviceTask 编译面（解析收录 + typed 映射 + V3 静态值域六规则——流程引擎核心设计 §2.3 卡） */
internal class BpmnServiceTaskTest {
    private fun linearServiceTask(vararg ext: String): String =
        BpmnXml("proc1")
            .apply {
                start("s")
                serviceTask("svc", name = "notify", ext = ext.joinToString(""))
                end("e")
                flow("f1", "s", "svc")
                flow("f2", "svc", "e")
            }.build()

    @Test
    fun `SPI noop 收录与 typed 映射`() {
        val outcome = compileXml(linearServiceTask(Kx.SERVICE_SPI_NOOP))
        assertTrue(outcome.success, "rules=${outcome.rules()}")
        val node = outcome.ir!!.nodes.first { it.key == "svc" }
        assertEquals(NodeType.SERVICE_TASK, node.type)
        val st: ServiceTaskIr = requireNotNull(node.serviceTask)
        assertEquals(ServiceTaskCarrierIr.SPI, st.carrier)
        assertEquals("noop", st.spiTypeKey)
        assertEquals("POST", st.method)
        assertEquals(3000, st.timeoutMs)
        assertEquals(0, st.retryCount)
        assertEquals(ServiceTaskFailureModeIr.CONTINUE, st.failureMode)
        assertNull(st.url)
        assertNull(st.requestMapping)
    }

    @Test
    fun `HTTP 全属性映射`() {
        val outcome = compileXml(linearServiceTask(Kx.SERVICE_HTTP))
        assertTrue(outcome.success, "rules=${outcome.rules()}")
        val st: ServiceTaskIr =
            requireNotNull(
                outcome.ir!!
                    .nodes
                    .first { it.key == "svc" }
                    .serviceTask,
            )
        assertEquals(ServiceTaskCarrierIr.HTTP, st.carrier)
        assertEquals("http://127.0.0.1:1/hook", st.url)
        assertEquals("PUT", st.method)
        assertEquals(500, st.timeoutMs)
        assertEquals(1, st.retryCount)
        assertEquals("""{"k":"v"}""", st.requestMapping)
        assertEquals("{}", st.responseMapping)
    }

    @Test
    fun `无扩展 = 缺省 SPI 携行面 + SPI_KEY 拦发布`() {
        val outcome = compileXml(linearServiceTask())
        assertTrue(outcome.hasRule("V3_SERVICE_TASK_SPI_KEY"))
        assertEquals(listOf("V3_SERVICE_TASK_SPI_KEY"), outcome.errorRules())
        assertNull(outcome.ir)
    }

    @Test
    fun `保存档双档降级（V3 静态值域随 saveMode 降 WARNING）`() {
        val outcome = compileXml(linearServiceTask(), saveMode = true)
        assertTrue(outcome.success, "保存档 WARNING 不拦草稿")
        assertEquals(listOf("V3_SERVICE_TASK_SPI_KEY"), outcome.issues.map { it.rule })
        assertEquals(
            "WARNING",
            outcome.issues
                .single()
                .level.name,
        )
    }

    @Test
    fun `carrier 值域外`() {
        val ext = "<kortex:serviceTask carrier=\"MQ\" spiTypeKey=\"noop\"/>"
        val outcome = compileXml(linearServiceTask(ext))
        assertTrue(outcome.hasRule("V3_SERVICE_TASK_CARRIER"))
        // 发布档 ERROR 拦截；容错缺省（SPI 落 IR）只在保存档降级后生效
        assertEquals(listOf("V3_SERVICE_TASK_CARRIER"), outcome.errorRules())
        assertNull(outcome.ir)
        val saved = compileXml(linearServiceTask(ext), saveMode = true)
        assertTrue(saved.success, "保存档降 WARNING 落缺省 SPI")
        assertEquals(
            ServiceTaskCarrierIr.SPI,
            saved.ir!!
                .nodes
                .first { it.key == "svc" }
                .serviceTask!!
                .carrier,
        )
    }

    @Test
    fun `HTTP 缺 url`() {
        val ext = "<kortex:serviceTask carrier=\"HTTP\"/>"
        val outcome = compileXml(linearServiceTask(ext))
        assertTrue(outcome.hasRule("V3_SERVICE_TASK_HTTP_URL"))
        assertEquals(listOf("V3_SERVICE_TASK_HTTP_URL"), outcome.errorRules())
    }

    @Test
    fun `timeoutMs 非法与非正两支`() {
        val bad = compileXml(linearServiceTask("<kortex:serviceTask carrier=\"SPI\" spiTypeKey=\"noop\" timeoutMs=\"abc\"/>"))
        assertTrue(bad.hasRule("V3_SERVICE_TASK_TIMEOUT"))
        val zero = compileXml(linearServiceTask("<kortex:serviceTask carrier=\"SPI\" spiTypeKey=\"noop\" timeoutMs=\"0\"/>"))
        assertTrue(zero.hasRule("V3_SERVICE_TASK_TIMEOUT"))
    }

    @Test
    fun `retryCount 值域 0–10（负数 非整数 超上界三拦，边界 10 合法）`() {
        val negative = compileXml(linearServiceTask("<kortex:serviceTask carrier=\"SPI\" spiTypeKey=\"noop\" retryCount=\"-1\"/>"))
        assertTrue(negative.hasRule("V3_SERVICE_TASK_RETRY"))
        val text = compileXml(linearServiceTask("<kortex:serviceTask carrier=\"SPI\" spiTypeKey=\"noop\" retryCount=\"x\"/>"))
        assertTrue(text.hasRule("V3_SERVICE_TASK_RETRY"))
        // 上界闸（评审 F6——命令事务内同步重试，防单命令串行万级 HTTP）
        val over = compileXml(linearServiceTask("<kortex:serviceTask carrier=\"SPI\" spiTypeKey=\"noop\" retryCount=\"11\"/>"))
        assertTrue(over.hasRule("V3_SERVICE_TASK_RETRY"))
        val boundary = compileXml(linearServiceTask("<kortex:serviceTask carrier=\"SPI\" spiTypeKey=\"noop\" retryCount=\"10\"/>"))
        assertFalse(boundary.hasRule("V3_SERVICE_TASK_RETRY"), "rules=${boundary.rules()}")
        assertTrue(boundary.success)
    }

    @Test
    fun `failureMode 值域外与 ROUTE 随错误边界批拦（两支同规则）`() {
        val route = compileXml(linearServiceTask("<kortex:serviceTask carrier=\"SPI\" spiTypeKey=\"noop\" failureMode=\"ROUTE\"/>"))
        assertTrue(route.hasRule("V3_SERVICE_TASK_FAILURE_MODE"))
        val garbage = compileXml(linearServiceTask("<kortex:serviceTask carrier=\"SPI\" spiTypeKey=\"noop\" failureMode=\"SILENT\"/>"))
        assertTrue(garbage.hasRule("V3_SERVICE_TASK_FAILURE_MODE"))
    }

    @Test
    fun `failureMode 显式 CONTINUE 合法落 IR`() {
        val outcome =
            compileXml(linearServiceTask("<kortex:serviceTask carrier=\"SPI\" spiTypeKey=\"noop\" failureMode=\"CONTINUE\"/>"))
        assertTrue(outcome.success, "rules=${outcome.rules()}")
        assertEquals(
            ServiceTaskFailureModeIr.CONTINUE,
            outcome.ir!!
                .nodes
                .first { it.key == "svc" }
                .serviceTask!!
                .failureMode,
        )
    }

    @Test
    fun `空串属性容错——blank spiTypeKey 与 url 与 method 逐一`() {
        val blankKey = compileXml(linearServiceTask("<kortex:serviceTask carrier=\"SPI\" spiTypeKey=\"\"/>"))
        assertTrue(blankKey.hasRule("V3_SERVICE_TASK_SPI_KEY"), "blank = 缺席口径")
        val blankUrl = compileXml(linearServiceTask("<kortex:serviceTask carrier=\"HTTP\" url=\"\"/>"))
        assertTrue(blankUrl.hasRule("V3_SERVICE_TASK_HTTP_URL"), "blank url = 缺席口径")
        val blankMethod =
            compileXml(linearServiceTask("<kortex:serviceTask carrier=\"SPI\" spiTypeKey=\"noop\" method=\"\"/>"), saveMode = true)
        assertTrue(blankMethod.success)
        assertEquals(
            "POST",
            blankMethod.ir!!
                .nodes
                .first { it.key == "svc" }
                .serviceTask!!
                .method,
            "blank method 落缺省",
        )
    }

    @Test
    fun `serviceTask 直挂子元素三支——非 BPMN 容忍、事件定义记 SUBSET、其他 BPMN 落 else`() {
        // 子元素噪声三元组：camunda 第三方 / BPMN 事件定义 / BPMN 其余元素
        val noise =
            "<camunda:properties id=\"cp\"/>" +
                "<bpmn:messageEventDefinition id=\"med\"/>" +
                "<bpmn:ioSpecification id=\"io\"/>"
        val xml =
            BpmnXml("proc1")
                .apply {
                    start("s")
                    serviceTask(
                        "svc",
                        ext = Kx.SERVICE_SPI_NOOP,
                        children = noise,
                    )
                    end("e")
                    flow("f1", "s", "svc")
                    flow("f2", "svc", "e")
                }.build()
        val outcome = compileXml(xml)
        // 直挂事件定义 = recordUnknown（SUBSET_ELEMENT 拦发布）；camunda 第三方容忍；ioSpecification else 容忍
        assertTrue(outcome.hasRule("SUBSET_ELEMENT"))
        val unknowns =
            BpmnParser
                .parse(xml)
                .process
                ?.unknownElements
                .orEmpty()
                .map { it.localName }
        assertEquals(listOf("messageEventDefinition"), unknowns)
    }

    @Test
    fun `无 id 服务任务解析容错（orEmpty 缺省臂）`() {
        val xml =
            BpmnXml("proc1")
                .apply {
                    start("s")
                    raw("<bpmn:serviceTask/>")
                    end("e")
                    flow("f1", "s", "e")
                }.build()
        val parsed = BpmnParser.parse(xml)
        assertEquals(
            "",
            parsed.process!!
                .nodes
                .first { it.kind == NodeKind.SERVICE_TASK }
                .id,
        )
    }

    @Test
    fun `MI 不随服务任务开放`() {
        val xml =
            BpmnXml("proc1")
                .apply {
                    start("s")
                    serviceTask("svc", ext = Kx.SERVICE_SPI_NOOP, mi = true)
                    end("e")
                    flow("f1", "s", "svc")
                    flow("f2", "svc", "e")
                }.build()
        val outcome = compileXml(xml)
        assertTrue(outcome.hasRule("SUBSET_MI_HOST"))
    }

    @Test
    fun `family 重复声明记 SUBSET_EXT_DUPLICATE（保留首个 + 发布档拦截）`() {
        val outcome = compileXml(linearServiceTask(Kx.SERVICE_SPI_NOOP, Kx.SERVICE_SPI_NOOP))
        assertTrue(outcome.hasRule("SUBSET_EXT_DUPLICATE"))
        assertEquals(listOf("SUBSET_EXT_DUPLICATE"), outcome.errorRules())
        assertNull(outcome.ir)
        val saved = compileXml(linearServiceTask(Kx.SERVICE_SPI_NOOP, Kx.SERVICE_SPI_NOOP), saveMode = true)
        assertTrue(saved.success, "保存档降 WARNING 保留首个声明落 IR")
    }

    @Test
    fun `userTask 宿主携 serviceTask family 免 SUBSET（family 白名单按元素族收录）`() {
        val xml =
            BpmnXml("proc1")
                .apply {
                    start("s")
                    userTask("t1", ext = Kx.SERVICE_SPI_NOOP)
                    end("e")
                    flow("f1", "s", "t1")
                    flow("f2", "t1", "e")
                }.build()
        val outcome = compileXml(xml)
        assertTrue(outcome.success, "rules=${outcome.rules()}")
        assertNull(
            outcome.ir!!
                .nodes
                .first { it.key == "t1" }
                .serviceTask,
            "userTask 不消费 serviceTask 族",
        )
    }
}
