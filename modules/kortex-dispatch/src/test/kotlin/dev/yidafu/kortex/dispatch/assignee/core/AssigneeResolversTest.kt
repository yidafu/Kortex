package dev.yidafu.kortex.dispatch.assignee.core

import dev.yidafu.kortex.common.spi.PluginStateSource
import dev.yidafu.kortex.common.spi.SpiRegistry
import dev.yidafu.kortex.dispatch.api.DispatchRole
import dev.yidafu.kortex.dispatch.api.DispatchStepContext
import dev.yidafu.kortex.dispatch.api.ExpressionEvaluator
import dev.yidafu.kortex.dispatch.api.OrgQueryApi
import dev.yidafu.kortex.dispatch.api.OrgStatus
import dev.yidafu.kortex.dispatch.api.OrgType
import dev.yidafu.kortex.dispatch.api.OrgUnitView
import dev.yidafu.kortex.dispatch.api.PersonProfileApi
import dev.yidafu.kortex.dispatch.api.PersonProfileView
import dev.yidafu.kortex.dispatch.api.PersonStatus
import dev.yidafu.kortex.dispatch.api.PersonSummaryView
import dev.yidafu.kortex.dispatch.api.ScoredTarget
import dev.yidafu.kortex.dispatch.dispatcher.core.OrgSuperiorResolver
import dev.yidafu.kortex.dispatch.infra.ScriptExpressionEvaluator
import dev.yidafu.kortex.script.BoundScriptEvaluator
import dev.yidafu.kortex.script.ScriptFunctionRegistry
import io.kotest.core.spec.IsolationMode
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/*
 * 八类办理人解析器单测（assignee/core——M-3 分支行为卡 + 路由未注册空结果）。
 */

private class Aw :
    PersonProfileApi,
    OrgQueryApi {
    val profiles =
        mapOf(
            "alice" to PersonProfileView("alice", status = PersonStatus.ACTIVE, primaryOrgKey = "dept", roleKeys = listOf("eng")),
            "bob" to PersonProfileView("bob", status = PersonStatus.ACTIVE, primaryOrgKey = "dept"),
        )

    override fun byUsername(username: String): PersonProfileView? = profiles[username]

    override fun batchByUsername(usernames: Collection<String>): List<PersonProfileView> = usernames.mapNotNull { profiles[it] }

    override fun listByRoleKey(roleKey: String): List<PersonSummaryView> =
        profiles.values.filter { roleKey in it.roleKeys }.map { PersonSummaryView(it.username, status = it.status) }

    override fun getOrgByKey(orgKey: String): OrgUnitView? =
        OrgUnitView(orgKey, orgKey, OrgType.DEPT, parentKey = null, status = OrgStatus.ENABLED, leaderUsername = "alice")

    override fun listOrgMembers(orgKey: String): List<PersonSummaryView> =
        profiles.values.filter { it.primaryOrgKey == orgKey }.map { PersonSummaryView(it.username, status = it.status) }

    override fun listSubtreeOrgKeys(orgKey: String): List<String> = listOf(orgKey)

    override fun resolveCompany(orgKey: String): OrgUnitView? = getOrgByKey(orgKey)

    override fun listByCrewTree(treeKey: String): List<OrgUnitView> = emptyList()
}

class AssigneeResolversTest : FunSpec() {
    private val workforce = Aw()
    private val evaluator: ExpressionEvaluator =
        ScriptExpressionEvaluator(
            BoundScriptEvaluator(ScriptFunctionRegistry(SpiRegistry(PluginStateSource { true }), emptyList())),
        )
    private val resolvers = BuiltInAssigneeResolvers(workforce, workforce, OrgSuperiorResolver(workforce, workforce), evaluator)
    private val router = AssigneeResolverRouter(resolvers)

    private fun ctxOf(
        roleInputs: Map<String, JsonElement> = emptyMap(),
        kx: Map<String, JsonElement> = emptyMap(),
    ): DispatchStepContext = DispatchStepContext(role = DispatchRole.HANDLER, ruleInputs = roleInputs, kx = kx)

    private fun usernamesOf(targets: List<ScoredTarget>): List<String> = targets.map { it.username }

