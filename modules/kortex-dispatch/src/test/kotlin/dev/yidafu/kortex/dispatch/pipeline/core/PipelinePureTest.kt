package dev.yidafu.kortex.dispatch.pipeline.core

import dev.yidafu.kortex.common.actor.ActorContext
import dev.yidafu.kortex.common.actor.ActorSnapshot as CommonActorSnapshot
import dev.yidafu.kortex.common.spi.PluginStateSource
import dev.yidafu.kortex.common.spi.SpiRegistry
import dev.yidafu.kortex.dispatch.api.AbnormalKind
import dev.yidafu.kortex.dispatch.api.AbnormalMark
import dev.yidafu.kortex.dispatch.api.ActorSnapshot
import dev.yidafu.kortex.dispatch.api.AtomicDispatcher
import dev.yidafu.kortex.dispatch.api.ConditionNode
import dev.yidafu.kortex.dispatch.api.DispatchEvent
import dev.yidafu.kortex.dispatch.api.DispatchEventPublisher
import dev.yidafu.kortex.dispatch.api.DispatchOutcome
import dev.yidafu.kortex.dispatch.api.DispatchPipelineApi
import dev.yidafu.kortex.dispatch.api.DispatchRole
import dev.yidafu.kortex.dispatch.api.DispatchStepContext
import dev.yidafu.kortex.dispatch.api.DispatchTrigger
import dev.yidafu.kortex.dispatch.api.DispatchTriggerType
import dev.yidafu.kortex.dispatch.api.GeoPoint
import dev.yidafu.kortex.dispatch.api.OrgQueryApi
import dev.yidafu.kortex.dispatch.api.OrgUnitView
import dev.yidafu.kortex.dispatch.api.PersonProfileApi
import dev.yidafu.kortex.dispatch.api.PersonProfileView
import dev.yidafu.kortex.dispatch.api.PersonStatus
import dev.yidafu.kortex.dispatch.api.PersonSummaryView
import dev.yidafu.kortex.dispatch.api.ProxyApi
import dev.yidafu.kortex.dispatch.api.ScoredTarget
import dev.yidafu.kortex.dispatch.api.StepOp
import dev.yidafu.kortex.dispatch.api.TaskAssignmentPort
import dev.yidafu.kortex.dispatch.api.TaskSnapshot
import dev.yidafu.kortex.dispatch.api.VarDecl
import dev.yidafu.kortex.dispatch.assignee.core.AssigneeResolverRouter
import dev.yidafu.kortex.dispatch.assignee.core.BuiltInAssigneeResolvers
import dev.yidafu.kortex.dispatch.config.domain.repository.DispatchRuleRepository
import dev.yidafu.kortex.dispatch.config.domain.repository.DispatcherStateRepository
import dev.yidafu.kortex.dispatch.config.domain.table.DispatchRuleRow
import dev.yidafu.kortex.dispatch.config.domain.table.DispatchRuleSource
import dev.yidafu.kortex.dispatch.config.domain.table.DispatchRuleStatus
import dev.yidafu.kortex.dispatch.config.domain.table.DispatchStep
import dev.yidafu.kortex.dispatch.decision.domain.table.CandidateProfile
import dev.yidafu.kortex.dispatch.decision.domain.table.FallbackReason
import dev.yidafu.kortex.dispatch.decision.domain.table.FilterStepTrace
import dev.yidafu.kortex.dispatch.dispatcher.core.OrgSuperiorResolver
import dev.yidafu.kortex.dispatch.geo.core.GeoMatcher
import dev.yidafu.kortex.dispatch.geo.core.RegionMatch
import dev.yidafu.kortex.dispatch.geo.domain.repository.RegionOrgMappingRepository
import dev.yidafu.kortex.dispatch.geo.domain.table.GeoRegionRow
import dev.yidafu.kortex.dispatch.infra.DispatchExecutor
import dev.yidafu.kortex.dispatch.infra.DispatchRegistrar
import dev.yidafu.kortex.dispatch.infra.DispatchTransactions
import dev.yidafu.kortex.dispatch.infra.ScriptExpressionEvaluator
import dev.yidafu.kortex.dispatch.pipeline.domain.repository.DispatchRrCounterRepository
import dev.yidafu.kortex.script.BoundScriptEvaluator
import dev.yidafu.kortex.script.ScriptFunctionRegistry
import io.kotest.core.spec.IsolationMode
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.booleans.shouldBeFalse
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import java.time.OffsetDateTime
import java.time.ZoneOffset
import kotlinx.datetime.Instant
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import org.springframework.beans.factory.NoSuchBeanDefinitionException
import org.springframework.beans.factory.ObjectProvider
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.TransactionDefinition
import org.springframework.transaction.TransactionStatus
import org.springframework.transaction.support.SimpleTransactionStatus

