package dev.yidafu.kortex.flow.compiler

import dev.yidafu.kortex.flow.core.definition.CompileIssue
import dev.yidafu.kortex.flow.core.definition.ir.NodeType
import dev.yidafu.kortex.flow.core.definition.ir.ProcessIr
import dev.yidafu.kortex.flow.core.definition.ir.RejectModeIr
import dev.yidafu.kortex.flow.core.definition.ir.VersionPolicyIr
import io.kotest.core.spec.IsolationMode
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe

/** IR 映射（typed 投影 + 值域容错缺省）与 V2 绑定值域 issue */
class IrEmitterTest :
    FunSpec({
        isolationMode = IsolationMode.InstancePerTest

        fun emitOf(xml: String): Pair<ProcessIr, List<String>> {
            val parsed = BpmnParser.parse(xml).process.shouldNotBeNull()
            val issues = mutableListOf<CompileIssue>()
            val ir = IrEmitter.emit(parsed, issues)
            return ir to issues.map { it.rule }
        }

        fun nodeOf(
            ir: ProcessIr,
            key: String,
        ) = ir.nodes.first { it.key == key }

        test("全类型映射与文档序") {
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
            issues.shouldBeEmpty()

            ir.irVersion shouldBe 1
            ir.processKey shouldBe "p1"
            ir.nodes.map { it.key } shouldBe
                listOf("s", "w", "gw", "t1", "fork", "mi1", "sub1", "ss", "st", "se", "join", "b", "kill", "e")
            nodeOf(ir, "s").type shouldBe NodeType.START
            nodeOf(ir, "w").type shouldBe NodeType.INTERMEDIATE_TIMER
            nodeOf(ir, "w").timer?.timeDuration shouldBe "PT10M"
            nodeOf(ir, "gw").type shouldBe NodeType.EXCLUSIVE_GATEWAY
            nodeOf(ir, "t1").type shouldBe NodeType.USER_TASK
            nodeOf(ir, "mi1").type shouldBe NodeType.MI_TASK
            nodeOf(ir, "sub1").type shouldBe NodeType.SUBPROCESS
            nodeOf(ir, "b").type shouldBe NodeType.BOUNDARY_TIMER
            nodeOf(ir, "b").cancelActivity shouldBe false
            nodeOf(ir, "b").attachedTo shouldBe "mi1"
            nodeOf(ir, "e").type shouldBe NodeType.END
            nodeOf(ir, "e").terminate shouldBe false
            nodeOf(ir, "kill").terminate shouldBe true
            nodeOf(ir, "ss").parentKey shouldBe "sub1"

            val task = nodeOf(ir, "t1")
            task.formBinding?.versionPolicy shouldBe VersionPolicyIr.FIXED
            task.formBinding?.fixedVersion shouldBe 2
            task.formBinding?.formVersion.shouldBeNull()
            task.assignee?.ruleKey shouldBe "rule_dispatch"
            task.assignee?.fixedUsers shouldBe listOf("u1", "u2")
            task.timeout?.actions?.map { it.name } shouldBe listOf("REMIND", "URGE")
            task.messageRuleKeys shouldBe listOf("msg_created", "msg_done")
            task.operations?.rejectMode shouldBe RejectModeIr.TERMINATE
            task.operations?.rejectEnabled shouldBe false

            val mi = nodeOf(ir, "mi1")
            mi.approval?.policy?.name shouldBe "M_OF_N"
            mi.approval?.m shouldBe 2
            mi.approval?.sequential shouldBe false

            ir.edges.size shouldBe 13
            val conditionEdge = ir.edges.first { it.key == "fa" }
            conditionEdge.condition?.language shouldBe "uel"
            conditionEdge.condition?.source shouldBe "\${ok == true}"
            val defaultEdge = ir.edges.first { it.key == "fd" }
            defaultEdge.isDefault shouldBe true
            conditionEdge.isDefault shouldBe false
            ir.flowConfig.recallEnabled shouldBe false
            ir.flowConfig.transferredHandlerVisibility.name shouldBe "CURRENT"
        }

        test("V2 绑定值域容错缺省") {
            val noKey =
                BpmnXml("p1")
                    .apply {
                        start("s", ext = "<kortex:formBinding/>")
                        end("e")
                        flow("f1", "s", "e")
                    }.build()
            emitOf(noKey).let { (ir, issues) ->
                issues shouldContain "V2_FORM_KEY"
                nodeOf(ir, "s").formBinding.shouldBeNull()
            }

            val badPolicy = noKey.replace("<kortex:formBinding/>", "<kortex:formBinding formKey=\"fk\" versionPolicy=\"PIN\"/>")
            emitOf(badPolicy).let { (ir, issues) ->
                issues shouldContain "V2_VERSION_POLICY"
                nodeOf(ir, "s").formBinding?.versionPolicy shouldBe VersionPolicyIr.FOLLOW_LATEST
            }

            val fixedNoVersion = noKey.replace("<kortex:formBinding/>", "<kortex:formBinding formKey=\"fk\" versionPolicy=\"FIXED\"/>")
            emitOf(fixedNoVersion).let { (ir, issues) ->
                issues shouldContain "V2_VERSION_POLICY"
                nodeOf(ir, "s").formBinding?.versionPolicy shouldBe VersionPolicyIr.FIXED
            }

            val badFixed = noKey.replace("<kortex:formBinding/>", "<kortex:formBinding formKey=\"fk\" fixedVersion=\"x\"/>")
            emitOf(badFixed).let { (ir, issues) ->
                issues shouldContain "V2_VERSION_POLICY"
                nodeOf(ir, "s").formBinding?.fixedVersion.shouldBeNull()
            }
        }

        test("V2 合法声明无 issue") {
            val xml =
                BpmnXml("p1")
                    .apply {
                        start("s", ext = Kx.FORM_LATEST)
                        end("e")
                        flow("f1", "s", "e")
                    }.build()
            emitOf(xml).let { (_, issues) -> issues.shouldBeEmpty() }
        }

        test("扩展容错映射（非法值落缺省不记 emitter issue 的面）") {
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
            issues.none { it.startsWith("V5") || it.startsWith("V3") } shouldBe true
            val task = nodeOf(ir, "t1")
            task.approval?.policy?.name shouldBe "ALL"
            task.approval?.m.shouldBeNull()
            task.operations?.rejectMode shouldBe RejectModeIr.JUMP
            task.timeout?.actions.isNullOrEmpty() shouldBe true
        }

        test("operations 布尔值域与缺省") {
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
            issues.count { it == "SUBSET_ATTR_VALUE" } shouldBe 1
            nodeOf(ir, "t1").operations?.rejectEnabled shouldBe true
            nodeOf(ir, "t1").operations?.transferEnabled shouldBe false
            nodeOf(ir, "t2").operations?.rejectEnabled shouldBe true
            nodeOf(ir, "t2").operations?.transferEnabled shouldBe true
        }

        test("flowConfig 值域容错缺省") {
            val xml =
                BpmnXml("p1")
                    .apply {
                        flowConfig("recallEnabled=\"maybe\" transferredHandlerVisibility=\"REMOVED\"")
                        start("s")
                        end("e")
                        flow("f1", "s", "e")
                    }.build()
            val (ir, issues) = emitOf(xml)
            issues.count { it == "SUBSET_ATTR_VALUE" } shouldBe 2
            ir.flowConfig.recallEnabled shouldBe true
            ir.flowConfig.transferredHandlerVisibility.name shouldBe "ALL"
        }

        test("boundary 缺省 cancelActivity 与悬空引用容错") {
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
            emitOf(xml).let { (ir, _) -> nodeOf(ir, "b").cancelActivity shouldBe true }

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
                edge.source shouldBe ""
                edge.target shouldBe ""
            }
        }

        test("MI 无 approval 缺省 ALL 与非 MI 不落 approval") {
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
            nodeOf(ir, "mi1").approval?.policy?.name shouldBe "ALL"
            nodeOf(ir, "t2").approval.shouldBeNull()
        }

        test("语言显式声明与非法语言仍原样进 IR") {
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
                ir.edges
                    .first { it.key == "f2" }
                    .condition
                    ?.language shouldBe "kortex-quickjs"
            }
        }
    })
