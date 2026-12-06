package dev.yidafu.kortex.flow.compiler

import dev.yidafu.kortex.flow.core.definition.CompileIssueLevel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * 发布校验编译器本地检查面（V1 图合法 / V4 条件 / V5 会签 / V3 值域 / SUBSET 值域）
 * + 级别档（保存降 WARNING、PARSE 恒 ERROR）+ fatal 门（图阶段不级联）。
 */
class BpmnValidatorTest {
    /** 合法线性基线（各反例在其上单点扰动） */
    private fun validXml(custom: BpmnXml.() -> Unit = {}): String =
        BpmnXml("proc1")
            .apply {
                start("s")
                userTask("t1")
                end("e")
                flow("f1", "s", "t1")
                flow("f2", "t1", "e")
                custom()
            }.build()

    @Test
    fun `合法基线零 issue 出 IR`() {
        val outcome = compileXml(validXml())
        assertTrue(outcome.issues.isEmpty())
        assertTrue(outcome.success)
        assertTrue(outcome.irHash!!.matches(Regex("^[0-9a-f]{64}$")))
    }

    // ---- V1 键 / 引用 / 作用域 ----

    @Test
    fun `流程键缺失与不一致`() {
        val blankKey = validXml().replace("id=\"proc1\"", "")
        assertTrue(compileXml(blankKey).hasRule("V1_PROCESS_KEY"))
        assertTrue(compileXml(validXml(), expectedProcessKey = "other").hasRule("V1_PROCESS_KEY"))
        assertFalse(compileXml(validXml(), expectedProcessKey = "proc1").hasRule("V1_PROCESS_KEY"))
    }

    @Test
    fun `键 NCName 与重复与节点流键冲突`() {
        val badName =
            BpmnXml("proc1")
                .apply {
                    start("1bad")
                    end("e")
                    flow("f1", "1bad", "e")
                }.build()
        assertTrue(compileXml(badName).hasRule("V1_KEY_NCNAME"))

        val dupNode =
            BpmnXml("proc1")
                .apply {
                    start("s")
                    end("e")
                    raw("<bpmn:endEvent id=\"e\"/>")
                    flow("f1", "s", "e")
                }.build()
        assertTrue(compileXml(dupNode).hasRule("V1_KEY_DUPLICATE"))

        val dupFlow =
            BpmnXml("proc1")
                .apply {
                    start("s")
                    end("e")
                    flow("f1", "s", "e")
                    raw("<bpmn:sequenceFlow id=\"f1\" sourceRef=\"s\" targetRef=\"e\"/>")
                }.build()
        assertTrue(compileXml(dupFlow).hasRule("V1_KEY_DUPLICATE"))

        val overlap =
            BpmnXml("proc1")
                .apply {
                    start("s")
                    end("e")
                    flow("e", "s", "e")
                }.build()
        assertTrue(compileXml(overlap).hasRule("V1_KEY_DUPLICATE"))
    }

    @Test
    fun `悬空引用与跨作用域流`() {
        val dangling =
            BpmnXml("proc1")
                .apply {
                    start("s")
                    end("e")
                    raw("<bpmn:sequenceFlow id=\"f1\" sourceRef=\"s\"/>")
                    raw("<bpmn:sequenceFlow id=\"f2\" targetRef=\"e\"/>")
                    flow("f3", "s", "e")
                }.build()
        assertTrue(compileXml(dangling).hasRule("V1_REF_DANGLING"))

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
        assertTrue(compileXml(crossScope).hasRule("V1_SCOPE_MISMATCH"))
    }

    @Test
    fun `default 边悬空与非本网关出边`() {
        val missingDefault =
            BpmnXml("proc1")
                .apply {
                    start("s")
                    exclusive("gw", default = "nope")
                    end("e")
                    flow("f1", "s", "gw")
                    flow("f2", "gw", "e")
                }.build()
        assertTrue(compileXml(missingDefault).hasRule("V1_REF_DANGLING"))

        val foreignDefault =
            BpmnXml("proc1")
                .apply {
                    start("s")
                    exclusive("gw", default = "f1")
                    end("e")
                    flow("f1", "s", "gw")
                    flow("f2", "gw", "e")
                }.build()
        assertTrue(compileXml(foreignDefault).hasRule("V1_REF_DANGLING"))
    }

    @Test
    fun `边界挂接缺失`() {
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
        assertTrue(compileXml(xml).hasRule("V1_BOUNDARY_TARGET_MISSING"))
    }