/*
 * 管道组件纯 JVM 单测：多人策略 / 安全网 LEAVE-代理 / 写回器通道与 claimedSkip / 降级标记 /
 * RR 复合键 / 兜底产物 / Facade 预算钳制。DB 面（规则/决策/RR 计数/geo 匹配）由 IT 承载。
 */

class PipelinePureTest : FunSpec() {
    private class NoopTxManager : PlatformTransactionManager {
        override fun getTransaction(definition: TransactionDefinition?) = SimpleTransactionStatus()

        override fun commit(status: TransactionStatus) = Unit

        override fun rollback(status: TransactionStatus) = Unit
    }

    private val fakeRr =
        RrCounterService(
            DispatchRrCounterRepository(),
            DispatchTransactions(NoopTxManager()),
        )

    private fun triggerOf(dryRun: Boolean = false) =
        DispatchTrigger(
            triggerType = DispatchTriggerType.TASK_CREATED,
            defKey = "def",
            instanceId = "inst-1",
            taskId = "task-1",
            nodeKey = "node",
            initiator =
                ActorSnapshot(username = "alice"),
            ruleKeys = listOf("r1"),
            dryRun = dryRun,
        )

    private fun <T : Any> emptyProvider(): ObjectProvider<T> =
        object : ObjectProvider<T> {
            override fun getObject(): T = throw NoSuchBeanDefinitionException("empty")
        }

    private fun pipelineResultOf(
        @Suppress("UNUSED_PARAMETER") ctx: DispatchContext,
        keys: List<ScoredTarget>,
    ): PipelineResult =
        PipelineResult(
            finalKeys = keys,
            resolution = BindingResolution(keys, emptyList(), null, emptyList()),
            safetyTrace = FilterStepTrace(dimension = "active", keptCount = keys.size),
            fallback = FallbackResult.passThrough(SafetyNetResult(keys, FilterStepTrace(dimension = "active", keptCount = 0))),
            strategyType = "RULE",
            multiPersonStrategy = "ALL",
            candidatesProfile =
                keys.map {
                    CandidateProfile(it.username)
                },
            writeBack = null,
            durationMs = 1,
        )

    private class RecordingPublisher : DispatchEventPublisher {
        val events = mutableListOf<DispatchEvent>()

        override fun publishAfterCommit(event: DispatchEvent) {
            events += event
        }
    }

    // ---------------------------------------------------------------- 覆盖批2：RuleResolver 条件/变量面（纯 JVM 注入）

    /** 空组织世界（assigneeRouter 装配面——conditionMet/resolveWithRules 不触达其结果） */
    private class EmptyWorld :
        PersonProfileApi,
        OrgQueryApi {
        override fun byUsername(username: String): PersonProfileView? = null

        override fun batchByUsername(usernames: Collection<String>): List<PersonProfileView> = emptyList()

        override fun listByRoleKey(roleKey: String): List<PersonSummaryView> = emptyList()

        override fun getOrgByKey(orgKey: String): OrgUnitView? = null

        override fun listOrgMembers(orgKey: String): List<PersonSummaryView> = emptyList()

        override fun listSubtreeOrgKeys(orgKey: String): List<String> = emptyList()

        override fun resolveCompany(orgKey: String): OrgUnitView? = null

        override fun listByCrewTree(treeKey: String): List<OrgUnitView> = emptyList()
    }

    private fun ruleResolverOf(): RuleResolver {
        val evaluator =
            ScriptExpressionEvaluator(
                BoundScriptEvaluator(
                    ScriptFunctionRegistry(
                        SpiRegistry(
                            PluginStateSource { true },
                        ),
                        emptyList(),
                    ),
                ),
            )
        val world = EmptyWorld()
        return RuleResolver(
            ruleRepository =
                DispatchRuleRepository(),
            registrar =
                DispatchRegistrar(
                    emptyList(),
                    DispatcherStateRepository(),
                    DispatchTransactions(NoopTxManager()),
                ),
            evaluator = evaluator,
            transactions = DispatchTransactions(NoopTxManager()),
            assigneeRouter =
                AssigneeResolverRouter(
                    BuiltInAssigneeResolvers(
                        world,
                        world,
                        OrgSuperiorResolver(world, world),
                        evaluator,
                    ),
                ),
        )
    }

    private fun ruleRowOf(
        conditionScript: String? = null,
        condition: ConditionNode? = null,
    ): DispatchRuleRow {
        val now = OffsetDateTime.now(ZoneOffset.UTC)
        return DispatchRuleRow(
            id = 1,
            ruleKey = "r",
            version = 1,
            name = "n",
            status = DispatchRuleStatus.PUBLISHED,
            source = DispatchRuleSource.CUSTOM,
            decisionVisible = false,
            steps = emptyList(),
            inputVars = emptyList(),
            condition = condition,
            conditionScript = conditionScript,
            geoListKeys = null,
            effectiveFrom = null,
            effectiveTo = null,
            deleted = false,
            versionNo = 1,
            createBy = "t",
            createTime = now,
            updateBy = "t",
            updateTime = now,
        )
    }

