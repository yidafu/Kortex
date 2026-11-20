package dev.yidafu.kortex.flow.it

import dev.yidafu.kortex.flow.api.FlowFormDirectoryPort
import dev.yidafu.kortex.flow.api.FormDirectoryRef
import dev.yidafu.kortex.flow.api.FormVersionStructure
import dev.yidafu.kortex.flow.core.definition.ir.BlockRefIr
import dev.yidafu.kortex.flow.core.definition.ir.FormBindingIr
import dev.yidafu.kortex.flow.core.definition.ir.IrNode
import dev.yidafu.kortex.flow.core.definition.ir.ProcessIr
import dev.yidafu.kortex.flow.core.kernel.command.TransactionExecutor
import dev.yidafu.kortex.flow.core.kernel.ports.RowIdSequence
import dev.yidafu.kortex.flow.infra.ExposedExecutionStore
import javax.sql.DataSource
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.transactions.TransactionManager
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.springframework.jdbc.datasource.DriverManagerDataSource
import org.testcontainers.containers.PostgreSQLContainer

/*
 * 流程域 IT 基建（切片 D——Testcontainers 真 PG；建表 = 执行 kortex-app V17 迁移 SQL 真身
 * （表单域 sla/workforce IT 同源引用零双源）；Exposed Database.connect + 事务桥 =
 * TransactionExecutor 端口真实现形（app 装配 = Spring tx 桥，本处 = Exposed 裸事务桥——语义同面）。
 */

object FlowPgInfra {
    val pg: PostgreSQLContainer<*> =
        PostgreSQLContainer("postgres:19-alpine").apply {
            withDatabaseName("flow_it")
            withUsername("test")
            withPassword("test")
            start()
        }

    val dataSource: DataSource =
        DriverManagerDataSource(pg.jdbcUrl, pg.username, pg.password)

    @Volatile
    private var database: Database? = null

    /** Exposed 连接（幂等——多 IT 共享容器单连接注册面；V17+V18+V19+V21 应用后注册） */
    fun db(): Database =
        database
            ?: synchronized(this) {
                database
                    ?: run {
                        applyScript("V17__flow_core_tables.sql")
                        applyScript("V18__flow_form_release.sql")
                        applyScript("V19__process_draft.sql")
                        applyScript("V21__flow_variable.sql")
                        Database.connect(dataSource).also { database = it }
                    }
            }

    /** 迁移 SQL 真身执行（裸 JDBC；语句级拆分按分号边界、注释行剥除） */
    private fun applyScript(resource: String) {
        val sql =
            FlowPgInfra::class.java
                .getResourceAsStream("/$resource")
                ?.readBytes()
                ?.decodeToString()
                ?: error("$resource 迁移资源缺失（test resources srcDir 引 kortex-app migrations）")
        val statements =
            sql
                .lineSequence()
                .filterNot { it.trimStart().startsWith("--") }
                .joinToString("\n")
                .split(";")
                .map { it.trim() }
                .filter { it.isNotEmpty() }
        java.io.File("/tmp/flowit-debug.log").appendText("statements=${statements.size}\n")
        dataSource.connection.use { conn ->
            statements.forEach { stmt ->
                java.io.File("/tmp/flowit-debug.log").appendText("exec: " + stmt.take(80).replace("\n", " ") + "\n")
                try {
                    conn.createStatement().use { it.execute(stmt) }
                } catch (ex: Exception) {
                    java.io.File("/tmp/flowit-debug.log").appendText("FAILED: " + ex.message + " SQL>>>" + stmt.take(400) + "\n")
                    throw ex
                }
            }
        }
    }
}

/** Exposed 裸事务桥（§2.5.6 管线事务边界——IT 与 app Spring 桥同语义面） */
object ExposedTx : TransactionExecutor {
    override fun <R> inTransaction(block: () -> R): R = transaction { block() }
}

/** DB 序号源（kx_flow_row_seq——事务内 nextval，app DbSequenceRowIdSequence 同构 Exposed 直查形） */
object SeqRowIds : RowIdSequence {
    override fun next(): Long {
        var id = 0L
        TransactionManager.current().exec("SELECT nextval('kx_flow_row_seq')") { rs ->
            rs.next()
            id = rs.getLong(1)
        }
        return id
    }
}

