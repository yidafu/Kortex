package dev.yidafu.kortex.flow.it

import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.dispatch.api.TaskAssignmentPort
import dev.yidafu.kortex.flow.core.FIXED_CLOCK
import dev.yidafu.kortex.flow.core.FakeAssignment
import dev.yidafu.kortex.flow.core.FakeDefinitions
import dev.yidafu.kortex.flow.core.FakeIdempotency
import dev.yidafu.kortex.flow.core.RecordingPublisher
import dev.yidafu.kortex.flow.core.TEST_SNAPSHOT_PORT
import dev.yidafu.kortex.flow.core.VOTE_EVALUATOR
import dev.yidafu.kortex.flow.core.kernel.Vote
import dev.yidafu.kortex.flow.core.kernel.command.CommandDispatcher
import dev.yidafu.kortex.flow.core.kernel.command.FlowCommand
import dev.yidafu.kortex.flow.core.kernel.command.KernelDeps
import dev.yidafu.kortex.flow.domain.table.FlowTaskTable
import dev.yidafu.kortex.flow.domain.table.FlowVariableTable
import dev.yidafu.kortex.flow.infra.ExposedExecutionStore
import dev.yidafu.kortex.flow.infra.FlowTaskAssignmentAdapter
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonPrimitive
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

/*
 * D2 写回真实化 IT（§7-8 适配器真库走查）：FlowTaskAssignmentAdapter 七方法 × kx_flow_task /
 * kx_flow_variable 真表——①变量 upsert ②原子「未签收校验 + 权威候选替换」（happy / TASK_CLAIMED /
 * 已终局 / 缺位 40414 / 标识非法）③直写候选去重 ④收口幂等静默 ⑤指派原语（终局 40966）⑥复核读。
 * 事务口径双态覆盖：签名直调（无事务自开）与 inTx 包裹（调用方事务加入）。
 */
class FlowTaskAssignmentIT {
    private val store: ExposedExecutionStore = PgHarness.boot()
    private val adapter: TaskAssignmentPort = FlowTaskAssignmentAdapter()

    @BeforeEach
    fun setUp() {
        truncateFlowTables()
    }

    @AfterEach
    fun tearDown() {
        truncateFlowTables()
    }

    /** 真实例起步（内核 START 命令面——t1 任务停靠，候选 = FakeAssignment alice） */
    private fun startedTask(businessKey: String): Pair<Long, String> {
        PgHarness(approvalChainIr()).start(businessKey)
        val task = inTx { store.loadInstance(businessKey) }!!.tasks.single()
        return task.id to task.instanceId
    }

    private fun dispatcher(): CommandDispatcher =
        CommandDispatcher(
            KernelDeps(
                store = store,
                definitions = FakeDefinitions("proc-approval", approvalChainIr()),
                clock = FIXED_CLOCK,
                evaluator = VOTE_EVALUATOR,
                assignment = FakeAssignment(default = listOf("alice")),
                snapshotPort = TEST_SNAPSHOT_PORT,
                publisher = RecordingPublisher(),
                ids = SeqRowIds,
                idempotency = FakeIdempotency(),
                tx = ExposedTx,
            ),
        )

