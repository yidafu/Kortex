package dev.yidafu.kortex.assembly.flow

import dev.yidafu.kortex.common.json.KJson
import dev.yidafu.kortex.design.modeling.form.core.snapshot.FieldNode
import dev.yidafu.kortex.design.modeling.form.core.snapshot.FormSnapshot
import dev.yidafu.kortex.design.modeling.form.core.snapshot.SnapshotAssembler
import dev.yidafu.kortex.design.modeling.form.domain.repository.FormDefRepository
import dev.yidafu.kortex.design.modeling.form.domain.repository.FormVersionRepository
import dev.yidafu.kortex.design.modeling.form.domain.table.FormStatus
import dev.yidafu.kortex.flow.api.FlowFormDirectoryPort
import dev.yidafu.kortex.flow.api.FormDirectoryRef
import dev.yidafu.kortex.flow.api.FormVersionStructure
import dev.yidafu.kortex.flow.compiler.BpmnCompiler
import dev.yidafu.kortex.flow.core.definition.FlowDefinitionService
import dev.yidafu.kortex.flow.core.definition.FlowDefinitionSnapshotPort
import dev.yidafu.kortex.flow.core.definition.ProcessCompilerPort
import dev.yidafu.kortex.flow.core.definition.PublishBindingValidator
import dev.yidafu.kortex.flow.core.definition.ir.IrNode
import dev.yidafu.kortex.flow.core.kernel.command.CommandDispatcher
import dev.yidafu.kortex.flow.core.kernel.command.KernelConfig
import dev.yidafu.kortex.flow.core.kernel.command.KernelDeps
import dev.yidafu.kortex.flow.core.kernel.command.TransactionExecutor
import dev.yidafu.kortex.flow.core.kernel.ports.AssignmentPort
import dev.yidafu.kortex.flow.core.kernel.ports.ConditionEvaluatorPort
import dev.yidafu.kortex.flow.core.kernel.ports.DefinitionSnapshotPort
import dev.yidafu.kortex.flow.core.kernel.ports.FlowClock
import dev.yidafu.kortex.flow.core.kernel.ports.RowIdSequence
import dev.yidafu.kortex.flow.core.kernel.ports.SnapshotProjectionPort
import dev.yidafu.kortex.flow.core.scheduler.FlowJobScheduler
import dev.yidafu.kortex.flow.core.scheduler.FlowSchedulerConfig
import dev.yidafu.kortex.flow.core.task.FlowTaskService
import dev.yidafu.kortex.flow.domain.repository.FlowJobOpsRepository
import dev.yidafu.kortex.flow.domain.repository.FlowTaskQueryRepository
import dev.yidafu.kortex.flow.domain.repository.ProcessDefinitionRepository
import dev.yidafu.kortex.flow.infra.ExposedExecutionStore
import dev.yidafu.kortex.message.api.OutboxPublisher
import dev.yidafu.kortex.runtime.formdata.domain.repository.FormDataVersionRepository
import dev.yidafu.kortex.runtime.formdata.domain.repository.WorkOrderRepository
import dev.yidafu.kortex.script.BoundScriptEvaluator
import dev.yidafu.kortex.script.ScriptLimits
import javax.sql.DataSource
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull
import org.jetbrains.exposed.v1.jdbc.transactions.TransactionManager
import org.slf4j.LoggerFactory
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.context.SmartLifecycle
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate

/*
 * 切片 D 流程域装配（F1+F2+R11-f——app 组装层，域间零编译依赖经 kortex-api 契约接口）：
 * 内核端口束（store/definitions/clock/evaluator/assignment/snapshot/publisher/ids/idempotency/tx）
 * + 定义资产发布管线（compiler = kortex-flow-compiler BpmnCompiler，仅发布路径）+ 任务面 + 调度器。
 * V17 迁移链随 kortex-app migrations 目录自动纳入；V18 审批种子见 FlowApprovalSeed。
 */

