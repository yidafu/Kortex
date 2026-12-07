package dev.yidafu.kortex.assembly.flow

import dev.yidafu.kortex.common.api.audit.AuditRecorder
import dev.yidafu.kortex.design.api.FormReleasePort
import dev.yidafu.kortex.design.modeling.form.domain.repository.FormDefRepository
import dev.yidafu.kortex.design.modeling.form.domain.repository.FormVersionRepository
import dev.yidafu.kortex.dispatch.api.DispatchRuleCompilePort
import dev.yidafu.kortex.dispatch.api.TaskAssignmentPort
import dev.yidafu.kortex.flow.api.FlowFormAssetReadPort
import dev.yidafu.kortex.flow.api.FlowFormDirectoryPort
import dev.yidafu.kortex.flow.compiler.BpmnCompiler
import dev.yidafu.kortex.flow.core.definition.*
import dev.yidafu.kortex.flow.core.kernel.command.CommandDispatcher
import dev.yidafu.kortex.flow.core.kernel.command.KernelConfig
import dev.yidafu.kortex.flow.core.kernel.command.KernelDeps
import dev.yidafu.kortex.flow.core.kernel.command.TransactionExecutor
import dev.yidafu.kortex.flow.core.kernel.ports.*
import dev.yidafu.kortex.flow.core.scheduler.FlowJobScheduler
import dev.yidafu.kortex.flow.core.scheduler.FlowSchedulerConfig
import dev.yidafu.kortex.flow.core.task.FlowTaskService
import dev.yidafu.kortex.flow.domain.repository.FlowFormReleaseRepository
import dev.yidafu.kortex.flow.domain.repository.FlowJobOpsRepository
import dev.yidafu.kortex.flow.domain.repository.FlowTaskQueryRepository
import dev.yidafu.kortex.flow.domain.repository.ProcessDefinitionRepository
import dev.yidafu.kortex.flow.infra.ExposedExecutionStore
import dev.yidafu.kortex.flow.infra.FlowTaskAssignmentAdapter
import dev.yidafu.kortex.message.api.OutboxPublisher
import dev.yidafu.kortex.runtime.formdata.domain.repository.FormDataVersionRepository
import dev.yidafu.kortex.runtime.formdata.domain.repository.WorkOrderRepository
import dev.yidafu.kortex.script.BoundScriptEvaluator
import javax.sql.DataSource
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

