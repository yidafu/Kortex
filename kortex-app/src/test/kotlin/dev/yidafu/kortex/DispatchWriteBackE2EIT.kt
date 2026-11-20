package dev.yidafu.kortex

import dev.yidafu.kortex.common.json.KJson
import dev.yidafu.kortex.dispatch.api.ActorSnapshot
import dev.yidafu.kortex.dispatch.api.DispatchPipelineApi
import dev.yidafu.kortex.dispatch.api.DispatchRole
import dev.yidafu.kortex.dispatch.api.DispatchTrigger
import dev.yidafu.kortex.dispatch.api.DispatchTriggerType
import dev.yidafu.kortex.dispatch.config.core.DispatchRuleService
import dev.yidafu.kortex.dispatch.config.core.RuleDraftPayload
import dev.yidafu.kortex.dispatch.config.domain.table.DispatchStep
import javax.sql.DataSource
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.testcontainers.service.connection.ServiceConnection
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import org.springframework.web.client.RestClient
import org.testcontainers.containers.PostgreSQLContainer
import org.testcontainers.junit.jupiter.Container
import org.testcontainers.junit.jupiter.Testcontainers

/*
 * D2 写回真实化全链 E2E IT（全装配真库——四通道端到端断言，分派域核心设计 §2.4-6）：
 * 分派管道 resolve（调用方事务内）→ FlowTaskAssignmentAdapter 写回 kx_flow_task（②候选/候选组）+
 * kx_flow_variable（①流程变量）→ DispatchOutboxBridge 入箱 kx_outbox_event（③dispatch.completed /
 * ④dispatch.cc 真库行）。桩面 IT（DispatchFlowTaskWriteBackIT）断言端口语义，本类断言真库出箱行
 * ——两处合围即四通道端到端完整。
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = [
        "kortex.crypto.key=it-crypto-key-0123456789abcdef",
        // dev 种子开门（V13——demo-alice/demo-bob ACTIVE 画像供给分派目标）
        "kortex.migration.devSeed=true",
    ],
)
@Testcontainers
class DispatchWriteBackE2EIT {
    companion object {
        @Container
        @ServiceConnection
        val postgres: PostgreSQLContainer<*> = PostgreSQLContainer("postgres:19-alpine")
    }

    @Autowired
    lateinit var dataSource: DataSource

    @Autowired
    lateinit var facade: DispatchPipelineApi

    @Autowired
    lateinit var ruleService: DispatchRuleService

    @Autowired
    lateinit var txManager: PlatformTransactionManager

    @org.springframework.boot.test.web.server.LocalServerPort
    var port: Int = 0

    private val client: RestClient by lazy {
        RestClient.builder().baseUrl("http://localhost:$port").build()
    }

    /** 分派 resolve 在调用方事务内（⑥a 写回 + ⑥c 入箱同生共死——设计事务口径的 IT 承载） */
    private fun inTx(block: () -> Unit) {
        TransactionTemplate(txManager).execute { block() }
    }

    private fun query(
        sql: String,
        binder: (java.sql.PreparedStatement) -> Unit = {},
    ): List<Map<String, Any?>> =
        dataSource.connection.use { conn ->
            conn.prepareStatement(sql).use { ps ->
                binder(ps)
                ps.executeQuery().use { rs ->
                    val meta = rs.metaData
                    buildList {
                        while (rs.next()) {
                            add((1..meta.columnCount).associate { i -> meta.getColumnName(i) to rs.getObject(i) })
                        }
                    }
                }
            }
        }

    private fun insertTask(
        id: Long,
        instanceId: String,
        assignee: String? = null,
    ) {
        dataSource.connection.use { conn ->
            conn
                .prepareStatement(
                    "INSERT INTO kx_flow_task (id, instance_id, activity_inst_id, business_key, node_key, assignee, " +
                        "candidate_users, candidate_groups, state, rev) VALUES (?, ?, 1, ?, 't1', ?, '[]'::jsonb, '[]'::jsonb, 'CREATED', 1)",
                ).use { ps ->
                    ps.setLong(1, id)
                    ps.setString(2, instanceId)
                    ps.setString(3, "BK-E2E-$id")
                    if (assignee == null) ps.setNull(4, java.sql.Types.VARCHAR) else ps.setString(4, assignee)
                    ps.executeUpdate()
                }
        }
    }

    private fun publishRule() {
        val existing = query("SELECT count(*) AS c FROM kx_dispatch_rule WHERE rule_key = 'e2e-wb-rule'").single()["c"]
        if ((existing as Long) > 0L) return
        val payload =
            RuleDraftPayload(
                name = "E2E 写回规则",
                steps =
                    listOf(
                        DispatchStep(
                            dispatcher = "person",
                            config = KJson.default.parseToJsonElement("""{"usernames":"demo-alice,demo-bob"}""").jsonObject,
                        ),
                    ),
                inputVars = emptyList(),
                condition = null,
                conditionScript = null,
                geoListKeys = null,
            )
        val draft = ruleService.create("e2e-wb-rule", payload, "e2e")
        ruleService.publish(draft.id, draft.versionNo, "e2e")
    }

    private fun usersOf(taskId: Long): List<String> =
        jsonArrayOf("SELECT candidate_users::text AS v FROM kx_flow_task WHERE id = ?") { it.setLong(1, taskId) }

    private fun usersGroupsOf(taskId: Long): List<String> =
        jsonArrayOf("SELECT candidate_groups::text AS v FROM kx_flow_task WHERE id = ?") { it.setLong(1, taskId) }

    private fun variableOf(
        instanceId: String,
        varKey: String,
    ): List<String> =
        jsonArrayOf("SELECT var_value::text AS v FROM kx_flow_variable WHERE instance_id = ? AND var_key = ?") { ps ->
            ps.setString(1, instanceId)
            ps.setString(2, varKey)
        }

    /** 单行 JSONB 文本列 → List<String> 投影（候选/候选组/变量共用读面） */
    private fun jsonArrayOf(
        sql: String,
        binder: (java.sql.PreparedStatement) -> Unit,
    ): List<String> {
        val rows = query(sql, binder)
        if (rows.isEmpty()) return emptyList()
        val raw = rows.single()["v"] as String
        val elements = KJson.default.parseToJsonElement(raw).jsonArray
        return elements.map { it.jsonPrimitive.content }
    }

    private fun outboxTypesOf(
        eventType: String,
        taskId: String,
    ): List<Map<String, Any?>> =
        query(
            "SELECT event_id, payload::text AS payload, business_key, task_id FROM kx_outbox_event " +
                "WHERE event_type = ? AND task_id = ?",
        ) { ps ->
            ps.setString(1, eventType)
            ps.setString(2, taskId)
        }

    @Test
    fun `TASK_CREATED 全链四通道——任务候选组变量与 completed 入箱真库行`() {
        publishRule()
        insertTask(9001, "inst-e2e-1")
        val trigger =
            DispatchTrigger(
                triggerType = DispatchTriggerType.TASK_CREATED,
                defKey = "flow-def-e2e",
                instanceId = "inst-e2e-1",
                taskId = "9001",
                nodeKey = "t1",
                businessKey = "BK-E2E-9001",
                initiator = ActorSnapshot(username = "demo-alice"),
                ruleKeys = listOf("e2e-wb-rule"),
            )
        inTx { facade.resolve(trigger) }

        // ②候选 + 组维度（kx_flow_task 真行）
        assertEquals(listOf("demo-alice", "demo-bob"), usersOf(9001))
        assertEquals(listOf("dispatch:handler"), usersGroupsOf(9001))
        // ①流程变量
        assertEquals(listOf("demo-alice", "demo-bob"), variableOf("inst-e2e-1", "dispatch_handler_assignees"))
        // ③出箱真库行（dispatch.completed——event_id UQ + payload 锚 + scope 三键）
        val completed = outboxTypesOf("dispatch.completed", "9001")
        assertEquals(1, completed.size)
        val payloadObj = KJson.default.parseToJsonElement(completed.single()["payload"] as String).jsonObject
        assertEquals("9001", payloadObj["taskId"]!!.jsonPrimitive.content)
        assertEquals("BK-E2E-9001", completed.single()["business_key"])
        assertTrue((completed.single()["event_id"] as String).isNotBlank())
    }

    @Test
    fun `CC 角色四通道之④——出箱入箱真库行与任务面零写回`() {
        publishRule()
        insertTask(9002, "inst-e2e-2")
        val trigger =
            DispatchTrigger(
                triggerType = DispatchTriggerType.TASK_CREATED,
                defKey = "flow-def-e2e",
                instanceId = "inst-e2e-2",
                taskId = "9002",
                nodeKey = "t1",
                role = DispatchRole.CC,
                initiator = ActorSnapshot(username = "demo-alice"),
                ruleKeys = listOf("e2e-wb-rule"),
            )
        inTx { facade.resolve(trigger) }

        assertTrue(usersOf(9002).isEmpty()) // CC 仅事件不写任务
        val cc = outboxTypesOf("dispatch.cc", "9002")
        assertEquals(1, cc.size)
        assertTrue((cc.single()["event_id"] as String).isNotBlank())
        // completed 通道不在场（CC 面互斥——单事件语义）
        assertEquals(0, outboxTypesOf("dispatch.completed", "9002").size)
    }

    @Test
    fun `人工指派操作面全链——MANUAL_REASSIGN 决策行与任务行写回`() {
        insertTask(9003, "inst-e2e-3", assignee = "demo-alice") // 已签收重派例外通道
        val statusBody =
            client
                .post()
                .uri("/api/dispatch/tasks/9003/assign")
                .header("Content-Type", "application/json")
                .body(
                    """{"targetUsername":"demo-bob","reason":"交接班重派","triggerType":"MANUAL_REASSIGN",""" +
                        """"instanceId":"inst-e2e-3","defKey":"flow-def-e2e","nodeKey":"t1","businessKey":"BK-E2E-9003"}""",
                ).exchange { _, res -> Pair(res.statusCode.value(), String(res.body.readAllBytes())) }
        assertEquals(200, statusBody.first)
        val envelope = KJson.default.parseToJsonElement(statusBody.second).jsonObject
        assertEquals(0, envelope["code"]!!.jsonPrimitive.content.toInt())
        val data = envelope["data"]!!.jsonObject
        assertEquals("9003", data["taskId"]!!.jsonPrimitive.content)
        assertEquals("demo-bob", data["assignee"]!!.jsonPrimitive.content)
        val decisionId = data["decisionId"]!!.jsonPrimitive.content.toLong()
        // 任务行写回真库（setAssignee + 候选收口）
        assertEquals("demo-bob", query("SELECT assignee FROM kx_flow_task WHERE id = 9003").single()["assignee"])
        assertEquals(0, usersOf(9003).size)
        // 决策行词表
        assertEquals(
            "MANUAL_REASSIGN",
            query("SELECT trigger_type FROM kx_dispatch_decision WHERE id = ?") { it.setLong(1, decisionId) }
                .single()["trigger_type"],
        )
    }

    @Test
    fun `人工指派操作面负例——任务缺位 404 透出`() {
        val status =
            client
                .post()
                .uri("/api/dispatch/tasks/999999/assign")
                .header("Content-Type", "application/json")
                .body("""{"targetUsername":"demo-bob","reason":"无任务"}""")
                .exchange { _, res -> res.statusCode.value() }
        assertEquals(404, status)
    }
}
