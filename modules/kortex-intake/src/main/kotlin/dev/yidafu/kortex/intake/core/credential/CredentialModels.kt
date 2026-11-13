package dev.yidafu.kortex.intake.core.credential

import dev.yidafu.kortex.intake.domain.table.IntakeCredentialRow
import dev.yidafu.kortex.intake.domain.table.PayloadMappingCarrier
import dev.yidafu.kortex.intake.domain.table.PullConfigCarrier

/*
 * 凭证管理面值对象（核心设计 §2-11 credential/CredentialModels.kt——就近 Models 不独立成层）。
 * SourceChannel 六值封闭集权威在表单域 §4.9.1，本域持机器四值白名单（人工二值 PHONE/APP 无凭证
 * 形态——服务端集成仅 = /form-data 创建端点的 source_channel 可选声明）。
 */

/** 机器四通道白名单（一凭证一通道；人工二值声明即 42201 拒——无凭证形态） */
val MACHINE_CHANNELS: Set<String> = setOf("API", "IOT_ALARM", "HOTLINE_PUSH", "POLL_PULL")

/** 拉模式通道（pull_config 仅其可携——签发校验） */
const val CHANNEL_POLL_PULL = "POLL_PULL"

/** 签发命令（wire → core 单载体；校验 fail-fast 42201 在服务层） */
data class IssueCredentialCommand(
    val appName: String,
    val systemKey: String,
    val displayName: String,
    val channel: String,
    val payloadMapping: PayloadMappingCarrier?,
    val pullConfig: PullConfigCarrier?,
    val dedupWindowSeconds: Int?,
    val remark: String?,
)

/** 签发/轮换结果（appSecret 明文仅签发/轮换返回值携带一次——不落日志不进审计） */
data class IssuedCredential(
    val row: IntakeCredentialRow,
    val appSecret: String,
)