    init {
        isolationMode = IsolationMode.InstancePerTest

        test("八类注册齐全") {
            router.availableKeys() shouldHaveSize 8
            router.availableKeys() shouldBe
                setOf("fixedPerson", "role", "dept", "initiatorSuperior", "initiator", "script", "candidateGroup", "multiInstanceRatio")
        }

        test("fixedPerson 存在性过滤与 CSV 与缺声明") {
            usernamesOf(router.route("fixedPerson", ctxOf(mapOf("usernames" to JsonPrimitive("alice, ghost"))), null)) shouldBe
                listOf("alice")
            router.route("fixedPerson", ctxOf(), null).shouldBeEmpty() // 未声明
        }

        test("role 与 dept 展开") {
            usernamesOf(router.route("role", ctxOf(mapOf("roleKeys" to JsonPrimitive("eng"))), null)) shouldBe listOf("alice")
            usernamesOf(router.route("dept", ctxOf(mapOf("orgKeys" to JsonPrimitive("dept"))), null)) shouldBe listOf("alice", "bob")
        }

        test("initiatorSuperior 与 initiator 与缺 initiator") {
            val kxInitiator = mapOf("kx:initiator" to JsonPrimitive("bob"))
            usernamesOf(router.route("initiatorSuperior", ctxOf(kx = kxInitiator), null)) shouldBe listOf("alice")
            usernamesOf(router.route("initiator", ctxOf(kx = kxInitiator), null)) shouldBe listOf("bob")
            router.route("initiator", ctxOf(), null).shouldBeEmpty()
            router.route("initiatorSuperior", ctxOf(kx = mapOf("kx:initiator" to JsonPrimitive("ghost"))), null).shouldBeEmpty()
        }

        test("script 求值与异常空结果") {
            val script = "function evaluate(ctx){ return 'alice,bob'; }"
            usernamesOf(router.route("script", ctxOf(mapOf("expression" to JsonPrimitive(script))), null)) shouldBe listOf("alice", "bob")
            router
                .route(
                    "script",
                    ctxOf(mapOf("expression" to JsonPrimitive("function evaluate(ctx){ throw new Error('x'); }"))),
                    null,
                ).shouldBeEmpty()
            router.route("script", ctxOf(), null).shouldBeEmpty() // 未声明
        }

        test("流程域形态占位与未注册键空结果") {
            router.route("candidateGroup", ctxOf(), null).shouldBeEmpty()
            router.route("multiInstanceRatio", ctxOf(), null).shouldBeEmpty()
            router.route("ghost", ctxOf(), null).shouldBeEmpty()
            router.route(null, ctxOf(), null).shouldBeEmpty()
        }

        test("config 直配通道") {
            usernamesOf(router.route("fixedPerson", ctxOf(), buildJsonObject { put("usernames", "alice") })) shouldBe listOf("alice")
        }

        test("双通道 CSV 清洗与 config 优先") {
            // config 优先于投影；CSV 空段清洗
            usernamesOf(
                router.route(
                    "fixedPerson",
                    ctxOf(mapOf("usernames" to JsonPrimitive("ghost"))),
                    buildJsonObject { put("usernames", " alice , bob , ") },
                ),
            ) shouldBe listOf("alice", "bob")
            // dept 经 config orgKeys 直配
            usernamesOf(router.route("dept", ctxOf(), buildJsonObject { put("orgKeys", "dept") })) shouldBe listOf("alice", "bob")
        }

        test("config 数值形态键回落投影") {
            // config usernames 数值原语（非字符串）→ assigneeStr config 臂空 → 投影回落
            usernamesOf(
                router.route(
                    "fixedPerson",
                    ctxOf(mapOf("usernames" to JsonPrimitive("alice"))),
                    buildJsonObject { put("usernames", 7) },
                ),
            ) shouldBe listOf("alice")
            // dept config orgKeys 数值 → 回落投影
            usernamesOf(
                router.route(
                    "dept",
                    ctxOf(mapOf("orgKeys" to JsonPrimitive("dept"))),
                    buildJsonObject { put("orgKeys", 9) },
                ),
            ) shouldBe listOf("alice", "bob")
        }

        test("投影通道非字符串原语缺位与 script 空段清洗") {
            // ruleInputs usernames 数值原语（非字符串）→ assigneeStr 双通道皆空 → 空结果（isString false 臂）
            router.route("fixedPerson", ctxOf(mapOf("usernames" to JsonPrimitive(7))), null).shouldBeEmpty()
            // script CSV 空段清洗（中间空段滤除臂）
            usernamesOf(
                router.route(
                    "script",
                    ctxOf(mapOf("expression" to JsonPrimitive("function evaluate(ctx){ return 'alice,,bob'; }"))),
                    null,
                ),
            ) shouldBe listOf("alice", "bob")
        }

        test("script 数值产出与非字符串 initiator") {
            // 表达式返回数值 → toString 通道（不过滤画像——原生产出形）
            router
                .route(
                    "script",
                    ctxOf(mapOf("expression" to JsonPrimitive("function evaluate(ctx){ return 42; }"))),
                    null,
                ) shouldHaveSize 1
            // 表达式返回 undefined → 空结果
            router
                .route(
                    "script",
                    ctxOf(mapOf("expression" to JsonPrimitive("function evaluate(ctx){ }"))),
                    null,
                ).shouldBeEmpty()
            // 非字符串 kx:initiator（数值）→ kxInitiator null → 空
            val numericInitiator = mapOf("kx:initiator" to JsonPrimitive(7))
            router.route("initiator", ctxOf(kx = numericInitiator), null).shouldBeEmpty()
            router.route("initiatorSuperior", ctxOf(kx = numericInitiator), null).shouldBeEmpty()
        }
    }
}
