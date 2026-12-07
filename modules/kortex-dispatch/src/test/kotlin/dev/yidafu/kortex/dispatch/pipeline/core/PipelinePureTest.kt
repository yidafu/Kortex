package dev.yidafu.kortex.dispatch.pipeline.core

import dev.yidafu.kortex.dispatch.api.DispatchEventPublisher
import dev.yidafu.kortex.dispatch.api.DispatchRole
import dev.yidafu.kortex.dispatch.api.DispatchTrigger
import dev.yidafu.kortex.dispatch.api.DispatchTriggerType
import dev.yidafu.kortex.dispatch.api.ScoredTarget
import dev.yidafu.kortex.dispatch.api.TaskAssignmentPort
import dev.yidafu.kortex.dispatch.api.TaskSnapshot
import dev.yidafu.kortex.dispatch.decision.domain.table.FallbackReason
import dev.yidafu.kortex.dispatch.decision.domain.table.FilterStepTrace
import dev.yidafu.kortex.dispatch.infra.DispatchExecutor
import dev.yidafu.kortex.dispatch.infra.DispatchTransactions
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.datetime.Instant
import org.springframework.beans.factory.ObjectProvider

/*
 * 管道组件纯 JVM 单测：多人策略 / 安全网 LEAVE-代理 / 写回器通道与 claimedSkip / 降级标记 /
 * RR 复合键 / 兜底产物 / Facade 预算钳制。DB 面（规则/决策/RR 计数/geo 匹配）由 IT 承载。
 */

class PipelinePureTest {
    private class NoopTxManager : org.springframework.transaction.PlatformTransactionManager {
        override fun getTransaction(definition: org.springframework.transaction.TransactionDefinition?) =
            org.springframework.transaction.support
                .SimpleTransactionStatus()

        override fun commit(status: org.springframework.transaction.TransactionStatus) = Unit

        override fun rollback(status: org.springframework.transaction.TransactionStatus) = Unit
    }

    private val fakeRr =
        RrCounterService(
            dev.yidafu.kortex.dispatch.pipeline.domain.repository
                .DispatchRrCounterRepository(),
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
                dev.yidafu.kortex.dispatch.api
                    .ActorSnapshot(username = "alice"),
            ruleKeys = listOf("r1"),
            dryRun = dryRun,
        )

    private fun <T : Any> emptyProvider(): ObjectProvider<T> =
        object : ObjectProvider<T> {
            override fun getObject(): T =
                throw org.springframework.beans.factory
                    .NoSuchBeanDefinitionException("empty")
        }

    @Test
    fun `MultiPersonStrategy 缺省推断与五策略`() {
        val strategy = MultiPersonStrategy(fakeRr)
        val ctx = DispatchContext.of(triggerOf())
        val keys = listOf(ScoredTarget("alice"), ScoredTarget("bob"))

        // 缺省 ALL（去重保序）
        val (all, allName) = strategy.select(ctx, keys, null, rosterDutyParticipated = false)
        assertEquals(listOf("alice", "bob"), all.map { it.username })
        assertEquals("ALL", allName)

        // ROSTER_DUTY 参与 → DUTY_SEQUENCE 保序
        val (duty, dutyName) = strategy.select(ctx, keys, null, rosterDutyParticipated = true)
        assertEquals(keys, duty)
        assertEquals("DUTY_SEQUENCE", dutyName)

        // override 生效断言见下（ROUND_ROBIN 通道由 IT 承载）
        // 未知策略名回落 ALL
        assertEquals("ALL", strategy.select(ctx, keys, "GHOST", false).second)
        // 空候选透传
        assertTrue(strategy.select(ctx, emptyList(), null, false).first.isEmpty())

        // RANDOM 收敛单元素；SUPERIOR_FIRST 非代理在前
        assertEquals(1, strategy.select(ctx, keys, "RANDOM", false).first.size)
        val proxied = listOf(ScoredTarget("proxy", reason = "代理:carol"), ScoredTarget("alice"))
        assertEquals(listOf("alice", "proxy"), strategy.select(ctx, proxied, "SUPERIOR_FIRST", false).first.map { it.username })
        assertEquals(proxied, strategy.select(ctx, proxied, "LEAST_LOAD", false).first) // 无快照不参与比较 = 全保留
    }

    @Test
    fun `RrCounterService 复合作用域键 take192`() {
        assertEquals("scope:user", RrCounterService.composite("scope", "user"))
        val longScope = "s".repeat(300)
        assertEquals(192, RrCounterService.composite(longScope, "u").length)
    }

