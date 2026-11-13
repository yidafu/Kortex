package dev.yidafu.kortex.message.infra

import dev.yidafu.kortex.message.outbox.core.MessageClock
import java.time.Clock
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

/*
 * 消息域配置装配面单测（@ConfigurationProperties 缺省值 + 域时钟 bean 工厂——app 装配路径的
 * 最小实证；@EnableConfigurationProperties 绑定面由框架承载，缺省构造即缺省键值）。
 */
class MessageInfraConfigurationTest {
    @Test
    fun `配置缺省值对齐设计口径`() {
        val props = MessageProperties()
        assertEquals(true, props.scanEnabled)
        assertEquals(5000, props.scanIntervalMs)
    }

    @Test
    fun `域时钟 bean 工厂产出系统 UTC 钟`() {
        val clock: MessageClock = MessageInfraConfiguration().messageClock()
        assertNotNull(clock.now())
        assertEquals(Clock.systemUTC().instant().epochSecond, clock.now().toInstant().epochSecond)
    }
}