/** kortex.flow.* 配置键（§2.12 子集——调度器 + 内核重试纵深；低频配置重启生效） */
@ConfigurationProperties("kortex.flow")
data class FlowProperties(
    val scheduler: SchedulerProps = SchedulerProps(),
    val command: CommandProps = CommandProps(),
    val kernel: KernelProps = KernelProps(),
    /** 审批种子门控（dev 演示——缺省关；e2e/bootRun 开 `kortex.flow.approval-seed.enabled=true`） */
    val approvalSeed: SeedProps = SeedProps(),
) {
    data class SchedulerProps(
        val enabled: Boolean = true,
        val pollIntervalMs: Long = 1000,
        val claimBatch: Int = 20,
        val lockTtlMs: Long = 60000,
        val retryMax: Int = 5,
        val retryBaseDelayMs: Long = 30000,
    )

    data class CommandProps(
        /** kortex.flow.command.retry-max（FL3 命令乐观锁重试上限） */
        val retryMax: Int = 3,
    )

    data class KernelProps(
        /** kortex.flow.kernel.max-advance-steps（单命令推进链步数上界） */
        val maxAdvanceSteps: Int = 1000,
    )

    data class SeedProps(
        val enabled: Boolean = false,
        val defKey: String = "std-approval",
        /** 审批人固定候选（V13 dev 种子 onDuty 人员） */
        val approver: String = "demo-alice",
    )
}

@Configuration(proxyBeanMethods = false)
class FlowWiring {
    // ------------------------------------------------------------ 内核端口束

    @Bean
    fun flowClock(): FlowClock =
        FlowClock {
            kotlinx.datetime.Instant.fromEpochMilliseconds(
                java.time.Clock
                    .systemUTC()
                    .millis(),
            )
        }

    @Bean
    fun flowRowIdSequence(dataSource: DataSource): RowIdSequence = DbSequenceRowIdSequence(dataSource)

    @Bean
    fun flowTransactionExecutor(transactionManager: PlatformTransactionManager): TransactionExecutor =
        object : TransactionExecutor {
            private val template = TransactionTemplate(transactionManager)

            override fun <R> inTransaction(block: () -> R): R = template.execute { block() } as R
        }

    @Bean
    fun exposedExecutionStore(): ExposedExecutionStore = ExposedExecutionStore()

    @Bean
    fun flowDefinitionSnapshotPort(repo: ProcessDefinitionRepository): DefinitionSnapshotPort = FlowDefinitionSnapshotPort(repo)

    @Bean
    fun flowFormDirectoryBridge(
        defRepo: FormDefRepository,
        versionRepo: FormVersionRepository,
    ): FlowFormDirectoryPort = FlowFormDirectoryBridge(defRepo, versionRepo)

    /** R15-1 流程表单设计态读桥（design 聚合端点消费 flow 侧资产——release 台账 latest + 流程 XML 投影） */
    @Bean
    fun flowFormAssetReadBridge(
        repo: ProcessDefinitionRepository,
        releaseRepo: dev.yidafu.kortex.flow.domain.repository.FlowFormReleaseRepository,
    ): dev.yidafu.kortex.flow.api.FlowFormAssetReadPort = FlowFormAssetReadBridge(repo, releaseRepo)

    @Bean
    fun flowSnapshotProjectionBridge(dataVersionRepo: FormDataVersionRepository): SnapshotProjectionPort =
        FlowSnapshotProjectionBridge(dataVersionRepo)

    @Bean
    fun flowConditionEvaluator(evaluator: BoundScriptEvaluator): ConditionEvaluatorPort = FlowConditionEvaluatorAdapter(evaluator)

    @Bean
    fun flowAssignmentPort(): AssignmentPort = DefaultAssignmentPort()

    // ------------------------------------------------------------ 内核 + 任务面

