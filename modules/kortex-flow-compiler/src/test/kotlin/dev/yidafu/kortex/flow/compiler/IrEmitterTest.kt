package dev.yidafu.kortex.flow.compiler

import dev.yidafu.kortex.flow.core.definition.CompileIssue
import dev.yidafu.kortex.flow.core.definition.ir.NodeType
import dev.yidafu.kortex.flow.core.definition.ir.ProcessIr
import dev.yidafu.kortex.flow.core.definition.ir.RejectModeIr
import dev.yidafu.kortex.flow.core.definition.ir.VersionPolicyIr
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** IR 映射（typed 投影 + 值域容错缺省）与 V2 绑定值域 issue */
class IrEmitterTest {
    private fun emitOf(xml: String): Pair<ProcessIr, List<String>> {
        val parsed = BpmnParser.parse(xml).process
        assertNotNull(parsed)
        val issues = mutableListOf<CompileIssue>()
        val ir = IrEmitter.emit(parsed, issues)
        return ir to issues.map { it.rule }
    }

    private fun nodeOf(
        ir: ProcessIr,
        key: String,
    ) = ir.nodes.first { it.key == key }

    @Test
    fun `全类型映射与文档序`() {
        val xml =
            BpmnXml("p1")
                .apply {
                    flowConfig("recallEnabled=\"false\" transferredHandlerVisibility=\"CURRENT\"")
                    start("s", ext = Kx.FORM_FIXED)
                    timerCatch("w")
                    exclusive("gw", default = "fd")
                    userTask("t1", ext = Kx.FORM_FIXED + Kx.ASSIGNEE + Kx.TIMEOUT_ACTIONS + Kx.MESSAGES + Kx.OPERATIONS)
                    parallel("fork")
                    userTask("mi1", ext = Kx.APPROVAL_M2, mi = true)
                    sub("sub1") {
                        start("ss")
                        userTask("st")
                        end("se")
                        flow("sf1", "ss", "st")
                        flow("sf2", "st", "se")
                    }
                    parallel("join")
                    boundary("b", host = "mi1", cancelActivity = "false")
                    terminateEnd("kill")
                    end("e")
                    flow("fs", "s", "w")
                    flow("fw", "w", "gw")
                    flow("fa", "gw", "t1", condition = "\${ok == true}")
                    flow("fd", "gw", "e")
                    flow("ft", "t1", "fork")
                    flow("fm", "fork", "mi1")
                    flow("fsu", "fork", "sub1")
                    flow("fj1", "mi1", "join")
                    flow("fj2", "sub1", "join")
                    flow("fj3", "join", "e")
                    flow("fb", "b", "kill")
                }.build()
        val (ir, issues) = emitOf(xml)
        assertTrue(issues.isEmpty())

        assertEquals(1, ir.irVersion)
        assertEquals("p1", ir.processKey)
        assertEquals(
            listOf("s", "w", "gw", "t1", "fork", "mi1", "sub1", "ss", "st", "se", "join", "b", "kill", "e"),
            ir.nodes.map { it.key },
        )
        assertEquals(NodeType.START, nodeOf(ir, "s").type)
        assertEquals(NodeType.INTERMEDIATE_TIMER, nodeOf(ir, "w").type)
        assertEquals("PT10M", nodeOf(ir, "w").timer?.timeDuration)
        assertEquals(NodeType.EXCLUSIVE_GATEWAY, nodeOf(ir, "gw").type)
        assertEquals(NodeType.USER_TASK, nodeOf(ir, "t1").type)
        assertEquals(NodeType.MI_TASK, nodeOf(ir, "mi1").type)
        assertEquals(NodeType.SUBPROCESS, nodeOf(ir, "sub1").type)
        assertEquals(NodeType.BOUNDARY_TIMER, nodeOf(ir, "b").type)
        assertEquals(false, nodeOf(ir, "b").cancelActivity)
        assertEquals("mi1", nodeOf(ir, "b").attachedTo)
        assertEquals(NodeType.END, nodeOf(ir, "e").type)
        assertTrue(!nodeOf(ir, "e").terminate)
        assertTrue(nodeOf(ir, "kill").terminate)
        assertEquals("sub1", nodeOf(ir, "ss").parentKey)

        val task = nodeOf(ir, "t1")
        assertEquals(VersionPolicyIr.FIXED, task.formBinding?.versionPolicy)
        assertEquals(2, task.formBinding?.fixedVersion)
        assertNull(task.formBinding?.formVersion)
        assertEquals("rule_dispatch", task.assignee?.ruleKey)
        assertEquals(listOf("u1", "u2"), task.assignee?.fixedUsers)
        assertEquals(listOf("REMIND", "URGE"), task.timeout?.actions?.map { it.name })
        assertEquals(listOf("msg_created", "msg_done"), task.messageRuleKeys)
        assertEquals(RejectModeIr.TERMINATE, task.operations?.rejectMode)
        assertEquals(false, task.operations?.rejectEnabled)

        val mi = nodeOf(ir, "mi1")
        assertEquals("M_OF_N", mi.approval?.policy?.name)
        assertEquals(2, mi.approval?.m)
        assertEquals(false, mi.approval?.sequential)

        assertEquals(13, ir.edges.size)
        val conditionEdge = ir.edges.first { it.key == "fa" }
        assertEquals("uel", conditionEdge.condition?.language)
        assertEquals("\${ok == true}", conditionEdge.condition?.source)
        val defaultEdge = ir.edges.first { it.key == "fd" }
        assertTrue(defaultEdge.isDefault)
        assertTrue(!conditionEdge.isDefault)
        assertEquals(ir.flowConfig.recallEnabled, false)
        assertEquals(ir.flowConfig.transferredHandlerVisibility.name, "CURRENT")
    }