/** 审批网关 IR（start → t1 → gw →（票面条件）tA /（默认）tB → end——真实链 IT 共用图面） */
fun approvalChainIr(approveCondition: String = "\${task.votes[0] == 'APPROVE'}"): ProcessIr =
    dev.yidafu.kortex.flow.core.definition.ir.ProcessIr(
        ProcessIr.CURRENT_VERSION,
        "proc-approval",
        listOf(
            IrNode(key = "start", type = dev.yidafu.kortex.flow.core.definition.ir.NodeType.START),
            IrNode(
                key = "t1",
                type = dev.yidafu.kortex.flow.core.definition.ir.NodeType.USER_TASK,
                name = "审批",
                formBinding =
                    dev.yidafu.kortex.flow.core.definition.ir.FormBindingIr(
                        formKey = "seed-approval-sheet",
                        blocks =
                            listOf(
                                dev.yidafu.kortex.flow.core.definition.ir
                                    .BlockRefIr("apply-info"),
                                dev.yidafu.kortex.flow.core.definition.ir
                                    .BlockRefIr("approval-opinion", editable = true),
                            ),
                    ),
            ),
            IrNode(key = "gw", type = dev.yidafu.kortex.flow.core.definition.ir.NodeType.EXCLUSIVE_GATEWAY),
            IrNode(key = "tA", type = dev.yidafu.kortex.flow.core.definition.ir.NodeType.USER_TASK),
            IrNode(key = "tB", type = dev.yidafu.kortex.flow.core.definition.ir.NodeType.USER_TASK),
            IrNode(key = "end", type = dev.yidafu.kortex.flow.core.definition.ir.NodeType.END),
        ),
        listOf(
            dev.yidafu.kortex.flow.core.definition.ir
                .IrEdge("e0", "start", "t1"),
            dev.yidafu.kortex.flow.core.definition.ir
                .IrEdge("e1", "t1", "gw"),
            dev.yidafu.kortex.flow.core.definition.ir.IrEdge(
                "e2",
                "gw",
                "tA",
                condition =
                    dev.yidafu.kortex.flow.core.definition.ir
                        .ConditionIr(source = approveCondition),
            ),
            dev.yidafu.kortex.flow.core.definition.ir
                .IrEdge("e3", "gw", "tB", isDefault = true),
            dev.yidafu.kortex.flow.core.definition.ir
                .IrEdge("e4", "tA", "end"),
            dev.yidafu.kortex.flow.core.definition.ir
                .IrEdge("e5", "tB", "end"),
        ),
    )

/** 表单目录替身（V2 校验 / 视图结构 IT 面） */
class FakeDirectory(
    private val forms: MutableMap<String, FormEntry> = mutableMapOf(),
) : FlowFormDirectoryPort {
    data class FormEntry(
        val version: Int?,
        val disabled: Boolean = false,
        val blocks: List<String> = emptyList(),
        val fieldsByBlock: Map<String, List<String>> = emptyMap(),
        val tableVersions: Map<String, Int> = emptyMap(),
    )

    fun register(
        formKey: String,
        entry: FormEntry,
    ) {
        forms[formKey] = entry
    }

    override fun resolve(formKey: String): FormDirectoryRef? =
        forms[formKey]?.let { FormDirectoryRef(formKey, it.version, it.disabled, it.blocks, it.tableVersions) }

    override fun blocksOf(
        formKey: String,
        version: Int,
    ): List<String>? = forms[formKey]?.takeIf { it.version == version }?.blocks

    override fun structureOf(
        formKey: String,
        version: Int,
    ): FormVersionStructure? = forms[formKey]?.takeIf { it.version == version }?.let { FormVersionStructure(it.blocks, it.fieldsByBlock) }
}

