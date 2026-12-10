package dev.yidafu.kortex.assembly.flow

import dev.yidafu.kortex.common.api.audit.AuditRecorder
import dev.yidafu.kortex.common.spi.SpiRegistry
import dev.yidafu.kortex.design.api.FormReleasePort
import dev.yidafu.kortex.design.modeling.form.domain.repository.FormDefRepository
import dev.yidafu.kortex.design.modeling.form.domain.repository.FormVersionRepository
import dev.yidafu.kortex.dispatch.api.DispatchRuleCompilePort
import dev.yidafu.kortex.dispatch.api.TaskAssignmentPort
import dev.yidafu.kortex.flow.api.ApprovalDecisionPort
import dev.yidafu.kortex.flow.api.FlowDispatchBindingPort
import dev.yidafu.kortex.flow.api.FlowFormAssetReadPort
import dev.yidafu.kortex.flow.api.FlowFormDirectoryPort
import dev.yidafu.kortex.flow.api.FlowViewResolutionApi
import dev.yidafu.kortex.flow.compiler.BpmnCompiler
import dev.yidafu.kortex.flow.core.definition.*
import dev.yidafu.kortex.flow.core.definition.FlowDispatchBindingService
import dev.yidafu.kortex.flow.core.facade.FlowFacade
import dev.yidafu.kortex.flow.core.facade.FlowFacadeService
import dev.yidafu.kortex.flow.core.kernel.command.CommandDispatcher
import dev.yidafu.kortex.flow.core.kernel.command.KernelConfig
import dev.yidafu.kortex.flow.core.kernel.command.KernelDeps
import dev.yidafu.kortex.flow.core.kernel.command.TransactionExecutor
import dev.yidafu.kortex.flow.core.kernel.ports.*
import dev.yidafu.kortex.flow.core.kernel.ports.ServiceTaskExecutorPort
import dev.yidafu.kortex.flow.core.kernel.ports.TaskFormHook
import dev.yidafu.kortex.flow.core.scheduler.FlowDeadJobService
import dev.yidafu.kortex.flow.core.scheduler.FlowJobScheduler
import dev.yidafu.kortex.flow.core.scheduler.FlowSchedulerConfig
import dev.yidafu.kortex.flow.core.task.FlowInstanceQueryService
import dev.yidafu.kortex.flow.core.task.FlowTaskQueryService
import dev.yidafu.kortex.flow.core.task.FlowTaskService
import dev.yidafu.kortex.flow.core.task.FlowViewResolutionService
import dev.yidafu.kortex.flow.domain.repository.FlowFormReleaseRepository
import dev.yidafu.kortex.flow.domain.repository.FlowInstanceUsageRepository
import dev.yidafu.kortex.flow.domain.repository.FlowJobOpsRepository
import dev.yidafu.kortex.flow.domain.repository.FlowTaskQueryRepository
import dev.yidafu.kortex.flow.domain.repository.ProcessDefinitionRepository
import dev.yidafu.kortex.flow.infra.ExposedExecutionStore
import dev.yidafu.kortex.flow.infra.FlowTaskAssignmentAdapter
import dev.yidafu.kortex.intake.api.IdempotencyPort
import dev.yidafu.kortex.message.api.OutboxPublisher
import dev.yidafu.kortex.runtime.api.DocumentRelApi
import dev.yidafu.kortex.runtime.formdata.domain.repository.FormDataVersionRepository
import dev.yidafu.kortex.runtime.formdata.domain.repository.WorkOrderRepository
import dev.yidafu.kortex.script.BoundScriptEvaluator
import java.time.Clock
import javax.sql.DataSource
import kotlinx.datetime.Instant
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