    @Test
    fun `候选写回——未签收权威替换与守卫三态`() {
        val (taskId, _) = startedTask("BK-WB-1")
        // 未签收：权威替换（users + 组维度）→ true；rev 递增；重复项去重
        assertTrue(adapter.addCandidatesIfUnclaimed(taskId.toString(), listOf("u1", "u2", "u1"), "dispatch:handler"))
        val row = taskRow(taskId)
        assertEquals(listOf("u1", "u2"), row[FlowTaskTable.candidateUsers])
        assertEquals(listOf("dispatch:handler"), row[FlowTaskTable.candidateGroups])
        assertEquals(2L, row[FlowTaskTable.rev])
        // 组缺省 = 空组集（listOfNotNull null 臂）
        assertTrue(adapter.addCandidatesIfUnclaimed(taskId.toString(), listOf("u3"), null))
        assertEquals(listOf("u3"), taskRow(taskId)[FlowTaskTable.candidateUsers])
        assertTrue(taskRow(taskId)[FlowTaskTable.candidateGroups].isEmpty())

        // 已签收 → false（TASK_CLAIMED 守卫——候选不被覆盖，签收即清空语义不被破坏）
        val claimedId = startedTask("BK-WB-2").first
        dispatcher().dispatch(FlowCommand.Claim(claimedId, "alice"))
        assertFalse(adapter.addCandidatesIfUnclaimed(claimedId.toString(), listOf("u9"), null))
        assertTrue(taskRow(claimedId)[FlowTaskTable.candidateUsers].isEmpty())
        assertEquals("alice", taskRow(claimedId)[FlowTaskTable.assignee])

        // 已终局 → false（同守卫通道）
        val doneId = startedTask("BK-WB-3").first
        val completeThrough = dispatcher()
        completeThrough.dispatch(FlowCommand.Claim(doneId, "alice"))
        completeThrough.dispatch(FlowCommand.TaskComplete(doneId, Vote.APPROVE, null, "alice"))
        assertFalse(adapter.addCandidatesIfUnclaimed(doneId.toString(), listOf("u9"), null))

        // 任务缺位 → 40414（写回失败通道——管道侧 WRITE_BACK_FAILED 收口）
        val missing =
            assertThrows<KortexException> {
                adapter.addCandidatesIfUnclaimed("999999", listOf("u1"), null)
            }
        assertEquals(40414, missing.errorCode.code)
        // 标识非法（非数字）→ 40414 同通道
        val malformed =
            assertThrows<KortexException> {
                adapter.addCandidatesIfUnclaimed("task-abc", listOf("u1"), null)
            }
        assertEquals(40414, malformed.errorCode.code)
    }

    @Test
    fun `直写候选与收口幂等静默`() {
        val taskId = startedTask("BK-WB-4").first
        adapter.addCandidateUser(taskId.toString(), "u1")
        adapter.addCandidateUser(taskId.toString(), "u1") // 追加去重
        adapter.addCandidateGroup(taskId.toString(), "g1")
        adapter.addCandidateGroup(taskId.toString(), "g1")
        // 初始候选（FakeAssignment alice）保留 + 追加去重
        assertEquals(listOf("alice", "u1"), taskRow(taskId)[FlowTaskTable.candidateUsers])
        assertEquals(listOf("g1"), taskRow(taskId)[FlowTaskTable.candidateGroups])

        // 收口：在册候选移除 → 幂等静默重复 / 无此候选 / 任务缺位 / 标识非法均不报错
        adapter.removeCandidateUser(taskId.toString(), "u1")
        assertEquals(listOf("alice"), taskRow(taskId)[FlowTaskTable.candidateUsers])
        adapter.removeCandidateUser(taskId.toString(), "u1")
        adapter.removeCandidateUser(taskId.toString(), "ghost")
        adapter.removeCandidateUser("999999", "u1")
        adapter.removeCandidateUser("task-abc", "u1")
        assertEquals(listOf("alice"), taskRow(taskId)[FlowTaskTable.candidateUsers])
        assertEquals(listOf("g1"), taskRow(taskId)[FlowTaskTable.candidateGroups])

        // 直写候选缺位 / 非法标识 → 40414（原语通道不静默）
        assertEquals(40414, assertThrows<KortexException> { adapter.addCandidateUser("999999", "u1") }.errorCode.code)
        assertEquals(40414, assertThrows<KortexException> { adapter.addCandidateGroup("task-abc", "g1") }.errorCode.code)
    }