    @Test
    fun `V2 绑定值域容错缺省`() {
        val noKey =
            BpmnXml("p1")
                .apply {
                    start("s", ext = "<kortex:formBinding/>")
                    end("e")
                    flow("f1", "s", "e")
                }.build()
        emitOf(noKey).let { (ir, issues) ->
            assertTrue("V2_FORM_KEY" in issues)
            assertNull(nodeOf(ir, "s").formBinding)
        }

        val badPolicy = noKey.replace("<kortex:formBinding/>", "<kortex:formBinding formKey=\"fk\" versionPolicy=\"PIN\"/>")
        emitOf(badPolicy).let { (ir, issues) ->
            assertTrue("V2_VERSION_POLICY" in issues)
            assertEquals(VersionPolicyIr.FOLLOW_LATEST, nodeOf(ir, "s").formBinding?.versionPolicy)
        }

        val fixedNoVersion = noKey.replace("<kortex:formBinding/>", "<kortex:formBinding formKey=\"fk\" versionPolicy=\"FIXED\"/>")
        emitOf(fixedNoVersion).let { (ir, issues) ->
            assertTrue("V2_VERSION_POLICY" in issues)
            assertEquals(VersionPolicyIr.FIXED, nodeOf(ir, "s").formBinding?.versionPolicy)
        }

        val badFixed = noKey.replace("<kortex:formBinding/>", "<kortex:formBinding formKey=\"fk\" fixedVersion=\"x\"/>")
        emitOf(badFixed).let { (ir, issues) ->
            assertTrue("V2_VERSION_POLICY" in issues)
            assertNull(nodeOf(ir, "s").formBinding?.fixedVersion)
        }
    }

    @Test
    fun `V2 合法声明无 issue`() {
        val xml =
            BpmnXml("p1")
                .apply {
                    start("s", ext = Kx.FORM_LATEST)
                    end("e")
                    flow("f1", "s", "e")
                }.build()
        emitOf(xml).let { (_, issues) -> assertTrue(issues.isEmpty()) }
    }

    @Test
    fun `扩展容错映射（非法值落缺省不记 emitter issue 的面）`() {
        val xml =
            BpmnXml("p1")
                .apply {
                    start("s")
                    userTask(
                        "t1",
                        ext =
                            "<kortex:approval policy=\"VOTE\" m=\"x\"/>" +
                                "<kortex:operations rejectMode=\"BACK\"/>" +
                                "<kortex:timeoutAction actions=\"REMIND,NOPE\"/>",
                        mi = true,
                    )
                    end("e")
                    flow("f1", "s", "t1")
                    flow("f2", "t1", "e")
                }.build()
        val (ir, issues) = emitOf(xml)
        // V5 / V3 值域由 validator 记；emitter 容错落缺省
        assertTrue(issues.none { it.startsWith("V5") || it.startsWith("V3") })
        val task = nodeOf(ir, "t1")
        assertEquals("ALL", task.approval?.policy?.name)
        assertNull(task.approval?.m)
        assertEquals(RejectModeIr.JUMP, task.operations?.rejectMode)
        assertTrue(task.timeout?.actions.isNullOrEmpty())
    }