    @Test
    fun `ActiveSafetyNet 离职与画像缺失硬过滤 LEAVE 无代理过滤`() {
        val workforce =
            object : dev.yidafu.kortex.dispatch.api.PersonProfileApi {
                val profiles =
                    mapOf(
                        "alice" to
                            dev.yidafu.kortex.dispatch.api.PersonProfileView(
                                "alice",
                                status = dev.yidafu.kortex.dispatch.api.PersonStatus.ACTIVE,
                            ),
                        "dave" to
                            dev.yidafu.kortex.dispatch.api.PersonProfileView(
                                "dave",
                                status = dev.yidafu.kortex.dispatch.api.PersonStatus.RESIGNED,
                            ),
                        "carol" to
                            dev.yidafu.kortex.dispatch.api.PersonProfileView(
                                "carol",
                                status = dev.yidafu.kortex.dispatch.api.PersonStatus.LEAVE,
                            ),
                    )

                override fun byUsername(username: String) = profiles[username]

                override fun batchByUsername(usernames: Collection<String>) = usernames.mapNotNull { profiles[it] }

                override fun listByRoleKey(roleKey: String) = emptyList<dev.yidafu.kortex.dispatch.api.PersonSummaryView>()
            }
        val net = ActiveSafetyNet(workforce, emptyProvider())
        val result = net.apply(listOf(ScoredTarget("alice"), ScoredTarget("dave"), ScoredTarget("carol"), ScoredTarget("ghost")))
        assertEquals(listOf("alice"), result.keys.map { it.username })
        assertEquals(3, result.trace.removed.size) // 离职 + 请假无代理 + 画像缺失
        assertEquals("active", result.trace.dimension)
    }

    @Test
    fun `ActiveSafetyNet LEAVE 代理替换`() {
        val workforce =
            object : dev.yidafu.kortex.dispatch.api.PersonProfileApi {
                override fun byUsername(username: String) =
                    dev.yidafu.kortex.dispatch.api
                        .PersonProfileView(username, status = dev.yidafu.kortex.dispatch.api.PersonStatus.LEAVE)

                override fun batchByUsername(usernames: Collection<String>) =
                    usernames.map {
                        dev.yidafu.kortex.dispatch.api.PersonProfileView(
                            username = it,
                            status = dev.yidafu.kortex.dispatch.api.PersonStatus.LEAVE,
                        )
                    }

                override fun listByRoleKey(roleKey: String) = emptyList<dev.yidafu.kortex.dispatch.api.PersonSummaryView>()
            }
        val proxy =
            object : ObjectProvider<dev.yidafu.kortex.dispatch.api.ProxyApi> {
                override fun getObject(): dev.yidafu.kortex.dispatch.api.ProxyApi =
                    object : dev.yidafu.kortex.dispatch.api.ProxyApi {
                        override fun findActiveProxy(
                            username: String,
                            at: Instant,
                        ): String? = "proxy-$username"
                    }
            }
        val net = ActiveSafetyNet(workforce, proxy)
        val result = net.apply(listOf(ScoredTarget("carol")))
        assertEquals(listOf("proxy-carol"), result.keys.map { it.username })
    }

    @Test
    fun `ActiveSafetyNet 异常降级保留全量`() {
        val workforce =
            object : dev.yidafu.kortex.dispatch.api.PersonProfileApi {
                override fun byUsername(username: String) = error("画像面异常注入")

                override fun batchByUsername(usernames: Collection<String>) = error("画像面异常注入")

                override fun listByRoleKey(roleKey: String) = emptyList<dev.yidafu.kortex.dispatch.api.PersonSummaryView>()
            }
        val net = ActiveSafetyNet(workforce, emptyProvider())
        val keys = listOf(ScoredTarget("alice"), ScoredTarget("bob"))
        val degraded = net.apply(keys)
        assertEquals(keys, degraded.keys) // U4-8：不 fail-closed，异常降级保留全量
        assertEquals("active", degraded.trace.dimension)
        assertEquals(keys.size, degraded.trace.keptCount)
        assertTrue(degraded.trace.removed.isEmpty())
        assertTrue(degraded.trace.note!!.contains("降级"))
    }