    @Bean
    fun flowInstanceEventBridge(
        outbox: OutboxPublisher,
        store: ExposedExecutionStore,
        orderRepo: WorkOrderRepository,
        decisions: dev.yidafu.kortex.flow.api.ApprovalDecisionPort,
    ): FlowInstanceEventBridge = FlowInstanceEventBridge(outbox, store, orderRepo, decisions)

    @Bean
    @Suppress("LongParameterList") // 内核端口束 DI 面——参数即依赖清单，收参数对象只加解包噪音
    fun flowCommandDispatcher(
        store: ExposedExecutionStore,
        definitions: DefinitionSnapshotPort,
        clock: FlowClock,
        evaluator: ConditionEvaluatorPort,
        assignment: AssignmentPort,
        snapshotPort: SnapshotProjectionPort,
        ids: RowIdSequence,
        idempotency: dev.yidafu.kortex.intake.api.IdempotencyPort,
        tx: TransactionExecutor,
        props: FlowProperties,
        eventBridge: FlowInstanceEventBridge,
    ): CommandDispatcher =
        CommandDispatcher(
            KernelDeps(
                store = store,
                definitions = definitions,
                clock = clock,
                evaluator = evaluator,
                assignment = assignment,
                snapshotPort = snapshotPort,
                publisher = eventBridge,
                ids = ids,
                idempotency = idempotency,
                tx = tx,
                config =
                    KernelConfig(
                        commandRetryMax = props.command.retryMax,
                        maxAdvanceSteps = props.kernel.maxAdvanceSteps,
                    ),
            ),
        )

    @Bean
    fun flowTaskQueryRepository(): FlowTaskQueryRepository = FlowTaskQueryRepository()

    /** R12-a 节点视图解析默认实现（E8 PermissionSetProvider 委托源——表单域槽位桥随 E8 批挂账） */
    @Bean
    fun flowViewResolutionApi(
        store: ExposedExecutionStore,
        relApi: dev.yidafu.kortex.runtime.api.DocumentRelApi,
        directory: FlowFormDirectoryPort,
    ): dev.yidafu.kortex.flow.api.FlowViewResolutionApi =
        dev.yidafu.kortex.flow.core.task
            .FlowViewResolutionService(store, relApi, directory)

    @Bean
    fun flowTaskService(
        dispatcher: CommandDispatcher,
        queryRepo: FlowTaskQueryRepository,
        store: ExposedExecutionStore,
    ): FlowTaskService = FlowTaskService(dispatcher, queryRepo, store)

    // ------------------------------------------------------------ 定义资产 + 发布管线

    @Bean
    fun processDefinitionRepository(): ProcessDefinitionRepository = ProcessDefinitionRepository()

    /** 编译器（FL9——BpmnCompiler object 实现 ProcessCompilerPort，仅发布路径消费；内核零 parser 依赖） */
    @Bean
    fun flowProcessCompiler(): ProcessCompilerPort = BpmnCompiler

    @Bean
    fun publishBindingValidator(directory: FlowFormDirectoryPort): PublishBindingValidator = PublishBindingValidator(directory)

    @Bean
    @Suppress("LongParameterList") // 发布管线依赖束 DI 面——同上口径
    fun flowDefinitionService(
        repo: ProcessDefinitionRepository,
        compiler: ProcessCompilerPort,
        directory: FlowFormDirectoryPort,
        validator: PublishBindingValidator,
        clock: FlowClock,
        tx: TransactionExecutor,
    ): FlowDefinitionService = FlowDefinitionService(repo, compiler, directory, validator, clock, tx)

    // ------------------------------------------------------------ 调度器（F4 最小）

    @Bean
    fun flowJobOpsRepository(dataSource: DataSource): FlowJobOpsRepository = FlowJobOpsRepository(dataSource)

