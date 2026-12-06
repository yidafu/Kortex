package dev.yidafu.kortex.sla.infra

import dev.yidafu.kortex.runtime.api.FormSnapshotApi
import dev.yidafu.kortex.sla.api.SlaDocumentReadPort
import dev.yidafu.kortex.sla.api.TaskQueryPort
import dev.yidafu.kortex.sla.clock.domain.repository.TaskDeadlineRepository
import dev.yidafu.kortex.sla.clock.domain.repository.WoDeadlineRepository
import dev.yidafu.kortex.sla.clock.domain.table.TaskDeadlineRow
import dev.yidafu.kortex.sla.escalation.core.EscalationActionContext
import dev.yidafu.kortex.sla.escalation.core.EscalationActionExecutor
import dev.yidafu.kortex.sla.escalation.core.EscalationPlanPure
import dev.yidafu.kortex.sla.escalation.core.EscalationTargetResolver
import dev.yidafu.kortex.sla.escalation.core.RoundBudget
import dev.yidafu.kortex.sla.escalation.core.TierOutcome
import dev.yidafu.kortex.sla.escalation.domain.repository.EscalationExecutionRepository
import dev.yidafu.kortex.sla.escalation.domain.table.EscalationExecutionRow
import dev.yidafu.kortex.sla.escalation.domain.table.EscalationExecutionStatus
import dev.yidafu.kortex.sla.escalation.domain.table.EscalationObjectType
import dev.yidafu.kortex.sla.policy.domain.repository.EscalationPolicyRepository
import dev.yidafu.kortex.sla.policy.domain.table.EscalationPolicyRow
import dev.yidafu.kortex.sla.policy.domain.table.RelativeTo
import java.time.Clock
import java.time.Duration
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.ObjectProvider
import org.springframework.boot.context.event.ApplicationReadyEvent
import org.springframework.context.event.EventListener
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate

/*
 * 升级链扫描器（§2.5.4 infra/EscalationScanScheduler / §2.5.5 管线——S4 8b 批）：
 * DOC 轮 day-one（表单组级 escalationKey 声明单级解析——§2.5.7-①）+ TASK 轮（随 S6 时钟行驱动，
 * 二级链解析 = SLA 绑定链 > 表单组级；任务面事件缺位期时钟行空集 = 轮空跳过）。
 * 防风暴四件套逐条对齐（§1.2-5）：①min-gap 阶梯不跃迁（latestSuccessByObject 仅 SUCCESS 锚——FAILED 不推进）
 * ②repeat-interval 三级窗口（档位级 → 链级 → 平台键 240，仅提醒类）③单轮预算 200 ④（对象×档位）
 * 终态幂等（latestTerminal 谓词 + 64 条带 ReentrantLock + 锁内终态复查——跨事务 check-then-act
 * 竞态修复，EscalationScanScheduler.kt:377-425 行为锚）。FAILED = 动作事务整体回滚后独立短事务
 * 落行（异常消息截 500），下轮重试不阻塞其余对象。
 */
