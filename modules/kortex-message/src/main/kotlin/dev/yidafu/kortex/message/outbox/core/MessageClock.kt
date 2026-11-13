package dev.yidafu.kortex.message.outbox.core

import java.time.Clock
import java.time.OffsetDateTime
import java.time.ZoneOffset

/*
 * 域时钟（§2.5.7 端口表 MessageClock——退避时刻 / occurred_at / 到期判据单源；SLA 域 §2.5.4 同款
 * 先例，测试钉固定钟）。包装 Clock 而非直接暴露 java.time.Clock bean——避免与后续域（SLA 同款）
 * 装配时的类型歧义；bean 注册见 infra/MessageInfraConfiguration。
 */
class MessageClock(
    private val delegate: Clock,
) {
    fun now(): OffsetDateTime = OffsetDateTime.ofInstant(delegate.instant(), ZoneOffset.UTC)
}