    @Bean
    fun flowJobScheduler(
        repo: FlowJobOpsRepository,
        dispatcher: CommandDispatcher,
        tx: TransactionExecutor,
        props: FlowProperties,
    ): FlowJobScheduler =
        FlowJobScheduler(
            repo,
            dispatcher,
            tx,
            FlowSchedulerConfig(
                enabled = props.scheduler.enabled,
                pollIntervalMs = props.scheduler.pollIntervalMs,
                claimBatch = props.scheduler.claimBatch,
                lockTtlMs = props.scheduler.lockTtlMs,
                retryMax = props.scheduler.retryMax,
                retryBaseDelayMs = props.scheduler.retryBaseDelayMs,
                commandRetryMax = props.command.retryMax,
            ),
        )

    @Bean
    fun flowSchedulerLifecycle(scheduler: FlowJobScheduler): SmartLifecycle =
        object : SmartLifecycle {
            private var running = false

            override fun start() {
                scheduler.start()
                running = true
            }

            override fun stop() {
                scheduler.stop()
                running = false
            }

            override fun isRunning(): Boolean = running

            override fun getPhase(): Int = Int.MAX_VALUE - 1
        }
}

// ============================================================ 桥适配器族

/** 序号源（kx_flow_row_seq——执行态四表行 id 单源；Exposed 事务连接内取值，零额外连接占用） */
class DbSequenceRowIdSequence(
    // DI 位保留（行 id 序列源与连接池同源——后续时钟/序列策略注入点）；本体走事务当前连接
    @Suppress("UnusedPrivateProperty", "UNUSED_PARAMETER") private val dataSource: DataSource,
) : RowIdSequence {
    override fun next(): Long {
        var id = 0L
        TransactionManager.current().exec("SELECT nextval('kx_flow_row_seq')") { rs ->
            rs.next()
            id = rs.getLong(1)
        }
        return id
    }
}

/**
 * 表单目录桥（V2 跨域校验 + formVersion 回填 + R12-a 视图结构源——design 域仓储直查，
 * 域间零编译依赖经 flow.api 端口）。
 */
class FlowFormDirectoryBridge(
    private val defRepo: FormDefRepository,
    private val versionRepo: FormVersionRepository,
) : FlowFormDirectoryPort {
    override fun resolve(formKey: String): FormDirectoryRef? {
        val def = defRepo.findByKey(formKey) ?: return null
        val published = def.status == FormStatus.PUBLISHED && def.currentVersion > 0
        val snapshot = if (published) snapshotOf(formKey, def.currentVersion) else null
        return FormDirectoryRef(
            formKey = formKey,
            publishedVersion = if (published) def.currentVersion else null,
            disabled = def.status == FormStatus.DISABLED,
            blocks = snapshot?.blocks?.map { it.blockKey }.orEmpty(),
            tableVersions = snapshot?.tableVersions.orEmpty(),
        )
    }

    override fun blocksOf(
        formKey: String,
        version: Int,
    ): List<String>? = snapshotOf(formKey, version)?.blocks?.map { it.blockKey }

    override fun structureOf(
        formKey: String,
        version: Int,
    ): FormVersionStructure? {
        val snapshot = snapshotOf(formKey, version) ?: return null
        val fields = FieldNode.flatten(snapshot.fields)
        val byBlock =
            snapshot.blocks.associate { block ->
                block.blockKey to fields.filter { it.groupName == block.blockKey }.map { it.fieldKey }
            }
        return FormVersionStructure(
            blocks = snapshot.blocks.map { it.blockKey },
            fieldsByBlock = byBlock,
        )
    }

    private fun snapshotOf(
        formKey: String,
        version: Int,
    ): FormSnapshot? =
        versionRepo.findByVersion(formKey, version)?.let { row ->
            runCatching {
                KJson.default.decodeFromJsonElement(
                    FormSnapshot.serializer(),
                    SnapshotAssembler.parse(row.snapshot).json,
                )
            }.getOrNull()
        }
}

/** FL8 求值投影桥（表单数据版本快照字段面——businessKey → 最新 docVersion payload 树） */
class FlowSnapshotProjectionBridge(
    private val dataVersionRepo: FormDataVersionRepository,
) : SnapshotProjectionPort {
    override fun project(businessKey: String): JsonObject? =
        dataVersionRepo
            .listByBusinessKey(businessKey)
            .maxByOrNull { it.docVersion }
            ?.payload as? JsonObject
}

