package dev.yidafu.kortex

import dev.yidafu.kortex.flow.core.kernel.TaskState
import dev.yidafu.kortex.flow.core.kernel.Vote
import dev.yidafu.kortex.flow.core.kernel.command.CommandDispatcher
import dev.yidafu.kortex.flow.core.kernel.command.FlowCommand
import dev.yidafu.kortex.flow.infra.ExposedExecutionStore
import dev.yidafu.kortex.runtime.api.ActorInfo
import dev.yidafu.kortex.runtime.api.GateBindingView
import dev.yidafu.kortex.runtime.formdata.core.workorder.GateService
import dev.yidafu.kortex.runtime.formdata.core.workorder.WoAction
import dev.yidafu.kortex.runtime.formdata.core.workorder.WorkOrderCommand
import dev.yidafu.kortex.runtime.formdata.core.workorder.WorkOrderCommandService
import dev.yidafu.kortex.runtime.formdata.domain.repository.WorkOrderRepository
import dev.yidafu.kortex.runtime.formdata.domain.table.WoGateStatus
import java.time.OffsetDateTime
import javax.sql.DataSource
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.testcontainers.service.connection.ServiceConnection
import org.springframework.context.ApplicationContext
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import org.testcontainers.containers.PostgreSQLContainer
import org.testcontainers.junit.jupiter.Container
import org.testcontainers.junit.jupiter.Testcontainers