/** kortex.flow.* 配置键（§2.12 子集——调度器 + 内核重试纵深 + 候选直取开关；低频配置重启生效） */
@ConfigurationProperties("kortex.flow")
data class FlowProperties(
    val scheduler: SchedulerProps = SchedulerProps(),
    val command: CommandProps = CommandProps(),
    val kernel: KernelProps = KernelProps(),
    /** 审批种子门控（dev 演示——缺省关；e2e/bootRun 开 `kortex.flow.approval-seed.enabled=true`） */
    val approvalSeed: SeedProps = SeedProps(),
    /** 候选集解析三态开关（S1 候选直取接线——回落 FIXED_ONLY 即今日行为，零 DDL 止血） */
    val assignment: AssignmentProps = AssignmentProps(),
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
        /** 会签种子模板键（§4.11.13-九补全二——并行 MI + kortex:approval ALL 双审批人；todo 11 P0-1） */
        val countersignKey: String = "countersign-approval",
        /** 审批人固定候选（V13 dev 种子 onDuty 人员） */
        val approver: String = "demo-alice",
    )

    data class AssignmentProps(
        /** kortex.flow.assignment.mode：FIXED_ONLY（今日行为）/ RULES_FIRST（缺省——fixedUsers 优先）/ RULES_ONLY */
        val mode: String = FlowProperties.MODE_RULES_FIRST,
    ) {
        // 拼错即启动失败（曾经静默落规则臂 = 忽略 fixedUsers 的隐性行为切换）
        init {
            require(mode in FlowProperties.ASSIGNMENT_MODES) {
                "kortex.flow.assignment.mode 非法：$mode（可选 ${FlowProperties.ASSIGNMENT_MODES.joinToString("/")}）"
            }
        }
    }

    companion object {
        const val MODE_FIXED_ONLY = "FIXED_ONLY"
        const val MODE_RULES_FIRST = "RULES_FIRST"
        const val MODE_RULES_ONLY = "RULES_ONLY"
        val ASSIGNMENT_MODES: Set<String> = setOf(MODE_FIXED_ONLY, MODE_RULES_FIRST, MODE_RULES_ONLY)
    }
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
    fun flowDefinitionSnapshotPort(
        repo: ProcessDefinitionRepository,
        releases: FlowFormReleaseRepository,
    ): DefinitionSnapshotPort = FlowDefinitionSnapshotPort(repo, releases)

    @Bean
    fun flowFormDirectoryBridge(
        defRepo: FormDefRepository,
        versionRepo: FormVersionRepository,
    ): FlowFormDirectoryPort = FlowFormDirectoryBridge(defRepo, versionRepo)

    /** R15-1 流程表单设计态读桥（design 聚合端点消费 flow 侧资产——release 台账 latest + 流程 XML 投影）；R15-3 扩草稿轴四面（draftVersionNo/listUserTasks/mergeNodeExtensions/ensureDefinition） */
    @Bean
    fun flowFormAssetReadBridge(
        drafts: ProcessDraftService,
        releaseRepo: FlowFormReleaseRepository,
    ): FlowFormAssetReadPort = FlowFormAssetReadBridge(drafts, releaseRepo)

    @Bean
    fun flowSnapshotProjectionBridge(dataVersionRepo: FormDataVersionRepository): SnapshotProjectionPort =
        FlowSnapshotProjectionBridge(dataVersionRepo)

    @Bean
    fun flowConditionEvaluator(evaluator: BoundScriptEvaluator): ConditionEvaluatorPort = FlowConditionEvaluatorAdapter(evaluator)

    // 候选集解析真身 = DispatchAssignmentAdapter（@Component 扫描装配——fixedUsers 直带 ∥ candidateOnly 规则直取）

    /** 节点分派绑定查询（dispatch_refs 运行期消费单点——S1 候选直取接线） */
    @Bean
    fun flowDispatchBindingService(repository: FlowFormReleaseRepository): dev.yidafu.kortex.flow.api.FlowDispatchBindingPort =
        dev.yidafu.kortex.flow.core.definition
            .FlowDispatchBindingService(repository)

    // ------------------------------------------------------------ 内核 + 任务面

    @Bean
    fun flowInstanceEventBridge(
        outbox: OutboxPublisher,
        store: ExposedExecutionStore,
        orderRepo: WorkOrderRepository,
        decisions: dev.yidafu.kortex.flow.api.ApprovalDecisionPort,
    ): FlowInstanceEventBridge = FlowInstanceEventBridge(outbox, store, decisions, orderRepo)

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
        taskHook: dev.yidafu.kortex.flow.core.kernel.ports.TaskFormHook?,
        serviceTaskExecutor: dev.yidafu.kortex.flow.core.kernel.ports.ServiceTaskExecutorPort,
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
                // R12-c E18 闸位 seed 供给（§4.11.13-三-1——GateTaskSeedHook 反查闸位行产 seed_json；
                // 缺省 null = 零挂点，bean 在场即挂）
                taskHook = taskHook,
                // T1 serviceTask 同步直执执行器（§2.3 卡——SPI·HTTP 适配，缺省 noop 由 KernelDeps 自带）
                serviceTaskExecutor = serviceTaskExecutor,
            ),
        )

    /** 服务任务同步直执执行器（T1——SPI 经 SpiRegistry 路由 + HTTP RestClient；原仓 M11 §4.11 口径） */
    @Bean
    fun serviceTaskExecutor(
        spiRegistry: dev.yidafu.kortex.common.spi.SpiRegistry,
    ): dev.yidafu.kortex.flow.core.kernel.ports.ServiceTaskExecutorPort = SpiHttpServiceTaskExecutor(spiRegistry)

    @Bean
    fun flowTaskQueryRepository(): FlowTaskQueryRepository = FlowTaskQueryRepository()

    /**
     * R12-a 节点视图解析默认实现（E8 PermissionSetProvider 委托源——R15-6 起以 release 钉版为权威：
     * 台账仓注入供 §10.2 降级链首臂读）。
     */
    @Bean
    fun flowViewResolutionApi(
        store: ExposedExecutionStore,
        relApi: dev.yidafu.kortex.runtime.api.DocumentRelApi,
        directory: FlowFormDirectoryPort,
        releaseRepo: dev.yidafu.kortex.flow.domain.repository.FlowFormReleaseRepository,
    ): dev.yidafu.kortex.flow.api.FlowViewResolutionApi =
        dev.yidafu.kortex.flow.core.task
            .FlowViewResolutionService(store, relApi, directory, releaseRepo)

    @Bean
    fun flowTaskService(
        dispatcher: CommandDispatcher,
        queryRepo: FlowTaskQueryRepository,
        store: ExposedExecutionStore,
        tx: dev.yidafu.kortex.flow.core.kernel.command.TransactionExecutor,
    ): FlowTaskService = FlowTaskService(dispatcher, queryRepo, store, tx)

    /**
     * D2 写回真实化——TaskAssignmentPort 生产适配器（§7-8 裁定：实现绑定 kx_flow_task = 流程域
     * 任务面唯一表，kortex-flow 为任务面所有方；装配让位口径 = DispatchPortDefaults
     * noOpTaskAssignmentPort @ConditionalOnMissingBean——本 bean 在场即 stub 不落池）。
     */
    @Bean
    fun flowTaskAssignmentAdapter(): TaskAssignmentPort = FlowTaskAssignmentAdapter()

    // ------------------------------------------------------------ 定义资产 + 发布管线

    @Bean
    fun processDefinitionRepository(): ProcessDefinitionRepository = ProcessDefinitionRepository()

    /** 编译器（FL9——BpmnCompiler object 实现 ProcessCompilerPort，仅发布路径消费；内核零 parser 依赖） */
    @Bean
    fun flowProcessCompiler(): ProcessCompilerPort = BpmnCompiler

    @Bean
    fun publishBindingValidator(
        directory: FlowFormDirectoryPort,
        spiRegistry: dev.yidafu.kortex.common.spi.SpiRegistry,
    ): PublishBindingValidator = PublishBindingValidator(directory, spiRegistry)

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

    /** R15-3 流程图草稿轴服务（PUT draft + 节点扩展合并 + ensureDefinition——FlowDefinitionService 同款装配形） */
    @Bean
    fun processDraftService(
        repo: ProcessDefinitionRepository,
        compiler: ProcessCompilerPort,
        tx: TransactionExecutor,
    ): ProcessDraftService = ProcessDraftService(repo, compiler, tx)

    /**
     * R15-4 联合发布编排（§8.2 单事务——design FormReleasePort / dispatch DispatchRuleCompilePort
     * 双端口 app 桥注入，flow 本体 definition/draft 服务直连；outbox/audit 同事务入箱）。
     */
    @Bean
    @Suppress("LongParameterList") // 编排依赖束 DI 面（§14.1 双向端口 + 同事务横切四件——参数打包已废止口径同上）
    fun flowFormReleaseService(
        releaseRepo: dev.yidafu.kortex.flow.domain.repository.FlowFormReleaseRepository,
        defRepo: ProcessDefinitionRepository,
        draftService: ProcessDraftService,
        definitionService: FlowDefinitionService,
        formRelease: FormReleasePort,
        dispatchCompile: DispatchRuleCompilePort,
        outbox: OutboxPublisher,
        audit: AuditRecorder,
        tx: TransactionExecutor,
    ): FlowFormReleaseService =
        FlowFormReleaseService(
            releaseRepo,
            defRepo,
            draftService,
            definitionService,
            formRelease,
            dispatchCompile,
            outbox,
            audit,
            tx,
        )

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