/**
 * 流程表单设计态读桥（R15-1——FlowFormAssetReadPort 生产实现；事务上下文随调用方 design 聚合服务
 * readOnly 事务进入，桥本体零事务注解——FlowFormDirectoryBridge 同款口径）。
 */
class FlowFormAssetReadBridge(
    private val repo: ProcessDefinitionRepository,
    private val releaseRepo: dev.yidafu.kortex.flow.domain.repository.FlowFormReleaseRepository,
) : dev.yidafu.kortex.flow.api.FlowFormAssetReadPort {
    /** kx_flow_form_release max(release_version)——INSERT-only 台账 latest 语义 */
    override fun latestReleaseVersion(formKey: String): Int? = releaseRepo.latestReleaseVersion(formKey)

    /** 一期流程域无草稿轴——投影最新已发布版本 bpmn_xml（R15-3/4 草稿轴落地后切真草稿源） */
    override fun processDraftXml(processDefKey: String): String? = repo.latestPublishedVersion(processDefKey)?.bpmnXml
}

/** 条件求值适配（FL2 单栈——UEL 翻译后的 JS 表达式进 QuickJS 沙箱；异常/超时按假 + 告警 §2.4） */
class FlowConditionEvaluatorAdapter(
    private val evaluator: BoundScriptEvaluator,
) : ConditionEvaluatorPort {
    private val log = LoggerFactory.getLogger(FlowConditionEvaluatorAdapter::class.java)

    @Suppress("SwallowedException") // 求值失败按假走默认边（网关兜底——V1 保证 default 边在场）
    override fun evaluate(
        source: String,
        projection: JsonObject,
    ): Boolean =
        try {
            val program = "function $ENTRY(ctx){ const {form, task, env} = ctx; return ($source); }"
            val result = evaluator.evaluate(program, entryFunction = ENTRY, variables = toPlain(projection), limits = ScriptLimits.DEFAULT)
            result == true
        } catch (ex: Exception) {
            log.warn("flow condition evaluate failed-as-false: source={} reason={}", source, ex.message)
            false
        }

    /** JsonObject → 求值变量面（Map/List/标量——jsLiteral JSON 文本通道绑定嵌套结构） */
    private fun toPlain(element: JsonElement): Map<String, Any?> =
        (element as? JsonObject)?.entries?.associate { (k, v) -> k to plainOf(v) }.orEmpty()

    private fun plainOf(element: JsonElement): Any? =
        when (element) {
            is JsonNull -> null
            is JsonPrimitive ->
                when {
                    element.isString -> element.contentOrNull
                    element.booleanOrNull != null -> element.booleanOrNull
                    element.longOrNull != null -> element.longOrNull
                    else -> element.doubleOrNull ?: element.contentOrNull
                }

            is JsonArray -> element.map(::plainOf)
            is JsonObject -> element.entries.associate { (k, v) -> k to plainOf(v) }
        }

    companion object {
        const val ENTRY = "__k2FlowCond"
    }
}

/**
 * 候选集解析缺省面（AssignmentPort 一期最小实现——fixedUsers 直带；ruleKey/role 分派域目录解析
 * 随切片 B TaskAssignmentPort 桥接换真；expression 一期不支持返回空集 40950 收口）。
 */
class DefaultAssignmentPort : AssignmentPort {
    override fun resolve(
        node: IrNode,
        projection: JsonObject,
    ): List<String> {
        val assignee = node.assignee ?: return emptyList()
        val fixed = assignee.fixedUsers
        if (fixed.isNotEmpty()) return fixed
        // role/ruleKey/expression = 分派域解析面（§2.5.5 端口表——TaskAssignmentPort 适配随切片 B）
        return emptyList()
    }
}
