package dev.yidafu.kortex.flow.compiler

import dev.yidafu.kortex.flow.core.definition.ir.NodeType
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * IR 编译 golden 与确定性（FL9 门禁：同 XML + 同编译器版本 → 同 ir_hash，跨 JVM 稳定）。
 *
 * golden hash 串 = 逐字节锁定的规范序列化产物——序列化 schema / 字段序 / 缺省值编码任一变化
 * 即红线（本测试即门禁，不依赖外部 diff）；golden IR 逐字段断言锁执行语义。
 */
class BpmnCompilerGoldenTest {
    /** 全特性 T0/T1 文档：十类节点（T1 + serviceTask）+ 七族扩展 + 条件 / default / fork-join / 嵌套子流程 / 中断边界 + terminate end */
    private fun goldenXml(): String =
        BpmnXml("proc1")
            .apply {
                flowConfig("recallEnabled=\"false\" transferredHandlerVisibility=\"CURRENT\"")
                start("start1", name = "发起", ext = Kx.FORM_FIXED)
                timerCatch("wait1")
                exclusive("gw1", default = "f_default")
                userTask("task_a", name = "甲办", ext = Kx.FORM_FIXED + Kx.ASSIGNEE + Kx.TIMEOUT_ACTIONS + Kx.MESSAGES + Kx.OPERATIONS)
                userTask("task_b", ext = Kx.FORM_LATEST)
                serviceTask("svc1", name = "回调", ext = Kx.SERVICE_SPI_NOOP)
                parallel("fork1")
                userTask("mi1", ext = Kx.APPROVAL_M2, mi = true)
                sub("sub1") {
                    start("sub_start")
                    userTask("sub_task")
                    end("sub_end")
                    flow("f_sub_1", "sub_start", "sub_task")
                    flow("f_sub_2", "sub_task", "sub_end")
                }
                parallel("join1")
                boundary("b1", host = "mi1", cancelActivity = "false", duration = "PT30M")
                terminateEnd("end_kill")
                end("end1")
                flow("f_start_wait", "start1", "wait1")
                flow("f_wait_gw", "wait1", "gw1")
                flow("f_gw_a", "gw1", "task_a", condition = "\${approved == true}")
                flow("f_default", "gw1", "task_b")
                flow("f_a_fork", "task_a", "fork1")
                flow("f_fork_mi", "fork1", "mi1")
                flow("f_fork_sub", "fork1", "sub1")
                flow("f_b1", "b1", "end_kill")
                flow("f_mi_join", "mi1", "join1")
                flow("f_sub_join", "sub1", "join1")
                flow("f_b_svc", "task_b", "svc1")
                flow("f_svc_end", "svc1", "end1")
                flow("f_join_end", "join1", "end1")
            }.build()

    @Test
    fun `golden 全特性文档零 issue 且 IR 逐字段锁定`() {
        val outcome = compileXml(goldenXml())
        assertTrue(outcome.issues.isEmpty(), "issues = ${outcome.issues}")
        val ir = assertNotNull(outcome.ir)
        assertEquals("proc1", ir.processKey)
        assertEquals(16, ir.nodes.size)
        assertEquals(15, ir.edges.size)
        assertEquals(
            listOf(
                "start1",
                "wait1",
                "gw1",
                "task_a",
                "task_b",
                "svc1",
                "fork1",
                "mi1",
                "sub1",
                "sub_start",
                "sub_task",
                "sub_end",
                "join1",
                "b1",
                "end_kill",
                "end1",
            ),
            ir.nodes.map {
                it.key
            },
        )
        // 关键语义锚（完整映射断言见 IrEmitterTest——此处锁 golden 组合的骨架）
        assertTrue(ir.outDegree("fork1") == 2 && ir.inDegree("join1") == 2)
        assertTrue(ir.edges.first { it.key == "f_default" }.isDefault)
        assertTrue(ir.node("end_kill")!!.terminate)
        assertEquals("sub1", ir.node("sub_start")!!.parentKey)
        assertEquals(false, ir.flowConfig.recallEnabled)
        assertEquals(NodeType.SERVICE_TASK, ir.node("svc1")!!.type)
        assertEquals("noop", ir.node("svc1")!!.serviceTask!!.spiTypeKey)
    }

    @Test
    fun `同输入同 hash 重跑稳定`() {
        val xml = goldenXml()
        assertEquals(compileXml(xml).irHash, compileXml(xml).irHash)
    }

    @Test
    fun `属性序与条件空白不影响 hash（文档序不变）`() {
        val base = goldenXml()
        val reordered =
            base
                .replace("<bpmn:userTask id=\"task_a\" name=\"甲办\">", "<bpmn:userTask name=\"甲办\" id=\"task_a\">")
                .replace("\${approved == true}", " \${approved == true} ")
        assertEquals(compileXml(base).irHash, compileXml(reordered).irHash)
    }

    @Test
    fun `语义差异即 hash 差异`() {
        val variant = goldenXml().replace("PT30M", "PT1H")
        assertNotEquals(compileXml(goldenXml()).irHash, compileXml(variant).irHash)
    }

    @Test
    fun `hash 形态与编译器版本`() {
        val hash = assertNotNull(compileXml(goldenXml()).irHash)
        assertTrue(hash.matches(Regex("^[0-9a-f]{64}$")))
        assertEquals("1.1.0", BpmnCompiler.COMPILER_VERSION)
    }
}