/** kortex.flow.* 配置键（调度器 + 内核重试纵深 + 候选直取开关；低频配置重启生效）*/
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
        /** 会签种子模板键（并行 MI + kortex:approval ALL 双审批人；P0-1 批）*/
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
            Instant.fromEpochMilliseconds(
                Clock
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
    fun flowDispatchBindingService(repository: FlowFormReleaseRepository): FlowDispatchBindingPort = FlowDispatchBindingService(repository)

    // ------------------------------------------------------------ 内核 + 任务面

    @Bean
    fun flowInstanceEventBridge(
        outbox: OutboxPublisher,
        store: ExposedExecutionStore,
        orderRepo: WorkOrderRepository,
        decisions: ApprovalDecisionPort,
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
        idempotency: IdempotencyPort,
        tx: TransactionExecutor,
        props: FlowProperties,
        eventBridge: FlowInstanceEventBridge,
        taskHook: TaskFormHook?,
        serviceTaskExecutor: ServiceTaskExecutorPort,
        access: FlowOperationsAccess,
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
                // R12-c E18 闸位 seed 供给（GateTaskSeedHook 反查闸位行产 seed_json；
                // 缺省 null = 零挂点，bean 在场即挂）
                taskHook = taskHook,
                // T1 serviceTask 同步直执执行器（SPI·HTTP 适配，缺省 noop 由 KernelDeps 自带）
                serviceTaskExecutor = serviceTaskExecutor,
                // 管理型命令（跳步 / 强终 / 死信处置）的身份闸——与 HTTP 面同一供给方，
                // 两套管理员口径必出偏差，故同一端口注入
                operationsAccess = access,
            ),
        )

    /** 服务任务同步直执执行器（T1——SPI 经 SpiRegistry 路由 + HTTP RestClient；原仓 M11 口径）*/
    @Bean
    fun serviceTaskExecutor(spiRegistry: SpiRegistry): ServiceTaskExecutorPort = SpiHttpServiceTaskExecutor(spiRegistry)

    @Bean
    fun flowTaskQueryRepository(): FlowTaskQueryRepository = FlowTaskQueryRepository()

    /**
     * R12-a 节点视图解析默认实现（E8 PermissionSetProvider 委托源——R15-6 起以 release 钉版为权威：
     * 台账仓注入供降级链首臂读）。
     */
    @Bean
    fun flowViewResolutionApi(
        store: ExposedExecutionStore,
        relApi: DocumentRelApi,
        directory: FlowFormDirectoryPort,
        releaseRepo: FlowFormReleaseRepository,
    ): FlowViewResolutionApi = FlowViewResolutionService(store, relApi, directory, releaseRepo)

    @Bean
    fun flowTaskService(
        dispatcher: CommandDispatcher,
        queryRepo: FlowTaskQueryRepository,
        store: ExposedExecutionStore,
        tx: TransactionExecutor,
        access: FlowOperationsAccess,
    ): FlowTaskService = FlowTaskService(dispatcher, queryRepo, store, tx, access)

    /**
     * 任务清单读面（待办 / 已办的谓词过滤、排序、分页与入参钳制）——与写面同前缀成对：写面只管命令
     * 落点与写后回读，清单形状（含 defKey 逐实例装载所需的事务）由本门面负责。
     */
    @Bean
    fun flowTaskQueryService(
        queryRepo: FlowTaskQueryRepository,
        store: ExposedExecutionStore,
        tx: TransactionExecutor,
    ): FlowTaskQueryService = FlowTaskQueryService(queryRepo, store, tx)

    /** 实例读面（实例视图含 di 图形原文 + 轨迹三族合流分页） */
    @Bean
    fun flowInstanceQueryService(
        store: ExposedExecutionStore,
        definitions: ProcessDefinitionRepository,
        tx: TransactionExecutor,
    ): FlowInstanceQueryService = FlowInstanceQueryService(store, definitions, tx)

    /**
     * D2 写回真实化——TaskAssignmentPort 生产适配器（裁定：实现绑定 kx_flow_task = 流程域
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
        spiRegistry: SpiRegistry,
    ): PublishBindingValidator = PublishBindingValidator(directory, spiRegistry)

    /** 在途实例存在性读仓（发布响应的「有没有在途实例」唯一读出口——直读执行树根行，不过命令面） */
    @Bean
    fun flowInstanceUsageRepository(): FlowInstanceUsageRepository = FlowInstanceUsageRepository()

    @Bean
    @Suppress("LongParameterList") // 发布管线依赖束 DI 面——同上口径
    fun flowDefinitionService(
        repo: ProcessDefinitionRepository,
        compiler: ProcessCompilerPort,
        directory: FlowFormDirectoryPort,
        validator: PublishBindingValidator,
        clock: FlowClock,
        tx: TransactionExecutor,
        usage: FlowInstanceUsageRepository,
    ): FlowDefinitionService = FlowDefinitionService(repo, compiler, directory, validator, clock, tx, usage)

    /** 定义面读门面（清单翻页 / 详情 / 版本清单 / 单版本明细——钳制与事务边界在这一层，协议层只投影） */
    @Bean
    fun flowDefinitionQueryService(
        repo: ProcessDefinitionRepository,
        tx: TransactionExecutor,
    ): FlowDefinitionQueryService = FlowDefinitionQueryService(repo, tx)

    /** R15-3 流程图草稿轴服务（PUT draft + 节点扩展合并 + ensureDefinition——FlowDefinitionService 同款装配形） */
    @Bean
    fun processDraftService(
        repo: ProcessDefinitionRepository,
        compiler: ProcessCompilerPort,
        tx: TransactionExecutor,
    ): ProcessDraftService = ProcessDraftService(repo, compiler, tx)

    /**
     * R15-4 联合发布编排（design FormReleasePort / dispatch DispatchRuleCompilePort
     * 双端口 app 桥注入，flow 本体 definition/draft 服务直连；outbox/audit 同事务入箱）。
     */
    @Bean
    @Suppress("LongParameterList") // 编排依赖束 DI 面（双向端口 + 同事务横切四件——参数打包已废止口径同上）
    fun flowFormReleaseService(
        releaseRepo: FlowFormReleaseRepository,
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

    /**
     * 死信运维门面（F5 管理面）——重放 / 丢弃一律走命令面：身份闸在内核守卫、rev CAS 在聚合刷写，
     * 协议层不再直写作业表，也不再自带管理员口径。
     */
    @Bean
    fun flowDeadJobService(
        dispatcher: CommandDispatcher,
        jobOps: FlowJobOpsRepository,
        tx: TransactionExecutor,
    ): FlowDeadJobService = FlowDeadJobService(dispatcher, jobOps, tx)

    /**
     * 流程域对外单一编程接口（Facade）——协议层与装配根的用例入口。
     *
     * 内部编排仍按聚合拆成七个服务（定义写/读、草稿、任务写/读、实例读、死信运维），这里只做用例
     * 收敛：动作后回读、管理闸前置、载荷缺项分码的出处只有门面一处。协议层因此只注入 [FlowFacade]，
     * 不持任何具体服务（`FlowLayeringDependencyTest` 机器钉住）。依赖全部按类型解析，不做手工装配。
     */
    @Bean
    @Suppress("LongParameterList") // 用例门面的依赖束 = 七个按聚合拆分的编排服务（参数即 DI 清单）
    fun flowFacade(
        definitions: FlowDefinitionService,
        definitionQuery: FlowDefinitionQueryService,
        drafts: ProcessDraftService,
        tasks: FlowTaskService,
        taskQuery: FlowTaskQueryService,
        instances: FlowInstanceQueryService,
        deadJobs: FlowDeadJobService,
    ): FlowFacade =
        FlowFacadeService(
            definitions = definitions,
            definitionQuery = definitionQuery,
            drafts = drafts,
            tasks = tasks,
            taskQuery = taskQuery,
            instances = instances,
            deadJobs = deadJobs,
        )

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