    @Test
    fun `边界宿主类型闸（2026-12-06 评审 F7——他类宿主不登记边界作业=静默死配置）`() {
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
        assertTrue(compileXml(onGateway).hasRule("V1_BOUNDARY_HOST_KIND"))
        // 宿主 = userTask：放行（既有语料全形态，基线零扰动）
        val onTask = validXml { boundary("b1", host = "t1") }
        assertFalse(compileXml(onTask).hasRule("V1_BOUNDARY_HOST_KIND"))
    }

    @Test
    fun `停靠活动出边恒一（2026-12-06 评审 F1——此前多出边可过全发布闸）`() {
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
        assertTrue(compileXml(svcTwo).hasRule("V1_ACTIVITY_OUT_DEGREE"))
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
        assertTrue(compileXml(taskTwo).hasRule("V1_ACTIVITY_OUT_DEGREE"))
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
        assertTrue(compileXml(timerTwo).hasRule("V1_ACTIVITY_OUT_DEGREE"))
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
        assertTrue(noneOutcome.hasRule("V1_ACTIVITY_OUT_DEGREE"))
        // 线性基线零扰动
        assertFalse(compileXml(validXml()).hasRule("V1_ACTIVITY_OUT_DEGREE"))
    }

    @Test
    fun `start 缺失与不唯一含子流程作用域`() {
        val noStart =
            BpmnXml("proc1")
                .apply {
                    raw("<bpmn:endEvent id=\"e\"/>")
                    raw("<bpmn:userTask id=\"t\"/>")
                    flow("f1", "t", "e")
                }.build()
        assertTrue(compileXml(noStart).hasRule("V1_START_MISSING"))

        val twoStarts =
            BpmnXml("proc1")
                .apply {
                    raw("<bpmn:startEvent id=\"s1\"/>")
                    raw("<bpmn:startEvent id=\"s2\"/>")
                    end("e")
                    flow("f1", "s1", "e")
                    flow("f2", "s2", "e")
                }.build()
        assertTrue(compileXml(twoStarts).hasRule("V1_START_NOT_UNIQUE"))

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
        assertTrue(compileXml(subNoStart).hasRule("V1_START_MISSING"))
    }

    // ---- V1 图遍历（fatal 净后运行） ----

    @Test
    fun `孤立节点与边界事件豁免`() {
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
        assertTrue(outcome.hasRule("V1_ORPHAN"))
        assertEquals("orphan", outcome.issues.first { it.rule == "V1_ORPHAN" }.elementId)
    }

    @Test
    fun `fatal 门阻断图阶段不级联`() {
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
        assertTrue(outcome.hasRule("V1_KEY_DUPLICATE"))
        assertFalse(outcome.hasRule("V1_ORPHAN"))
    }

    @Test
    fun `死端与死环与合法回退环`() {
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
        assertTrue(outcome.hasRule("V1_DEAD_PATH"))
        // dead 自 start 可达（t1 → dead）——是死端而非孤立节点
        assertFalse(outcome.hasRule("V1_ORPHAN"))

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
        assertTrue(loopOutcome.hasRule("V1_GATEWAY_CONDITION_MISSING"))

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
        assertFalse(compileXml(legalLoop).hasRule("V1_DEAD_PATH"))
    }

    @Test
    fun `排他网关非默认出线必带条件`() {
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
        assertTrue(compileXml(missing).hasRule("V1_GATEWAY_CONDITION_MISSING"))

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
        assertFalse(compileXml(withDefault).hasRule("V1_GATEWAY_CONDITION_MISSING"))
    }

    @Test
    fun `fork join 配平`() {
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
        assertTrue(compileXml(unbalanced).hasRule("V1_FORK_JOIN_UNBALANCED"))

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
        assertFalse(compileXml(balanced).hasRule("V1_FORK_JOIN_UNBALANCED"))
    }

    @Test
    fun `end 缺失不级联死端`() {
        val xml =
            BpmnXml("proc1")
                .apply {
                    start("s")
                    userTask("t1")
                    flow("f1", "s", "t1")
                    flow("f2", "t1", "t1")
                }.build()
        val outcome = compileXml(xml)
        assertTrue(outcome.hasRule("V1_END_MISSING"))
        assertFalse(outcome.hasRule("V1_DEAD_PATH"))
    }

    // ---- V1 事件定义白名单 / 定时 ----

