package dev.yidafu.kortex

import dev.yidafu.kortex.common.json.KJson
import dev.yidafu.kortex.flow.core.definition.FlowFormReleaseService
import dev.yidafu.kortex.flow.core.kernel.command.CommandDispatcher
import dev.yidafu.kortex.flow.core.kernel.command.FlowCommand
import dev.yidafu.kortex.flow.domain.repository.FlowFormReleaseRepository
import dev.yidafu.kortex.runtime.api.GateStartApproval
import dev.yidafu.kortex.runtime.api.WorkOrderApprovalPort
import java.sql.PreparedStatement
import java.sql.ResultSet
import javax.sql.DataSource
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.testcontainers.service.connection.ServiceConnection
import org.testcontainers.containers.PostgreSQLContainer
import org.testcontainers.junit.jupiter.Container
import org.testcontainers.junit.jupiter.Testcontainers

/*
 * S1 候选直取缝位 IT（全装配真库——发布 refs → 桥 → 管道 → kx_flow_task 候选全链接线，三域交互 G1 收口）：
 * V901 种子草稿直发（真发布管线：ff: 规则编译 + dispatch_refs 台账 + 定义发布）→ START（实例钉 releaseId）
 * → 处置上报候选来自规则目标（RULES_ONLY 模式强制规则臂——fixedUsers 语义不参与，区分于种子直带）→
 * 决策行同事务照写 → 草稿补丁重发布 v2 → 新实例候选随 v2、在途实例任务行不受影响。
 * 规则版本精确钉选（pins 命中 v1 / 缺失不串版本）由 DispatchDomainIT 合围——本类补「发布→建单→候选」
 * 生产入口缝位（此前全仓零合围，E2E 直调 facade 绕开生产入口的盲区）。
 */
@SpringBootTest(
    properties = [
        "kortex.crypto.key=it-crypto-key-0123456789abcdef",
        // dev 种子开门——V900 demo 画像 + V901 小表告警草稿（发布夹具源）；
        // Liquibase contexts 路线（2026-12-11 切换批，取代旧 kortex.migration.devSeed）
        "spring.liquibase.contexts=dev-seed",
        // V901 种子表单声明 approvalGates[COMPLETION]=std-approval；联合发布复用臂重跑整条校验链后
        // #20 要该模板「存在 ∧ 已发布 ∧ 未挂起」——故本 IT 与 dev/E2E 同形开审批种子（缺省关 = 声明悬空）
        "kortex.flow.approval-seed.enabled=true",
        // 强制规则臂：fixedUsers 语义不参与——候选来源可归因到 dispatch_refs 接线
        // 强制规则臂：fixedUsers 语义不参与——候选来源可归因到 dispatch_refs 接线
        "kortex.flow.assignment.mode=RULES_ONLY",
    ],
)
@Testcontainers
class FlowAssignmentSeamIT {
    companion object {
        private const val DEF_KEY = "remote-meter-alarm-flow"

        @Container
        @ServiceConnection
        val postgres: PostgreSQLContainer<*> = PostgreSQLContainer("postgres:19-alpine")
    }

    @Autowired
    lateinit var releaseService: FlowFormReleaseService

    @Autowired
    lateinit var releaseRepo: FlowFormReleaseRepository

    @Autowired
    lateinit var dispatcher: CommandDispatcher

    /** 装配层审批桥（生产形态——本用例验它的取版优先序，不经手工拼装） */
    @Autowired
    lateinit var approvalPort: WorkOrderApprovalPort

    @Autowired
    lateinit var dataSource: DataSource

    private fun query(
        sql: String,
        binder: (PreparedStatement) -> Unit = {},
    ): List<Map<String, Any?>> =
        dataSource.connection.use { conn ->
            conn.prepareStatement(sql).use { ps ->
                binder(ps)
                collectRows(ps.executeQuery())
            }
        }

    private fun collectRows(rs: ResultSet): List<Map<String, Any?>> {
        val meta = rs.metaData
        val rows = mutableListOf<Map<String, Any?>>()
        while (rs.next()) {
            val row = mutableMapOf<String, Any?>()
            for (idx in 1..meta.columnCount) {
                row[meta.getColumnLabel(idx)] = rs.getObject(idx)
            }
            rows.add(row)
        }
        return rows
    }