    @Test
    fun `operations 布尔值域与缺省`() {
        val xml =
            BpmnXml("p1")
                .apply {
                    start("s")
                    userTask("t1", ext = "<kortex:operations rejectEnabled=\"sure\" transferEnabled=\"false\"/>")
                    userTask("t2", ext = "<kortex:operations/>")
                    end("e")
                    flow("f1", "s", "t1")
                    flow("f2", "t1", "t2")
                    flow("f3", "t2", "e")
                }.build()
        val (ir, issues) = emitOf(xml)
        assertEquals(1, issues.count { it == "SUBSET_ATTR_VALUE" })
        assertEquals(true, nodeOf(ir, "t1").operations?.rejectEnabled)
        assertEquals(false, nodeOf(ir, "t1").operations?.transferEnabled)
        assertEquals(true, nodeOf(ir, "t2").operations?.rejectEnabled)
        assertEquals(true, nodeOf(ir, "t2").operations?.transferEnabled)
    }

    @Test
    fun `flowConfig 值域容错缺省`() {
        val xml =
            BpmnXml("p1")
                .apply {
                    flowConfig("recallEnabled=\"maybe\" transferredHandlerVisibility=\"REMOVED\"")
                    start("s")
                    end("e")
                    flow("f1", "s", "e")
                }.build()
        val (ir, issues) = emitOf(xml)
        assertEquals(2, issues.count { it == "SUBSET_ATTR_VALUE" })
        assertEquals(true, ir.flowConfig.recallEnabled)
        assertEquals("ALL", ir.flowConfig.transferredHandlerVisibility.name)
    }

    @Test
    fun `boundary 缺省 cancelActivity 与悬空引用容错`() {
        val xml =
            BpmnXml("p1")
                .apply {
                    start("s")
                    userTask("t1")
                    boundary("b", host = "t1")
                    end("e")
                    flow("f1", "s", "t1")
                    flow("f2", "t1", "e")
                    flow("fb", "b", "e")
                }.build()
        emitOf(xml).let { (ir, _) -> assertEquals(true, nodeOf(ir, "b").cancelActivity) }

        val dangling =
            BpmnXml("p1")
                .apply {
                    start("s")
                    end("e")
                    raw("<bpmn:sequenceFlow id=\"fz\"/>")
                    flow("f1", "s", "e")
                }.build()
        emitOf(dangling).let { (ir, _) ->
            val edge = ir.edges.first { it.key == "fz" }
            assertEquals("", edge.source)
            assertEquals("", edge.target)
        }
    }

    @Test
    fun `MI 无 approval 缺省 ALL 与非 MI 不落 approval`() {
        val xml =
            BpmnXml("p1")
                .apply {
                    start("s")
                    userTask("mi1", mi = true)
                    userTask("t2")
                    end("e")
                    flow("f1", "s", "mi1")
                    flow("f2", "mi1", "t2")
                    flow("f3", "t2", "e")
                }.build()
        val (ir, _) = emitOf(xml)
        assertEquals("ALL", nodeOf(ir, "mi1").approval?.policy?.name)
        assertNull(nodeOf(ir, "t2").approval)
    }

    @Test
    fun `语言显式声明与非法语言仍原样进 IR`() {
        val xml =
            BpmnXml("p1")
                .apply {
                    start("s")
                    exclusive("gw")
                    end("a")
                    end("b")
                    flow("f1", "s", "gw")
                    flow("f2", "gw", "a", condition = "\${x == true}", language = "kortex-quickjs")
                    flow("f3", "gw", "b")
                }.build()
        emitOf(xml).let { (ir, _) ->
            assertEquals(
                "kortex-quickjs",
                ir.edges
                    .first { it.key == "f2" }
                    .condition
                    ?.language,
            )
        }
    }
}