/** 真 PG 内核运行面（store = ExposedExecutionStore 真身 + fake 端口族——链路 IT 共用） */
class PgHarness(
    val ir: ProcessIr,
    private val defKey: String = "proc-approval",
    val store: ExposedExecutionStore = ExposedExecutionStore(),
    val publisher: dev.yidafu.kortex.flow.core.RecordingPublisher =
        dev.yidafu.kortex.flow.core
            .RecordingPublisher(),
    assignment: dev.yidafu.kortex.flow.core.kernel.ports.AssignmentPort =
        dev.yidafu.kortex.flow.core
            .FakeAssignment(default = listOf("alice")),
    evaluator: dev.yidafu.kortex.flow.core.kernel.ports.ConditionEvaluatorPort = dev.yidafu.kortex.flow.core.VOTE_EVALUATOR,
    taskHook: dev.yidafu.kortex.flow.core.kernel.ports.TaskFormHook? = null,
) {
    val deps =
        dev.yidafu.kortex.flow.core.kernel.command.KernelDeps(
            store = store,
            definitions =
                dev.yidafu.kortex.flow.core
                    .FakeDefinitions(defKey, ir),
            clock = dev.yidafu.kortex.flow.core.FIXED_CLOCK,
            evaluator = evaluator,
            assignment = assignment,
            snapshotPort = dev.yidafu.kortex.flow.core.TEST_SNAPSHOT_PORT,
            publisher = publisher,
            ids = SeqRowIds,
            idempotency =
                dev.yidafu.kortex.flow.core
                    .FakeIdempotency(),
            tx = ExposedTx,
            taskHook = taskHook,
        )

    val dispatcher =
        dev.yidafu.kortex.flow.core.kernel.command
            .CommandDispatcher(deps)

    fun start(businessKey: String = "BK-IT"): dev.yidafu.kortex.flow.core.kernel.command.CommandReceipt =
        dispatcher.dispatch(
            dev.yidafu.kortex.flow.core.kernel.command.FlowCommand
                .Start(businessKey, defKey, "alice"),
        )

    companion object {
        /** 容器 + 库先决（多 IT 共享单容器） */
        fun boot(): ExposedExecutionStore {
            FlowPgInfra.db()
            return ExposedExecutionStore()
        }
    }
}

/** 每用例清库（表间无 FK——直删序任意；保留序列现值无碍唯一性） */
fun truncateFlowTables() {
    FlowPgInfra.dataSource.connection.use { conn ->
        listOf(
            "kx_flow_transition_log",
            "kx_flow_hi_job",
            "kx_flow_hi_task",
            "kx_flow_hi_activity",
            "kx_flow_job",
            "kx_flow_task",
            "kx_flow_variable",
            "kx_flow_activity_inst",
            "kx_flow_execution",
            "kx_process_publish_snapshot",
            "kx_process_version",
            "kx_process_def",
        ).forEach { table -> conn.createStatement().use { it.execute("TRUNCATE TABLE $table") } }
    }
}

/** 旁路直写（CAS 冲突注入面——绕过聚合模拟并发已提交行） */
fun rawUpdate(sql: String) {
    FlowPgInfra.dataSource.connection.use { conn -> conn.createStatement().use { it.execute(sql) } }
}

/** 单值计数查询（审计面断言） */
fun countOf(
    table: String,
    column: String,
    value: String,
): Int =
    FlowPgInfra.dataSource.connection.use { conn ->
        conn
            .prepareStatement("SELECT count(*) FROM $table WHERE $column = ?")
            .use { ps ->
                ps.setString(1, value)
                ps.executeQuery().use { rs ->
                    rs.next()
                    rs.getInt(1)
                }
            }
    }

/** 测试侧直读包装（store 直调面——命令管线外的一切 store 访问须在 Exposed 事务内） */
fun <T> inTx(block: () -> T): T = transaction { block() }

/** 旁路参数化直写（JSON 载体插入——字符串内插安全面） */
fun rawUpdateParams(
    sql: String,
    params: List<Any?>,
) {
    FlowPgInfra.dataSource.connection.use { conn ->
        conn
            .prepareStatement(sql)
            .use { ps ->
                params.forEachIndexed { index, value ->
                    when (value) {
                        is Int -> ps.setInt(index + 1, value)
                        is Long -> ps.setLong(index + 1, value)
                        is String -> ps.setString(index + 1, value)
                        is Boolean -> ps.setBoolean(index + 1, value)
                        else -> ps.setObject(index + 1, value)
                    }
                }
                ps.executeUpdate()
            }
    }
}
