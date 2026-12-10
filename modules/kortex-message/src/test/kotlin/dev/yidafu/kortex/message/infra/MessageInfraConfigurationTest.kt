package dev.yidafu.kortex.message.infra

import dev.yidafu.kortex.message.outbox.core.MessageClock
import io.kotest.core.spec.IsolationMode
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import java.time.Clock

/*
 * 消息域配置装配面单测（@ConfigurationProperties 缺省值 + 域时钟 bean 工厂——app 装配路径的
 * 最小实证；@EnableConfigurationProperties 绑定面由框架承载，缺省构造即缺省键值）。
 */
class MessageInfraConfigurationTest :
    FunSpec({
        isolationMode = IsolationMode.InstancePerTest

        test("配置缺省值对齐设计口径") {
            val props = MessageProperties()
            props.scanEnabled shouldBe true
            props.scanIntervalMs shouldBe 5000
        }

        test("域时钟 bean 工厂产出系统 UTC 钟") {
            val clock: MessageClock = MessageInfraConfiguration().messageClock()
            clock.now().shouldNotBeNull()
            clock.now().toInstant().epochSecond shouldBe Clock.systemUTC().instant().epochSecond
        }
    })