    @Test
    fun `事件定义白名单与定时时长值域`() {
        val endBadDef =
            BpmnXml("proc1")
                .apply {
                    start("s")
                    end("e", defs = "<bpmn:cancelEventDefinition/>")
                    flow("f1", "s", "e")
                }.build()
        assertTrue(compileXml(endBadDef).hasRule("V1_EVENT_DEFINITION"))

        val endTerminateOk =
            BpmnXml("proc1")
                .apply {
                    start("s")
                    terminateEnd("e")
                    flow("f1", "s", "e")
                }.build()
        assertFalse(compileXml(endTerminateOk).hasRule("V1_EVENT_DEFINITION"))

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
        assertTrue(compileXml(badDuration).hasRule("V1_TIMER_DURATION_INVALID"))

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
        assertTrue(outcome.hasRule("V1_EVENT_DEFINITION") || outcome.hasRule("V1_TIMER_DURATION_INVALID"))
    }

    @Test
    fun `DI 缺失各形态`() {
        val noPlane =
            BpmnXml("proc1")
                .apply {
                    start("s")
                    end("e")
                    flow("f1", "s", "e")
                }.build(withDi = false)
        val planeOutcome = compileXml(noPlane)
        assertTrue(planeOutcome.hasRule("V1_DI_MISSING"))
        assertTrue(planeOutcome.issues.any { it.rule == "V1_DI_MISSING" && it.elementId == null })

        val missingShape =
            BpmnXml("proc1")
                .apply {
                    start("s")
                    end("e")
                    flow("f1", "s", "e")
                }.build(shapes = setOf("s"))
        val shapeOutcome = compileXml(missingShape)
        assertTrue(shapeOutcome.hasRule("V1_DI_MISSING"))
        assertEquals("e", shapeOutcome.issues.first { it.rule == "V1_DI_MISSING" && it.elementId != null }.elementId)

        val missingEdge =
            BpmnXml("proc1")
                .apply {
                    start("s")
                    end("e")
                    flow("f1", "s", "e")
                }.build(edges = emptySet())
        assertTrue(compileXml(missingEdge).issues.any { it.rule == "V1_DI_MISSING" && it.elementId == "f1" })
    }

    // ---- V4 条件表达式 ----

    @Test
    fun `V4 语言与语法`() {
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
        assertTrue(compileXml(badLanguage).hasRule("V4_LANGUAGE"))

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
        assertTrue(compileXml(badSyntax).hasRule("V4_CONDITION_SYNTAX"))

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
        assertFalse(compileXml(ok).hasRule("V4_CONDITION_SYNTAX"))
    }

    // ---- V5 会签 / 驳回配置 ----

    @Test
    fun `V5 approval 与 m 值域`() {
        val badPolicy =
            BpmnXml("proc1")
                .apply {
                    start("s")
                    userTask("t1", ext = "<kortex:approval policy=\"VOTE\"/>", mi = true)
                    end("e")
                    flow("f1", "s", "t1")
                    flow("f2", "t1", "e")
                }.build()
        assertTrue(compileXml(badPolicy).hasRule("V5_APPROVAL_POLICY"))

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
        assertTrue(compileXml(mMissing).hasRule("V5_M_RANGE"))

        val mZero = mMissing.replace("<kortex:approval policy=\"M_OF_N\"/>", "<kortex:approval policy=\"M_OF_N\" m=\"0\"/>")
        assertTrue(compileXml(mZero).hasRule("V5_M_RANGE"))

        val mNotNumber = mMissing.replace("<kortex:approval policy=\"M_OF_N\"/>", "<kortex:approval policy=\"M_OF_N\" m=\"two\"/>")
        assertTrue(compileXml(mNotNumber).hasRule("V5_M_RANGE"))

        assertFalse(
            compileXml(
                BpmnXml("proc1")
                    .apply {
                        start("s")
                        userTask("t1", ext = Kx.APPROVAL_M2, mi = true)
                        end("e")
                        flow("f1", "s", "t1")
                        flow("f2", "t1", "e")
                    }.build(),
            ).hasRule("V5_M_RANGE"),
        )
    }

    @Test
    fun `V5 rejectMode 值域与驳回目标存在`() {
        val badMode =
            BpmnXml("proc1")
                .apply {
                    start("s")
                    userTask("t1", ext = "<kortex:operations rejectMode=\"BACK\"/>")
                    end("e")
                    flow("f1", "s", "t1")
                    flow("f2", "t1", "e")
                }.build()
        assertTrue(compileXml(badMode).hasRule("V5_REJECT_MODE"))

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
        assertTrue(outcome.hasRule("V5_REJECT_TARGET"))

        val okTarget = ghostTarget.replace("rejectToNodes=\"ghost\"", "rejectToNodes=\"t1, e\"")
        assertFalse(compileXml(okTarget).hasRule("V5_REJECT_TARGET"))
    }