    private fun candidatesOf(
        businessKey: String,
        nodeKey: String,
    ): List<String> {
        val row =
            query(
                "SELECT candidate_users::text AS candidates FROM kx_flow_task WHERE business_key = ? AND node_key = ?",
            ) { ps ->
                ps.setString(1, businessKey)
                ps.setString(2, nodeKey)
            }.singleOrNull()
        val json = row?.get("candidates") as? String ?: return emptyList()
        val array =
            KJson.default.decodeFromString(
                JsonArray
                    .serializer(),
                json,
            )
        return array.map { element -> (element as JsonPrimitive).content }
    }

    private fun decisionCount(businessKey: String): Int =
        query("SELECT count(*) AS n FROM kx_dispatch_decision WHERE business_key = ?") { ps ->
            ps.setString(1, businessKey)
        }.firstOrNull()?.get("n")?.let { (it as Number).toInt() } ?: 0

    @Test
    fun `发布 refs 接线 START 候选来自规则 重发布在途不受扰`() {
        // ① 首发（幂等键通道）——seed 草稿直发：ff: 规则编译 + dispatch_refs 台账 + 流程定义发布
        releaseService.release("remote-meter-alarm", "seam-it-r1", "it")
        val r1 =
            transaction {
                releaseRepo.findLatestByFormAndProcess("remote-meter-alarm", "remote-meter-alarm-flow")
            } ?: error("首发台账行缺失")
        assertTrue(r1.dispatchRefs.toString().contains("Activity_1eoldaa"))

        // ② START 实例 A（钉 R1）→ 处置上报候选 = demo-bob（规则目标，dispatch_refs → ff: 规则 → person 分派器）
        dispatcher.dispatch(
            FlowCommand.Start(
                businessKey = "seam-it-a",
                defKey = "remote-meter-alarm-flow",
                actor = "demo-alice",
                releaseId = r1.releaseId,
            ),
        )
        assertEquals(listOf("demo-bob"), candidatesOf("seam-it-a", "Activity_1eoldaa"))
        assertTrue(decisionCount("seam-it-a") >= 1) // candidateOnly 决策行同事务照写

        // ③ 草稿补丁（处置上报分派目标换 demo-alice——fixedUsers 位不动，RULES_ONLY 下无语义）→ 重发布 v2
        patchDraftDispatch("\"usernames\":[\"demo-bob\"]", "\"usernames\":[\"demo-alice\"]")
        releaseService.release("remote-meter-alarm", "seam-it-r2", "it")
        val r2 =
            transaction {
                releaseRepo.findLatestByFormAndProcess("remote-meter-alarm", "remote-meter-alarm-flow")
            } ?: error("重发布台账行缺失")
        assertTrue(r2.releaseVersion > r1.releaseVersion)

        // ④ 新实例 B（钉 R2）→ 候选随 v2 = demo-alice；在途 A 任务行不受重发布影响（仍 v1 产物）
        dispatcher.dispatch(
            FlowCommand.Start(
                businessKey = "seam-it-b",
                defKey = "remote-meter-alarm-flow",
                actor = "demo-alice",
                releaseId = r2.releaseId,
            ),
        )
        assertEquals(listOf("demo-alice"), candidatesOf("seam-it-b", "Activity_1eoldaa"))
        assertEquals(listOf("demo-bob"), candidatesOf("seam-it-a", "Activity_1eoldaa"))
    }

