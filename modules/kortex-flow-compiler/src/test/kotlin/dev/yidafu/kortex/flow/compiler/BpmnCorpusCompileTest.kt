package dev.yidafu.kortex.flow.compiler

import dev.yidafu.kortex.flow.core.definition.CompileIssueLevel
import dev.yidafu.kortex.flow.core.definition.ir.ApprovalPolicyIr
import dev.yidafu.kortex.flow.core.definition.ir.ConditionIr
import dev.yidafu.kortex.flow.core.definition.ir.NodeType
import io.kotest.assertions.withClue
import io.kotest.core.spec.IsolationMode
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldNotBeEmpty
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import java.io.File

/**
 * 真实生产语料回归门禁（溯源与甄选准则见——2026-11-14 自原生产 Flowable 环境
 * 导出 55 份，按「缺陷件必保 / 复杂度锚必保 / 每族留代表 / 条件形态多样性留样 / 同形克隆砍」
 * 甄选 13 份入库）。与 [BpmnXml] 手铸语料互补：手铸语料锁「构造 × 规则」矩阵，本语料锁
 * 「真实世界导出 × 编译器」行为面——原系统扩展（flowable:* / modeler:* 属性与扩展元素）须容忍
 * 跳过、旧前缀 DI（omgdi/omgdc）须按 namespaceURI 正确解析、越子集构造（inclusiveGateway）须
 * 拒收且级联可解释、原生产模型缺陷（死路径）须被 V1 逮住。
 *
 * 层次：
 * - E0 全语料不变式：零 PARSE / 结论良构（无 ERROR ⇔ 携 ir + irHash）；
 * - 确定性：双档各编两遍同 issues / 同 IR / 同 irHash（FL9 门禁在真实语料上的横向铺开）；
 * - E1 缺陷清单：10 份净编译 + 3 缺陷件（2 越子集级联悬挂 / 1 生产死路径），规则 → 元素逐项锁定；
 * - E2 代表样本深断言：MI 会签缺省 ALL / 越子集 saveMode 草稿降级 / 死路径两节点点名 /
 *   热线统一流复杂度锚（多网关级联 + 三并行 MI）/ Fy 热线纯通过驳回链。
 */