/*
 * 闸位会签支路 IT（P0-1 会签执行语义门禁）：全装配 Boot + 真 PG +
 * 会签种子模板（countersign-approval——并行 MI + kortex:approval ALL 双审批人 demo-alice×demo-bob，
 * FlowApprovalSeed dev 门控真发布管线落库）全链走通：
 * 办结闸改道开闸 → 引擎 START 并行展开两会签任务 → 双 APPROVE 收敛 INSTANCE_COMPLETED →
 * 网桥实例 id 反查闸位行 → gateDriven CLOSE（提交人资格 guard 改验）→ 工单 CLOSED；
 * 任一拒票短路（ALL 策略 REJECT_TERMINATE）→ 闸位行 REJECTED 打回（工单保持 PROCESSING）。
 * 闸位机制对模板内部编排零感知——会签 = 纯模板配置事（MI 词表零扩、内核零改动）。
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = [
        "kortex.crypto.key=it-crypto-key-0123456789abcdef",
        "kortex.flow.approval-seed.enabled=true",
    ],
)
@Testcontainers
class WoGateCountersignIT {
    companion object {
        @Container
        @ServiceConnection
        val postgres: PostgreSQLContainer<*> = PostgreSQLContainer("postgres:19-alpine")
    }

    @Autowired
    lateinit var dataSource: DataSource

    @Autowired
    lateinit var gateService: GateService

    @Autowired
    lateinit var commandService: WorkOrderCommandService

    @Autowired
    lateinit var orderRepo: WorkOrderRepository

    @Autowired
    lateinit var dispatcher: CommandDispatcher

    @Autowired
    lateinit var store: ExposedExecutionStore

    private fun seedGateBinding() {
        dataSource.connection.use { conn ->
            conn.createStatement().use { stmt ->
                stmt.execute(
                    "UPDATE kx_form_def SET publish_config = ?::jsonb WHERE form_key = 'seed-approval-sheet'"
                        .replace(
                            "?",
                            "'{\"approvalGates\":[{\"gate\":\"COMPLETION\",\"approvalKey\":\"countersign-approval\"}]}'",
                        ),
                )
            }
        }
    }

    private fun processingOrder(
        businessKey: String,
        handler: String,
    ) {
        transaction {
            orderRepo.insert(
                businessKey = businessKey,
                formKey = "seed-approval-sheet",
                formVersion = 1,
                woTypeCode = "999999",
                deptCode = "demo-field-dept",
                deptName = "现场处置部",
                title = "闸位会签 IT 单",
                description = null,
                priority = "NORMAL",
                startedBy = "demo-carol",
                startedByName = null,
                sourceChannel = "APP",
                sourceSystem = null,
                deadlineAt = null,
                longitude = null,
                latitude = null,
                status = "PROCESSING",
                actor = handler,
                now = OffsetDateTime.now(),
            )
        }
    }

    @Autowired
    lateinit var ctx: ApplicationContext

    private fun <T> springTx(block: () -> T): T =
        TransactionTemplate(
            ctx.getBean(PlatformTransactionManager::class.java),
        ).execute { block() } ?: error("事务回调返回 null（防御）")

    private fun statusOf(businessKey: String): String = transaction { orderRepo.requireByBusinessKey(businessKey).status }

    private fun activeTasks(engineKey: String): List<Long> =
        transaction {
            store
                .loadInstance(engineKey)
                ?.tasks
                ?.filter {
                    it.state == TaskState.CREATED ||
                        it.state == TaskState.CLAIMED
                }?.map { it.id }
                .orEmpty()
        }

    @Test
    fun `会签种子模板就位（真发布管线——countersign-approval 并行 MI 双审批人）`() {
        val count =
            dataSource.connection.use { conn ->
                conn.createStatement().use { stmt ->
                    stmt
                        .executeQuery(
                            "SELECT count(*) FROM kx_process_version WHERE process_def_key = 'countersign-approval' AND ir_json IS NOT NULL",
                        ).use { rs ->
                            rs.next()
                            rs.getInt(1)
                        }
                }
            }
        assertEquals(1, count)
    }

    @Test
    fun `办结闸会签全链——改道开闸并行双任务，双 APPROVE 收敛驱动 gateDriven CLOSE 落 CLOSED`() {
        seedGateBinding()
        val bk = "GT-CS-${System.nanoTime()}"
        processingOrder(bk, "demo-bob")

        val order = transaction { orderRepo.requireByBusinessKey(bk) }
        val binding = GateBindingView("COMPLETION", "countersign-approval")
        val result =
            springTx {
                gateService.openGateForCommand(
                    order,
                    WorkOrderCommand(
                        businessKey = bk,
                        action = WoAction.CLOSE,
                        actor = ActorInfo("demo-bob"),
                        closeReason = "RESOLVED",
                    ),
                    binding,
                )
            }
        // 原命令不执行——工单保持 PROCESSING；闸位行 IN_FLIGHT
        assertEquals("PROCESSING", result.toStatus)
        assertEquals("PROCESSING", statusOf(bk))
        val gate = transaction { gateService.listGates(bk).single() }
        assertEquals(WoGateStatus.IN_FLIGHT, gate.status)
        assertEquals("countersign-approval", gate.defKey)
        assertTrue(gate.approvalInstanceId.startsWith("G::"))

        // 并行 MI 展开 = 双会签任务（demo-alice × demo-bob）
        val tasks = activeTasks(gate.approvalInstanceId)
        assertEquals(2, tasks.size)

        // 双 APPROVE（任一次序）→ ALL 收敛 → INSTANCE_COMPLETED → 网桥结论路由
        dispatcher.dispatch(
            FlowCommand.TaskComplete(
                tasks[0],
                Vote.APPROVE,
                "同意办结",
                actor = "demo-alice",
                idemKey = "it-cs-1-${tasks[0]}",
            ),
        )
        dispatcher.dispatch(
            FlowCommand.TaskComplete(
                tasks[1],
                Vote.APPROVE,
                "同意办结",
                actor = "demo-bob",
                idemKey = "it-cs-2-${tasks[1]}",
            ),
        )

        assertEquals("CLOSED", statusOf(bk))
        val concluded = transaction { gateService.listGates(bk).single() }
        assertEquals(WoGateStatus.APPROVED, concluded.status)
        assertEquals("RESOLVED", transaction { orderRepo.requireByBusinessKey(bk).closeReason })
    }

    @Test
    fun `会签任一拒票短路——ALL 策略 REJECT_TERMINATE，闸位行 REJECTED 打回（工单保持 PROCESSING）`() {
        seedGateBinding()
        val bk = "GT-CR-${System.nanoTime()}"
        processingOrder(bk, "demo-bob")

        val order = transaction { orderRepo.requireByBusinessKey(bk) }
        val result =
            springTx {
                gateService.openGateForCommand(
                    order,
                    WorkOrderCommand(businessKey = bk, action = WoAction.CLOSE, actor = ActorInfo("demo-bob")),
                    GateBindingView("COMPLETION", "countersign-approval"),
                )
            }
        assertEquals("PROCESSING", result.toStatus)
        val gate = transaction { gateService.listGates(bk).single() }
        val tasks = activeTasks(gate.approvalInstanceId)
        assertEquals(2, tasks.size)

        // 首票 APPROVE 不收敛（M_OF_N/ALL 需全量）+ 次票 REJECT 短路
        dispatcher.dispatch(
            FlowCommand.TaskComplete(
                tasks[0],
                Vote.APPROVE,
                null,
                actor = "demo-alice",
                idemKey = "it-cr-1-${tasks[0]}",
            ),
        )
        dispatcher.dispatch(
            FlowCommand.TaskComplete(
                tasks[1],
                Vote.REJECT,
                "证据不足",
                actor = "demo-bob",
                idemKey = "it-cr-2-${tasks[1]}",
            ),
        )

        assertEquals("PROCESSING", statusOf(bk))
        val rejected = transaction { gateService.listGates(bk).single() }
        assertEquals(WoGateStatus.REJECTED, rejected.status)
        assertEquals("证据不足", rejected.comment)
        assertNotNull(rejected.decidedBy)
    }
}