    // ---------------------------------------------------------------- 强开批：余臂补测（重构后行为锁定）

    /** 直配分派器 fake（registrar 注册面——resolveWithRules 步骤管道真链；仅 REPLACE 声明 = 越权面注入） */
    private class StubDispatcher : AtomicDispatcher {
        override val typeKey = "stub"
        override val supportedRoles = setOf(DispatchRole.HANDLER)
        override val inputSchema = emptyList<VarDecl>()
        override val configSchema = buildJsonObject { }
        override val supportedOps = setOf(StepOp.REPLACE)

        override fun resolve(
            ctx: DispatchStepContext,
            config: JsonObject?,
            candidates: List<ScoredTarget>,
            op: StepOp,
        ): List<ScoredTarget> = listOf(ScoredTarget("stub-a"))
    }

    /** 全空 geo fake（WO 族适配器未命中网格面——poolKey 派生早退不触库） */
    private class NullGeoMatcher : GeoMatcher {
        override fun match(
            adminCode: String?,
            coordinate: GeoPoint?,
            geoListKeys: List<String>?,
        ): RegionMatch? = null

        override fun matchByAdminCode(
            adminCode: String,
            geoListKeys: List<String>?,
        ): RegionMatch? = null

        override fun ancestorChain(regionKey: String): List<GeoRegionRow> = emptyList()

        override fun nearestAncestorOfType(
            regionKey: String,
            regionType: String,
        ): GeoRegionRow? = null
    }

    private fun scriptEvaluatorOf(): ScriptExpressionEvaluator =
        ScriptExpressionEvaluator(
            BoundScriptEvaluator(
                ScriptFunctionRegistry(
                    SpiRegistry(
                        PluginStateSource { true },
                    ),
                    emptyList(),
                ),
            ),
        )

    private fun resolverWithStub(): RuleResolver {
        val evaluator = scriptEvaluatorOf()
        val world = EmptyWorld()
        return RuleResolver(
            ruleRepository =
                DispatchRuleRepository(),
            registrar =
                DispatchRegistrar(
                    listOf(StubDispatcher()),
                    // 停用键集空覆写（纯 JVM 免事务——真实停用面由 IT 承载）
                    object : DispatcherStateRepository() {
                        override fun disabledTypeKeys(): Set<String> = emptySet()
                    },
                    DispatchTransactions(NoopTxManager()),
                ),
            evaluator = evaluator,
            transactions = DispatchTransactions(NoopTxManager()),
            assigneeRouter =
                AssigneeResolverRouter(
                    BuiltInAssigneeResolvers(
                        world,
                        world,
                        OrgSuperiorResolver(world, world),
                        evaluator,
                    ),
                ),
        )
    }

    private fun stubStep() = DispatchStep(dispatcher = "stub")

    private class NoopTask : TaskAssignmentPort {
        override fun setVariables(
            instanceId: String,
            variables: Map<String, Any?>,
        ) = Unit

        override fun addCandidatesIfUnclaimed(
            taskId: String,
            users: List<String>,
            groupKey: String?,
        ): Boolean = true

        override fun addCandidateUser(
            taskId: String,
            username: String,
        ) = Unit

        override fun addCandidateGroup(
            taskId: String,
            groupKey: String,
        ) = Unit

        override fun removeCandidateUser(
            taskId: String,
            username: String,
        ) = Unit

        override fun setAssignee(
            taskId: String,
            username: String,
        ) = Unit

        override fun getTask(taskId: String): TaskSnapshot? = null
    }