    @Test
    fun `表单字段条件驱动候选 命中派规则目标 不命中不派该目标`() {
        // 处置上报节点改成带表单条件的规则（warn_level == HIGH → demo-bob）
        val conditionalDsl =
            """{"nodeKey":"Activity_1eoldaa","steps":[{"dispatcher":"person","config":{"usernames":["demo-bob"]}}],""" +
                """"condition":{"op":"eq","var":"warn_level","value":"HIGH"},"fallbackChain":[]}"""
        replaceNodeDispatch("Activity_1eoldaa", conditionalDsl)
        try {
            releaseService.release("remote-meter-alarm", "seam-it-cond-r1", "it")
            val release =
                transaction {
                    releaseRepo.findLatestByFormAndProcess("remote-meter-alarm", "remote-meter-alarm-flow")
                } ?: error("条件规则发布台账行缺失")

            // 条件命中：单据 warn_level=HIGH → 规则目标（若 ruleInputs 不是扁平面，这里会兜底改派）
            insertDocPayload("seam-it-cond-hi", """{"warn_level":"HIGH"}""")
            dispatcher.dispatch(
                FlowCommand.Start(
                    businessKey = "seam-it-cond-hi",
                    defKey = "remote-meter-alarm-flow",
                    actor = "demo-alice",
                    releaseId = release.releaseId,
                ),
            )
            assertEquals(listOf("demo-bob"), candidatesOf("seam-it-cond-hi", "Activity_1eoldaa"))

            // 条件不命中：单据 warn_level=LOW → 不得派给规则目标（空候选则 START 抛 40950）
            insertDocPayload("seam-it-cond-lo", """{"warn_level":"LOW"}""")
            val low =
                runCatching {
                    dispatcher.dispatch(
                        FlowCommand.Start(
                            businessKey = "seam-it-cond-lo",
                            defKey = "remote-meter-alarm-flow",
                            actor = "demo-alice",
                            releaseId = release.releaseId,
                        ),
                    )
                }
            val lowCandidates =
                if (low.isSuccess) candidatesOf("seam-it-cond-lo", "Activity_1eoldaa") else emptyList()
            assertTrue(
                lowCandidates.none { it == "demo-bob" },
                "条件不命中仍派给规则目标 = 表单字段条件未生效（ruleInputs 形态回归）：$lowCandidates",
            )
        } finally {
            // 复原种子分派声明（本类用例共享同一草稿——避免条件串到其它用例）
            replaceNodeDispatch(
                "Activity_1eoldaa",
                """{"nodeKey":"Activity_1eoldaa","steps":[{"dispatcher":"person","config":{"usernames":["demo-bob"]}}],"fallbackChain":[]}""",
            )
        }
    }

    @Test
    fun `闸位发起取版——工单钉版优先于最新发布，无钉版回落最新`() {
        // 夹具：同一 (formKey, defKey) 连发两版——「最新发布」= R2，钉版指向 R1 才能证出优先序
        releaseService.release("remote-meter-alarm", "seam-pin-r1", "it")
        val r1 =
            transaction {
                releaseRepo.findLatestByFormAndProcess("remote-meter-alarm", DEF_KEY)
            } ?: error("钉版夹具首发台账缺失")
        patchDraftDispatch("\"usernames\":[\"demo-bob\"]", "\"usernames\":[\"demo-alice\"]")
        try {
            releaseService.release("remote-meter-alarm", "seam-pin-r2", "it")
            val r2 =
                transaction {
                    releaseRepo.findLatestByFormAndProcess("remote-meter-alarm", DEF_KEY)
                } ?: error("钉版夹具重发台账缺失")
            assertTrue(r2.releaseVersion > r1.releaseVersion)
            // 端口读面：声明键缺位 = null（独立表单 / 纯审批流程属合法形态，不 fail-fast）
            assertEquals(r2.releaseId, transaction { approvalPort.releaseIdForNewOrder("remote-meter-alarm", DEF_KEY) })
            assertEquals(null, transaction { approvalPort.releaseIdForNewOrder("remote-meter-alarm", null) })

            // 建单钉版单：flow_release_id = R1 → 闸位实例头落 R1（不是最新 R2）
            insertOrderWithPin("seam-pin-pinned", r1.releaseId)
            transaction { approvalPort.start(gateStart("seam-pin-pinned")) }
            assertEquals(r1.releaseId, instanceReleaseIdOf("seam-pin-pinned"), "在途单取版被新版本改写")

            // 无钉版单（存量形态）：回落最新发布 = R2
            insertOrderWithPin("seam-pin-legacy", null)
            transaction { approvalPort.start(gateStart("seam-pin-legacy")) }
            assertEquals(r2.releaseId, instanceReleaseIdOf("seam-pin-legacy"), "无钉版应回落最新发布")
        } finally {
            patchDraftDispatch("\"usernames\":[\"demo-alice\"]", "\"usernames\":[\"demo-bob\"]")
        }
    }

    private fun gateStart(businessKey: String): GateStartApproval =
        GateStartApproval(
            engineKey = businessKey,
            businessKey = businessKey,
            gate = "PRE",
            defKey = DEF_KEY,
            initiator = "demo-alice",
            formKey = "remote-meter-alarm",
            formVersion = 1,
            submitDocVersion = 1,
        )