class BpmnCorpusCompileTest :
    FunSpec({
        isolationMode = IsolationMode.InstancePerTest

        /** 语料注册表：文件名 → XML 原文（文件名全语料唯一） */
        val corpus: Map<String, String> by lazy {
            val dir =
                File(
                    requireNotNull(BpmnCorpusCompileTest::class.java.getResource("/corpus")) {
                        "语料资源缺失：src/test/resources/corpus"
                    }.toURI(),
                )
            dir
                .walkTopDown()
                .filter { it.isFile && it.name.endsWith(".bpmn20.xml") }
                .associate { it.name to it.readText() }
        }

        /** E1 缺陷清单：文件 → 规则 → 元素 id 集（null = process 级） */
        val expectedDefects: Map<String, Map<String, Set<String?>>> =
            mapOf(
                "WaterSupplyRinseDailyApprovedModelKey.bpmn20.xml" to
                    mapOf(
                        "SUBSET_ELEMENT" to setOf(null),
                        "V1_REF_DANGLING" to
                            setOf(
                                "sid-1B6F9932-914C-4D26-94B6-E34DB45CB1AE",
                                "sid-2B087AA4-CF17-45E1-92B7-D1F32AFB34FF",
                                "sid-B7EE8F35-94E7-40F5-998B-A3AADB5C1C1A",
                                "sid-B8F06F4D-1CD3-493D-858F-A02BD6BBD07D",
                            ),
                    ),
                "WaterSupplyRinseUnifiedApprovedModelKey.bpmn20.xml" to
                    mapOf(
                        "SUBSET_ELEMENT" to setOf(null),
                        "V1_REF_DANGLING" to
                            setOf(
                                "sid-0F138AD8-DB07-4237-935E-915DEB3F6184",
                                "sid-1B6F9932-914C-4D26-94B6-E34DB45CB1AE",
                                "sid-2B087AA4-CF17-45E1-92B7-D1F32AFB34FF",
                                "sid-B7EE8F35-94E7-40F5-998B-A3AADB5C1C1A",
                                "sid-B8F06F4D-1CD3-493D-858F-A02BD6BBD07D",
                                "sid-F749D55F-C391-45C8-B0A1-D2C0AA309AB6",
                            ),
                    ),
                "project-manage.bpmn20.xml" to
                    mapOf(
                        "V1_DEAD_PATH" to
                            setOf(
                                "sid-5E940982-E9D8-4E79-84DB-4A054A04E436",
                                "sid-63671E3A-4BC3-4FD2-9130-05830BA826F9",
                            ),
                        // 2026-12-06 评审 F1 新增出度闸：两死路径节点（付款/回款录入）即零出边 userTask——
                        // 同两元素被更直接归因的出度规则点名（死路径根因 = 无出边）
                        "V1_ACTIVITY_OUT_DEGREE" to
                            setOf(
                                "sid-5E940982-E9D8-4E79-84DB-4A054A04E436",
                                "sid-63671E3A-4BC3-4FD2-9130-05830BA826F9",
                            ),
                    ),
            )

        /** E0 全语料不变式：零 PARSE / 结论良构 */
        test("全语料编译不炸且结论良构（零 PARSE，无 ERROR 才携 ir 与 irHash）") {
            withClue("语料总数漂移（甄选口径变更须同步本锚）") { corpus.size shouldBe 13 }
            for ((name, xml) in corpus) {
                val outcome = compileXml(xml)
                withClue("$name 出现解析失败：${outcome.issues}") {
                    outcome.issues.none { it.rule.startsWith("PARSE") } shouldBe true
                }
                if (outcome.issues.any { it.level == CompileIssueLevel.ERROR }) {
                    withClue("$name 有 ERROR 仍携 IR") { outcome.ir.shouldBeNull() }
                    withClue("$name 有 ERROR 仍携 hash") { outcome.irHash.shouldBeNull() }
                } else {
                    withClue("$name 无 ERROR 却无 IR") { outcome.ir.shouldNotBeNull() }
                    withClue("$name 无 ERROR 却无 hash") { outcome.irHash.shouldNotBeNull() }
                }
            }
        }

        /** 确定性（FL9）：发布档 + 保存档各编两遍，同 issues / 同 IR / 同 irHash */
        test("全语料确定性——双档各编两遍同 issues 同 IR 同 irHash") {
            for ((name, xml) in corpus) {
                for (saveMode in listOf(false, true)) {
                    val a = compileXml(xml, saveMode = saveMode)
                    val b = compileXml(xml, saveMode = saveMode)
                    withClue("$name saveMode=$saveMode issues 不确定") { a.issues shouldBe b.issues }
                    withClue("$name saveMode=$saveMode IR 不确定") { a.ir shouldBe b.ir }
                    withClue("$name saveMode=$saveMode irHash 不确定") { a.irHash shouldBe b.irHash }
                }
            }
        }

        /**
         * E1 缺陷清单（规则 → 元素 id 逐项锁定）。三缺陷件成因链：
         * - WaterSupplyRinse{Daily,Unified}Approved：inclusiveGateway 越子集（SUBSET_ELEMENT，process 级
         *   elementId = null）→ 拒收不成节点 → 引用它的顺序流 V1_REF_DANGLING（级联可解释，非编译器缺陷）；
         * - project-manage：「付款录入」「回款录入」两 userTask 只有入边无出边——原生产模型真实死路径。
         */
        test("缺陷件规则与元素逐项锁定，其余十份零 issue 净编译") {
            for ((name, defects) in expectedDefects) {
                val outcome = compileXml(corpus.getValue(name))
                val actual =
                    outcome.issues
                        .groupBy({ it.rule }, { it.elementId })
                        .mapValues { it.value.toSet() }
                withClue("$name 缺陷面漂移") { defects shouldBe actual }
                withClue("$name 有 ERROR 仍携 IR") { outcome.ir.shouldBeNull() }
            }
            for (name in corpus.keys - expectedDefects.keys) {
                val outcome = compileXml(corpus.getValue(name))
                withClue("$name 预期净编译，实际 issues=${outcome.issues}") { outcome.issues.shouldBeEmpty() }
                withClue("$name 净编译却无 IR") { outcome.ir.shouldNotBeNull() }
            }
        }

        /** E2-a MI 会签样本：并行 MI × 2 → MI_TASK，kortex 扩展缺席时 approval 缺省 ALL */
        test("MI 会签样本——两并行 MI 任务发射 MI_TASK 与缺省 ALL 会签，条件边语言缺省 uel") {
            val outcome = compileXml(corpus.getValue("AbnormalReportMultiReviewerModelKey.bpmn20.xml"))
            withClue("issues=${outcome.issues}") { outcome.issues.shouldBeEmpty() }
            val ir = outcome.ir.shouldNotBeNull()
            ir.nodes.size shouldBe 8
            ir.edges.size shouldBe 9
            val miTasks = ir.nodes.filter { it.type == NodeType.MI_TASK }
            miTasks.size shouldBe 2
            for (task in miTasks) {
                val approval = withClue("${task.key} 无 approval") { task.approval.shouldNotBeNull() }
                approval.policy shouldBe ApprovalPolicyIr.ALL
                approval.m.shouldBeNull()
                approval.sequential shouldBe false
            }
            withClue("非 MI 任务保持 USER_TASK") { ir.nodes.count { it.type == NodeType.USER_TASK } shouldBe 2 }
            val agreeEdges = ir.edges.filter { it.condition?.source == "\${outcome=='AGREE'}" }
            agreeEdges.shouldNotBeEmpty()
            agreeEdges.first().condition?.language shouldBe ConditionIr.LANGUAGE_UEL
        }

        /** E2-b 越子集件双档（WaterSupplyRinseDaily）：发布档拒收；保存档全 WARNING 携草稿 IR——inclusive 缺席、级联悬挂边原样 */
        test("越子集件双档——发布拒收，保存档降 WARNING 携草稿 IR 与级联悬挂边") {
            val name = "WaterSupplyRinseDailyApprovedModelKey.bpmn20.xml"
            val publish = compileXml(corpus.getValue(name))
            publish.ir.shouldBeNull()

            val draft = compileXml(corpus.getValue(name), saveMode = true)
            val ir = withClue("保存档应携草稿 IR") { draft.ir.shouldNotBeNull() }
            draft.irHash.shouldNotBeNull()
            withClue("保存档应全 WARNING") {
                (draft.issues.isNotEmpty() && draft.issues.all { it.level == CompileIssueLevel.WARNING }) shouldBe true
            }
            withClue("IR 节点 = 全量 10 − 拒收的 inclusiveGateway") { ir.nodes.size shouldBe 9 }
            ir.edges.size shouldBe 14
            withClue("inclusiveGateway 不应成节点") { ir.nodes.none { it.key == INCLUSIVE_GATEWAY_KEY } shouldBe true }
            withClue("级联悬挂边（3 出 1 入）应原样保留") {
                ir.edges.count { it.source == INCLUSIVE_GATEWAY_KEY || it.target == INCLUSIVE_GATEWAY_KEY } shouldBe 4
            }
        }

        /** E2-c 生产死路径样本（project-manage）：发布档拒收并点名两录入节点 */
        test("生产死路径件——付款录入与回款录入被 V1_DEAD_PATH 点名") {
            val outcome = compileXml(corpus.getValue("project-manage.bpmn20.xml"))
            outcome.ir.shouldBeNull()
            val dead = outcome.issues.filter { it.rule == "V1_DEAD_PATH" }
            dead.map { it.elementId }.toSet() shouldBe
                setOf("sid-5E940982-E9D8-4E79-84DB-4A054A04E436", "sid-63671E3A-4BC3-4FD2-9130-05830BA826F9")
        }

        /**
         * E2-d 热线工单统一流程（全语料最复杂件，用户点名保留的复杂度锚）：18 节点 / 28 边 / 8 排他网关 /
         * 3 并行 MI / 17 条件边——多网关级联分流 + 来源三向（applyFrom）+ 类型二向（applyType）+ 通过/驳回链
         * （outcome）全量发射锁定；网关条件不变量为 V1_GATEWAY_CONDITION_MISSING 零 issue 的结构成因。
         */
        test("热线统一流样本——最复杂真实导出的节点构成、网关条件不变量与三并行 MI 锁定") {
            val outcome = compileXml(corpus.getValue("GroupHotlineTaskUnifiedModelKey.bpmn20.xml"))
            withClue("issues=${outcome.issues}") { outcome.issues.shouldBeEmpty() }
            val ir = outcome.ir.shouldNotBeNull()
            ir.nodes.size shouldBe 18
            ir.edges.size shouldBe 28
            ir.nodes.count { it.type == NodeType.START } shouldBe 1
            ir.nodes.count { it.type == NodeType.END } shouldBe 2
            ir.nodes.count { it.type == NodeType.EXCLUSIVE_GATEWAY } shouldBe 8
            val miTasks = ir.nodes.filter { it.type == NodeType.MI_TASK }
            withClue("三并行 MI 任务") { miTasks.size shouldBe 3 }
            withClue("非 MI 任务保持 USER_TASK") { ir.nodes.count { it.type == NodeType.USER_TASK } shouldBe 4 }

            // 排他网关每条出边 = 携条件或 default（17 条件边 × 8 网关零 default 仍过 V1 的结构不变量）
            for (gateway in ir.nodes.filter { it.type == NodeType.EXCLUSIVE_GATEWAY }) {
                val outgoing = ir.edges.filter { it.source == gateway.key }
                withClue("${gateway.key} 无出边") { outgoing.shouldNotBeEmpty() }
                withClue("${gateway.key} 存在无条件非默认出边") {
                    outgoing.all { it.condition != null || it.isDefault } shouldBe true
                }
            }
            for (task in miTasks) {
                withClue("${task.key} 无 approval") { task.approval.shouldNotBeNull().policy } shouldBe ApprovalPolicyIr.ALL
            }
            withClue("条件边数 = conditionExpression 数") { ir.edges.count { it.condition != null } shouldBe 17 }
            val sources = ir.edges.mapNotNull { it.condition?.source }.toSet()
            for (expected in listOf("\${applyFrom=='HANDLE'}", "\${applyFrom=='GO'}", "\${applyFrom=='ARRIVAL'}")) {
                withClue("applyFrom 三向分流缺 $expected：$sources") { sources.contains(expected) shouldBe true }
            }
            withClue("条件语言须全 uel") {
                ir.edges.filter { it.condition != null }.all { it.condition?.language == ConditionIr.LANGUAGE_UEL } shouldBe true
            }
        }

        /** E2-e Fy 热线多网关样本：六网关纯 outcome 通过/驳回链（12 条件边 = 6 网关 × 2 支）发射锁定 */
        test("Fy 热线多网关样本——六网关通过驳回链的条件边数锁定") {
            val outcome = compileXml(corpus.getValue("FyHotlineModelKey.bpmn20.xml"))
            withClue("issues=${outcome.issues}") { outcome.issues.shouldBeEmpty() }
            val ir = outcome.ir.shouldNotBeNull()
            ir.nodes.size shouldBe 15
            ir.edges.size shouldBe 20
            ir.nodes.count { it.type == NodeType.EXCLUSIVE_GATEWAY } shouldBe 6
            ir.nodes.count { it.type == NodeType.USER_TASK } shouldBe 7
            val conditional = ir.edges.filter { it.condition != null }
            withClue("条件边 = 6 网关 × 通过/驳回两支") { conditional.size shouldBe 12 }
            conditional.mapNotNull { it.condition?.source }.toSet() shouldBe
                setOf("\${outcome=='AGREE'}", "\${outcome=='REJECT'}")
            for (gateway in ir.nodes.filter { it.type == NodeType.EXCLUSIVE_GATEWAY }) {
                withClue("${gateway.key} 存在无条件非默认出边") {
                    ir.edges.filter { it.source == gateway.key }.all { it.condition != null || it.isDefault } shouldBe true
                }
            }
        }
    }) {
    companion object {
        /** WaterSupplyRinse 两件的越子集 inclusiveGateway 节点键 */
        const val INCLUSIVE_GATEWAY_KEY = "sid-C3617921-3E55-4612-A455-4FAC349432FD"
    }
}
