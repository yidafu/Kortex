package dev.yidafu.kortex.flow.compiler

import dev.yidafu.kortex.flow.core.definition.CompileIssueLevel
import io.kotest.assertions.withClue
import io.kotest.core.spec.IsolationMode
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe

/** 解析层：PARSE_*（恒 ERROR）与 SUBSET_*（白名单外不吞）+ 结构保真 */
class BpmnParserTest :
    FunSpec({
        isolationMode = IsolationMode.InstancePerTest

        fun linearXml(): String =
            BpmnXml("proc1")
                .apply {
                    start("s")
                    end("t")
                    flow("f1", "s", "t")
                }.build()

        test("malformed xml 与 DOCTYPE 拒收") {
            val malformed = BpmnParser.parse("not xml at all")
            malformed.process.shouldBeNull()
            malformed.issues.map { it.rule } shouldBe listOf("PARSE_XML")
            malformed.issues.all { it.message.contains("解析失败") } shouldBe true

            val withDoctype = linearXml().replace("<bpmn:definitions", "<!DOCTYPE bpmn:definitions [<!ENTITY e \"x\">]><bpmn:definitions")
            val doctype = BpmnParser.parse(withDoctype)
            doctype.process.shouldBeNull()
            doctype.issues.map { it.rule } shouldBe listOf("PARSE_DOCTYPE")
        }

        test("根非 definitions 与 process 缺失或多于一个") {
            val badRoot = BpmnParser.parse("<foo/>")
            badRoot.process.shouldBeNull()
            badRoot.issues.map { it.rule } shouldBe listOf("PARSE_ROOT")

            val noProcess = BpmnXml("proc1").build().replace(Regex("<bpmn:process.*</bpmn:process>"), "")
            val missing = BpmnParser.parse(noProcess)
            missing.process.shouldBeNull()
            missing.issues.map { it.rule } shouldBe listOf("PARSE_PROCESS_MISSING")

            val two = linearXml().replace("</bpmn:process>", "</bpmn:process><bpmn:process id=\"p2\"/>")
            BpmnParser.parse(two).issues.map { it.rule } shouldBe listOf("PARSE_PROCESS_MULTIPLE")
        }

        test("process id 缺省空白归 null 属性读取保真") {
            val blankId = linearXml().replace("id=\"proc1\"", "id=\"  \"")
            BpmnParser
                .parse(blankId)
                .process
                ?.processKey
                .shouldBeNull()

            val parsed = BpmnParser.parse(linearXml()).process.shouldNotBeNull()
            parsed.processKey shouldBe "proc1"
            parsed.nodes.size shouldBe 2
            parsed.flows.size shouldBe 1
            parsed.nodes[0].kind shouldBe NodeKind.START_EVENT
            parsed.nodes[1].kind shouldBe NodeKind.END_EVENT
            parsed.diPlanePresent shouldBe true
            parsed.diShapeIds shouldBe setOf("s", "t")
            parsed.diEdgeIds shouldBe setOf("f1")
        }

        test("越层元素与容忍元素") {
            val xml =
                BpmnXml("proc1")
                    .apply {
                        start("s")
                        end("t")
                        // serviceTask 已随 T1 收编入白名单（serviceTask 专项用例见 BpmnServiceTaskTest）——
                        // callActivity 仍为 T1 未实现词汇，作越层代表例
                        raw("<bpmn:callActivity id=\"ca\" calledElement=\"other\"/>")
                        raw("<bpmn:laneSet id=\"ls\"/>")
                        raw("<camunda:properties id=\"cp\"/>")
                        raw("<kortex:listener id=\"lnr\"/>")
                        raw("<bpmn:documentation>doc</bpmn:documentation>")
                        flow("f1", "s", "t")
                    }.build()
            val outcome = BpmnParser.parse(xml)
            // 解析层只记清单；SUBSET_ELEMENT issue 由校验器统一换算（级联面单点）
            val unknowns = outcome.process?.unknownElements.orEmpty()
            // callActivity / laneSet 记 SUBSET；camunda 第三方 ns 容忍跳过；kortex 直挂容器记 SUBSET；documentation 容忍
            unknowns.map { it.localName } shouldBe listOf("callActivity", "laneSet", "listener")
            val compiled = compileXml(xml)
            compiled.issues.count { it.rule == "SUBSET_ELEMENT" } shouldBe 3
            compiled.issues.all { it.level == CompileIssueLevel.ERROR } shouldBe true
        }

        test("kortex dispatch 扩展 = R15-4 白名单（free payload 另路编译免 SUBSET_ELEMENT）") {
            val dispatchExt =
                "<kortex:dispatch>{\"nodeKey\":\"t1\",\"steps\":[" +
                    "{\"dispatcher\":\"PERSON\",\"config\":{\"user\":\"a\"}}]}</kortex:dispatch>"
            val xml =
                BpmnXml("proc1")
                    .apply {
                        start("s")
                        userTask("t1", ext = dispatchExt)
                        end("e")
                        flow("f1", "s", "t1")
                        flow("f2", "t1", "e")
                    }.build()
            val outcome = BpmnParser.parse(xml)
            withClue("dispatch 不入 unknown 清单") {
                outcome.process
                    ?.unknownElements
                    .orEmpty()
                    .shouldBeEmpty()
            }
            val compiled = compileXml(xml)
            compiled.issues.count { it.rule == "SUBSET_ELEMENT" } shouldBe 0
        }

        test("MI 宿主限定与 loopCardinality 不开放") {
            val xml =
                BpmnXml("proc1")
                    .apply {
                        start("s")
                        userTask("t1", mi = true, miChildren = "<bpmn:loopCardinality>3</bpmn:loopCardinality>")
                        raw("<bpmn:parallelGateway id=\"pg\"><bpmn:multiInstanceLoopCharacteristics/></bpmn:parallelGateway>")
                        end("e")
                        flow("f1", "s", "t1")
                        flow("f2", "t1", "pg")
                        flow("f3", "pg", "e")
                    }.build()
            val outcome = BpmnParser.parse(xml)
            outcome.issues.map { it.rule } shouldBe listOf("SUBSET_MI_CARDINALITY", "SUBSET_MI_HOST")
            val task =
                outcome.process
                    .shouldNotBeNull()
                    .nodes
                    .first { it.id == "t1" }
            task.mi shouldBe true
            task.miSequential shouldBe false
        }

        test("MI 顺序标记读取") {
            val xml =
                BpmnXml("proc1")
                    .apply {
                        start("s")
                        userTask("t1", mi = true, sequential = true)
                        end("e")
                        flow("f1", "s", "t1")
                        flow("f2", "t1", "e")
                    }.build()
            val task =
                BpmnParser
                    .parse(xml)
                    .process
                    .shouldNotBeNull()
                    .nodes
                    .first { it.id == "t1" }
            task.miSequential shouldBe true
        }

        test("扩展重复声明与宿主白名单") {
            val xml =
                BpmnXml("proc1")
                    .apply {
                        start("s")
                        userTask("t1", ext = "${Kx.FORM_LATEST} ${Kx.FORM_FIXED}")
                        raw(
                            "<bpmn:exclusiveGateway id=\"gw\"><bpmn:extensionElements><kortex:assignee ruleKey=\"r\"/></bpmn:extensionElements></bpmn:exclusiveGateway>",
                        )
                        end("e")
                        flow("f1", "s", "t1")
                        flow("f2", "t1", "gw")
                        flow("f3", "gw", "e")
                    }.build()
            val outcome = BpmnParser.parse(xml)
            outcome.issues.map { it.rule } shouldBe listOf("SUBSET_EXT_DUPLICATE")
            val process = outcome.process.shouldNotBeNull()
            val task = process.nodes.first { it.id == "t1" }
            task.ext?.formBinding?.keys shouldBe setOf("formKey")
            val gw = process.nodes.first { it.id == "gw" }
            gw.ext.shouldBeNull()
            process.unknownElements.map { it.localName } shouldBe listOf("assignee")
        }

        test("flowConfig 读取与重复声明") {
            val xml =
                BpmnXml("proc1")
                    .apply {
                        flowConfig("recallEnabled=\"true\" transferredHandlerVisibility=\"CURRENT\"")
                        start("s")
                        end("t")
                        flow("f1", "s", "t")
                    }.build()
            val config =
                BpmnParser
                    .parse(xml)
                    .process
                    .shouldNotBeNull()
                    .flowConfig
                    .shouldNotBeNull()
            config.attrs["recallEnabled"] shouldBe "true"
            config.attrs["transferredHandlerVisibility"] shouldBe "CURRENT"

            val duplicated =
                xml.replace(
                    "<bpmn:extensionElements><kortex:flowConfig recallEnabled=\"true\" transferredHandlerVisibility=\"CURRENT\"/></bpmn:extensionElements>",
                    "<bpmn:extensionElements><kortex:flowConfig recallEnabled=\"true\"/></bpmn:extensionElements>" +
                        "<bpmn:extensionElements><kortex:flowConfig recallEnabled=\"false\"/></bpmn:extensionElements>",
                )
            BpmnParser.parse(duplicated).issues.map { it.rule } shouldBe listOf("SUBSET_EXT_DUPLICATE")
        }

        test("子流程嵌套作用域与越层事件定义") {
            val xml =
                BpmnXml("proc1")
                    .apply {
                        start("s", children = "<bpmn:timerEventDefinition/>")
                        sub("sub1") {
                            start("ss")
                            end("se")
                            flow("sf1", "ss", "se")
                        }
                        end("t")
                        flow("f1", "s", "sub1")
                        flow("f2", "sub1", "t")
                    }.build()
            val outcome = BpmnParser.parse(xml)
            val process = outcome.process.shouldNotBeNull()
            process.unknownElements.map { it.localName } shouldBe listOf("timerEventDefinition")
            val sub = process.nodes.first { it.id == "ss" }
            sub.parentKey shouldBe "sub1"
            val subFlow = process.flows.first()
            subFlow.parentKey shouldBe "sub1"
        }

        test("boundary 与 intermediate 事件定义读取") {
            val xml =
                BpmnXml("proc1")
                    .apply {
                        start("s")
                        userTask("t1")
                        boundary("b1", host = "t1", defsOverride = "<bpmn:messageEventDefinition/>")
                        timerCatch(
                            "w1",
                            defsOverride = "<bpmn:timerEventDefinition><bpmn:timeCycle>R/PT1H</bpmn:timeCycle></bpmn:timerEventDefinition>",
                        )
                        end("e")
                        flow("f1", "s", "t1")
                        flow("f2", "t1", "w1")
                        flow("f3", "w1", "e")
                        flow("fb", "b1", "e")
                    }.build()
            val nodes =
                BpmnParser
                    .parse(xml)
                    .process
                    ?.nodes
                    .orEmpty()
            val boundaryNode = nodes.first { it.id == "b1" }
            boundaryNode.eventDefs shouldBe listOf("messageEventDefinition")
            boundaryNode.timerDuration.shouldBeNull()
            val waitNode = nodes.first { it.id == "w1" }
            waitNode.timerOtherPeriod shouldBe true
            waitNode.eventDefs shouldBe listOf("timerEventDefinition")
        }

        test("条件正文与 language 属性读取") {
            val xml =
                BpmnXml("proc1")
                    .apply {
                        start("s")
                        exclusive("gw")
                        end("a")
                        end("b")
                        flow("f1", "s", "gw")
                        flow("f2", "gw", "a", condition = "\${x == true}", language = "uel")
                        flow("f3", "gw", "b", condition = "  ")
                    }.build()
            val flows =
                BpmnParser
                    .parse(xml)
                    .process
                    ?.flows
                    .orEmpty()
            flows[1].conditionSource shouldBe "\${x == true}"
            flows[1].conditionLanguage shouldBe "uel"
            flows[2].conditionSource.shouldBeNull()
            flows[2].conditionLanguage.shouldBeNull()
            flows[0].conditionSource.shouldBeNull()
        }

        test("DI 反例与畸形 DI 容忍") {
            val noPlane =
                BpmnXml("proc1")
                    .apply {
                        start("s")
                        end("t")
                        flow("f1", "s", "t")
                    }.build(diOverride = "<bpmndi:BPMNDiagram id=\"dg\"/>")
            val parsedNoPlane = BpmnParser.parse(noPlane).process.shouldNotBeNull()
            parsedNoPlane.diPlanePresent shouldBe false
            parsedNoPlane.diShapeIds.shouldBeEmpty()

            val brokenDi =
                BpmnXml("proc1")
                    .apply {
                        start("s")
                        end("t")
                        flow("f1", "s", "t")
                    }.build(
                        diOverride =
                            "<bpmndi:BPMNDiagram id=\"dg\"><bpmndi:BPMNPlane id=\"pl\" bpmnElement=\"proc1\">" +
                                "<bpmndi:BPMNShape id=\"x\"/>" +
                                "<bpmndi:BPMNShape id=\"y\" bpmnElement=\"s\"/>" +
                                "<camunda:label id=\"z\"/>" +
                                "<bpmndi:BPMNLabel id=\"l\"/>" +
                                "</bpmndi:BPMNPlane></bpmndi:BPMNDiagram>",
                    )
            val parsed = BpmnParser.parse(brokenDi).process.shouldNotBeNull()
            parsed.diPlanePresent shouldBe true
            parsed.diShapeIds shouldBe setOf("s")
            parsed.diEdgeIds.shouldBeEmpty()
        }
    })
