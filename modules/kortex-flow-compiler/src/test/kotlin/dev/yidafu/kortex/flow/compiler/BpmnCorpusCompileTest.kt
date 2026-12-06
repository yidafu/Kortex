package dev.yidafu.kortex.flow.compiler

import dev.yidafu.kortex.flow.core.definition.CompileIssueLevel
import dev.yidafu.kortex.flow.core.definition.ir.ApprovalPolicyIr
import dev.yidafu.kortex.flow.core.definition.ir.ConditionIr
import dev.yidafu.kortex.flow.core.definition.ir.NodeType
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * 真实生产语料回归门禁（溯源与甄选准则见 corpus/README.md——2026-11-14 自原生产 Flowable 环境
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
class BpmnCorpusCompileTest {
    /** 语料注册表：文件名 → XML 原文（文件名全语料唯一） */
    private val corpus: Map<String, String> by lazy {
        val dir =
            File(
                requireNotNull(javaClass.getResource("/corpus")) { "语料资源缺失：src/test/resources/corpus" }.toURI(),
            )
        dir
            .walkTopDown()
            .filter { it.isFile && it.name.endsWith(".bpmn20.xml") }
            .associate { it.name to it.readText() }
    }

    /** E1 缺陷清单：文件 → 规则 → 元素 id 集（null = process 级） */
    private val expectedDefects: Map<String, Map<String, Set<String?>>> =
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

    private companion object {
        /** WaterSupplyRinse 两件的越子集 inclusiveGateway 节点键 */
        const val INCLUSIVE_GATEWAY_KEY = "sid-C3617921-3E55-4612-A455-4FAC349432FD"
    }

    /** E0 全语料不变式：零 PARSE / 结论良构 */
    @Test
    fun `全语料编译不炸且结论良构（零 PARSE，无 ERROR 才携 ir 与 irHash）`() {
        assertEquals(13, corpus.size, "语料总数漂移（corpus/README.md 甄选口径）")
        for ((name, xml) in corpus) {
            val outcome = compileXml(xml)
            assertTrue(outcome.issues.none { it.rule.startsWith("PARSE") }, "$name 出现解析失败：${outcome.issues}")
            if (outcome.issues.any { it.level == CompileIssueLevel.ERROR }) {
                assertNull(outcome.ir, "$name 有 ERROR 仍携 IR")
                assertNull(outcome.irHash, "$name 有 ERROR 仍携 hash")
            } else {
                assertNotNull(outcome.ir, "$name 无 ERROR 却无 IR")
                assertNotNull(outcome.irHash, "$name 无 ERROR 却无 hash")
            }
        }
    }

    /** 确定性（FL9）：发布档 + 保存档各编两遍，同 issues / 同 IR / 同 irHash */
    @Test
    fun `全语料确定性——双档各编两遍同 issues 同 IR 同 irHash`() {
        for ((name, xml) in corpus) {
            for (saveMode in listOf(false, true)) {
                val a = compileXml(xml, saveMode = saveMode)
                val b = compileXml(xml, saveMode = saveMode)
                assertEquals(a.issues, b.issues, "$name saveMode=$saveMode issues 不确定")
                assertEquals(a.ir, b.ir, "$name saveMode=$saveMode IR 不确定")
                assertEquals(a.irHash, b.irHash, "$name saveMode=$saveMode irHash 不确定")
            }
        }
    }

    /**
     * E1 缺陷清单（规则 → 元素 id 逐项锁定）。三缺陷件成因链：
     * - WaterSupplyRinse{Daily,Unified}Approved：inclusiveGateway 越子集（SUBSET_ELEMENT，process 级
     *   elementId = null）→ 拒收不成节点 → 引用它的顺序流 V1_REF_DANGLING（级联可解释，非编译器缺陷）；
     * - project-manage：「付款录入」「回款录入」两 userTask 只有入边无出边——原生产模型真实死路径。
     */
    @Test
    fun `缺陷件规则与元素逐项锁定，其余十份零 issue 净编译`() {
        for ((name, defects) in expectedDefects) {
            val outcome = compileXml(corpus.getValue(name))
            val actual =
                outcome.issues
                    .groupBy({ it.rule }, { it.elementId })
                    .mapValues { it.value.toSet() }
            assertEquals(defects, actual, "$name 缺陷面漂移")
            assertNull(outcome.ir, "$name 有 ERROR 仍携 IR")
        }
        for (name in corpus.keys - expectedDefects.keys) {
            val outcome = compileXml(corpus.getValue(name))
            assertTrue(outcome.issues.isEmpty(), "$name 预期净编译，实际 issues=${outcome.issues}")
            assertNotNull(outcome.ir, "$name 净编译却无 IR")
        }
    }

