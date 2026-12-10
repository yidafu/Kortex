package dev.yidafu.kortex.flow.compiler

import dev.yidafu.kortex.flow.core.definition.CompileIssueLevel
import io.kotest.assertions.withClue
import io.kotest.core.spec.IsolationMode
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.booleans.shouldBeFalse
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.shouldBe

/**
 * 发布校验编译器本地检查面（V1 图合法 / V4 条件 / V5 会签 / V3 值域 / SUBSET 值域）
 * + 级别档（保存降 WARNING、PARSE 恒 ERROR）+ fatal 门（图阶段不级联）。
 */
class BpmnValidatorTest :
    FunSpec({
        isolationMode = IsolationMode.InstancePerTest

        /** 合法线性基线（各反例在其上单点扰动） */
        fun validXml(custom: BpmnXml.() -> Unit = {}): String =
            BpmnXml("proc1")
                .apply {
                    start("s")
                    userTask("t1")
                    end("e")
                    flow("f1", "s", "t1")
                    flow("f2", "t1", "e")
                    custom()
                }.build()

        test("合法基线零 issue 出 IR") {
            val outcome = compileXml(validXml())
            outcome.issues.isEmpty().shouldBeTrue()
            outcome.success.shouldBeTrue()
            outcome.irHash!!.matches(Regex("^[0-9a-f]{64}$")).shouldBeTrue()
        }

        // ---- V1 键 / 引用 / 作用域 ----

        test("流程键缺失与不一致") {
            val blankKey = validXml().replace("id=\"proc1\"", "")
            compileXml(blankKey).hasRule("V1_PROCESS_KEY").shouldBeTrue()
            (compileXml(validXml(), expectedProcessKey = "other").hasRule("V1_PROCESS_KEY")).shouldBeTrue()
            (compileXml(validXml(), expectedProcessKey = "proc1").hasRule("V1_PROCESS_KEY")).shouldBeFalse()
        }

        test("键 NCName 与重复与节点流键冲突") {
            val badName =
                BpmnXml("proc1")
                    .apply {
                        start("1bad")
                        end("e")
                        flow("f1", "1bad", "e")
                    }.build()
            compileXml(badName).hasRule("V1_KEY_NCNAME").shouldBeTrue()

            val dupNode =
                BpmnXml("proc1")
                    .apply {
                        start("s")
                        end("e")
                        raw("<bpmn:endEvent id=\"e\"/>")
                        flow("f1", "s", "e")
                    }.build()
            compileXml(dupNode).hasRule("V1_KEY_DUPLICATE").shouldBeTrue()

            val dupFlow =
                BpmnXml("proc1")
                    .apply {
                        start("s")
                        end("e")
                        flow("f1", "s", "e")
                        raw("<bpmn:sequenceFlow id=\"f1\" sourceRef=\"s\" targetRef=\"e\"/>")
                    }.build()
            compileXml(dupFlow).hasRule("V1_KEY_DUPLICATE").shouldBeTrue()

            val overlap =
                BpmnXml("proc1")
                    .apply {
                        start("s")
                        end("e")
                        flow("e", "s", "e")
                    }.build()
            compileXml(overlap).hasRule("V1_KEY_DUPLICATE").shouldBeTrue()
        }

        test("悬空引用与跨作用域流") {
            val dangling =
                BpmnXml("proc1")
                    .apply {
                        start("s")
                        end("e")
                        raw("<bpmn:sequenceFlow id=\"f1\" sourceRef=\"s\"/>")
                        raw("<bpmn:sequenceFlow id=\"f2\" targetRef=\"e\"/>")
                        flow("f3", "s", "e")
                    }.build()
            compileXml(dangling).hasRule("V1_REF_DANGLING").shouldBeTrue()

            val crossScope =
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
                        raw("<bpmn:sequenceFlow id=\"fx\" sourceRef=\"s\" targetRef=\"se\"/>")
                    }.build()
            compileXml(crossScope).hasRule("V1_SCOPE_MISMATCH").shouldBeTrue()
        }

        test("default 边悬空与非本网关出边") {
            val missingDefault =
                BpmnXml("proc1")
                    .apply {
                        start("s")
                        exclusive("gw", default = "nope")
                        end("e")
                        flow("f1", "s", "gw")
                        flow("f2", "gw", "e")
                    }.build()
            compileXml(missingDefault).hasRule("V1_REF_DANGLING").shouldBeTrue()

            val foreignDefault =
                BpmnXml("proc1")
                    .apply {
                        start("s")
                        exclusive("gw", default = "f1")
                        end("e")
                        flow("f1", "s", "gw")
                        flow("f2", "gw", "e")
                    }.build()
            compileXml(foreignDefault).hasRule("V1_REF_DANGLING").shouldBeTrue()
        }

        test("边界挂接缺失") {
            val xml =
                BpmnXml("proc1")
                    .apply {
                        start("s")
                        userTask("t1")
                        boundary("b1", host = "ghost")
                        end("e")
                        flow("f1", "s", "t1")
                        flow("f2", "t1", "e")
                        flow("fb", "b1", "e")
                    }.build()
            compileXml(xml).hasRule("V1_BOUNDARY_TARGET_MISSING").shouldBeTrue()
        }

        test("边界宿主类型闸（2026-12-06 评审 F7——他类宿主不登记边界作业=静默死配置）") {
            // 宿主 = 排他网关：拦
            val onGateway =
                BpmnXml("proc1")
                    .apply {
                        start("s")
                        exclusive("gw")
                        userTask("t1")
                        end("e")
                        flow("f1", "s", "gw")
                        flow("f2", "gw", "t1")
                        flow("f3", "t1", "e")
                        boundary("b1", host = "gw")
                        flow("fb", "b1", "e")
                    }.build()
            compileXml(onGateway).hasRule("V1_BOUNDARY_HOST_KIND").shouldBeTrue()
            // 宿主 = userTask：放行（既有语料全形态，基线零扰动）
            val onTask = validXml { boundary("b1", host = "t1") }
            compileXml(onTask).hasRule("V1_BOUNDARY_HOST_KIND").shouldBeFalse()
        }

        test("停靠活动出边恒一（2026-12-06 评审 F1——此前多出边可过全发布闸）") {
            // serviceTask 双出边：此前运行期 KERNEL_DEFENSIVE 楔死实例
            val svcTwo =
                BpmnXml("proc1")
                    .apply {
                        start("s")
                        serviceTask("svc")
                        userTask("t1")
                        userTask("t2")
                        end("e")
                        flow("f1", "s", "svc")
                        flow("f2", "svc", "t1")
                        flow("f3", "svc", "t2")
                        flow("f4", "t1", "e")
                        flow("f5", "t2", "e")
                    }.build()
            compileXml(svcTwo).hasRule("V1_ACTIVITY_OUT_DEGREE").shouldBeTrue()
            // userTask 双出边：此前静默首边丢分支——同规则拦
            val taskTwo =
                BpmnXml("proc1")
                    .apply {
                        start("s")
                        userTask("t1")
                        userTask("t2")
                        userTask("t3")
                        end("e")
                        flow("f1", "s", "t1")
                        flow("f2", "t1", "t2")
                        flow("f3", "t1", "t3")
                        flow("f4", "t2", "e")
                        flow("f5", "t3", "e")
                    }.build()
            compileXml(taskTwo).hasRule("V1_ACTIVITY_OUT_DEGREE").shouldBeTrue()
            // 中间捕获双出边同拦（定时捕获亦走单出边推进）
            val timerTwo =
                BpmnXml("proc1")
                    .apply {
                        start("s")
                        userTask("t1")
                        timerCatch("w")
                        userTask("t2")
                        userTask("t3")
                        end("e")
                        flow("f1", "s", "t1")
                        flow("f2", "t1", "w")
                        flow("f3", "w", "t2")
                        flow("f4", "w", "t3")
                        flow("f5", "t2", "e")
                        flow("f6", "t3", "e")
                    }.build()
            compileXml(timerTwo).hasRule("V1_ACTIVITY_OUT_DEGREE").shouldBeTrue()
            // 零出边同臂（比死端判定更直接归因）
            val svcNone =
                BpmnXml("proc1")
                    .apply {
                        start("s")
                        serviceTask("svc")
                        end("e")
                        flow("f1", "s", "svc")
                    }.build()
            val noneOutcome = compileXml(svcNone)
            noneOutcome.hasRule("V1_ACTIVITY_OUT_DEGREE").shouldBeTrue()
            // 线性基线零扰动
            compileXml(validXml()).hasRule("V1_ACTIVITY_OUT_DEGREE").shouldBeFalse()
        }

        test("start 缺失与不唯一含子流程作用域") {
            val noStart =
                BpmnXml("proc1")
                    .apply {
                        raw("<bpmn:endEvent id=\"e\"/>")
                        raw("<bpmn:userTask id=\"t\"/>")
                        flow("f1", "t", "e")
                    }.build()
            compileXml(noStart).hasRule("V1_START_MISSING").shouldBeTrue()

            val twoStarts =
                BpmnXml("proc1")
                    .apply {
                        raw("<bpmn:startEvent id=\"s1\"/>")
                        raw("<bpmn:startEvent id=\"s2\"/>")
                        end("e")
                        flow("f1", "s1", "e")
                        flow("f2", "s2", "e")
                    }.build()
            compileXml(twoStarts).hasRule("V1_START_NOT_UNIQUE").shouldBeTrue()

            val subNoStart =
                BpmnXml("proc1")
                    .apply {
                        start("s")
                        sub("sub1") {
                            raw("<bpmn:endEvent id=\"se\"/>")
                        }
                        end("e")
                        flow("f1", "s", "sub1")
                        flow("f2", "sub1", "e")
                    }.build()
            compileXml(subNoStart).hasRule("V1_START_MISSING").shouldBeTrue()
        }

        // ---- V1 图遍历（fatal 净后运行） ----

        test("孤立节点与边界事件豁免") {
            val xml =
                BpmnXml("proc1")
                    .apply {
                        start("s")
                        userTask("t1")
                        boundary("b1", host = "t1")
                        end("e")
                        raw("<bpmn:userTask id=\"orphan\"/>")
                        flow("f1", "s", "t1")
                        flow("f2", "t1", "e")
                        flow("fb", "b1", "e")
                    }.build()
            val outcome = compileXml(xml)
            outcome.hasRule("V1_ORPHAN").shouldBeTrue()
            outcome.issues.first { it.rule == "V1_ORPHAN" }.elementId shouldBe "orphan"
        }

        test("fatal 门阻断图阶段不级联") {
            val xml =
                BpmnXml("proc1")
                    .apply {
                        raw("<bpmn:startEvent id=\"s\"/>")
                        raw("<bpmn:startEvent id=\"s\"/>")
                        end("e")
                        raw("<bpmn:userTask id=\"orphan\"/>")
                        flow("f1", "s", "e")
                    }.build()
            val outcome = compileXml(xml)
            outcome.hasRule("V1_KEY_DUPLICATE").shouldBeTrue()
            outcome.hasRule("V1_ORPHAN").shouldBeFalse()
        }

        test("死端与死环与合法回退环") {
            val deadEnd =
                BpmnXml("proc1")
                    .apply {
                        start("s")
                        userTask("t1")
                        end("e")
                        raw("<bpmn:userTask id=\"dead\"/>")
                        flow("f1", "s", "t1")
                        flow("f2", "t1", "dead")
                        flow("f3", "t1", "e")
                    }.build()
            val outcome = compileXml(deadEnd)
            outcome.hasRule("V1_DEAD_PATH").shouldBeTrue()
            // dead 自 start 可达（t1 → dead）——是死端而非孤立节点
            outcome.hasRule("V1_ORPHAN").shouldBeFalse()

            val deadLoop =
                BpmnXml("proc1")
                    .apply {
                        start("s")
                        userTask("t1")
                        exclusive("gw")
                        userTask("t2")
                        userTask("t3")
                        end("e")
                        flow("f1", "s", "t1")
                        flow("f2", "t1", "gw")
                        flow("f3", "gw", "t2", condition = "\${x == true}")
                        flow("f4", "gw", "t3")
                        flow("f5", "t2", "t3")
                        flow("f6", "t3", "t2")
                        flow("f7", "t3", "e")
                    }.build()
            val loopOutcome = compileXml(deadLoop)
            loopOutcome.hasRule("V1_GATEWAY_CONDITION_MISSING").shouldBeTrue()

            val legalLoop =
                BpmnXml("proc1")
                    .apply {
                        start("s")
                        userTask("t1")
                        exclusive("gw", default = "f4")
                        userTask("rework")
                        end("e")
                        flow("f1", "s", "t1")
                        flow("f2", "t1", "gw")
                        flow("f3", "gw", "rework", condition = "\${x == true}")
                        flow("f4", "gw", "e")
                        flow("f5", "rework", "t1")
                    }.build()
            compileXml(legalLoop).hasRule("V1_DEAD_PATH").shouldBeFalse()
        }

        test("排他网关非默认出线必带条件") {
            val missing =
                BpmnXml("proc1")
                    .apply {
                        start("s")
                        exclusive("gw")
                        end("a")
                        end("b")
                        flow("f1", "s", "gw")
                        flow("f2", "gw", "a")
                        flow("f3", "gw", "b", condition = "\${x == true}")
                    }.build()
            compileXml(missing).hasRule("V1_GATEWAY_CONDITION_MISSING").shouldBeTrue()

            val withDefault =
                BpmnXml("proc1")
                    .apply {
                        start("s")
                        exclusive("gw", default = "f3")
                        end("a")
                        end("b")
                        flow("f1", "s", "gw")
                        flow("f2", "gw", "a", condition = "\${x == true}")
                        flow("f3", "gw", "b")
                    }.build()
            compileXml(withDefault).hasRule("V1_GATEWAY_CONDITION_MISSING").shouldBeFalse()
        }

        test("fork join 配平") {
            val unbalanced =
                BpmnXml("proc1")
                    .apply {
                        start("s")
                        parallel("fork1")
                        userTask("ta")
                        userTask("tb")
                        parallel("join1")
                        userTask("tc")
                        end("e")
                        flow("f1", "s", "fork1")
                        flow("f2", "fork1", "ta")
                        flow("f3", "fork1", "tb")
                        flow("f4", "ta", "join1")
                        flow("f5", "tb", "tc")
                        flow("f6", "tc", "e")
                    }.build()
            compileXml(unbalanced).hasRule("V1_FORK_JOIN_UNBALANCED").shouldBeTrue()

            val balanced =
                BpmnXml("proc1")
                    .apply {
                        start("s")
                        parallel("fork1")
                        userTask("ta")
                        userTask("tb")
                        parallel("join1")
                        end("e")
                        flow("f1", "s", "fork1")
                        flow("f2", "fork1", "ta")
                        flow("f3", "fork1", "tb")
                        flow("f4", "ta", "join1")
                        flow("f5", "tb", "join1")
                        flow("f6", "join1", "e")
                    }.build()
            compileXml(balanced).hasRule("V1_FORK_JOIN_UNBALANCED").shouldBeFalse()
        }

        test("end 缺失不级联死端") {
            val xml =
                BpmnXml("proc1")
                    .apply {
                        start("s")
                        userTask("t1")
                        flow("f1", "s", "t1")
                        flow("f2", "t1", "t1")
                    }.build()
            val outcome = compileXml(xml)
            outcome.hasRule("V1_END_MISSING").shouldBeTrue()
            outcome.hasRule("V1_DEAD_PATH").shouldBeFalse()
        }

        // ---- V1 事件定义白名单 / 定时 ----

        test("事件定义白名单与定时时长值域") {
            val endBadDef =
                BpmnXml("proc1")
                    .apply {
                        start("s")
                        end("e", defs = "<bpmn:cancelEventDefinition/>")
                        flow("f1", "s", "e")
                    }.build()
            compileXml(endBadDef).hasRule("V1_EVENT_DEFINITION").shouldBeTrue()

            val endTerminateOk =
                BpmnXml("proc1")
                    .apply {
                        start("s")
                        terminateEnd("e")
                        flow("f1", "s", "e")
                    }.build()
            compileXml(endTerminateOk).hasRule("V1_EVENT_DEFINITION").shouldBeFalse()

            val badDuration =
                BpmnXml("proc1")
                    .apply {
                        start("s")
                        userTask("t1")
                        boundary("b1", host = "t1", duration = "1hour")
                        end("e")
                        flow("f1", "s", "t1")
                        flow("f2", "t1", "e")
                        flow("fb", "b1", "e")
                    }.build()
            compileXml(badDuration).hasRule("V1_TIMER_DURATION_INVALID").shouldBeTrue()

            val noDuration =
                BpmnXml("proc1")
                    .apply {
                        start("s")
                        timerCatch("w1", duration = null)
                        end("e")
                        flow("f1", "s", "w1")
                        flow("f2", "w1", "e")
                    }.build()
            val outcome = compileXml(noDuration)
            (outcome.hasRule("V1_EVENT_DEFINITION") || outcome.hasRule("V1_TIMER_DURATION_INVALID")).shouldBeTrue()
        }

        test("DI 缺失各形态") {
            val noPlane =
                BpmnXml("proc1")
                    .apply {
                        start("s")
                        end("e")
                        flow("f1", "s", "e")
                    }.build(withDi = false)
            val planeOutcome = compileXml(noPlane)
            planeOutcome.hasRule("V1_DI_MISSING").shouldBeTrue()
            (planeOutcome.issues.any { it.rule == "V1_DI_MISSING" && it.elementId == null }).shouldBeTrue()

            val missingShape =
                BpmnXml("proc1")
                    .apply {
                        start("s")
                        end("e")
                        flow("f1", "s", "e")
                    }.build(shapes = setOf("s"))
            val shapeOutcome = compileXml(missingShape)
            shapeOutcome.hasRule("V1_DI_MISSING").shouldBeTrue()
            shapeOutcome.issues.first { it.rule == "V1_DI_MISSING" && it.elementId != null }.elementId shouldBe "e"

            val missingEdge =
                BpmnXml("proc1")
                    .apply {
                        start("s")
                        end("e")
                        flow("f1", "s", "e")
                    }.build(edges = emptySet())
            (compileXml(missingEdge).issues.any { it.rule == "V1_DI_MISSING" && it.elementId == "f1" }).shouldBeTrue()
        }

        // ---- V4 条件表达式 ----

        test("V4 语言与语法") {
            val badLanguage =
                BpmnXml("proc1")
                    .apply {
                        start("s")
                        exclusive("gw")
                        end("a")
                        end("b")
                        flow("f1", "s", "gw")
                        flow("f2", "gw", "a", condition = "\${x == true}", language = "kortex-quickjs")
                        flow("f3", "gw", "b")
                    }.build()
            compileXml(badLanguage).hasRule("V4_LANGUAGE").shouldBeTrue()

            val badSyntax =
                BpmnXml("proc1")
                    .apply {
                        start("s")
                        exclusive("gw")
                        end("a")
                        end("b")
                        flow("f1", "s", "gw")
                        flow("f2", "gw", "a", condition = "x == true")
                        flow("f3", "gw", "b")
                    }.build()
            compileXml(badSyntax).hasRule("V4_CONDITION_SYNTAX").shouldBeTrue()

            val ok =
                BpmnXml("proc1")
                    .apply {
                        start("s")
                        exclusive("gw")
                        end("a")
                        end("b")
                        flow("f1", "s", "gw")
                        flow("f2", "gw", "a", condition = "\${x == true && y ge 3}")
                        flow("f3", "gw", "b")
                    }.build()
            compileXml(ok).hasRule("V4_CONDITION_SYNTAX").shouldBeFalse()
        }

        // ---- V5 会签 / 驳回配置 ----

        test("V5 approval 与 m 值域") {
            val badPolicy =
                BpmnXml("proc1")
                    .apply {
                        start("s")
                        userTask("t1", ext = "<kortex:approval policy=\"VOTE\"/>", mi = true)
                        end("e")
                        flow("f1", "s", "t1")
                        flow("f2", "t1", "e")
                    }.build()
            compileXml(badPolicy).hasRule("V5_APPROVAL_POLICY").shouldBeTrue()

            val mMissing =
                BpmnXml("proc1")
                    .apply {
                        start("s")
                        userTask("t1", ext = Kx.APPROVAL_M2, mi = true)
                        end("e")
                        flow("f1", "s", "t1")
                        flow("f2", "t1", "e")
                    }.build()
                    .replace(" m=\"2\"", "")
            compileXml(mMissing).hasRule("V5_M_RANGE").shouldBeTrue()

            val mZero = mMissing.replace("<kortex:approval policy=\"M_OF_N\"/>", "<kortex:approval policy=\"M_OF_N\" m=\"0\"/>")
            compileXml(mZero).hasRule("V5_M_RANGE").shouldBeTrue()

            val mNotNumber = mMissing.replace("<kortex:approval policy=\"M_OF_N\"/>", "<kortex:approval policy=\"M_OF_N\" m=\"two\"/>")
            compileXml(mNotNumber).hasRule("V5_M_RANGE").shouldBeTrue()

            compileXml(
                BpmnXml("proc1")
                    .apply {
                        start("s")
                        userTask("t1", ext = Kx.APPROVAL_M2, mi = true)
                        end("e")
                        flow("f1", "s", "t1")
                        flow("f2", "t1", "e")
                    }.build(),
            ).hasRule("V5_M_RANGE").shouldBeFalse()
        }

        test("V5 rejectMode 值域与驳回目标存在") {
            val badMode =
                BpmnXml("proc1")
                    .apply {
                        start("s")
                        userTask("t1", ext = "<kortex:operations rejectMode=\"BACK\"/>")
                        end("e")
                        flow("f1", "s", "t1")
                        flow("f2", "t1", "e")
                    }.build()
            compileXml(badMode).hasRule("V5_REJECT_MODE").shouldBeTrue()

            val ghostTarget =
                BpmnXml("proc1")
                    .apply {
                        start("s")
                        userTask("t1", ext = "<kortex:operations rejectToNodes=\"ghost\"/>")
                        end("e")
                        flow("f1", "s", "t1")
                        flow("f2", "t1", "e")
                    }.build()
            val outcome = compileXml(ghostTarget)
            outcome.hasRule("V5_REJECT_TARGET").shouldBeTrue()

            val okTarget = ghostTarget.replace("rejectToNodes=\"ghost\"", "rejectToNodes=\"t1, e\"")
            compileXml(okTarget).hasRule("V5_REJECT_TARGET").shouldBeFalse()
        }

        test("V5 顺序 MI × 超时自动动作拦截") {
            val blocked =
                BpmnXml("proc1")
                    .apply {
                        start("s")
                        userTask("t1", ext = Kx.TIMEOUT_ACTIONS, mi = true, sequential = true)
                        end("e")
                        flow("f1", "s", "t1")
                        flow("f2", "t1", "e")
                    }.build()
            compileXml(blocked).hasRule("V5_SEQUENTIAL_MI_TIMEOUT").shouldBeTrue()

            val parallelMiOk =
                BpmnXml("proc1")
                    .apply {
                        start("s")
                        userTask("t1", ext = Kx.TIMEOUT_ACTIONS, mi = true)
                        end("e")
                        flow("f1", "s", "t1")
                        flow("f2", "t1", "e")
                    }.build()
            compileXml(parallelMiOk).hasRule("V5_SEQUENTIAL_MI_TIMEOUT").shouldBeFalse()

            val remindOnlyOk =
                BpmnXml("proc1")
                    .apply {
                        start("s")
                        userTask("t1", ext = Kx.TIMEOUT_REMIND_ONLY, mi = true, sequential = true)
                        end("e")
                        flow("f1", "s", "t1")
                        flow("f2", "t1", "e")
                    }.build()
            compileXml(remindOnlyOk).hasRule("V5_SEQUENTIAL_MI_TIMEOUT").shouldBeFalse()
        }

        // ---- V3 / SUBSET 值域 ----

        test("V3 timeoutAction 值域") {
            val invalid =
                BpmnXml("proc1")
                    .apply {
                        start("s")
                        userTask("t1", ext = "<kortex:timeoutAction actions=\"REMIND,NUKE\"/>")
                        end("e")
                        flow("f1", "s", "t1")
                        flow("f2", "t1", "e")
                    }.build()
            compileXml(invalid).hasRule("V3_TIMEOUT_ACTION_VALUE").shouldBeTrue()

            val missing = invalid.replace("actions=\"REMIND,NUKE\"", "")
            compileXml(missing).hasRule("V3_TIMEOUT_ACTION_VALUE").shouldBeTrue()
        }

        test("SUBSET 属性值域（cancelActivity 布尔、message 空段、flowConfig）") {
            val badCancel =
                BpmnXml("proc1")
                    .apply {
                        start("s")
                        userTask("t1")
                        boundary("b1", host = "t1", cancelActivity = "yes")
                        end("e")
                        flow("f1", "s", "t1")
                        flow("f2", "t1", "e")
                        flow("fb", "b1", "e")
                    }.build()
            compileXml(badCancel).hasRule("SUBSET_ATTR_VALUE").shouldBeTrue()

            val blankMessages =
                BpmnXml("proc1")
                    .apply {
                        start("s")
                        userTask("t1", ext = "<kortex:messageRuleKeys keys=\"m1,,m2\"/>")
                        end("e")
                        flow("f1", "s", "t1")
                        flow("f2", "t1", "e")
                    }.build()
            compileXml(blankMessages).hasRule("SUBSET_ATTR_VALUE").shouldBeTrue()

            val badConfig =
                BpmnXml("proc1")
                    .apply {
                        flowConfig("recallEnabled=\"sure\" transferredHandlerVisibility=\"REMOVED\"")
                        start("s")
                        end("e")
                        flow("f1", "s", "e")
                    }.build()
            val outcome = compileXml(badConfig)
            outcome.issues.count { it.rule == "SUBSET_ATTR_VALUE" } shouldBe 2

            val goodConfig =
                BpmnXml("proc1")
                    .apply {
                        flowConfig("recallEnabled=\"false\" transferredHandlerVisibility=\"CURRENT\"")
                        start("s")
                        end("e")
                        flow("f1", "s", "e")
                    }.build()
            compileXml(goodConfig).issues.isEmpty().shouldBeTrue()
        }

        // ---- 级别档与门面出口 ----

        test("保存档规则级降 WARNING 且出 IR，PARSE 恒 ERROR") {
            val invalid = compileXml(validXml().replace("targetRef=\"e\"", "targetRef=\"ghost\""), saveMode = true)
            // 命中锚（防空集恒真）：下方 all-WARNING 对空 issue 集恒真，必须先证注入的悬挂引用确有 issue
            // （规则发射点 = BpmnValidator.kt:137 「顺序流 targetRef 悬空」）
            withClue("悬挂 targetRef 必须产出 V1_REF_DANGLING") { (invalid.issues.any { it.rule == "V1_REF_DANGLING" }).shouldBeTrue() }
            (invalid.issues.all { it.level == CompileIssueLevel.WARNING }).shouldBeTrue()
            invalid.success.shouldBeTrue()

            val unparseable = compileXml("not xml", saveMode = true)
            unparseable.success.shouldBeFalse()
            withClue("不可解析必须落 PARSE_XML（BpmnParser.kt:42）") { (unparseable.issues.any { it.rule == "PARSE_XML" }).shouldBeTrue() }
            (unparseable.issues.all { it.level == CompileIssueLevel.ERROR }).shouldBeTrue()

            val publishMode = compileXml(validXml().replace("targetRef=\"e\"", "targetRef=\"ghost\""))
            publishMode.success.shouldBeFalse()
            withClue("发布档同一 issue 必须在场（防空集恒真）") { (publishMode.issues.any { it.rule == "V1_REF_DANGLING" }).shouldBeTrue() }
            (publishMode.issues.none { it.level == CompileIssueLevel.WARNING }).shouldBeTrue()
            (publishMode.issues.all { it.level == CompileIssueLevel.ERROR }).shouldBeTrue()
        }
    })
