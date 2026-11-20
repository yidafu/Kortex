package dev.yidafu.kortex.message.infra

import dev.yidafu.kortex.message.outbox.core.MessageClock
import java.time.Clock
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration

/*
 * 消息域配置单点（消息通知域核心设计 §2.8——@ConfigurationProperties kortex.message.* 单点）。
 * 留存清理两键（retention.online-months / batch-size）随 N4 批登记；渠道级参数为表列非 yaml。
 */

@ConfigurationProperties(prefix = "kortex.message")
data class MessageProperties(
    /** 扫描总开关（测试关停走直调 service 断言防调度竞态，§2.8 注记） */
    val scanEnabled: Boolean = true,
    /** 扫描节拍 fixedDelay 毫秒（@Scheduled 注解占位缺省同值——afterCommit wakeUp 为加速项、此值为延迟地板） */
    val scanIntervalMs: Long = 5000,
    /** 认领租约心跳切片秒（§2.5.4 U6 #8——10s 切片轮询 CAS 续期；测试注入缝，生产恒缺省） */
    val heartbeatSliceSeconds: Long = 10,
    /** 留存清理：在线留存月数（§2.8 / §6-2——对齐原仓 message.archive.online-months 语义） */
    val retentionOnlineMonths: Int = 12,
    /** 留存清理：月批 DELETE 分批行数（§2.8 提案缺省 1000） */
    val retentionBatchSize: Int = 1000,
)

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(MessageProperties::class)
class MessageInfraConfiguration {
    /** 域时钟 bean（测试以同名 @Bean 覆盖钉固定钟——§2.5.7 端口表 MessageClock） */
    @Bean
    fun messageClock(): MessageClock = MessageClock(Clock.systemUTC())
}