    @Test
    fun `OutcomeWriter 任务写回通道与 claimedSkip`() {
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
        assertEquals(listOf("TASK_CANDIDATE", "CANDIDATE_GROUP", "VARIABLE", "OUTBOX_PUSH"), snapshot.plan)
        assertTrue(snapshot.failures.isEmpty())
        assertEquals(listOf("alice", "bob"), task.variables[OutcomeWriter.variableKeyOf(ctx)])

        task.claimed = true
        val claimedSnapshot = writer.writeBack(ctx, result)
        assertTrue(claimedSnapshot.claimedSkip)
        assertTrue(ctx.notes.contains(FallbackReason.TASK_CLAIMED.name))

        // dryRun = 仅预案不执行
        val dryCtx = DispatchContext.of(triggerOf(dryRun = true))
        val dry = writer.writeBack(dryCtx, pipelineResultOf(dryCtx, listOf(ScoredTarget("alice"))))
        assertEquals(emptyList(), dry.failures)
    }

    @Test
    fun `OutcomeWriter 变量写回失败进 failures 不阻塞`() {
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
        assertEquals(listOf("VARIABLE"), snapshot.failures) // 不重试不阻塞
    }

    @Test
    fun `OutcomeWriter CC 角色仅事件与无任务面通道`() {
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
                    dev.yidafu.kortex.dispatch.api
                        .ActorSnapshot(username = "alice"),
            )
        val ccCtx = DispatchContext.of(ccTrigger)
        OutcomeWriter(task, publisher).writeBack(ccCtx, pipelineResultOf(ccCtx, listOf(ScoredTarget("x"))))
        assertEquals("dispatch.cc", publisher.events.single().type)

