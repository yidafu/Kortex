package dev.yidafu.kortex.sla.infra

import dev.yidafu.kortex.sla.clock.core.BusinessCalendar
import dev.yidafu.kortex.workforce.api.RosterViewApi
import java.time.Clock
import java.time.LocalDate
import java.time.ZoneOffset
import org.springframework.beans.factory.ObjectProvider
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration

/*
 * SLA 域技术面装配（§2.5.4 协作定式）：时钟单源 = java.time.Clock bean（生产系统钟 UTC /
 * 测试钉固定钟——扫描、端口、事件确定性共用）；业务日历 = 平台窗口键 + RosterViewApi.dateType
 * 契约桥（缺位供给回落周一~五——RosterViewStub 恒 null 即回落形态，§2.4 换轨行）。
 * MessageClock 同款「包装 Clock 避免 bean 冲突」由各测试侧自持（域内消费一律注入 Clock）。
 */
@Configuration(proxyBeanMethods = false)
class SlaInfraConfiguration {
    @Bean
    @ConditionalOnMissingBean(Clock::class)
    fun slaClock(): Clock = Clock.system(ZoneOffset.UTC)

    @Bean
    fun slaBusinessCalendar(
        properties: SlaProperties,
        rosterViewProvider: ObjectProvider<RosterViewApi>,
    ): BusinessCalendar {
        val resolver: (LocalDate) -> String? = { date ->
            rosterViewProvider
                .ifAvailable
                ?.dateType(kotlinx.datetime.LocalDate(date.year, date.monthValue, date.dayOfMonth))
                ?.name
        }
        return BusinessCalendar(ZoneOffset.UTC, properties.calendarSpec, resolver)
    }
}
