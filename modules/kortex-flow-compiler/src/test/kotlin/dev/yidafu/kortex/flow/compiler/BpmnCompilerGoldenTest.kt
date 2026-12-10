package dev.yidafu.kortex.flow.compiler

import dev.yidafu.kortex.flow.core.definition.ir.NodeType
import io.kotest.assertions.withClue
import io.kotest.core.spec.IsolationMode
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe

/**
 * IR 编译 golden 与确定性（FL9 门禁：同 XML + 同编译器版本 → 同 ir_hash，跨 JVM 稳定）。
 *
 * 本文件实际锁定的三面（逐条对应用例）：同输入重跑稳定（进程内确定性，抓 HashMap 序之类的不确定实现）、
 * 属性序与条件空白不改 hash（规范化不变量）、语义差异即 hash 差异（灵敏度）；外加摘要形态与编译器版本。
 *
 * 登记（作弊审查，2026-12-08）：**golden 摘要字面量并未钉**。全仓 `ir_hash` 无一处字面量，
 * 本类 `hash 形态与编译器版本` 只锁 `^[0-9a-f]{64}$` 形态——因此「规范序列化 schema / 字段序 /
 * 缺省值编码变化即红」这条 FL9 口径**不由本文件保证**（两侧同批重算，schema 漂移对自身恒等）。
 * 补法：在能解析 `junit-jupiter-api:5.10.1` 的机器上跑一次本类取 goldenXml() 的实测摘要，
 * 以 `compileXml(goldenXml()).irHash shouldBe "<64 hex>"` 补一条用例；
 * 本机 `:kortex-flow-compiler:test` 离线依赖不可解析，取不到可信值，故不硬贴期望值。
 */
class BpmnCompilerGoldenTest :
    FunSpec({
        isolationMode = IsolationMode.InstancePerTest

        /** 全特性 T0/T1 XML 基线：十类节点（T1 + serviceTask）+ 七族扩展 + 条件 / default / fork-join / 嵌套子流程 / 中断边界 + terminate end */
        fun goldenXml(): String =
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

        test("golden 全特性 XML 零 issue 且 IR 逐字段锁定") {
            val outcome = compileXml(goldenXml())
            withClue("issues = ${outcome.issues}") { outcome.issues.isEmpty().shouldBeTrue() }
            val ir = outcome.ir.shouldNotBeNull()
            ir.processKey shouldBe "proc1"
            ir.nodes.size shouldBe 16
            ir.edges.size shouldBe 15
            ir.nodes.map {
                it.key
            } shouldBe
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
                )
            // 关键语义锚（完整映射断言见 IrEmitterTest——此处锁 golden 组合的骨架）
            (ir.outDegree("fork1") == 2 && ir.inDegree("join1") == 2).shouldBeTrue()
            (ir.edges.first { it.key == "f_default" }.isDefault).shouldBeTrue()
            ir.node("end_kill")!!.terminate.shouldBeTrue()
            ir.node("sub_start")!!.parentKey shouldBe "sub1"
            ir.flowConfig.recallEnabled shouldBe false
            ir.node("svc1")!!.type shouldBe NodeType.SERVICE_TASK
            ir.node("svc1")!!.serviceTask!!.spiTypeKey shouldBe "noop"
        }

        test("同输入同 hash 重跑稳定") {
            val xml = goldenXml()
            compileXml(xml).irHash shouldBe compileXml(xml).irHash
        }

        test("属性序与条件空白不影响 hash（文档序不变）") {
            val base = goldenXml()
            val reordered =
                base
                    .replace("<bpmn:userTask id=\"task_a\" name=\"甲办\">", "<bpmn:userTask name=\"甲办\" id=\"task_a\">")
                    .replace("\${approved == true}", " \${approved == true} ")
            compileXml(reordered).irHash shouldBe compileXml(base).irHash
        }

        test("语义差异即 hash 差异") {
            val variant = goldenXml().replace("PT30M", "PT1H")
            compileXml(variant).irHash shouldNotBe compileXml(goldenXml()).irHash
        }

        test("hash 形态与编译器版本") {
            val hash = compileXml(goldenXml()).irHash.shouldNotBeNull()
            hash.matches(Regex("^[0-9a-f]{64}$")).shouldBeTrue()
            BpmnCompiler.COMPILER_VERSION shouldBe "1.1.0"
        }
    })
