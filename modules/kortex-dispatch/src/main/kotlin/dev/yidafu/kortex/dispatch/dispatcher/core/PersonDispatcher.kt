package dev.yidafu.kortex.dispatch.dispatcher.core

import dev.yidafu.kortex.dispatch.api.BuiltinDispatcherKeys
import dev.yidafu.kortex.dispatch.api.DispatchRole
import dev.yidafu.kortex.dispatch.api.DispatchStepContext
import dev.yidafu.kortex.dispatch.api.DispatcherConfigSchemas
import dev.yidafu.kortex.dispatch.api.DispatcherKeyCatalogs
import dev.yidafu.kortex.dispatch.api.PersonProfileApi
import dev.yidafu.kortex.dispatch.api.RuleInputDataType
import dev.yidafu.kortex.dispatch.api.ScoredTarget
import dev.yidafu.kortex.dispatch.api.StepOp
import dev.yidafu.kortex.dispatch.api.VarDecl
import kotlinx.serialization.json.JsonObject
import org.springframework.stereotype.Component

/*
 * PERSON 分派器（§2.4.3——PersonDispatcher.kt:14-54 对齐）：usernames 指定人（画像存在性
 * 校验——不存在者跳过）；投影回落双键 usernames / target_username（D34 seed 投影名）。
 */

@Component
class PersonDispatcher(
    private val personProfileApi: PersonProfileApi,
) : AbstractAtomicDispatcher() {
    override val typeKey: String = BuiltinDispatcherKeys.PERSON
    override val title: String = "直接指定人"
    override val supportedRoles: Set<DispatchRole> = setOf(DispatchRole.HANDLER, DispatchRole.REVIEWER, DispatchRole.CC)
    override val inputSchema: List<VarDecl> =
        listOf(
            VarDecl("usernames", "指定人员集", RuleInputDataType.PERSON, required = false),
        )
    override val configSchema: JsonObject =
        DispatcherConfigSchemas.objectSchema(
            "指定人员",
            mapOf(
                "usernames" to
                    DispatcherConfigSchemas.keySet(
                        "指定人员",
                        DispatcherKeyCatalogs.PERSON,
                        alias = "target_username",
                    ),
            ),
        )

    override fun resolve(
        ctx: DispatchStepContext,
        config: JsonObject?,
        candidates: List<ScoredTarget>,
        op: StepOp,
    ): List<ScoredTarget> {
        val usernames =
            stringsConfig(ctx, config, "usernames").ifEmpty {
                // D34 seed 投影名兼容别名（单值）
                stringConfig(ctx, config, "target_username")?.let(::listOf).orEmpty()
            }
        if (usernames.isEmpty()) return candidates.also { ctx.note("person 未声明 usernames——原样") }
        return usernames
            .filter { username -> personProfileApi.byUsername(username) != null }
            .distinct()
            .map { username -> ScoredTarget(username, reason = "person") }
    }
}
