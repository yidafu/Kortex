package dev.yidafu.kortex.common.config

import kotlin.test.Test
import kotlin.test.assertNotNull
import org.springframework.context.annotation.Configuration
import org.springframework.scheduling.annotation.EnableScheduling

/*
 * §5.6 调度开关装配断言（2026-11-14 P3 收口批——测试用例-平台底座.md 提案行）：
 * @EnableScheduling 在场 = 幂等清理 Job 等平台 @Scheduled 生效承载（域内调度复用本开关）。
 */
class SchedulingConfigurationTest {
    @Test
    fun `调度开关——EnableScheduling 在场且为 Configuration 装配类`() {
        assertNotNull(SchedulingConfiguration::class.java.getAnnotation(EnableScheduling::class.java))
        assertNotNull(SchedulingConfiguration::class.java.getAnnotation(Configuration::class.java))
    }
}