    /** E2-a MI 会签样本：并行 MI × 2 → MI_TASK，kortex 扩展缺席时 approval 缺省 ALL（§2.5.1） */
    @Test
    fun `MI 会签样本——两并行 MI 任务发射 MI_TASK 与缺省 ALL 会签，条件边语言缺省 uel`() {
        val outcome = compileXml(corpus.getValue("AbnormalReportMultiReviewerModelKey.bpmn20.xml"))
        assertTrue(outcome.issues.isEmpty(), "issues=${outcome.issues}")
        val ir = assertNotNull(outcome.ir)
        assertEquals(8, ir.nodes.size)
        assertEquals(9, ir.edges.size)
        val miTasks = ir.nodes.filter { it.type == NodeType.MI_TASK }
        assertEquals(2, miTasks.size)
        for (task in miTasks) {
            val approval = assertNotNull(task.approval, "${task.key} 无 approval")
            assertEquals(ApprovalPolicyIr.ALL, approval.policy)
            assertNull(approval.m)
            assertEquals(false, approval.sequential)
        }
        assertEquals(2, ir.nodes.count { it.type == NodeType.USER_TASK }, "非 MI 任务保持 USER_TASK")
        val agreeEdges = ir.edges.filter { it.condition?.source == "\${outcome=='AGREE'}" }
        assertTrue(agreeEdges.isNotEmpty(), "AGREE 条件边缺失")
        assertEquals(ConditionIr.LANGUAGE_UEL, agreeEdges.first().condition?.language)
    }

    /** E2-b 越子集件双档（WaterSupplyRinseDaily）：发布档拒收；保存档全 WARNING 携草稿 IR——inclusive 缺席、级联悬挂边原样 */
    @Test
    fun `越子集件双档——发布拒收，保存档降 WARNING 携草稿 IR 与级联悬挂边`() {
        val name = "WaterSupplyRinseDailyApprovedModelKey.bpmn20.xml"
        val publish = compileXml(corpus.getValue(name))
        assertNull(publish.ir)

        val draft = compileXml(corpus.getValue(name), saveMode = true)
        val ir = assertNotNull(draft.ir, "保存档应携草稿 IR")
        assertNotNull(draft.irHash)
        assertTrue(draft.issues.isNotEmpty() && draft.issues.all { it.level == CompileIssueLevel.WARNING }, "保存档应全 WARNING")
        assertEquals(9, ir.nodes.size, "IR 节点 = 全量 10 − 拒收的 inclusiveGateway")
        assertEquals(14, ir.edges.size)
        assertTrue(ir.nodes.none { it.key == INCLUSIVE_GATEWAY_KEY }, "inclusiveGateway 不应成节点")
        assertEquals(
            4,
            ir.edges.count { it.source == INCLUSIVE_GATEWAY_KEY || it.target == INCLUSIVE_GATEWAY_KEY },
            "级联悬挂边（3 出 1 入）应原样保留",
        )
    }

    /** E2-c 生产死路径样本（project-manage）：发布档拒收并点名两录入节点 */
    @Test
    fun `生产死路径件——付款录入与回款录入被 V1_DEAD_PATH 点名`() {
        val outcome = compileXml(corpus.getValue("project-manage.bpmn20.xml"))
        assertNull(outcome.ir)
        val dead = outcome.issues.filter { it.rule == "V1_DEAD_PATH" }
        assertEquals(
            setOf("sid-5E940982-E9D8-4E79-84DB-4A054A04E436", "sid-63671E3A-4BC3-4FD2-9130-05830BA826F9"),
            dead.map { it.elementId }.toSet(),
        )
    }