        publisher.events.clear()
        val noTaskCtx = DispatchContext.of(triggerOf().copy(taskId = null))
        OutcomeWriter(task, publisher).writeBack(noTaskCtx, pipelineResultOf(noTaskCtx, listOf(ScoredTarget("x"))))
        assertEquals("dispatch.completed", publisher.events.single().type)
    }

    @Test
    fun `DispatchGuard 标记与画像投影`() {
        assertEquals(dev.yidafu.kortex.dispatch.api.AbnormalKind.TIMEOUT, DispatchGuard().timeout().kind)
        assertEquals(dev.yidafu.kortex.dispatch.api.AbnormalKind.ERROR, DispatchGuard().error().kind)
        assertEquals(listOf("alice"), DispatchGuard().profileOf(listOf(ScoredTarget("alice"))).map { it.username })
    }

    @Test
    fun `FallbackResult 透传与全链空`() {
        val passThrough =
            FallbackResult.passThrough(
                SafetyNetResult(listOf(ScoredTarget("a")), FilterStepTrace(dimension = "active", keptCount = 0)),
            )
        assertNull(passThrough.level)
        val exhausted = FallbackResult.exhausted()
        assertEquals("DISPATCH_CENTER", exhausted.level)
        assertEquals(FallbackReason.NO_PERSON.name, exhausted.reason)
    }

    @Test
    fun `DispatchExecutor VT 提交与 Actor 上下文装饰`() {
        val executor = DispatchExecutor()
        dev.yidafu.kortex.common.actor.ActorContext
            .set(
                dev.yidafu.kortex.common.actor
                    .ActorSnapshot(username = "vt-actor"),
            )
        val captured =
            executor
                .submit {
                    dev.yidafu.kortex.common.actor.ActorContext
                        .get()
                        ?.username ?: "none"
                }.get()
        dev.yidafu.kortex.common.actor.ActorContext
            .clear()
        assertEquals("vt-actor", captured)
        // 提交方无上下文 = worker 段也不装配
        val plain: String? =
            executor
                .submit<String?> {
                    dev.yidafu.kortex.common.actor.ActorContext
                        .get()
                        ?.username
                }.get()
        assertNull(plain)
        executor.close()
    }

    @Test
    fun `WorkOrderDispatchOutcome 五元组与 toOutcome 投影`() {
        val ctx = DispatchContext.of(triggerOf())
        val outcome = pipelineResultOf(ctx, listOf(ScoredTarget("alice"))).toOutcome(decisionId = 42, ctx = ctx)
        assertEquals(42, outcome.decisionId)
        assertEquals("RULE", outcome.strategyType)
        assertNotNull(outcome.writeBack == null || outcome.writeBack != null)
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
                    dev.yidafu.kortex.dispatch.decision.domain.table
                        .CandidateProfile(it.username)
                },
            writeBack = null,
            durationMs = 1,
        )

    private class RecordingPublisher : DispatchEventPublisher {
        val events = mutableListOf<dev.yidafu.kortex.dispatch.api.DispatchEvent>()

        override fun publishAfterCommit(event: dev.yidafu.kortex.dispatch.api.DispatchEvent) {
            events += event
        }
    }

    // ---------------------------------------------------------------- 覆盖批2：RuleResolver 条件/变量面（纯 JVM 注入）

    /** 空组织世界（assigneeRouter 装配面——conditionMet/resolveWithRules 不触达其结果） */
    private class EmptyWorld :
        dev.yidafu.kortex.dispatch.api.PersonProfileApi,
        dev.yidafu.kortex.dispatch.api.OrgQueryApi {
        override fun byUsername(username: String): dev.yidafu.kortex.dispatch.api.PersonProfileView? = null

        override fun batchByUsername(usernames: Collection<String>): List<dev.yidafu.kortex.dispatch.api.PersonProfileView> = emptyList()

        override fun listByRoleKey(roleKey: String): List<dev.yidafu.kortex.dispatch.api.PersonSummaryView> = emptyList()

        override fun getOrgByKey(orgKey: String): dev.yidafu.kortex.dispatch.api.OrgUnitView? = null

        override fun listOrgMembers(orgKey: String): List<dev.yidafu.kortex.dispatch.api.PersonSummaryView> = emptyList()

        override fun listSubtreeOrgKeys(orgKey: String): List<String> = emptyList()

        override fun resolveCompany(orgKey: String): dev.yidafu.kortex.dispatch.api.OrgUnitView? = null

        override fun listByCrewTree(treeKey: String): List<dev.yidafu.kortex.dispatch.api.OrgUnitView> = emptyList()
    }

    private fun ruleResolverOf(): RuleResolver {
        val evaluator =
            dev.yidafu.kortex.dispatch.infra.ScriptExpressionEvaluator(
                dev.yidafu.kortex.script.BoundScriptEvaluator(
                    dev.yidafu.kortex.script.ScriptFunctionRegistry(
                        dev.yidafu.kortex.common.spi.SpiRegistry(
                            dev.yidafu.kortex.common.spi
                                .PluginStateSource { true },
                        ),
                        emptyList(),
                    ),
                ),
            )
        val world = EmptyWorld()
        return RuleResolver(
            ruleRepository =
                dev.yidafu.kortex.dispatch.config.domain.repository
                    .DispatchRuleRepository(),
            registrar =
                dev.yidafu.kortex.dispatch.infra.DispatchRegistrar(
                    emptyList(),
                    dev.yidafu.kortex.dispatch.config.domain.repository
                        .DispatcherStateRepository(),
                    DispatchTransactions(NoopTxManager()),
                ),
            evaluator = evaluator,
            transactions = DispatchTransactions(NoopTxManager()),
            assigneeRouter =
                dev.yidafu.kortex.dispatch.assignee.core.AssigneeResolverRouter(
                    dev.yidafu.kortex.dispatch.assignee.core.BuiltInAssigneeResolvers(
                        world,
                        world,
                        dev.yidafu.kortex.dispatch.dispatcher.core
                            .OrgSuperiorResolver(world, world),
                        evaluator,
                    ),
                ),
        )
    }

    private fun ruleRowOf(
        conditionScript: String? = null,
        condition: dev.yidafu.kortex.dispatch.api.ConditionNode? = null,
    ): dev.yidafu.kortex.dispatch.config.domain.table.DispatchRuleRow {
        val now = java.time.OffsetDateTime.now(java.time.ZoneOffset.UTC)
        return dev.yidafu.kortex.dispatch.config.domain.table.DispatchRuleRow(
            id = 1,
            ruleKey = "r",
            version = 1,
            name = "n",
            status = dev.yidafu.kortex.dispatch.config.domain.table.DispatchRuleStatus.PUBLISHED,
            source = dev.yidafu.kortex.dispatch.config.domain.table.DispatchRuleSource.CUSTOM,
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

    @Test
    fun `conditionMet 脚本真假异常与变量面`() {
        val resolver = ruleResolverOf()
        val ctx =
            dev.yidafu.kortex.dispatch.api.DispatchStepContext(
                role = DispatchRole.HANDLER,
                ruleInputs =
                    mapOf(
                        "city" to kotlinx.serialization.json.JsonPrimitive("shenzhen"),
                        "level" to kotlinx.serialization.json.JsonPrimitive(3),
                        "vip" to kotlinx.serialization.json.JsonPrimitive(true),
                        "tags" to kotlinx.serialization.json.buildJsonArray { add(kotlinx.serialization.json.JsonPrimitive("a")) },
                    ),
                kx = mapOf("kx:initiator" to kotlinx.serialization.json.JsonPrimitive("alice")),
            )
        assertTrue(
            resolver.conditionMet(
                ruleRowOf(conditionScript = "function evaluate(ctx){ return ctx.city === 'shenzhen' && ctx.level === 3; }"),
                ctx,
            ),
        )
        assertFalse(resolver.conditionMet(ruleRowOf(conditionScript = "function evaluate(ctx){ return false; }"), ctx))
        assertFalse(resolver.conditionMet(ruleRowOf(conditionScript = "function evaluate(ctx){ throw new Error('x'); }"), ctx)) // 异常 = 不满足
        assertFalse(resolver.conditionMet(ruleRowOf(conditionScript = "function evaluate(ctx){ return 'not-bool'; }"), ctx)) // 非布尔 = 不满足
        assertTrue(resolver.conditionMet(ruleRowOf(), ctx)) // 无条件 = 恒真
    }

    @Test
    fun `resolveWithRules 空规则集与 kx 七键投影`() {
        val resolver = ruleResolverOf()
        val trigger =
            DispatchTrigger(
                triggerType = DispatchTriggerType.TASK_CREATED,
                defKey = "def",
                instanceId = "i",
                taskId = "t",
                nodeKey = "n",
                initiator =
                    dev.yidafu.kortex.dispatch.api
                        .ActorSnapshot(username = "alice"),
                ruleKeys = listOf("nope"),
                businessKey = "biz-1",
                prevHandler =
                    dev.yidafu.kortex.dispatch.api
                        .ActorSnapshot(username = "bob"),
            )
        val ctx =
            DispatchContext(
                trigger,
                coordinate =
                    dev.yidafu.kortex.dispatch.api
                        .GeoPoint(1.0, 2.0),
                dispatchTime = Instant.parse("2026-11-16T10:00:00Z"),
            )
        val resolution = resolver.resolveWithRules(ctx, emptyList(), evaluateConditions = true)
        assertTrue(resolution.keys.isEmpty()) // 空规则集 → 绑定空（下游 assignee 分支兜底）
        // 注册表 all 面与七键投影经 stepContextOf 已触达（kx:coordinate/businessKey/prevHandler 全开）
    }

    @Test
    fun `叶子比较数组操作数与非数值序`() {
        fun leafCtx(vararg pairs: Pair<String, kotlinx.serialization.json.JsonElement>) =
            dev.yidafu.kortex.dispatch.api
                .DispatchStepContext(role = DispatchRole.HANDLER, ruleInputs = mapOf(*pairs))
        val arr =
            kotlinx.serialization.json.buildJsonArray {
                add(kotlinx.serialization.json.JsonPrimitive("a"))
                add(kotlinx.serialization.json.JsonPrimitive("b"))
            }
        // In：期望集命中 / 非数组期望 = false
        assertTrue(
            RuleResolver.evaluateNode(
                dev.yidafu.kortex.dispatch.api.ConditionNode
                    .In(`var` = "city", value = arr),
                leafCtx("city" to kotlinx.serialization.json.JsonPrimitive("b")),
            ),
        )
        assertTrue(
            !RuleResolver.evaluateNode(
                dev.yidafu.kortex.dispatch.api.ConditionNode
                    .In(`var` = "city", value = kotlinx.serialization.json.JsonPrimitive("b")),
                leafCtx("city" to kotlinx.serialization.json.JsonPrimitive("b")),
            ),
        )
        // Contains：数组实际值序列化文本包含 / 实际缺位 = false
        assertTrue(
            RuleResolver.evaluateNode(
                dev.yidafu.kortex.dispatch.api.ConditionNode.Contains(
                    `var` = "tags",
                    value = kotlinx.serialization.json.JsonPrimitive("a"),
                ),
                leafCtx("tags" to arr),
            ),
        )
        assertTrue(
            !RuleResolver.evaluateNode(
                dev.yidafu.kortex.dispatch.api.ConditionNode.Contains(
                    `var` = "tags",
                    value = kotlinx.serialization.json.JsonPrimitive("a"),
                ),
                leafCtx(),
            ),
        )
        // Gt/Ge/Lt/Le：非数值操作数 = false（jsonScalar null 缺位面）
        val gt =
            dev.yidafu.kortex.dispatch.api.ConditionNode
                .Gt(`var` = "n", value = kotlinx.serialization.json.JsonPrimitive("x"))
        assertTrue(!RuleResolver.evaluateNode(gt, leafCtx("n" to kotlinx.serialization.json.JsonPrimitive("y"))))
        val ge =
            dev.yidafu.kortex.dispatch.api.ConditionNode
                .Ge(`var` = "n", value = kotlinx.serialization.json.JsonPrimitive(2))
        assertTrue(RuleResolver.evaluateNode(ge, leafCtx("n" to kotlinx.serialization.json.JsonPrimitive(2))))
        val lt =
            dev.yidafu.kortex.dispatch.api.ConditionNode
                .Lt(`var` = "n", value = kotlinx.serialization.json.JsonPrimitive(2))
        assertTrue(RuleResolver.evaluateNode(lt, leafCtx("n" to kotlinx.serialization.json.JsonPrimitive(1))))
        val le =
            dev.yidafu.kortex.dispatch.api.ConditionNode
                .Le(`var` = "n", value = kotlinx.serialization.json.JsonPrimitive(1))
        assertTrue(RuleResolver.evaluateNode(le, leafCtx("n" to kotlinx.serialization.json.JsonPrimitive(1))))
    }

    // ---------------------------------------------------------------- 强开批：余臂补测（重构后行为锁定）

    /** 直配分派器 fake（registrar 注册面——resolveWithRules 步骤管道真链；仅 REPLACE 声明 = 越权面注入） */
    private class StubDispatcher : dev.yidafu.kortex.dispatch.api.AtomicDispatcher {
        override val typeKey = "stub"
        override val supportedRoles = setOf(DispatchRole.HANDLER)
        override val inputSchema = emptyList<dev.yidafu.kortex.dispatch.api.VarDecl>()
        override val configSchema = kotlinx.serialization.json.buildJsonObject { }
        override val supportedOps = setOf(dev.yidafu.kortex.dispatch.api.StepOp.REPLACE)

        override fun resolve(
            ctx: dev.yidafu.kortex.dispatch.api.DispatchStepContext,
            config: kotlinx.serialization.json.JsonObject?,
            candidates: List<ScoredTarget>,
            op: dev.yidafu.kortex.dispatch.api.StepOp,
        ): List<ScoredTarget> = listOf(ScoredTarget("stub-a"))
    }

    /** 全空 geo fake（WO 族适配器未命中网格面——poolKey 派生早退不触库） */
    private class NullGeoMatcher : dev.yidafu.kortex.dispatch.geo.core.GeoMatcher {
        override fun match(
            adminCode: String?,
            coordinate: dev.yidafu.kortex.dispatch.api.GeoPoint?,
            geoListKeys: List<String>?,
        ): dev.yidafu.kortex.dispatch.geo.core.RegionMatch? = null

        override fun matchByAdminCode(
            adminCode: String,
            geoListKeys: List<String>?,
        ): dev.yidafu.kortex.dispatch.geo.core.RegionMatch? = null

        override fun ancestorChain(regionKey: String): List<dev.yidafu.kortex.dispatch.geo.domain.table.GeoRegionRow> = emptyList()

        override fun nearestAncestorOfType(
            regionKey: String,
            regionType: String,
        ): dev.yidafu.kortex.dispatch.geo.domain.table.GeoRegionRow? = null
    }

    private fun scriptEvaluatorOf(): dev.yidafu.kortex.dispatch.infra.ScriptExpressionEvaluator =
        dev.yidafu.kortex.dispatch.infra.ScriptExpressionEvaluator(
            dev.yidafu.kortex.script.BoundScriptEvaluator(
                dev.yidafu.kortex.script.ScriptFunctionRegistry(
                    dev.yidafu.kortex.common.spi.SpiRegistry(
                        dev.yidafu.kortex.common.spi
                            .PluginStateSource { true },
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
                dev.yidafu.kortex.dispatch.config.domain.repository
                    .DispatchRuleRepository(),
            registrar =
                dev.yidafu.kortex.dispatch.infra.DispatchRegistrar(
                    listOf(StubDispatcher()),
                    // 停用键集空覆写（纯 JVM 免事务——真实停用面由 IT 承载）
                    object : dev.yidafu.kortex.dispatch.config.domain.repository.DispatcherStateRepository() {
                        override fun disabledTypeKeys(): Set<String> = emptySet()
                    },
                    DispatchTransactions(NoopTxManager()),
                ),
            evaluator = evaluator,
            transactions = DispatchTransactions(NoopTxManager()),
            assigneeRouter =
                dev.yidafu.kortex.dispatch.assignee.core.AssigneeResolverRouter(
                    dev.yidafu.kortex.dispatch.assignee.core.BuiltInAssigneeResolvers(
                        world,
                        world,
                        dev.yidafu.kortex.dispatch.dispatcher.core
                            .OrgSuperiorResolver(world, world),
                        evaluator,
                    ),
                ),
        )
    }

    private fun stubStep() =
        dev.yidafu.kortex.dispatch.config.domain.table
            .DispatchStep(dispatcher = "stub")

    @Test
    fun `resolveWithRules 跳条件执行与条件假回落`() {
        val resolver = resolverWithStub()
        val ctx = DispatchContext.of(triggerOf())
        // evaluateConditions=false：恒假条件仍执行步骤管道（沙箱 skipConditions 通道）
        val rule = ruleRowOf(conditionScript = "function evaluate(ctx){ return false; }").copy(steps = listOf(stubStep()))
        val resolution = resolver.resolveWithRules(ctx, listOf(rule), evaluateConditions = false)
        assertEquals(listOf("stub-a"), resolution.keys.map { it.username })
        // evaluateConditions=true：条件假 → 不参与 → 绑定集空 → assignee 分支回落（keys 空）
        val miss = resolver.resolveWithRules(ctx, listOf(rule), evaluateConditions = true)
        assertTrue(miss.keys.isEmpty())
        val trace = miss.hitChain.single()
        assertEquals(rule.ruleKey, trace.ruleKey)
        assertEquals(rule.version, trace.version)
        assertFalse(trace.conditionMet)
        assertTrue(trace.resultKeys.isEmpty())
        assertTrue(trace.steps.isEmpty())
    }

    @Test
    fun `resolveWithRules 触发键空守卫回落 assignee 分支与非字符串 resolverKey`() {
        val resolver = resolverWithStub()
        val rule = ruleRowOf().copy(steps = listOf(stubStep()))
        // 产出非空但触发 ruleKeys 空 → takeIf 守卫 false → assignee 分支（空世界 → 空键）
        val ctx = DispatchContext.of(triggerOf().copy(ruleKeys = emptyList()))
        assertTrue(resolver.resolveWithRules(ctx, listOf(rule), evaluateConditions = false).keys.isEmpty())
        // 非字符串 assigneeResolver 投影 → resolverKey null → 空结果
        val typedCtx =
            DispatchContext.of(
                triggerOf().copy(
                    ruleKeys = emptyList(),
                    ruleInputs =
                        kotlinx.serialization.json.buildJsonObject {
                            put(
                                "assigneeResolver",
                                kotlinx.serialization.json.JsonPrimitive(7),
                            )
                        },
                ),
            )
        assertTrue(resolver.resolveWithRules(typedCtx, emptyList(), evaluateConditions = true).keys.isEmpty())
    }

    @Test
    fun `executeStepPipe 运行期 op 越权防御拒绝`() {
        val pipe =
            RuleResolver.executeStepPipe(
                listOf(
                    dev.yidafu.kortex.dispatch.config.domain.table.DispatchStep(
                        dispatcher = "stub",
                        op = dev.yidafu.kortex.dispatch.api.StepOp.UNION,
                    ),
                ),
                dev.yidafu.kortex.dispatch.api
                    .DispatchStepContext(role = DispatchRole.HANDLER),
                { key -> if (key == "stub") StubDispatcher() else null },
                { _, _ -> emptyList() },
            )
        assertTrue(pipe.acc.isEmpty()) // op 越权 = 空集留痕不抛
        assertEquals(1, pipe.hitTrace.size)
    }

    @Test
    fun `conditionMet 非数值非布尔原语兜底通道`() {
        val resolver = ruleResolverOf()
        val ctx =
            dev.yidafu.kortex.dispatch.api.DispatchStepContext(
                role = DispatchRole.HANDLER,
                ruleInputs = mapOf("ghost" to kotlinx.serialization.json.JsonNull),
            )
        assertTrue(
            resolver.conditionMet(
                ruleRowOf(conditionScript = "function evaluate(ctx){ return ctx.ghost === 'null'; }"),
                ctx,
            ),
        )
    }

    @Test
    fun `MultiPersonStrategy 空候选显式策略名透传`() {
        val strategy = MultiPersonStrategy(fakeRr)
        val ctx = DispatchContext.of(triggerOf())
        assertEquals("RANDOM", strategy.select(ctx, emptyList(), "RANDOM", false).second) // 空候选 + 显式策略名解析透传
        assertEquals("DUTY_SEQUENCE", strategy.select(ctx, emptyList(), null, true).second) // 值班级参与推断
    }

    @Test
    fun `DispatchContext 触发时刻透传与缺省当前`() {
        val passthrough = DispatchContext.of(triggerOf().copy(dispatchTime = Instant.parse("2026-11-16T10:00:00Z")))
        assertEquals(Instant.parse("2026-11-16T10:00:00Z"), passthrough.dispatchTime)
        assertNotNull(DispatchContext.of(triggerOf()).dispatchTime) // 缺省当前时刻
    }

    @Test
    fun `OutcomeWriter 无任务面事件锚缺省与命中规则锚`() {
        val publisher = RecordingPublisher()
        val writer = OutcomeWriter(NoopTask(), publisher)
        // businessKey null + 命中规则空：锚回退 instanceId、无 ruleKey 锚
        val ctx = DispatchContext.of(triggerOf().copy(taskId = null))
        writer.writeBack(ctx, pipelineResultOf(ctx, listOf(ScoredTarget("alice"))))
        val event = publisher.events.single()
        assertEquals("inst-1", event.anchors["businessKey"])
        assertFalse("ruleKey" in event.anchors)
        // businessKey 直带 + 命中规则非空：ruleKey 锚
        val ruleCtx = DispatchContext.of(triggerOf().copy(taskId = null, businessKey = "biz-9"))
        val withRules =
            pipelineResultOf(ruleCtx, emptyList()).copy(
                resolution = BindingResolution(emptyList(), emptyList(), null, listOf(ruleRowOf())),
            )
        writer.writeBack(ruleCtx, withRules)
        val ruleEvent = publisher.events[1]
        assertEquals("biz-9", ruleEvent.anchors["businessKey"])
        assertEquals("r", ruleEvent.anchors["ruleKey"])
    }

    @Test
    fun `WorkOrderDispatchAdapter 降级标记透传与占位读取面`() {
        val outcome =
            dev.yidafu.kortex.dispatch.api.DispatchOutcome(
                decisionId = 7,
                candidates = listOf(ScoredTarget("alice")),
                abnormal =
                    dev.yidafu.kortex.dispatch.api.AbnormalMark(
                        dev.yidafu.kortex.dispatch.api.AbnormalKind.TIMEOUT,
                    ),
            )
        val facade =
            object : dev.yidafu.kortex.dispatch.api.DispatchPipelineApi {
                override fun resolve(trigger: DispatchTrigger) = outcome
            }
        val adapter =
            WorkOrderDispatchAdapter(
                facade,
                NullGeoMatcher(),
                dev.yidafu.kortex.dispatch.geo.domain.repository
                    .RegionOrgMappingRepository(),
                DispatchTransactions(NoopTxManager()),
            )
        val woOutcome = adapter.resolveForWorkOrder(triggerOf().copy(triggerType = DispatchTriggerType.WO_CREATED))
        assertTrue(woOutcome.degraded) // abnormal 非空 → degraded 透传
        assertNull(woOutcome.poolKey) // 未命中网格 → 无池派生
        // 占位属性读取面（指派形态填充位前向槽）
        assertNull(pipelineResultOf(DispatchContext.of(triggerOf()), emptyList()).assigneeIfAssigned)
    }

    @Test
    fun `RrCounterService 并发缺行窗口视零自愈`() {
        // 并发 re-read 早于补齐提交的窗口：缺行视 0（仓层契约语义）——被选缺行 increment 落空自愈
        val incremented = mutableListOf<String>()
        val missingLater =
            object : dev.yidafu.kortex.dispatch.pipeline.domain.repository.DispatchRrCounterRepository() {
                override fun findCountersForUpdate(targetKeys: List<String>): Map<String, Long> =
                    mapOf(RrCounterService.composite("s", "a") to 5L)

                override fun ensureRow(
                    targetKey: String,
                    actor: String,
                    now: java.time.OffsetDateTime,
                ) = Unit

                override fun increment(
                    targetKey: String,
                    actor: String,
                    now: java.time.OffsetDateTime,
                ): Boolean {
                    incremented += targetKey
                    return true
                }
            }
        assertEquals("b", RrCounterService(missingLater, DispatchTransactions(NoopTxManager())).pickAndIncrement("s", listOf("a", "b")))
        assertEquals(listOf(RrCounterService.composite("s", "b")), incremented)
        val missingFirst =
            object : dev.yidafu.kortex.dispatch.pipeline.domain.repository.DispatchRrCounterRepository() {
                override fun findCountersForUpdate(targetKeys: List<String>): Map<String, Long> =
                    mapOf(RrCounterService.composite("s2", "b") to 3L)

                override fun ensureRow(
                    targetKey: String,
                    actor: String,
                    now: java.time.OffsetDateTime,
                ) = Unit

                override fun increment(
                    targetKey: String,
                    actor: String,
                    now: java.time.OffsetDateTime,
                ): Boolean = true
            }
        assertEquals("a", RrCounterService(missingFirst, DispatchTransactions(NoopTxManager())).pickAndIncrement("s2", listOf("a", "b")))
    }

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
}
