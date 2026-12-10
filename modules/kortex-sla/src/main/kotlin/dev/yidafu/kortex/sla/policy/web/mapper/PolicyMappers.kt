package dev.yidafu.kortex.sla.policy.web.mapper

import dev.yidafu.kortex.sla.api.model.EscalationPolicy
import dev.yidafu.kortex.sla.api.model.EscalationPolicyUpsert
import dev.yidafu.kortex.sla.api.model.EscalationTier
import dev.yidafu.kortex.sla.api.model.EscalationTierTarget
import dev.yidafu.kortex.sla.api.model.SlaClockConfig
import dev.yidafu.kortex.sla.api.model.SlaPauseConfig
import dev.yidafu.kortex.sla.api.model.SlaPolicy
import dev.yidafu.kortex.sla.api.model.SlaPolicyUpsert
import dev.yidafu.kortex.sla.policy.core.EscalationPolicyUpsertCommand
import dev.yidafu.kortex.sla.policy.core.SlaPolicyUpsertCommand
import dev.yidafu.kortex.sla.policy.domain.table.ClockType
import dev.yidafu.kortex.sla.policy.domain.table.EscalationPolicyRow
import dev.yidafu.kortex.sla.policy.domain.table.EscalationTargetSpec
import dev.yidafu.kortex.sla.policy.domain.table.EscalationTierSpec
import dev.yidafu.kortex.sla.policy.domain.table.EscalationTiers
import dev.yidafu.kortex.sla.policy.domain.table.EscalationTrigger
import dev.yidafu.kortex.sla.policy.domain.table.RelativeTo
import dev.yidafu.kortex.sla.policy.domain.table.SlaClockSpec
import dev.yidafu.kortex.sla.policy.domain.table.SlaPauseSpec
import dev.yidafu.kortex.sla.policy.domain.table.SlaPolicyRow
import dev.yidafu.kortex.sla.policy.domain.table.TargetType
import java.time.Instant as JavaInstant
import java.time.OffsetDateTime
import java.time.ZoneOffset
import kotlinx.datetime.Instant

/*
 * Wire↔Domain 映射收口（规则 5/6——mapper/ 包收口，生成 wire DTO 与领域行互转；
 * Instant 载体互转 = kotlinx ↔ OffsetDateTime UTC，OrgWebMappers 同款助手；
 * wire/domain 枚举名同串直映——存储形态与原仓逐字节一致）。
 */

fun OffsetDateTime.toKotlinInstant(): Instant = Instant.fromEpochMilliseconds(toInstant().toEpochMilli())

fun Instant.toOffsetDateTime(): OffsetDateTime = OffsetDateTime.ofInstant(JavaInstant.ofEpochMilli(toEpochMilliseconds()), ZoneOffset.UTC)

// ============ 策略资产 ============

fun SlaPolicyRow.toWire(): SlaPolicy =
    SlaPolicy(
        slaKey = slaKey,
        name = name,
        enabled = enabled,
        tto = ttoConfig.toWire(),
        ttr = ttrConfig.toWire(),
        pause = pauseConfig.toWire(),
        ttoBreachAction = SlaPolicy.TtoBreachAction.valueOf(ttoBreachAction),
        escalationKey = escalationKey,
        calendarKey = calendarKey,
        description = description,
        versionNo = versionNo,
        updateTime = updateTime.toKotlinInstant(),
    )

fun SlaPolicyUpsert.toCommand(): SlaPolicyUpsertCommand =
    SlaPolicyUpsertCommand(
        slaKey = slaKey,
        name = name,
        enabled = enabled ?: true,
        tto = tto.toDomain(),
        ttr = ttr.toDomain(),
        calendarKey = calendarKey,
        pause = pause.toDomain(),
        ttoBreachAction = ttoBreachAction?.value ?: "REMIND",
        escalationKey = escalationKey,
        description = description,
        version = version,
    )

fun SlaClockSpec.toWire(): SlaClockConfig =
    SlaClockConfig(
        type = SlaClockConfig.Type.valueOf(type.name),
        duration = duration,
        at = at,
    )

fun SlaClockConfig.toDomain(): SlaClockSpec = SlaClockSpec(ClockType.valueOf(type.value), duration, at)

fun SlaPauseSpec.toWire(): SlaPauseConfig = SlaPauseConfig(suspended, delegate, waiting)

fun SlaPauseConfig.toDomain(): SlaPauseSpec = SlaPauseSpec(suspended, delegate, waiting)

// ============ 升级链资产 ============

fun EscalationPolicyRow.toWire(): EscalationPolicy =
    EscalationPolicy(
        escalationKey = escalationKey,
        name = name,
        enabled = enabled,
        tiers = tiers.tiers.map { it.toWire() },
        minGapMinutes = minGapMinutes,
        repeatIntervalMinutes = repeatIntervalMinutes,
        description = description,
        versionNo = versionNo,
        updateTime = updateTime.toKotlinInstant(),
    )

fun EscalationPolicyUpsert.toCommand(): EscalationPolicyUpsertCommand =
    EscalationPolicyUpsertCommand(
        escalationKey = escalationKey,
        name = name,
        enabled = enabled ?: true,
        tiers = EscalationTiers(tiers.map { it.toDomain() }),
        minGapMinutes = minGapMinutes,
        repeatIntervalMinutes = repeatIntervalMinutes,
        description = description,
        version = version,
    )

fun EscalationTierSpec.toWire(): EscalationTier =
    EscalationTier(
        triggerType = EscalationTier.TriggerType.valueOf(triggerType.name),
        action = action,
        target =
            EscalationTierTarget(
                type = EscalationTierTarget.Type.valueOf(target.type.name),
                ref = target.ref,
                level = target.level,
                relativeTo = target.relativeTo?.let { EscalationTierTarget.RelativeTo.valueOf(it.name) },
            ),
        threshold = threshold,
        actionParams = actionParams,
        repeatIntervalMinutes = repeatIntervalMinutes,
    )

fun EscalationTier.toDomain(): EscalationTierSpec =
    EscalationTierSpec(
        triggerType = EscalationTrigger.valueOf(triggerType.value),
        action = action,
        target =
            EscalationTargetSpec(
                type = TargetType.valueOf(target.type.value),
                ref = target.ref,
                level = target.level,
                relativeTo = target.relativeTo?.let { RelativeTo.valueOf(it.value) },
            ),
        threshold = threshold,
        actionParams = actionParams,
        repeatIntervalMinutes = repeatIntervalMinutes,
    )
