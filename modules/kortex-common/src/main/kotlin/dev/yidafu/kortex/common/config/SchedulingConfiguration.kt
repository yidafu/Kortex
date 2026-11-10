package dev.yidafu.kortex.common.config

import org.springframework.context.annotation.Configuration
import org.springframework.scheduling.annotation.EnableScheduling

/** 平台调度开关（幂等清理 Job 等平台级 @Scheduled 的启用点；域内调度随域落码复用本开关） */
@Configuration
@EnableScheduling
class SchedulingConfiguration