    /**
     * E2-d 热线工单统一流程（全语料最复杂件，用户点名保留的复杂度锚）：18 节点 / 28 边 / 8 排他网关 /
     * 3 并行 MI / 17 条件边——多网关级联分流 + 来源三向（applyFrom）+ 类型二向（applyType）+ 通过/驳回链
     * （outcome）全量发射锁定；网关条件不变量为 V1_GATEWAY_CONDITION_MISSING 零 issue 的结构成因。
     */
    @Test
    fun `热线统一流样本——最复杂真实导出的节点构成、网关条件不变量与三并行 MI 锁定`() {
        val outcome = compileXml(corpus.getValue("GroupHotlineTaskUnifiedModelKey.bpmn20.xml"))
        assertTrue(outcome.issues.isEmpty(), "issues=${outcome.issues}")
        val ir = assertNotNull(outcome.ir)
        assertEquals(18, ir.nodes.size)
        assertEquals(28, ir.edges.size)
        assertEquals(1, ir.nodes.count { it.type == NodeType.START })
        assertEquals(2, ir.nodes.count { it.type == NodeType.END })
        assertEquals(8, ir.nodes.count { it.type == NodeType.EXCLUSIVE_GATEWAY })
        val miTasks = ir.nodes.filter { it.type == NodeType.MI_TASK }
        assertEquals(3, miTasks.size, "三并行 MI 任务")
        assertEquals(4, ir.nodes.count { it.type == NodeType.USER_TASK }, "非 MI 任务保持 USER_TASK")

        // 排他网关每条出边 = 携条件或 default（17 条件边 × 8 网关零 default 仍过 V1 的结构不变量）
        for (gateway in ir.nodes.filter { it.type == NodeType.EXCLUSIVE_GATEWAY }) {
            val outgoing = ir.edges.filter { it.source == gateway.key }
            assertTrue(outgoing.isNotEmpty(), "${gateway.key} 无出边")
            assertTrue(outgoing.all { it.condition != null || it.isDefault }, "${gateway.key} 存在无条件非默认出边")
        }
        for (task in miTasks) {
            assertEquals(ApprovalPolicyIr.ALL, assertNotNull(task.approval, "${task.key} 无 approval").policy)
        }
        assertEquals(17, ir.edges.count { it.condition != null }, "条件边数 = conditionExpression 数")
        val sources = ir.edges.mapNotNull { it.condition?.source }.toSet()
        for (expected in listOf("\${applyFrom=='HANDLE'}", "\${applyFrom=='GO'}", "\${applyFrom=='ARRIVAL'}")) {
            assertTrue(expected in sources, "applyFrom 三向分流缺 $expected：$sources")
        }
        assertTrue(ir.edges.filter { it.condition != null }.all { it.condition?.language == ConditionIr.LANGUAGE_UEL }, "条件语言须全 uel")
    }

    /** E2-e Fy 热线多网关样本：六网关纯 outcome 通过/驳回链（12 条件边 = 6 网关 × 2 支）发射锁定 */
    @Test
    fun `Fy 热线多网关样本——六网关通过驳回链的条件边数锁定`() {
        val outcome = compileXml(corpus.getValue("FyHotlineModelKey.bpmn20.xml"))
        assertTrue(outcome.issues.isEmpty(), "issues=${outcome.issues}")
        val ir = assertNotNull(outcome.ir)
        assertEquals(15, ir.nodes.size)
        assertEquals(20, ir.edges.size)
        assertEquals(6, ir.nodes.count { it.type == NodeType.EXCLUSIVE_GATEWAY })
        assertEquals(7, ir.nodes.count { it.type == NodeType.USER_TASK })
        val conditional = ir.edges.filter { it.condition != null }
        assertEquals(12, conditional.size, "条件边 = 6 网关 × 通过/驳回两支")
        assertEquals(
            setOf("\${outcome=='AGREE'}", "\${outcome=='REJECT'}"),
            conditional.mapNotNull { it.condition?.source }.toSet(),
        )
        for (gateway in ir.nodes.filter { it.type == NodeType.EXCLUSIVE_GATEWAY }) {
            assertTrue(
                ir.edges.filter { it.source == gateway.key }.all { it.condition != null || it.isDefault },
                "${gateway.key} 存在无条件非默认出边",
            )
        }
    }
}