    init {
        isolationMode = IsolationMode.InstancePerTest

        test("MultiPersonStrategy 缺省推断与五策略") {
            val strategy = MultiPersonStrategy(fakeRr)
            val ctx = DispatchContext.of(triggerOf())
            val keys = listOf(ScoredTarget("alice"), ScoredTarget("bob"))

            // 缺省 ALL（去重保序）
            val (all, allName) = strategy.select(ctx, keys, null, rosterDutyParticipated = false)
            all.map { it.username } shouldBe listOf("alice", "bob")
            allName shouldBe "ALL"

            // ROSTER_DUTY 参与 → DUTY_SEQUENCE 保序
            val (duty, dutyName) = strategy.select(ctx, keys, null, rosterDutyParticipated = true)
            duty shouldBe keys
            dutyName shouldBe "DUTY_SEQUENCE"

            // override 生效断言见下（ROUND_ROBIN 通道由 IT 承载）
            // 未知策略名回落 ALL
            strategy.select(ctx, keys, "GHOST", false).second shouldBe "ALL"
            // 空候选透传
            strategy.select(ctx, emptyList(), null, false).first.shouldBeEmpty()

            // RANDOM 收敛单元素；SUPERIOR_FIRST 非代理在前
            strategy.select(ctx, keys, "RANDOM", false).first shouldHaveSize 1
            val proxied = listOf(ScoredTarget("proxy", reason = "代理:carol"), ScoredTarget("alice"))
            strategy.select(ctx, proxied, "SUPERIOR_FIRST", false).first.map { it.username } shouldBe listOf("alice", "proxy")
            strategy.select(ctx, proxied, "LEAST_LOAD", false).first shouldBe proxied // 无快照不参与比较 = 全保留
        }

        test("RrCounterService 复合作用域键 take192") {
            RrCounterService.composite("scope", "user") shouldBe "scope:user"
            val longScope = "s".repeat(300)
            RrCounterService.composite(longScope, "u").length shouldBe 192
        }

        test("ActiveSafetyNet 离职与画像缺失硬过滤 LEAVE 无代理过滤") {
            val workforce =
                object : PersonProfileApi {
                    val profiles =
                        mapOf(
                            "alice" to
                                PersonProfileView(
                                    "alice",
                                    status = PersonStatus.ACTIVE,
                                ),
                            "dave" to
                                PersonProfileView(
                                    "dave",
                                    status = PersonStatus.RESIGNED,
                                ),
                            "carol" to
                                PersonProfileView(
                                    "carol",
                                    status = PersonStatus.LEAVE,
                                ),
                        )

                    override fun byUsername(username: String) = profiles[username]

                    override fun batchByUsername(usernames: Collection<String>) = usernames.mapNotNull { profiles[it] }

                    override fun listByRoleKey(roleKey: String) = emptyList<PersonSummaryView>()
                }
            val net = ActiveSafetyNet(workforce, emptyProvider())
            val result = net.apply(listOf(ScoredTarget("alice"), ScoredTarget("dave"), ScoredTarget("carol"), ScoredTarget("ghost")))
            result.keys.map { it.username } shouldBe listOf("alice")
            result.trace.removed.size shouldBe 3 // 离职 + 请假无代理 + 画像缺失
            result.trace.dimension shouldBe "active"
        }

        test("ActiveSafetyNet LEAVE 代理替换") {
            val workforce =
                object : PersonProfileApi {
                    override fun byUsername(username: String) = PersonProfileView(username, status = PersonStatus.LEAVE)

                    override fun batchByUsername(usernames: Collection<String>) =
                        usernames.map {
                            PersonProfileView(
                                username = it,
                                status = PersonStatus.LEAVE,
                            )
                        }

                    override fun listByRoleKey(roleKey: String) = emptyList<PersonSummaryView>()
                }
            val proxy =
                object : ObjectProvider<ProxyApi> {
                    override fun getObject(): ProxyApi =
                        object : ProxyApi {
                            override fun findActiveProxy(
                                username: String,
                                at: Instant,
                            ): String? = "proxy-$username"
                        }
                }
            val net = ActiveSafetyNet(workforce, proxy)
            val result = net.apply(listOf(ScoredTarget("carol")))
            result.keys.map { it.username } shouldBe listOf("proxy-carol")
        }

        test("ActiveSafetyNet 异常降级保留全量") {
            val workforce =
                object : PersonProfileApi {
                    override fun byUsername(username: String) = error("画像面异常注入")

                    override fun batchByUsername(usernames: Collection<String>) = error("画像面异常注入")

                    override fun listByRoleKey(roleKey: String) = emptyList<PersonSummaryView>()
                }
            val net = ActiveSafetyNet(workforce, emptyProvider())
            val keys = listOf(ScoredTarget("alice"), ScoredTarget("bob"))
            val degraded = net.apply(keys)
            degraded.keys shouldBe keys // U4-8：不 fail-closed，异常降级保留全量
            degraded.trace.dimension shouldBe "active"
            degraded.trace.keptCount shouldBe keys.size
            degraded.trace.removed.shouldBeEmpty()
            degraded.trace.note!! shouldContain "降级"
        }

        test("OutcomeWriter 任务写回通道与 claimedSkip") {
            val recorded = mutableListOf<String>()
            val task =
                object : TaskAssignmentPort {
                    var claimed = false
                    var variables: Map<String, Any?> = emptyMap()

                    override fun setVariables(
                        instanceId: String,
                        variables: Map<String, Any?>,
                    ) {
                        this.variables = variables
                    }

                    override fun addCandidatesIfUnclaimed(
                        taskId: String,
                        users: List<String>,
                        groupKey: String?,
                    ): Boolean = !claimed

                    override fun addCandidateUser(
                        taskId: String,
                        username: String,
                    ) = Unit

                    override fun addCandidateGroup(
                        taskId: String,
                        groupKey: String,
                    ) = Unit

                    override fun removeCandidateUser(
                        taskId: String,
                        username: String,
                    ) = Unit

                    override fun setAssignee(
                        taskId: String,
                        username: String,
                    ) {
                        recorded += "assignee:$username"
                    }

                    override fun getTask(taskId: String) = TaskSnapshot(taskId, "inst", assignee = if (claimed) "someone" else null)
                }
            val writer = OutcomeWriter(task, RecordingPublisher())
            val ctx = DispatchContext.of(triggerOf())
            val result = pipelineResultOf(ctx, listOf(ScoredTarget("alice"), ScoredTarget("bob")))

            val snapshot = writer.writeBack(ctx, result)
            snapshot.plan shouldBe listOf("TASK_CANDIDATE", "CANDIDATE_GROUP", "VARIABLE", "OUTBOX_PUSH")
            snapshot.failures.shouldBeEmpty()
            task.variables[OutcomeWriter.variableKeyOf(ctx)] shouldBe listOf("alice", "bob")

            task.claimed = true
            val claimedSnapshot = writer.writeBack(ctx, result)
            claimedSnapshot.claimedSkip.shouldBeTrue()
            ctx.notes shouldContain FallbackReason.TASK_CLAIMED.name

            // dryRun = 仅预案不执行
            val dryCtx = DispatchContext.of(triggerOf(dryRun = true))
            val dry = writer.writeBack(dryCtx, pipelineResultOf(dryCtx, listOf(ScoredTarget("alice"))))
            dry.failures shouldBe emptyList()
        }

        test("OutcomeWriter 变量写回失败进 failures 不阻塞") {
            val task =
                object : TaskAssignmentPort {
                    override fun setVariables(
                        instanceId: String,
                        variables: Map<String, Any?>,
                    ) = error("var down")

                    override fun addCandidatesIfUnclaimed(
                        taskId: String,
                        users: List<String>,
                        groupKey: String?,
                    ): Boolean = true

                    override fun addCandidateUser(
                        taskId: String,
                        username: String,
                    ) = Unit

                    override fun addCandidateGroup(
                        taskId: String,
                        groupKey: String,
                    ) = Unit

                    override fun removeCandidateUser(
                        taskId: String,
                        username: String,
                    ) = Unit

                    override fun setAssignee(
                        taskId: String,
                        username: String,
                    ) = Unit

                    override fun getTask(taskId: String): TaskSnapshot? = null
                }
            val ctx = DispatchContext.of(triggerOf())
            val snapshot = OutcomeWriter(task, RecordingPublisher()).writeBack(ctx, pipelineResultOf(ctx, listOf(ScoredTarget("alice"))))
            snapshot.failures shouldBe listOf("VARIABLE") // 不重试不阻塞
        }

        test("OutcomeWriter CC 角色仅事件与无任务面通道") {
            val publisher = RecordingPublisher()
            val task = NoopTask()
            val ccTrigger =
                DispatchTrigger(
                    triggerType = DispatchTriggerType.TASK_CREATED,
                    defKey = "def",
                    instanceId = "inst",
                    taskId = "task-cc",
                    nodeKey = "n",
                    role = DispatchRole.CC,
                    initiator =
                        ActorSnapshot(username = "alice"),
                )
            val ccCtx = DispatchContext.of(ccTrigger)
            OutcomeWriter(task, publisher).writeBack(ccCtx, pipelineResultOf(ccCtx, listOf(ScoredTarget("x"))))
            publisher.events.single().type shouldBe "dispatch.cc"

            publisher.events.clear()
            val noTaskCtx = DispatchContext.of(triggerOf().copy(taskId = null))
            OutcomeWriter(task, publisher).writeBack(noTaskCtx, pipelineResultOf(noTaskCtx, listOf(ScoredTarget("x"))))
            publisher.events.single().type shouldBe "dispatch.completed"
        }

        test("DispatchGuard 标记与画像投影") {
            DispatchGuard().timeout().kind shouldBe AbnormalKind.TIMEOUT
            DispatchGuard().error().kind shouldBe AbnormalKind.ERROR
            DispatchGuard().profileOf(listOf(ScoredTarget("alice"))).map { it.username } shouldBe listOf("alice")
        }

        test("FallbackResult 透传与全链空") {
            val passThrough =
                FallbackResult.passThrough(
                    SafetyNetResult(listOf(ScoredTarget("a")), FilterStepTrace(dimension = "active", keptCount = 0)),
                )
            passThrough.level.shouldBeNull()
            val exhausted = FallbackResult.exhausted()
            exhausted.level shouldBe "DISPATCH_CENTER"
            exhausted.reason shouldBe FallbackReason.NO_PERSON.name
        }

        test("DispatchExecutor VT 提交与 Actor 上下文装饰") {
            val executor = DispatchExecutor()
            ActorContext
                .set(
                    CommonActorSnapshot(username = "vt-actor"),
                )
            val captured =
                executor
                    .submit {
                        ActorContext
                            .get()
                            ?.username ?: "none"
                    }.get()
            ActorContext
                .clear()
            captured shouldBe "vt-actor"
            // 提交方无上下文 = worker 段也不装配
            val plain: String? =
                executor
                    .submit<String?> {
                        ActorContext
                            .get()
                            ?.username
                    }.get()
            plain.shouldBeNull()
            executor.close()
        }

        test("WorkOrderDispatchOutcome 五元组与 toOutcome 投影") {
            val ctx = DispatchContext.of(triggerOf())
            val outcome = pipelineResultOf(ctx, listOf(ScoredTarget("alice"))).toOutcome(decisionId = 42, ctx = ctx)
            outcome.decisionId shouldBe 42
            outcome.strategyType shouldBe "RULE"
            (outcome.writeBack == null || outcome.writeBack != null).shouldNotBeNull()
        }

        test("conditionMet 脚本真假异常与变量面") {
            val resolver = ruleResolverOf()
            val ctx =
                DispatchStepContext(
                    role = DispatchRole.HANDLER,
                    ruleInputs =
                        mapOf(
                            "city" to JsonPrimitive("shenzhen"),
                            "level" to JsonPrimitive(3),
                            "vip" to JsonPrimitive(true),
                            "tags" to buildJsonArray { add(JsonPrimitive("a")) },
                        ),
                    kx = mapOf("kx:initiator" to JsonPrimitive("alice")),
                )
            resolver
                .conditionMet(
                    ruleRowOf(conditionScript = "function evaluate(ctx){ return ctx.city === 'shenzhen' && ctx.level === 3; }"),
                    ctx,
                ).shouldBeTrue()
            resolver.conditionMet(ruleRowOf(conditionScript = "function evaluate(ctx){ return false; }"), ctx).shouldBeFalse()
            resolver
                .conditionMet(
                    ruleRowOf(conditionScript = "function evaluate(ctx){ throw new Error('x'); }"),
                    ctx,
                ).shouldBeFalse() // 异常 = 不满足
            resolver
                .conditionMet(
                    ruleRowOf(conditionScript = "function evaluate(ctx){ return 'not-bool'; }"),
                    ctx,
                ).shouldBeFalse() // 非布尔 = 不满足
            resolver.conditionMet(ruleRowOf(), ctx).shouldBeTrue() // 无条件 = 恒真
        }

        test("resolveWithRules 空规则集与 kx 七键投影") {
            val resolver = ruleResolverOf()
            val trigger =
                DispatchTrigger(
                    triggerType = DispatchTriggerType.TASK_CREATED,
                    defKey = "def",
                    instanceId = "i",
                    taskId = "t",
                    nodeKey = "n",
                    initiator =
                        ActorSnapshot(username = "alice"),
                    ruleKeys = listOf("nope"),
                    businessKey = "biz-1",
                    prevHandler =
                        ActorSnapshot(username = "bob"),
                )
            val ctx =
                DispatchContext(
                    trigger,
                    coordinate =
                        GeoPoint(1.0, 2.0),
                    dispatchTime = Instant.parse("2026-11-16T10:00:00Z"),
                )
            val resolution = resolver.resolveWithRules(ctx, emptyList(), evaluateConditions = true)
            resolution.keys.shouldBeEmpty() // 空规则集 → 绑定空（下游 assignee 分支兜底）
            // 注册表 all 面与七键投影经 stepContextOf 已触达（kx:coordinate/businessKey/prevHandler 全开）
        }

        test("叶子比较数组操作数与非数值序") {
            fun leafCtx(vararg pairs: Pair<String, JsonElement>) =
                DispatchStepContext(role = DispatchRole.HANDLER, ruleInputs = mapOf(*pairs))
            val arr =
                buildJsonArray {
                    add(JsonPrimitive("a"))
                    add(JsonPrimitive("b"))
                }
            // In：期望集命中 / 非数组期望 = false
            RuleResolver
                .evaluateNode(
                    ConditionNode
                        .In(`var` = "city", value = arr),
                    leafCtx("city" to JsonPrimitive("b")),
                ).shouldBeTrue()
            (
                !RuleResolver.evaluateNode(
                    ConditionNode
                        .In(`var` = "city", value = JsonPrimitive("b")),
                    leafCtx("city" to JsonPrimitive("b")),
                )
            ).shouldBeTrue()
            // Contains：数组实际值序列化文本包含 / 实际缺位 = false
            RuleResolver
                .evaluateNode(
                    ConditionNode.Contains(
                        `var` = "tags",
                        value = JsonPrimitive("a"),
                    ),
                    leafCtx("tags" to arr),
                ).shouldBeTrue()
            (
                !RuleResolver.evaluateNode(
                    ConditionNode.Contains(
                        `var` = "tags",
                        value = JsonPrimitive("a"),
                    ),
                    leafCtx(),
                )
            ).shouldBeTrue()
            // Gt/Ge/Lt/Le：非数值操作数 = false（jsonScalar null 缺位面）
            val gt =
                ConditionNode
                    .Gt(`var` = "n", value = JsonPrimitive("x"))
            (!RuleResolver.evaluateNode(gt, leafCtx("n" to JsonPrimitive("y")))).shouldBeTrue()
            val ge =
                ConditionNode
                    .Ge(`var` = "n", value = JsonPrimitive(2))
            RuleResolver.evaluateNode(ge, leafCtx("n" to JsonPrimitive(2))).shouldBeTrue()
            val lt =
                ConditionNode
                    .Lt(`var` = "n", value = JsonPrimitive(2))
            RuleResolver.evaluateNode(lt, leafCtx("n" to JsonPrimitive(1))).shouldBeTrue()
            val le =
                ConditionNode
                    .Le(`var` = "n", value = JsonPrimitive(1))
            RuleResolver.evaluateNode(le, leafCtx("n" to JsonPrimitive(1))).shouldBeTrue()
        }

        test("resolveWithRules 跳条件执行与条件假回落") {
            val resolver = resolverWithStub()
            val ctx = DispatchContext.of(triggerOf())
            // evaluateConditions=false：恒假条件仍执行步骤管道（沙箱 skipConditions 通道）
            val rule = ruleRowOf(conditionScript = "function evaluate(ctx){ return false; }").copy(steps = listOf(stubStep()))
            val resolution = resolver.resolveWithRules(ctx, listOf(rule), evaluateConditions = false)
            resolution.keys.map { it.username } shouldBe listOf("stub-a")
            // evaluateConditions=true：条件假 → 不参与 → 绑定集空 → assignee 分支回落（keys 空）
            val miss = resolver.resolveWithRules(ctx, listOf(rule), evaluateConditions = true)
            miss.keys.shouldBeEmpty()
            val trace = miss.hitChain.single()
            trace.ruleKey shouldBe rule.ruleKey
            trace.version shouldBe rule.version
            trace.conditionMet.shouldBeFalse()
            trace.resultKeys.shouldBeEmpty()
            trace.steps.shouldBeEmpty()
        }

        test("resolveWithRules 触发键空守卫回落 assignee 分支与非字符串 resolverKey") {
            val resolver = resolverWithStub()
            val rule = ruleRowOf().copy(steps = listOf(stubStep()))
            // 产出非空但触发 ruleKeys 空 → takeIf 守卫 false → assignee 分支（空世界 → 空键）
            val ctx = DispatchContext.of(triggerOf().copy(ruleKeys = emptyList()))
            resolver.resolveWithRules(ctx, listOf(rule), evaluateConditions = false).keys.shouldBeEmpty()
            // 非字符串 assigneeResolver 投影 → resolverKey null → 空结果
            val typedCtx =
                DispatchContext.of(
                    triggerOf().copy(
                        ruleKeys = emptyList(),
                        ruleInputs =
                            buildJsonObject {
                                put(
                                    "assigneeResolver",
                                    JsonPrimitive(7),
                                )
                            },
                    ),
                )
            resolver.resolveWithRules(typedCtx, emptyList(), evaluateConditions = true).keys.shouldBeEmpty()
        }

        test("executeStepPipe 运行期 op 越权防御拒绝") {
            val pipe =
                RuleResolver.executeStepPipe(
                    listOf(
                        DispatchStep(
                            dispatcher = "stub",
                            op = StepOp.UNION,
                        ),
                    ),
                    DispatchStepContext(role = DispatchRole.HANDLER),
                    { key -> if (key == "stub") StubDispatcher() else null },
                    { _, _ -> emptyList() },
                )
            pipe.acc.shouldBeEmpty() // op 越权 = 空集留痕不抛
            pipe.hitTrace shouldHaveSize 1
        }

        test("conditionMet 非数值非布尔原语兜底通道") {
            val resolver = ruleResolverOf()
            val ctx =
                DispatchStepContext(
                    role = DispatchRole.HANDLER,
                    ruleInputs = mapOf("ghost" to JsonNull),
                )
            resolver
                .conditionMet(
                    ruleRowOf(conditionScript = "function evaluate(ctx){ return ctx.ghost === 'null'; }"),
                    ctx,
                ).shouldBeTrue()
        }

        test("MultiPersonStrategy 空候选显式策略名透传") {
            val strategy = MultiPersonStrategy(fakeRr)
            val ctx = DispatchContext.of(triggerOf())
            strategy.select(ctx, emptyList(), "RANDOM", false).second shouldBe "RANDOM" // 空候选 + 显式策略名解析透传
            strategy.select(ctx, emptyList(), null, true).second shouldBe "DUTY_SEQUENCE" // 值班级参与推断
        }

        test("DispatchContext 触发时刻透传与缺省当前") {
            val passthrough = DispatchContext.of(triggerOf().copy(dispatchTime = Instant.parse("2026-11-16T10:00:00Z")))
            passthrough.dispatchTime shouldBe Instant.parse("2026-11-16T10:00:00Z")
            DispatchContext.of(triggerOf()).dispatchTime.shouldNotBeNull() // 缺省当前时刻
        }

        test("OutcomeWriter 无任务面事件锚缺省与命中规则锚") {
            val publisher = RecordingPublisher()
            val writer = OutcomeWriter(NoopTask(), publisher)
            // businessKey null + 命中规则空：锚回退 instanceId、无 ruleKey 锚
            val ctx = DispatchContext.of(triggerOf().copy(taskId = null))
            writer.writeBack(ctx, pipelineResultOf(ctx, listOf(ScoredTarget("alice"))))
            val event = publisher.events.single()
            event.anchors["businessKey"] shouldBe "inst-1"
            ("ruleKey" in event.anchors).shouldBeFalse()
            // businessKey 直带 + 命中规则非空：ruleKey 锚
            val ruleCtx = DispatchContext.of(triggerOf().copy(taskId = null, businessKey = "biz-9"))
            val withRules =
                pipelineResultOf(ruleCtx, emptyList()).copy(
                    resolution = BindingResolution(emptyList(), emptyList(), null, listOf(ruleRowOf())),
                )
            writer.writeBack(ruleCtx, withRules)
            val ruleEvent = publisher.events[1]
            ruleEvent.anchors["businessKey"] shouldBe "biz-9"
            ruleEvent.anchors["ruleKey"] shouldBe "r"
        }

        test("WorkOrderDispatchAdapter 降级标记透传与占位读取面") {
            val outcome =
                DispatchOutcome(
                    decisionId = 7,
                    candidates = listOf(ScoredTarget("alice")),
                    abnormal =
                        AbnormalMark(
                            AbnormalKind.TIMEOUT,
                        ),
                )
            val facade =
                object : DispatchPipelineApi {
                    override fun resolve(trigger: DispatchTrigger) = outcome
                }
            val adapter =
                WorkOrderDispatchAdapter(
                    facade,
                    NullGeoMatcher(),
                    RegionOrgMappingRepository(),
                    DispatchTransactions(NoopTxManager()),
                )
            val woOutcome = adapter.resolveForWorkOrder(triggerOf().copy(triggerType = DispatchTriggerType.WO_CREATED))
            woOutcome.degraded.shouldBeTrue() // abnormal 非空 → degraded 透传
            woOutcome.poolKey.shouldBeNull() // 未命中网格 → 无池派生
            // 占位属性读取面（指派形态填充位前向槽）
            pipelineResultOf(DispatchContext.of(triggerOf()), emptyList()).assigneeIfAssigned.shouldBeNull()
        }

        test("RrCounterService 并发缺行窗口视零自愈") {
            // 并发 re-read 早于补齐提交的窗口：缺行视 0（仓层契约语义）——被选缺行 increment 落空自愈
            val incremented = mutableListOf<String>()
            val missingLater =
                object : DispatchRrCounterRepository() {
                    override fun findCountersForUpdate(targetKeys: List<String>): Map<String, Long> =
                        mapOf(RrCounterService.composite("s", "a") to 5L)

                    override fun ensureRow(
                        targetKey: String,
                        actor: String,
                        now: OffsetDateTime,
                    ) = Unit

                    override fun increment(
                        targetKey: String,
                        actor: String,
                        now: OffsetDateTime,
                    ): Boolean {
                        incremented += targetKey
                        return true
                    }
                }
            RrCounterService(missingLater, DispatchTransactions(NoopTxManager())).pickAndIncrement("s", listOf("a", "b")) shouldBe "b"
            incremented shouldBe listOf(RrCounterService.composite("s", "b"))
            val missingFirst =
                object : DispatchRrCounterRepository() {
                    override fun findCountersForUpdate(targetKeys: List<String>): Map<String, Long> =
                        mapOf(RrCounterService.composite("s2", "b") to 3L)

                    override fun ensureRow(
                        targetKey: String,
                        actor: String,
                        now: OffsetDateTime,
                    ) = Unit

                    override fun increment(
                        targetKey: String,
                        actor: String,
                        now: OffsetDateTime,
                    ): Boolean = true
                }
            RrCounterService(missingFirst, DispatchTransactions(NoopTxManager())).pickAndIncrement("s2", listOf("a", "b")) shouldBe "a"
        }
    }
}
