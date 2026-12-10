package dev.yidafu.kortex.flow.compiler

import io.kotest.core.spec.IsolationMode
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.booleans.shouldBeFalse
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe

/** 行为域：BPMN 边界形态族：NCName、缺 id、命名空间、作用域与缺省值。原文件名按「覆盖率补测第 N 轮」编号，无业务语义，已按被测面重命名。 */
class BpmnCompilerEdgeFormsTest :
    FunSpec({
        isolationMode = IsolationMode.InstancePerTest

        // ---- 解析与校验：引用与键的空白 / 缺失形态 ----

        test("流键非法 NCName 与幽灵引用") {
            val xml =
                BpmnXml("proc1")
                    .apply {
                        start("s")
                        end("e")
                        raw("<bpmn:sequenceFlow id=\"9f\" sourceRef=\"ghost_s\" targetRef=\"ghost_t\"/>")
                        flow("f1", "s", "e")
                    }.build()
            val outcome = compileXml(xml)
            outcome.hasRule("V1_KEY_NCNAME").shouldBeTrue()
            val dangling = outcome.issues.filter { it.rule == "V1_REF_DANGLING" }
            dangling.size shouldBe 2
        }

        test("元素缺 id 归空串且判非法 NCName") {
            val xml =
                BpmnXml("proc1")
                    .apply {
                        raw("<bpmn:startEvent/>")
                        end("e")
                        raw("<bpmn:sequenceFlow sourceRef=\"s\" targetRef=\"e\"/>")
                    }.build()
            val outcome = compileXml(xml)
            outcome.issues.count { it.rule == "V1_KEY_NCNAME" } shouldBe 2
            val parsed = BpmnParser.parse(xml).process!!
            parsed.nodes[0].id shouldBe ""
            parsed.flows[0].id shouldBe ""
        }

        test("边界缺挂接属性与空白挂接") {
            val noAttr =
                BpmnXml("proc1")
                    .apply {
                        start("s")
                        userTask("t1")
                        raw(
                            "<bpmn:boundaryEvent id=\"b1\"><bpmn:timerEventDefinition><bpmn:timeDuration>PT1H</bpmn:timeDuration></bpmn:timerEventDefinition></bpmn:boundaryEvent>",
                        )
                        end("e")
                        flow("f1", "s", "t1")
                        flow("f2", "t1", "e")
                        flow("fb", "b1", "e")
                    }.build()
            compileXml(noAttr).hasRule("V1_BOUNDARY_TARGET_MISSING").shouldBeTrue()

            val blankAttr = noAttr.replace("<bpmn:boundaryEvent id=\"b1\">", "<bpmn:boundaryEvent id=\"b1\" attachedToRef=\"  \">")
            compileXml(blankAttr).hasRule("V1_BOUNDARY_TARGET_MISSING").shouldBeTrue()
        }

        test("跨作用域流两向（自子流程内引出）") {
            val xml =
                BpmnXml("proc1")
                    .apply {
                        start("s")
                        sub("sub1") {
                            start("ss")
                            end("se")
                            flow("sf1", "ss", "se")
                        }
                        end("e")
                        flow("f1", "s", "sub1")
                        flow("f2", "sub1", "e")
                        raw("<bpmn:sequenceFlow id=\"fx\" sourceRef=\"ss\" targetRef=\"e\"/>")
                    }.build()
            val outcome = compileXml(xml)
            outcome.issues.count { it.rule == "V1_SCOPE_MISMATCH" } shouldBe 1
        }

        test("子流程作用域 start 不唯一") {
            val xml =
                BpmnXml("proc1")
                    .apply {
                        start("s")
                        sub("sub1") {
                            raw("<bpmn:startEvent id=\"a\"/>")
                            raw("<bpmn:startEvent id=\"b\"/>")
                            end("se")
                            flow("sf1", "a", "se")
                            flow("sf2", "b", "se")
                        }
                        end("e")
                        flow("f1", "s", "sub1")
                        flow("f2", "sub1", "e")
                    }.build()
            val outcome = compileXml(xml)
            val notUnique = outcome.issues.first { it.rule == "V1_START_NOT_UNIQUE" }
            notUnique.elementId shouldBe "sub1"
        }

        // ---- 事件定义白名单补面（经编译面走校验器） ----

        test("边界事件定义白名单外各形态经编译面拦截") {
            val message =
                BpmnXml("proc1")
                    .apply {
                        start("s")
                        userTask("t1")
                        boundary("b1", host = "t1", defsOverride = "<bpmn:messageEventDefinition/>")
                        end("e")
                        flow("f1", "s", "t1")
                        flow("f2", "t1", "e")
                        flow("fb", "b1", "e")
                    }.build()
            compileXml(message).hasRule("V1_EVENT_DEFINITION").shouldBeTrue()

            val emptyDefs = message.replace("<bpmn:messageEventDefinition/>", "")
            compileXml(emptyDefs).hasRule("V1_EVENT_DEFINITION").shouldBeTrue()

            val timeCycle =
                BpmnXml("proc1")
                    .apply {
                        start("s")
                        userTask("t1")
                        boundary(
                            "b1",
                            host = "t1",
                            defsOverride = "<bpmn:timerEventDefinition><bpmn:timeCycle>R/PT1H</bpmn:timeCycle></bpmn:timerEventDefinition>",
                        )
                        end("e")
                        flow("f1", "s", "t1")
                        flow("f2", "t1", "e")
                        flow("fb", "b1", "e")
                    }.build()
            compileXml(timeCycle).hasRule("V1_EVENT_DEFINITION").shouldBeTrue()
        }

        test("中间捕获 timeDate 与空时长") {
            val timeDate =
                BpmnXml("proc1")
                    .apply {
                        start("s")
                        timerCatch(
                            "w1",
                            defsOverride =
                                "<bpmn:timerEventDefinition><bpmn:timeDate>2026-01-01</bpmn:timeDate></bpmn:timerEventDefinition>",
                        )
                        end("e")
                        flow("f1", "s", "w1")
                        flow("f2", "w1", "e")
                    }.build()
            compileXml(timeDate).hasRule("V1_EVENT_DEFINITION").shouldBeTrue()

            val blankDuration =
                BpmnXml("proc1")
                    .apply {
                        start("s")
                        timerCatch("w1", duration = "")
                        end("e")
                        flow("f1", "s", "w1")
                        flow("f2", "w1", "e")
                    }.build()
            compileXml(blankDuration).hasRule("V1_TIMER_DURATION_INVALID").shouldBeTrue()
        }

        test("end 错误事件定义属 T0 语义位不拦") {
            val xml =
                BpmnXml("proc1")
                    .apply {
                        start("s")
                        end("e", defs = "<bpmn:errorEventDefinition errorRef=\"err\"/>")
                        flow("f1", "s", "e")
                    }.build()
            compileXml(xml).hasRule("V1_EVENT_DEFINITION").shouldBeFalse()
        }

        // ---- 扩展值域补面 ----

        test("approval 缺 policy 无 issue 且顺序 MI 无超时声明不拦") {
            val xml =
                BpmnXml("proc1")
                    .apply {
                        start("s")
                        userTask("t1", ext = "<kortex:approval/>", mi = true, sequential = true)
                        end("e")
                        flow("f1", "s", "t1")
                        flow("f2", "t1", "e")
                    }.build()
            val outcome = compileXml(xml)
            outcome.hasRule("V5_APPROVAL_POLICY").shouldBeFalse()
            outcome.hasRule("V5_SEQUENTIAL_MI_TIMEOUT").shouldBeFalse()
            outcome.success.shouldBeTrue()
        }

        test("formBinding 空 formKey 与 assignee 空白属性") {
            val xml =
                BpmnXml("proc1")
                    .apply {
                        start("s")
                        userTask(
                            "t1",
                            ext =
                                "<kortex:formBinding formKey=\"\"/>" +
                                    "<kortex:assignee ruleKey=\"\" role=\"\" expression=\"\"/>",
                        )
                        end("e")
                        flow("f1", "s", "t1")
                        flow("f2", "t1", "e")
                    }.build()
            val outcome = compileXml(xml)
            outcome.hasRule("V2_FORM_KEY").shouldBeTrue()
            val task = BpmnParser.parse(xml).process!!.let { p -> IrEmitter.emit(p, mutableListOf()).nodes.first { it.key == "t1" } }
            task.formBinding.shouldBeNull()
            task.assignee?.ruleKey.shouldBeNull()
            task.assignee?.role.shouldBeNull()
            task.assignee?.expression.shouldBeNull()
        }

        test("transferEnabled 非布尔与 flowConfig 空属性缺省") {
            val invalid =
                BpmnXml("proc1")
                    .apply {
                        start("s")
                        userTask("t1", ext = "<kortex:operations transferEnabled=\"maybe\"/>")
                        end("e")
                        flow("f1", "s", "t1")
                        flow("f2", "t1", "e")
                    }.build()
            compileXml(invalid).hasRule("SUBSET_ATTR_VALUE").shouldBeTrue()

            val emptyConfig =
                BpmnXml("proc1")
                    .apply {
                        flowConfig("")
                        start("s")
                        end("e")
                        flow("f1", "s", "e")
                    }.build()
            val emptyOutcome = compileXml(emptyConfig)
            emptyOutcome.issues.isEmpty().shouldBeTrue()
            emptyOutcome.ir!!.flowConfig.recallEnabled shouldBe true
        }

        // ---- 命名空间与容器形态容忍面 ----

        test("definitions 级非 process 元素被过滤") {
            val base =
                BpmnXml("proc1")
                    .apply {
                        start("s")
                        end("e")
                        flow("f1", "s", "e")
                    }.build()
            // definitions 级混入非 process 的 BPMN 元素（消息声明）——不影响单 process 解析，DI 保持齐备
            val xml = base.replace("<bpmndi:BPMNDiagram", "<bpmn:message id=\"m1\"/><bpmndi:BPMNDiagram")
            val outcome = compileXml(xml)
            outcome.success.shouldBeTrue()
        }

        test("extensionElements 内非 kortex 子元素与子流程级扩展") {
            val xml =
                BpmnXml("proc1")
                    .apply {
                        start("s", children = "<camunda:props/>")
                        sub("sub1") {
                            raw("<bpmn:extensionElements><kortex:flowConfig recallEnabled=\"true\"/></bpmn:extensionElements>")
                            start("ss")
                            end("se")
                            flow("sf1", "ss", "se")
                        }
                        end("e")
                        raw("<bpmn:extensionElements><camunda:props/><kortex:listener id=\"l\"/></bpmn:extensionElements>")
                        flow("f1", "s", "sub1")
                        flow("f2", "sub1", "e")
                    }.build()
            val outcome = compileXml(xml)
            outcome.hasRule("SUBSET_ELEMENT").shouldBeTrue()
            val parsed = BpmnParser.parse(xml).process!!
            parsed.unknownElements.map { it.localName } shouldBe listOf("flowConfig", "listener")
        }

        test("节点内杂子元素混合形态（第三方 ns、事件定义、MI、ext 共存）") {
            val xml =
                BpmnXml("proc1")
                    .apply {
                        start("s")
                        userTask(
                            "t1",
                            ext = "<camunda:props/><kortex:listener id=\"l\"/>",
                            mi = true,
                            children = "<camunda:props/><bpmn:timerEventDefinition/>",
                        )
                        end("e")
                        flow("f1", "s", "t1")
                        flow("f2", "t1", "e")
                    }.build()
            val outcome = compileXml(xml)
            val unknowns = BpmnParser.parse(xml).process!!.unknownElements
            (unknowns.any { it.localName == "listener" }).shouldBeTrue()
            (unknowns.any { it.localName == "timerEventDefinition" }).shouldBeTrue()
            outcome.hasRule("SUBSET_ELEMENT").shouldBeTrue()
        }

        test("边界与捕获事件的非 BPMN 定义子元素容忍") {
            val xml =
                BpmnXml("proc1")
                    .apply {
                        start("s")
                        userTask("t1")
                        raw(
                            "<bpmn:boundaryEvent id=\"b1\" attachedToRef=\"t1\"><camunda:timerEventDefinition/>" +
                                "<bpmn:timerEventDefinition><bpmn:timeDuration>PT1H</bpmn:timeDuration></bpmn:timerEventDefinition></bpmn:boundaryEvent>",
                        )
                        di("b1")
                        end("e")
                        flow("f1", "s", "t1")
                        flow("f2", "t1", "e")
                        flow("fb", "b1", "e")
                    }.build()
            val outcome = compileXml(xml)
            outcome.success.shouldBeTrue()
        }

        test("end 事件非 BPMN 命名空间定义子元素容忍") {
            val xml =
                BpmnXml("proc1")
                    .apply {
                        start("s")
                        end("e", defs = "<camunda:cancelEventDefinition/>")
                        flow("f1", "s", "e")
                    }.build()
            compileXml(xml).hasRule("V1_EVENT_DEFINITION").shouldBeFalse()
        }

        test("conditionExpression 空 language 属性归缺省 uel") {
            val xml =
                BpmnXml("proc1")
                    .apply {
                        start("s")
                        exclusive("gw")
                        end("a")
                        end("b")
                        flow("f1", "s", "gw")
                        flow("f2", "gw", "a", condition = "\${x == true}", language = "")
                        flow("f3", "gw", "b")
                    }.build()
            val flowParsed = BpmnParser.parse(xml).process!!.flows[1]
            flowParsed.conditionLanguage.shouldBeNull()
            compileXml(xml).hasRule("V4_LANGUAGE").shouldBeFalse()
        }

        test("网关空白 default 与空白流端点归 null") {
            val xml =
                BpmnXml("proc1")
                    .apply {
                        start("s")
                        raw("<bpmn:exclusiveGateway id=\"gw\" default=\"  \"/>")
                        end("e")
                        raw("<bpmn:sequenceFlow id=\"f1\" sourceRef=\"\" targetRef=\"\"/>")
                        flow("f2", "s", "gw")
                        flow("f3", "gw", "e")
                    }.build()
            val parsed = BpmnParser.parse(xml).process!!
            parsed.nodes
                .first { it.id == "gw" }
                .defaultFlowId
                .shouldBeNull()
            parsed.flows
                .first { it.id == "f1" }
                .sourceRef
                .shouldBeNull()
            parsed.flows
                .first { it.id == "f1" }
                .targetRef
                .shouldBeNull()
        }

        test("DI 畸形面（Edge 缺 bpmnElement、Plane 外 Shape、非 DI 命名空间图）") {
            val broken =
                BpmnXml("proc1")
                    .apply {
                        start("s")
                        end("e")
                        flow("f1", "s", "e")
                    }.build(
                        diOverride =
                            "<camunda:diagram id=\"c1\"/><bpmndi:BPMNDiagram id=\"dg1\"><bpmndi:BPMNShape id=\"sh_s\" bpmnElement=\"s\"/>" +
                                "<bpmndi:BPMNPlane id=\"pl1\" bpmnElement=\"proc1\">" +
                                "<bpmndi:BPMNEdge id=\"ed1\"/>" +
                                "<camunda:edge id=\"ed2\" bpmnElement=\"f1\"/>" +
                                "</bpmndi:BPMNPlane></bpmndi:BPMNDiagram>",
                    )
            val parsed = BpmnParser.parse(broken).process!!
            parsed.diPlanePresent.shouldBeTrue()
            parsed.diEdgeIds.isEmpty().shouldBeTrue()
            // camunda:diagram 不在 DI 命名空间——不参与 plane 判定；BPMNPlane 外的 Shape 不收
            val outcome = compileXml(broken)
            (outcome.issues.any { it.rule == "V1_DI_MISSING" && it.elementId == "f1" }).shouldBeTrue()
        }

        test("边界定时声明缺 duration 落 IR timer null") {
            val xml =
                BpmnXml("proc1")
                    .apply {
                        start("s")
                        userTask("t1")
                        boundary("b1", host = "t1", defsOverride = "<bpmn:timerEventDefinition/>")
                        end("e")
                        flow("f1", "s", "t1")
                        flow("f2", "t1", "e")
                        flow("fb", "b1", "e")
                    }.build()
            val parsed = BpmnParser.parse(xml).process!!
            val ir = IrEmitter.emit(parsed, mutableListOf())
            ir.nodes
                .first { it.key == "b1" }
                .timer
                .shouldBeNull()
        }

        test("各节点缺 id 归空串") {
            val timerDef = "<bpmn:timerEventDefinition><bpmn:timeDuration>PT1H</bpmn:timeDuration></bpmn:timerEventDefinition>"
            val xml =
                BpmnXml("proc1")
                    .apply {
                        start("s")
                        raw("<bpmn:subProcess/>")
                        raw("<bpmn:endEvent/>")
                        raw("<bpmn:userTask/>")
                        raw("<bpmn:boundaryEvent attachedToRef=\"t1\">$timerDef</bpmn:boundaryEvent>")
                        raw("<bpmn:intermediateCatchEvent>$timerDef</bpmn:intermediateCatchEvent>")
                        flow("f1", "s", "e")
                    }.build()
            val parsed = BpmnParser.parse(xml).process!!
            parsed.nodes.count { it.id.isEmpty() } shouldBe 5
        }

        test("documentation 子元素各节点容忍") {
            val xml =
                BpmnXml("proc1")
                    .apply {
                        start("s", children = "<bpmn:documentation>d</bpmn:documentation>")
                        userTask("t1", children = "<bpmn:documentation>d</bpmn:documentation>")
                        raw(
                            "<bpmn:boundaryEvent id=\"b1\" attachedToRef=\"t1\"><bpmn:documentation>d</bpmn:documentation>" +
                                "<bpmn:timerEventDefinition><bpmn:timeDuration>PT1H</bpmn:timeDuration></bpmn:timerEventDefinition></bpmn:boundaryEvent>",
                        )
                        di("b1")
                        end("e", defs = "<bpmn:documentation>d</bpmn:documentation>")
                        flow("f1", "s", "t1")
                        flow("f2", "t1", "e")
                        flow("fb", "b1", "e")
                    }.build()
            val parsed = BpmnParser.parse(xml).process!!
            parsed.unknownElements.isEmpty().shouldBeTrue()
            BpmnParser
                .parse(xml)
                .issues
                .isEmpty()
                .shouldBeTrue()
        }

        test("定时定义子元素 timeDate 与未识别形态") {
            val xml =
                BpmnXml("proc1")
                    .apply {
                        start("s")
                        userTask("t1")
                        boundary(
                            "b1",
                            host = "t1",
                            defsOverride =
                                "<bpmn:timerEventDefinition><bpmn:timeDate>2026-01-01</bpmn:timeDate></bpmn:timerEventDefinition>",
                        )
                        di("b1")
                        timerCatch("w1", defsOverride = "<bpmn:timerEventDefinition><bpmn:other/></bpmn:timerEventDefinition>")
                        end("e")
                        flow("f1", "s", "t1")
                        flow("f2", "t1", "e")
                        flow("fb", "b1", "e")
                        flow("fw", "e", "w1")
                    }.build()
            val parsed = BpmnParser.parse(xml).process!!
            val boundaryNode = parsed.nodes.first { it.id == "b1" }
            boundaryNode.timerOtherPeriod.shouldBeTrue()
            val waitNode = parsed.nodes.first { it.id == "w1" }
            waitNode.timerOtherPeriod.shouldBeFalse()
            waitNode.timerDuration.shouldBeNull()
        }

        test("条件表达式非 BPMN 命名空间被忽略") {
            val xml =
                BpmnXml("proc1")
                    .apply {
                        start("s")
                        exclusive("gw")
                        end("a")
                        end("b")
                        flow("f1", "s", "gw")
                        flow("f2", "gw", "a", condition = "\${x == true}")
                        flow("f3", "gw", "b")
                    }.build()
                    .replace(
                        "<bpmn:conditionExpression>\${x == true}</bpmn:conditionExpression>",
                        "<camunda:conditionExpression>\${x == true}</camunda:conditionExpression>",
                    )
            val parsed = BpmnParser.parse(xml).process!!
            parsed.flows[1].conditionSource.shouldBeNull()
        }

        test("网关扩展内第三方命名空间子元素忽略") {
            val xml =
                BpmnXml("proc1")
                    .apply {
                        start("s")
                        raw(
                            "<bpmn:exclusiveGateway id=\"gw\"><bpmn:extensionElements><camunda:props/></bpmn:extensionElements></bpmn:exclusiveGateway>",
                        )
                        end("e")
                        flow("f1", "s", "gw")
                        flow("f2", "gw", "e", condition = "\${x == true}")
                    }.build()
            val parsed = BpmnParser.parse(xml).process!!
            parsed.nodes
                .first { it.id == "gw" }
                .ext
                .shouldBeNull()
            parsed.unknownElements.isEmpty().shouldBeTrue()
        }

        test("assignee 属性部分缺省") {
            val xml =
                BpmnXml("proc1")
                    .apply {
                        start("s")
                        userTask("t1", ext = "<kortex:assignee ruleKey=\"only_rule\"/>")
                        userTask("t2", ext = "<kortex:assignee role=\"ROLE_X\"/>")
                        end("e")
                        flow("f1", "s", "t1")
                        flow("f2", "t1", "t2")
                        flow("f3", "t2", "e")
                    }.build()
            val parsed = BpmnParser.parse(xml).process!!
            val ir = IrEmitter.emit(parsed, mutableListOf())
            val assignee = ir.nodes.first { it.key == "t1" }.assignee
            assignee?.ruleKey shouldBe "only_rule"
            assignee?.role.shouldBeNull()
            assignee?.fixedUsers.isNullOrEmpty().shouldBeTrue()
            assignee?.expression.shouldBeNull()
            val roleOnly = ir.nodes.first { it.key == "t2" }.assignee
            roleOnly?.ruleKey.shouldBeNull()
            roleOnly?.role shouldBe "ROLE_X"
        }

        test("定时事件杂子元素与条件流杂子元素容忍") {
            val xml =
                BpmnXml("proc1")
                    .apply {
                        start("s")
                        userTask("t1")
                        raw(
                            "<bpmn:boundaryEvent id=\"b1\" attachedToRef=\"t1\">" +
                                "<bpmn:timerEventDefinition><bpmn:customPeriod>x</bpmn:customPeriod></bpmn:timerEventDefinition>" +
                                "</bpmn:boundaryEvent>",
                        )
                        di("b1")
                        raw(
                            "<bpmn:intermediateCatchEvent id=\"w1\"><bpmn:documentation>d</bpmn:documentation>" +
                                "<camunda:timerEventDefinition/>" +
                                "<bpmn:timerEventDefinition><bpmn:timeDuration>PT1H</bpmn:timeDuration></bpmn:timerEventDefinition>" +
                                "</bpmn:intermediateCatchEvent>",
                        )
                        di("w1")
                        end("e")
                        raw(
                            "<bpmn:sequenceFlow id=\"f1\" sourceRef=\"s\" targetRef=\"t1\"><bpmn:documentation>d</bpmn:documentation></bpmn:sequenceFlow>",
                        )
                        flow("f2", "t1", "w1")
                        flow("f3", "w1", "b1")
                        flow("f4", "b1", "e")
                    }.build()
            val parsed = BpmnParser.parse(xml).process!!
            val boundaryNode = parsed.nodes.first { it.id == "b1" }
            boundaryNode.eventDefs shouldBe listOf("timerEventDefinition")
            boundaryNode.timerDuration.shouldBeNull()
            val waitNode = parsed.nodes.first { it.id == "w1" }
            waitNode.eventDefs shouldBe listOf("timerEventDefinition")
            waitNode.timerDuration shouldBe "PT1H"
            parsed.flows
                .first { it.id == "f1" }
                .conditionSource
                .shouldBeNull()
            parsed.unknownElements.isEmpty().shouldBeTrue()
        }
    })