@Component
@Suppress("LongParameterList") // 扫描器装配面十四参 = 段间协作定式（DeadlineScanScheduler 同款先例）
class EscalationScanScheduler(
    private val woDeadlineRepository: WoDeadlineRepository,
    private val taskDeadlineRepository: TaskDeadlineRepository,
    private val executionRepository: EscalationExecutionRepository,
    private val escalationPolicyRepository: EscalationPolicyRepository,
    private val slaPolicyRepository: dev.yidafu.kortex.sla.policy.domain.repository.SlaPolicyRepository,
    private val targetResolver: EscalationTargetResolver,
    private val actionExecutor: EscalationActionExecutor,
    private val documentReadProvider: ObjectProvider<SlaDocumentReadPort>,
    private val formSnapshotProvider: ObjectProvider<FormSnapshotApi>,
    private val taskQueryProvider: ObjectProvider<TaskQueryPort>,
    private val properties: SlaProperties,
    private val clock: Clock,
    transactionManager: PlatformTransactionManager,
) {
    private val log = LoggerFactory.getLogger(EscalationScanScheduler::class.java)

    /** 扫描读事务（REQUIRED——跟随调度线程无外层事务即自起短事务） */
    private val readTx = TransactionTemplate(transactionManager)

    /** 单档位短事务（REQUIRES_NEW——终态检查 + 动作 + 执行记录三步原子） */
    private val shortTx =
        TransactionTemplate(transactionManager).apply {
            propagationBehavior = TransactionTemplate.PROPAGATION_REQUIRES_NEW
        }

    @Volatile
    private var ready = false

    private var declarationReadAbsentLogged = false

    @EventListener(ApplicationReadyEvent::class)
    fun markReady() {
        ready = true
    }

    /** 每分钟节奏（kortex.sla.scan.escalation-cron 缺省 0 * * * * ?——与单据时钟扫描分开可配） */
    @Scheduled(cron = "\${kortex.sla.scan.escalation-cron:0 * * * * ?}")
    fun scan() {
        if (!properties.scanEnabled || !ready) return
        scanOnce()
    }

    /** 测试直调入口（scan.enabled=false 关停键——IT 断言面） */
    fun scanOnce() {
        val chains = read { escalationPolicyRepository.listEnabled() }.associateBy { it.escalationKey }
        if (chains.isEmpty()) return
        val state = ScanState(now = nowOf(), chains = chains, budget = RoundBudget(properties.escalationBatchBudget))
        runCatching { scanDocs(state) }.onFailure { log.warn("升级链 DOC 轮失败", it) }
        if (!state.budget.exhausted) runCatching { scanTasks(state) }.onFailure { log.warn("升级链 TASK 轮失败", it) }
    }

    /** DOC 对象轮（在途单据 id 游标推进——scanEscalationDocsAfter；声明读端口缺位 = 轮跳过注记） */
    private fun scanDocs(st: ScanState) {
        val documentRead = documentReadProvider.ifAvailable
        val formSnapshot = formSnapshotProvider.ifAvailable
        if (formSnapshot == null) {
            logOnceDeclarationReadAbsent()
            return
        }
        var cursor = 0L
        var pages = 0
        while (pages < MAX_SCAN_PAGES) {
            if (st.budget.exhausted) return
            val docs = read { woDeadlineRepository.scanEscalationDocsAfter(cursor, properties.scanBatchSize) }
            if (docs.isEmpty()) return
            val keys = docs.map { it.businessKey }
            val dims = documentRead?.byBusinessKeys(keys).orEmpty()
            val snapshots = formSnapshot.snapshotsOf(keys)
            for (doc in docs) {
                if (st.budget.exhausted) return
                val declaration = snapshots[doc.businessKey]?.publishConfig?.escalationKey ?: continue
                val chain = st.chains[declaration] ?: continue // 声明链停用/缺位 = 跳过（运行期退化）
                val dim = dims[doc.businessKey]
                runObject(
                    st,
                    ref = ChainRef(chain.escalationKey, EscalationObjectType.DOC, doc.businessKey, doc.businessKey, chain),
                    breach =
                        BreachInput(
                            ttoBreach = doc.responseBreachedAt != null, // DOC 轮 TTO_BREACH = R11 工单级首响越限标记
                            ttrBreach = doc.escalatedAt != null,
                            dwellAnchor = dim?.startedAt?.let(::parseOf),
                        ),
                    handlerActor = dim?.handlerActor,
                    initiator = dim?.startedBy,
                )
            }
            cursor = docs.last().id
            pages++
            if (docs.size < properties.scanBatchSize) return
        }
        log.warn("升级链 DOC 轮达游标页上限（本轮截断，下轮继续）")
    }

    /** TASK 对象轮（kx_task_deadline RUNNING 游标——时钟行缺位期空集轮空；二级链解析 §2.5.7-①） */
    private fun scanTasks(st: ScanState) {
        val documentRead = documentReadProvider.ifAvailable
        val formSnapshot = formSnapshotProvider.ifAvailable
        var cursor = 0L
        var pages = 0
        while (pages < MAX_SCAN_PAGES) {
            if (st.budget.exhausted) return
            val rows = read { taskDeadlineRepository.listRunningAfter(cursor, properties.scanBatchSize) }
            if (rows.isEmpty()) return
            val keys = rows.map { it.businessKey }.distinct()
            val dims = documentRead?.byBusinessKeys(keys).orEmpty()
            val snapshots = formSnapshot?.snapshotsOf(keys).orEmpty()
            for (row in rows) {
                if (st.budget.exhausted) return
                val chain = resolveTaskChain(row, st, snapshots) ?: continue
                val dim = dims[row.businessKey]
                val subject = subjectOf(row)
                runObject(
                    st,
                    ref = ChainRef(chain.escalationKey, EscalationObjectType.TASK, row.taskId, row.businessKey, chain),
                    breach =
                        BreachInput(
                            ttoBreach = row.escalatedAt != null,
                            ttrBreach = false, // TTR 为单据级口径——TASK 轮不判定（§2.5.3 四型锚分离）
                            dwellAnchor = row.startedAt, // TASK_DWELL 停留锚 = 任务起算时刻（自然时间口径）
                        ),
                    handlerActor = subject,
                    initiator = dim?.startedBy,
                )
            }
            cursor = rows.last().id
            pages++
            if (rows.size < properties.scanBatchSize) return
        }
        log.warn("升级链 TASK 轮达游标页上限（本轮截断，下轮继续）")
    }

    /** 二级链解析（SLA 绑定链 > 表单组级——策略启用 ∧ tto_breach_action=ESCALATION ∧ escalation_key 非空） */
    private fun resolveTaskChain(
        row: TaskDeadlineRow,
        st: ScanState,
        snapshots: Map<String, dev.yidafu.kortex.runtime.api.PublishedSnapshot>,
    ): EscalationPolicyRow? {
        val policy = read { slaPolicyRepository.findByKey(row.slaKey) }
        val bindingKey =
            policy
                ?.takeIf { it.enabled && it.ttoBreachAction == TTO_BREACH_ACTION_ESCALATION }
                ?.escalationKey
                ?.takeIf { it.isNotBlank() }
        bindingKey?.let { st.chains[it] }?.let { return it }
        return snapshots[row.businessKey]?.publishConfig?.escalationKey?.let { st.chains[it] }
    }

    /** 任务相对人锚（CURRENT_HANDLER = 任务 assignee——TaskQueryPort 缺位 = null 空目标降级） */
    private fun subjectOf(row: TaskDeadlineRow): String? = taskQueryProvider.ifAvailable?.getTask(row.taskId)?.assignee

    /** 单对象档位序执行（§2.5.5 runObject——档位序 / min-gap 不跃迁 / repeat 窗口 / 条带锁幂等） */
    private fun runObject(
        st: ScanState,
        ref: ChainRef,
        breach: BreachInput,
        handlerActor: String?,
        initiator: String?,
    ) {
        var lastExec = read { executionRepository.latestSuccessByObject(ref.escalationKey, ref.objectKey) }?.executedAt
        val chainMinGap =
            Duration.ofMinutes(
                EscalationPlanPure.chainMinGapMinutes(ref.chain.minGapMinutes, properties.escalationMinGapMinutes).toLong(),
            )
        for ((idx, tier) in ref.chain.tiers.tiers
            .withIndex()) {
            if (st.budget.exhausted) return
            if (!EscalationPlanPure.conditionMet(tier, st.now, breach.ttoBreach, breach.ttrBreach, breach.dwellAnchor)) continue
            if (lastExec != null && Duration.between(lastExec, st.now) < chainMinGap) {
                return // min-gap：本轮该对象停止，阶梯不跃迁（§2.5.7-②）
            }
            val windowStart =
                EscalationPlanPure.repeatWindowStart(
                    tier.action,
                    tier.repeatIntervalMinutes,
                    ref.chain.repeatIntervalMinutes,
                    properties.escalationRepeatIntervalMinutes,
                    st.now,
                    EscalationActionExecutor.Actions.REMINDER_LIKE,
                )
            val subject = if (tier.target.relativeTo == RelativeTo.CURRENT_HANDLER) handlerActor ?: initiator else initiator
            val targets =
                if (tier.action in EscalationActionExecutor.Actions.TARGETED_ACTIONS) {
                    targetResolver.resolve(tier.target, subject)
                } else {
                    emptyList()
                }
            val outcome = executeTier(st, ref, idx, tier, subject, initiator, targets, windowStart)
            outcome ?: continue // 竞态败者：不计预算不记动作指标
            st.budget.consume()
            if (outcome is TierOutcome.Success) lastExec = st.now // 仅 SUCCESS 推进 min-gap 锚
        }
    }

    /** 单档位执行（条带锁 + 锁内终态复查 + 动作/执行记录同事务；异常独立短事务落 FAILED） */
    private fun executeTier(
        st: ScanState,
        ref: ChainRef,
        idx: Int,
        tier: dev.yidafu.kortex.sla.policy.domain.table.EscalationTierSpec,
        subject: String?,
        initiator: String?,
        targets: List<String>,
        windowStart: OffsetDateTime?,
    ): TierOutcome? =
        try {
            stripOf(ref.escalationKey, ref.objectKey, idx).withLock {
                shortTx.execute {
                    if (executionRepository.latestTerminal(ref.escalationKey, ref.objectKey, idx, windowStart) != null) {
                        return@execute null // 竞态败者：无新行不计预算（§2.5.3 迁移表）
                    }
                    val outcome =
                        actionExecutor.execute(
                            EscalationActionContext(
                                escalationKey = ref.escalationKey,
                                objectType = ref.objectType,
                                objectKey = ref.objectKey,
                                businessKey = ref.businessKey,
                                tierIndex = idx,
                                tier = tier,
                                subject = subject,
                                initiator = initiator,
                                targets = targets,
                                executedAt = st.now,
                            ),
                        )
                    executionRepository.insert(outcome.toRow(ref, idx, tier, targets, st.now), EscalationActionExecutor.SCANNER_ACTOR)
                    outcome
                }
            }
        } catch (ex: Exception) {
            runCatching {
                shortTx.execute {
                    executionRepository.insert(
                        EscalationExecutionRow(
                            id = 0,
                            escalationKey = ref.escalationKey,
                            objectType = ref.objectType,
                            objectKey = ref.objectKey,
                            businessKey = ref.businessKey,
                            tierIndex = idx,
                            triggerType = tier.triggerType.name,
                            action = tier.action,
                            targets = null, // FAILED 行 targets null（§2.3.6）
                            status = EscalationExecutionStatus.FAILED,
                            detail = (ex.message ?: ex.javaClass.simpleName).take(500),
                            executedAt = st.now,
                        ),
                        EscalationActionExecutor.SCANNER_ACTOR,
                    )
                }
            }.onFailure { log.error("升级链 FAILED 行落库失败（重试面兜底）ref={}", ref.escalationKey, it) }
            null
        }

    private fun TierOutcome.toRow(
        ref: ChainRef,
        idx: Int,
        tier: dev.yidafu.kortex.sla.policy.domain.table.EscalationTierSpec,
        targets: List<String>,
        now: OffsetDateTime,
    ): EscalationExecutionRow =
        when (this) {
            is TierOutcome.Success -> {
                EscalationExecutionRow(
                    id = 0,
                    escalationKey = ref.escalationKey,
                    objectType = ref.objectType,
                    objectKey = ref.objectKey,
                    businessKey = ref.businessKey,
                    tierIndex = idx,
                    triggerType = tier.triggerType.name,
                    action = tier.action,
                    targets = targets.ifEmpty { this.targets }.ifEmpty { null },
                    status = EscalationExecutionStatus.SUCCESS,
                    detail = detail?.take(500),
                    executedAt = now,
                )
            }

            is TierOutcome.Skipped -> {
                EscalationExecutionRow(
                    id = 0,
                    escalationKey = ref.escalationKey,
                    objectType = ref.objectType,
                    objectKey = ref.objectKey,
                    businessKey = ref.businessKey,
                    tierIndex = idx,
                    triggerType = tier.triggerType.name,
                    action = tier.action,
                    targets = null,
                    status = EscalationExecutionStatus.SKIPPED,
                    detail = reason.take(500),
                    executedAt = now,
                )
            }
        }

    private fun logOnceDeclarationReadAbsent() {
        if (declarationReadAbsentLogged) return
        declarationReadAbsentLogged = true
        log.info("FormSnapshotApi 缺位——DOC 轮表单组级声明读不可用（轮跳过，§7-15 裁定②接线批生效）")
    }

    private fun <T> read(block: () -> T): T {
        // execute 签名 @Nullable——回调可返回 null（可空查询），类型面收窄为 T
        @Suppress("UNCHECKED_CAST", "USELESS_CAST")
        return readTx.execute { block() } as T
    }

    private fun parseOf(raw: String): OffsetDateTime = OffsetDateTime.parse(raw)

    private fun nowOf(): OffsetDateTime = OffsetDateTime.ofInstant(clock.instant(), ZoneOffset.UTC)

    /** 单轮扫描状态（§2.5.5 ScanState——now/chains/budget 传递） */
    private class ScanState(
        val now: OffsetDateTime,
        val chains: Map<String, EscalationPolicyRow>,
        val budget: RoundBudget,
    )

    /** 档位执行对象引用（链键 + 对象锚 + 链资产） */
    private data class ChainRef(
        val escalationKey: String,
        val objectType: EscalationObjectType,
        val objectKey: String,
        val businessKey: String,
        val chain: EscalationPolicyRow,
    )

    /** 触发条件输入（四型判定的时钟标记面——DOC/TASK 轮各自投影） */
    private data class BreachInput(
        val ttoBreach: Boolean,
        val ttrBreach: Boolean,
        val dwellAnchor: OffsetDateTime?,
    )

    companion object {
        /** 游标页上限常量（§2.5.7-④——达上限 warn 留痕本轮截断下轮继续） */
        const val MAX_SCAN_PAGES = 50

        /** 条带锁条数（64 条带 ReentrantLock——哈希取带，碰撞只致无害串行化，§2.5.7-③） */
        private const val STRIPE_COUNT = 64

        /** 绑定链条件动作词值（tto_breach_action == ESCALATION——§2.5.7-①） */
        const val TTO_BREACH_ACTION_ESCALATION = "ESCALATION"

        private val STRIPES = Array(STRIPE_COUNT) { ReentrantLock() }

        /** 条带锁取带（escalationKey+objectKey+tierIndex 哈希——同对象同档互斥） */
        private fun stripOf(
            escalationKey: String,
            objectKey: String,
            tierIndex: Int,
        ): ReentrantLock = STRIPES[("$escalationKey|$objectKey|$tierIndex".hashCode() and 0x7fffffff) % STRIPE_COUNT]
    }
}