    @Test
    fun `V5 顺序 MI × 超时自动动作拦截`() {
        val blocked =
            BpmnXml("proc1")
                .apply {
                    start("s")
                    userTask("t1", ext = Kx.TIMEOUT_ACTIONS, mi = true, sequential = true)
                    end("e")
                    flow("f1", "s", "t1")
                    flow("f2", "t1", "e")
                }.build()
        assertTrue(compileXml(blocked).hasRule("V5_SEQUENTIAL_MI_TIMEOUT"))

        val parallelMiOk =
            BpmnXml("proc1")
                .apply {
                    start("s")
                    userTask("t1", ext = Kx.TIMEOUT_ACTIONS, mi = true)
                    end("e")
                    flow("f1", "s", "t1")
                    flow("f2", "t1", "e")
                }.build()
        assertFalse(compileXml(parallelMiOk).hasRule("V5_SEQUENTIAL_MI_TIMEOUT"))

        val remindOnlyOk =
            BpmnXml("proc1")
                .apply {
                    start("s")
                    userTask("t1", ext = Kx.TIMEOUT_REMIND_ONLY, mi = true, sequential = true)
                    end("e")
                    flow("f1", "s", "t1")
                    flow("f2", "t1", "e")
                }.build()
        assertFalse(compileXml(remindOnlyOk).hasRule("V5_SEQUENTIAL_MI_TIMEOUT"))
    }

    // ---- V3 / SUBSET 值域 ----

    @Test
    fun `V3 timeoutAction 值域`() {
        val invalid =
            BpmnXml("proc1")
                .apply {
                    start("s")
                    userTask("t1", ext = "<kortex:timeoutAction actions=\"REMIND,NUKE\"/>")
                    end("e")
                    flow("f1", "s", "t1")
                    flow("f2", "t1", "e")
                }.build()
        assertTrue(compileXml(invalid).hasRule("V3_TIMEOUT_ACTION_VALUE"))

        val missing = invalid.replace("actions=\"REMIND,NUKE\"", "")
        assertTrue(compileXml(missing).hasRule("V3_TIMEOUT_ACTION_VALUE"))
    }

    @Test
    fun `SUBSET 属性值域（cancelActivity 布尔、message 空段、flowConfig）`() {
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
        assertTrue(compileXml(badCancel).hasRule("SUBSET_ATTR_VALUE"))

        val blankMessages =
            BpmnXml("proc1")
                .apply {
                    start("s")
                    userTask("t1", ext = "<kortex:messageRuleKeys keys=\"m1,,m2\"/>")
                    end("e")
                    flow("f1", "s", "t1")
                    flow("f2", "t1", "e")
                }.build()
        assertTrue(compileXml(blankMessages).hasRule("SUBSET_ATTR_VALUE"))

        val badConfig =
            BpmnXml("proc1")
                .apply {
                    flowConfig("recallEnabled=\"sure\" transferredHandlerVisibility=\"REMOVED\"")
                    start("s")
                    end("e")
                    flow("f1", "s", "e")
                }.build()
        val outcome = compileXml(badConfig)
        assertEquals(2, outcome.issues.count { it.rule == "SUBSET_ATTR_VALUE" })

        val goodConfig =
            BpmnXml("proc1")
                .apply {
                    flowConfig("recallEnabled=\"false\" transferredHandlerVisibility=\"CURRENT\"")
                    start("s")
                    end("e")
                    flow("f1", "s", "e")
                }.build()
        assertTrue(compileXml(goodConfig).issues.isEmpty())
    }

    // ---- 级别档与门面出口 ----

    @Test
    fun `保存档规则级降 WARNING 且出 IR，PARSE 恒 ERROR`() {
        val invalid = compileXml(validXml().replace("targetRef=\"e\"", "targetRef=\"ghost\""), saveMode = true)
        assertTrue(invalid.issues.all { it.level == CompileIssueLevel.WARNING })
        assertTrue(invalid.success)

        val unparseable = compileXml("not xml", saveMode = true)
        assertFalse(unparseable.success)
        assertTrue(unparseable.issues.all { it.level == CompileIssueLevel.ERROR })

        val publishMode = compileXml(validXml().replace("targetRef=\"e\"", "targetRef=\"ghost\""))
        assertFalse(publishMode.success)
        assertTrue(publishMode.issues.none { it.level == CompileIssueLevel.WARNING })
        assertTrue(publishMode.issues.all { it.level == CompileIssueLevel.ERROR })
    }
}
