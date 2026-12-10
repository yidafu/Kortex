package dev.yidafu.kortex.dispatch.dispatcher.core

import dev.yidafu.kortex.dispatch.api.BuiltinDispatcherKeys
import dev.yidafu.kortex.dispatch.api.DispatchRole
import dev.yidafu.kortex.dispatch.api.DispatchStepContext
import dev.yidafu.kortex.dispatch.api.DispatcherConfigSchemas
import dev.yidafu.kortex.dispatch.api.DispatcherKeyCatalogs
import dev.yidafu.kortex.dispatch.api.RosterViewApi
import dev.yidafu.kortex.dispatch.api.RuleInputDataType
import dev.yidafu.kortex.dispatch.api.ScoredTarget
import dev.yidafu.kortex.dispatch.api.StepOp
import dev.yidafu.kortex.dispatch.api.VarDecl
import dev.yidafu.kortex.dispatch.geo.core.GeoMatcher
import java.time.OffsetDateTime
import java.time.ZoneOffset
import kotlinx.datetime.Instant
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.springframework.beans.factory.ObjectProvider
import org.springframework.stereotype.Component

/*
 * ROSTER_DUTY 分派器（RosterDutyDispatcher.kt:14-114 对齐）：rosterKey 直取或
 * 坐标区域祖先链上溯 → dutySequence 有序槽位（LEADER→PRIMARY→BACKUP + seq，D32）按序产出
 * （DUTY_SEQUENCE 消费优先序）。收窄 = onDuty 时刻在班者保留，全不在班 = 空集进兜底。
 * 班表能力缺位（RosterViewApi 未装配）→ 生成空结果 / 收窄原样（能力探测跳过）；
 * 无安排 = 空（兜底原因 NO_ROSTER）。
 */

@Component
class RosterDutyDispatcher(
    private val rosterViewProvider: ObjectProvider<RosterViewApi>,
    private val geoMatcher: GeoMatcher,
) : AbstractAtomicDispatcher() {
    override val typeKey: String = BuiltinDispatcherKeys.ROSTER_DUTY
    override val title: String = "班表值班派单"
    override val supportedOps: Set<StepOp> = setOf(StepOp.REPLACE, StepOp.UNION, StepOp.INTERSECT)
    override val supportedRoles: Set<DispatchRole> = setOf(DispatchRole.HANDLER, DispatchRole.REVIEWER, DispatchRole.CC)
    override val inputSchema: List<VarDecl> =
        listOf(
            VarDecl("rosterKey", "班表键（空 = 坐标区域祖先链上溯）", RuleInputDataType.TEXT, required = false),
        )
    override val configSchema: JsonObject =
        DispatcherConfigSchemas.objectSchema(
            "班表值班派单",
            mapOf(
                "rosterKey" to DispatcherConfigSchemas.keySet("班表键（空 = 坐标区域祖先链上溯）", DispatcherKeyCatalogs.ROSTER, single = true),
            ),
        )

    override fun resolve(
        ctx: DispatchStepContext,
        config: JsonObject?,
        candidates: List<ScoredTarget>,
        op: StepOp,
    ): List<ScoredTarget> {
        val rosterView =
            rosterViewProvider.ifAvailable
                ?: return when (op) {
                    StepOp.INTERSECT -> candidates.also { ctx.note("roster-duty 班表能力缺位——收窄原样") }
                    else -> emptyList<ScoredTarget>().also { ctx.note("roster-duty 班表能力缺位——生成空结果") }
                }
        val moment = dispatchMoment(ctx)
        val sequence =
            stringConfig(ctx, config, "rosterKey")?.let { rosterKey ->
                rosterView.dutySequence(moment, rosterKey = rosterKey)
            } ?: run {
                // 坐标区域祖先链上溯（命中区域键链上首个有班表的祖先——无坐标 = 无安排）
                val matched = geoMatcher.match(null, ctx.coordinate, ctx.geoListKeys.ifEmpty { null })
                matched
                    ?.let { hit -> geoMatcher.ancestorChain(hit.regionKey).map { it.regionKey } }
                    ?.firstNotNullOfOrNull { regionKey -> rosterView.dutySequence(moment, regionChain = listOf(regionKey)) }
            }
        if (sequence == null || sequence.slots.isEmpty()) {
            return emptyList<ScoredTarget>().also { ctx.note("roster-duty 无安排——空结果（NO_ROSTER）") }
        }
        val ordered =
            sequence.slots
                .sortedWith(compareBy({ slotKindRank(it.kind) }, { it.seq }))
                .map { it.username }
        return when (op) {
            StepOp.INTERSECT -> {
                val onDuty = rosterView.onDuty(moment, ordered)
                if (onDuty.isEmpty()) {
                    emptyList<ScoredTarget>().also { ctx.note("roster-duty 全不在班——空集进兜底") }
                } else {
                    ordered.distinct().filter { it in onDuty }.map { username ->
                        ScoredTarget(username, reason = "roster:${sequence.rosterKey}")
                    }
                }
            }

            else -> {
                ordered.distinct().map { username -> ScoredTarget(username, reason = "roster:${sequence.rosterKey}") }
            }
        }
    }

    /** 分派时刻（触发 dispatchTime 缺省当前时刻；沙箱虚拟时刻覆盖） */
    private fun dispatchMoment(ctx: DispatchStepContext): Instant =
        (ctx.kx["kx:dispatchTime"] as? JsonPrimitive)?.content?.let { raw ->
            runCatching { Instant.parse(raw) }.getOrNull()
        } ?: Instant.fromEpochMilliseconds(
            OffsetDateTime
                .now(ZoneOffset.UTC)
                .toInstant()
                .toEpochMilli(),
        )

    companion object {
        /** D32 槽位序权重：LEADER → PRIMARY → BACKUP（未知 kind 殿后保序） */
        fun slotKindRank(kind: String): Int =
            when (kind.uppercase()) {
                "LEADER" -> 0
                "PRIMARY" -> 1
                "BACKUP" -> 2
                else -> 3
            }
    }
}
