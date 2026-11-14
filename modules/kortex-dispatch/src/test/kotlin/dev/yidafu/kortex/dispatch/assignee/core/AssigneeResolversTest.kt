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
import dev.yidafu.kortex.script.BoundScriptEvaluator
import dev.yidafu.kortex.script.ScriptFunctionRegistry
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/*
 * 八类办理人解析器单测（§2.4.5 assignee/core——M-3 分支行为卡 + 路由未注册空结果）。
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

class AssigneeResolversTest {
    private val workforce = Aw()
    private val evaluator: ExpressionEvaluator =
        dev.yidafu.kortex.dispatch.infra.ScriptExpressionEvaluator(
            BoundScriptEvaluator(ScriptFunctionRegistry(SpiRegistry(PluginStateSource { true }), emptyList())),
        )
    private val resolvers = BuiltInAssigneeResolvers(workforce, workforce, OrgSuperiorResolver(workforce, workforce), evaluator)
    private val router = AssigneeResolverRouter(resolvers)

    private fun ctxOf(
        roleInputs: Map<String, kotlinx.serialization.json.JsonElement> = emptyMap(),
        kx: Map<String, kotlinx.serialization.json.JsonElement> = emptyMap(),
    ): DispatchStepContext = DispatchStepContext(role = DispatchRole.HANDLER, ruleInputs = roleInputs, kx = kx)

    private fun usernamesOf(targets: List<ScoredTarget>): List<String> = targets.map { it.username }

    @Test
    fun `八类注册齐全`() {
        assertEquals(8, router.availableKeys().size)
        assertEquals(
            setOf("fixedPerson", "role", "dept", "initiatorSuperior", "initiator", "script", "candidateGroup", "multiInstanceRatio"),
            router.availableKeys(),
        )
    }

    @Test
    fun `fixedPerson 存在性过滤与 CSV 与缺声明`() {
        assertEquals(
            listOf("alice"),
            usernamesOf(router.route("fixedPerson", ctxOf(mapOf("usernames" to JsonPrimitive("alice, ghost"))), null)),
        )
        assertTrue(router.route("fixedPerson", ctxOf(), null).isEmpty()) // 未声明
    }

    @Test
    fun `role 与 dept 展开`() {
        assertEquals(listOf("alice"), usernamesOf(router.route("role", ctxOf(mapOf("roleKeys" to JsonPrimitive("eng"))), null)))
        assertEquals(listOf("alice", "bob"), usernamesOf(router.route("dept", ctxOf(mapOf("orgKeys" to JsonPrimitive("dept"))), null)))
    }

    @Test
    fun `initiatorSuperior 与 initiator 与缺 initiator`() {
        val kxInitiator = mapOf("kx:initiator" to JsonPrimitive("bob"))
        assertEquals(listOf("alice"), usernamesOf(router.route("initiatorSuperior", ctxOf(kx = kxInitiator), null)))
        assertEquals(listOf("bob"), usernamesOf(router.route("initiator", ctxOf(kx = kxInitiator), null)))
        assertTrue(router.route("initiator", ctxOf(), null).isEmpty())
        assertTrue(router.route("initiatorSuperior", ctxOf(kx = mapOf("kx:initiator" to JsonPrimitive("ghost"))), null).isEmpty())
    }

    @Test
    fun `script 求值与异常空结果`() {
        val script = "function evaluate(ctx){ return 'alice,bob'; }"
        assertEquals(listOf("alice", "bob"), usernamesOf(router.route("script", ctxOf(mapOf("expression" to JsonPrimitive(script))), null)))
        assertTrue(
            router
                .route(
                    "script",
                    ctxOf(mapOf("expression" to JsonPrimitive("function evaluate(ctx){ throw new Error('x'); }"))),
                    null,
                ).isEmpty(),
        )
        assertTrue(router.route("script", ctxOf(), null).isEmpty()) // 未声明
    }

    @Test
    fun `流程域形态占位与未注册键空结果`() {
        assertTrue(router.route("candidateGroup", ctxOf(), null).isEmpty())
        assertTrue(router.route("multiInstanceRatio", ctxOf(), null).isEmpty())
        assertTrue(router.route("ghost", ctxOf(), null).isEmpty())
        assertTrue(router.route(null, ctxOf(), null).isEmpty())
    }

    @Test
    fun `config 直配通道`() {
        assertEquals(
            listOf("alice"),
            usernamesOf(router.route("fixedPerson", ctxOf(), buildJsonObject { put("usernames", "alice") })),
        )
    }

    @Test
    fun `双通道 CSV 清洗与 config 优先`() {
        // config 优先于投影；CSV 空段清洗
        assertEquals(
            listOf("alice", "bob"),
            usernamesOf(
                router.route(
                    "fixedPerson",
                    ctxOf(mapOf("usernames" to JsonPrimitive("ghost"))),
                    buildJsonObject { put("usernames", " alice , bob , ") },
                ),
            ),
        )
        // dept 经 config orgKeys 直配
        assertEquals(
            listOf("alice", "bob"),
            usernamesOf(router.route("dept", ctxOf(), buildJsonObject { put("orgKeys", "dept") })),
        )
    }

    @Test
    fun `config 数值形态键回落投影`() {
        // config usernames 数值原语（非字符串）→ assigneeStr config 臂空 → 投影回落
        assertEquals(
            listOf("alice"),
            usernamesOf(
                router.route(
                    "fixedPerson",
                    ctxOf(mapOf("usernames" to JsonPrimitive("alice"))),
                    buildJsonObject { put("usernames", 7) },
                ),
            ),
        )
        // dept config orgKeys 数值 → 回落投影
        assertEquals(
            listOf("alice", "bob"),
            usernamesOf(
                router.route(
                    "dept",
                    ctxOf(mapOf("orgKeys" to JsonPrimitive("dept"))),
                    buildJsonObject { put("orgKeys", 9) },
                ),
            ),
        )
    }

    @Test
    fun `投影通道非字符串原语缺位与 script 空段清洗`() {
        // ruleInputs usernames 数值原语（非字符串）→ assigneeStr 双通道皆空 → 空结果（isString false 臂）
        assertTrue(router.route("fixedPerson", ctxOf(mapOf("usernames" to JsonPrimitive(7))), null).isEmpty())
        // script CSV 空段清洗（中间空段滤除臂）
        assertEquals(
            listOf("alice", "bob"),
            usernamesOf(
                router.route(
                    "script",
                    ctxOf(mapOf("expression" to JsonPrimitive("function evaluate(ctx){ return 'alice,,bob'; }"))),
                    null,
                ),
            ),
        )
    }

    @Test
    fun `script 数值产出与非字符串 initiator`() {
        // 表达式返回数值 → toString 通道（不过滤画像——原生产出形）
        assertEquals(
            1,
            router
                .route(
                    "script",
                    ctxOf(mapOf("expression" to JsonPrimitive("function evaluate(ctx){ return 42; }"))),
                    null,
                ).size,
        )
        // 表达式返回 undefined → 空结果
        assertTrue(
            router
                .route(
                    "script",
                    ctxOf(mapOf("expression" to JsonPrimitive("function evaluate(ctx){ }"))),
                    null,
                ).isEmpty(),
        )
        // 非字符串 kx:initiator（数值）→ kxInitiator null → 空
        val numericInitiator = mapOf("kx:initiator" to JsonPrimitive(7))
        assertTrue(router.route("initiator", ctxOf(kx = numericInitiator), null).isEmpty())
        assertTrue(router.route("initiatorSuperior", ctxOf(kx = numericInitiator), null).isEmpty())
    }
}