    /** 工单行直插（只给钉版列赋值——本用例只验审批实例取版，不跑建单链） */
    private fun insertOrderWithPin(
        businessKey: String,
        flowReleaseId: String?,
    ) {
        dataSource.connection.use { conn ->
            conn
                .prepareStatement(
                    "INSERT INTO kx_work_order (business_key, form_key, form_version, flow_release_id, wo_type_code, " +
                        "dept_code, dept_name, started_by, status, source_channel, doc_version, version_no, started_at, " +
                        "create_by, create_time, update_by, update_time) " +
                        "VALUES (?, 'remote-meter-alarm', 1, ?, '900600', 'ROOT', 'IT', 'it', 'PENDING_APPROVAL', 'API', " +
                        "1, 1, now(), 'it', now(), 'it', now())",
                ).use { ps ->
                    ps.setString(1, businessKey)
                    ps.setString(2, flowReleaseId)
                    ps.executeUpdate()
                }
        }
    }

    private fun instanceReleaseIdOf(businessKey: String): String? =
        query("SELECT release_id FROM kx_flow_execution WHERE business_key = ?") { ps ->
            ps.setString(1, businessKey)
        }.single()["release_id"] as? String

    /** 单据快照行（FL8 投影 form 段数据源——START 时候选集解析读的就是它） */
    private fun insertDocPayload(
        businessKey: String,
        payload: String,
    ) {
        dataSource.connection.use { conn ->
            conn
                .prepareStatement(
                    "INSERT INTO kx_form_data_version (business_key, doc_version, payload, create_by, create_time) " +
                        "VALUES (?, 1, ?::jsonb, 'it', now())",
                ).use { ps ->
                    ps.setString(1, businessKey)
                    ps.setString(2, payload)
                    ps.executeUpdate()
                }
        }
    }

    /** 节点分派元素整体替换（按 nodeKey 定位元素——不受用例间先后补丁影响） */
    private fun replaceNodeDispatch(
        nodeKey: String,
        dsl: String,
    ) {
        val element =
            Regex(
                """<kortex:dispatch>(?:(?!</kortex:dispatch>)[\s\S])*?"""" +
                    Regex.escape(nodeKey) +
                    """"(?:(?!</kortex:dispatch>)[\s\S])*?</kortex:dispatch>""",
            )
        rewriteProcessXml { xml ->
            val replaced = element.replaceFirst(xml, "<kortex:dispatch>$dsl</kortex:dispatch>")
            check(replaced != xml) { "节点分派元素替换未命中：$nodeKey" }
            replaced
        }
    }

    /** 分派 XML 定点补丁（仅 ⑥ 目标位——双臂：草稿原文 ∥ 已发布版本，重发布读通道同款回落语义） */
    private fun patchDraftDispatch(
        from: String,
        to: String,
    ) = rewriteProcessXml { xml ->
        check(xml.contains(from)) { "草稿补丁锚点未命中：$from" }
        xml.replace(from, to)
    }

    /** 流程 XML 读改写（草稿优先，缺则最新已发布版本——发布/草稿双通道同款回落语义） */
    private fun rewriteProcessXml(mutate: (String) -> String) {
        dataSource.connection.use { conn ->
            conn.autoCommit = false
            val draftXml =
                conn.prepareStatement("SELECT draft_xml FROM kx_process_def WHERE process_def_key = ?").use { ps ->
                    ps.setString(1, DEF_KEY)
                    ps.executeQuery().use { rs ->
                        rs.next()
                        rs.getString(1)
                    }
                }
            if (!draftXml.isNullOrBlank()) {
                conn.prepareStatement("UPDATE kx_process_def SET draft_xml = ? WHERE process_def_key = ?").use { up ->
                    up.setString(1, mutate(draftXml))
                    up.setString(2, DEF_KEY)
                    up.executeUpdate()
                }
            } else {
                val published =
                    conn
                        .prepareStatement(
                            "SELECT bpmn_xml FROM kx_process_version WHERE process_def_key = ? ORDER BY version DESC LIMIT 1",
                        ).use { ps ->
                            ps.setString(1, DEF_KEY)
                            ps.executeQuery().use { rs ->
                                rs.next()
                                rs.getString(1)
                            }
                        }
                val publishedXml = checkNotNull(published) { "已发布版本缺失：$DEF_KEY" }
                conn
                    .prepareStatement(
                        "UPDATE kx_process_version SET bpmn_xml = ? WHERE process_def_key = ? AND version = " +
                            "(SELECT max(version) FROM kx_process_version WHERE process_def_key = ?)",
                    ).use { up ->
                        up.setString(1, mutate(publishedXml))
                        up.setString(2, DEF_KEY)
                        up.setString(3, DEF_KEY)
                        up.executeUpdate()
                    }
            }
            conn.commit()
        }
    }
}