    @Test
    fun `指派原语与复核读——终局拒与快照三态`() {
        val (taskId, instanceId) = startedTask("BK-WB-5")
        adapter.addCandidateUser(taskId.toString(), "u0")
        adapter.setAssignee(taskId.toString(), "assignee-a")
        val row = taskRow(taskId)
        assertEquals("assignee-a", row[FlowTaskTable.assignee])
        assertEquals("CREATED", row[FlowTaskTable.state]) // 状态机归内核命令——纯 assignee 写

        val snapshot = adapter.getTask(taskId.toString())!!
        assertEquals(taskId.toString(), snapshot.taskId)
        assertEquals(instanceId, snapshot.instanceId)
        assertEquals("assignee-a", snapshot.assignee)
        assertEquals(listOf("alice", "u0"), snapshot.candidateUsers)
        assertTrue(snapshot.claimed)

        // 已终局指派 → 40966；缺位 / 非法标识 → 40414
        val doneId = startedTask("BK-WB-6").first
        val completeThrough = dispatcher()
        completeThrough.dispatch(FlowCommand.Claim(doneId, "alice"))
        completeThrough.dispatch(FlowCommand.TaskComplete(doneId, Vote.APPROVE, null, "alice"))
        assertEquals(40966, assertThrows<KortexException> { adapter.setAssignee(doneId.toString(), "u1") }.errorCode.code)
        assertEquals(40414, assertThrows<KortexException> { adapter.setAssignee("999999", "u1") }.errorCode.code)
        assertEquals(40414, assertThrows<KortexException> { adapter.setAssignee("task-abc", "u1") }.errorCode.code)

        // 复核读三态：缺位 / 非法标识 = null；无 assignee = unclaimed
        assertNull(adapter.getTask("999999"))
        assertNull(adapter.getTask("task-abc"))
        val freshId = startedTask("BK-WB-7").first
        assertFalse(adapter.getTask(freshId.toString())!!.claimed)
    }

    @Test
    fun `流程变量通道——实例作用域 upsert 覆盖写与值面投影`() {
        adapter.setVariables(
            "inst-var-1",
            mapOf(
                "dispatch_handler_assignees" to listOf("u1", "u2"), // 主形态 List<String>
                "dispatch_cc_assignees" to listOf("cc1"), // CC 角色变量
                "scalar" to "v",
                "count" to 3,
                "flag" to true,
                "nested" to mapOf("k" to "inner"), // Map → JsonObject
                "role" to FlowVarTestRole.HANDLER, // Enum → 常量名
                "raw" to JsonPrimitive("raw-el"), // JsonElement 直通
                "blank" to null, // JsonNull
                "other" to FlowVarValue(7), // else 臂 toString
            ),
        )
        val values = variableRows("inst-var-1")
        assertEquals(10, values.size)
        assertEquals("""["u1","u2"]""", values.getValue("dispatch_handler_assignees").toString())
        assertEquals("""["cc1"]""", values.getValue("dispatch_cc_assignees").toString())
        assertEquals("v", values.getValue("scalar").jsonPrimitive.content)
        assertEquals("3", values.getValue("count").jsonPrimitive.content)
        assertEquals("true", values.getValue("flag").jsonPrimitive.content)
        assertEquals("""{"k":"inner"}""", values.getValue("nested").toString())
        assertEquals("HANDLER", values.getValue("role").jsonPrimitive.content)
        assertEquals("raw-el", values.getValue("raw").jsonPrimitive.content)
        assertEquals("null", values.getValue("blank").toString())
        assertEquals("FlowVarValue(value=7)", values.getValue("other").jsonPrimitive.content)

        // 同键重写 = 覆盖（行数不增）——分派重解析语义
        adapter.setVariables("inst-var-1", mapOf("dispatch_handler_assignees" to listOf("u9")))
        val rewritten = variableRows("inst-var-1")
        assertEquals(10, rewritten.size)
        assertEquals("""["u9"]""", rewritten.getValue("dispatch_handler_assignees").toString())
        // 实例隔离
        adapter.setVariables("inst-var-2", mapOf("k" to "v2"))
        assertEquals(1, variableRows("inst-var-2").size)
        assertEquals(10, variableRows("inst-var-1").size)
    }

    private fun taskRow(taskId: Long) = inTx { FlowTaskTable.selectAll().where { FlowTaskTable.id eq taskId }.single() }

    private fun variableRows(instanceId: String): Map<String, JsonElement> =
        inTx {
            FlowVariableTable
                .selectAll()
                .where { FlowVariableTable.instanceId eq instanceId }
                .associate { it[FlowVariableTable.varKey] to it[FlowVariableTable.varValue] }
        }
}

/** 变量值投影覆盖辅助枚举 / 载体（variableElementOf 分支直测锚） */
private enum class FlowVarTestRole {
    HANDLER,
}

private data class FlowVarValue(
    val value: Int,
)
