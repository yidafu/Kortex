package dev.yidafu.kortex.common.config

import io.kotest.core.spec.IsolationMode
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldNotBeNull
import org.springframework.context.annotation.Configuration
import org.springframework.scheduling.annotation.EnableScheduling

/*
 *  调度开关装配断言（2026-11-14 P3 收口批）：
 * @EnableScheduling 在场 = 幂等清理 Job 等平台 @Scheduled 生效承载（域内调度复用本开关）。
 */
class SchedulingConfigurationTest :
    FunSpec({
        isolationMode = IsolationMode.InstancePerTest

        test("调度开关——EnableScheduling 在场且为 Configuration 装配类") {
            SchedulingConfiguration::class.java.getAnnotation(EnableScheduling::class.java).shouldNotBeNull()
            SchedulingConfiguration::class.java.getAnnotation(Configuration::class.java).shouldNotBeNull()
        }
    })
