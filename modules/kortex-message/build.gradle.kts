// 消息通知域模块（平台事件栈底座——出箱 + 匹配 + 投递 + 渠道 + 通知中心）：
// 包基 dev.yidafu.kortex.message，outbox/rule/template/channel/delivery/notification 子域 + core + infra。
// 切片 C2 范围 = N1 发件箱底座（OutboxPublisher 契约 + KEvent 载体落 kortex-api message.api 手写包、
// kx_outbox_event Table 对象收编本域 outbox/domain〔建表 + 匹配状态机列 = V2 段——零新表 ALTER」、
// 入箱 MANDATORY + insertIgnore 幂等 + MessageScanScheduler 补偿退避 + afterCommit wakeUp）。
// N2 批（2026-11-17）= rule/template 子域 + channel 数据面：kx_msg_rule/kx_msg_template/kx_msg_channel
// （建表 + 种子 = kortex-app V10）、RuleService CRUD/发布锁版本/启停（version_no CAS）+ TemplateService
// 版本资产 + TemplateRenderer render/renderStrict（C-36 三级回退链）+ RouteKernel/RuleMatcher 决策内核
// （QuickJS 100ms fail-closed）+ RecipientResolver 六类（七分支）+ 活跃规则 TTL 缓存 + 种子 17+17 对账。
// N3 投递管道 / N4 管理端与留存 / N5 前端一期顺延。
// 依赖方向 message → {kortex-api, kortex-common, kortex-script} 单向；common 旧 outbox 包的物理迁移由集线批统一执行。
import kotlinx.kover.gradle.plugin.dsl.AggregationType
import kotlinx.kover.gradle.plugin.dsl.CoverageUnit

plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.spring)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.kover)
}

dependencies {
    implementation(platform(project(":kortex-bom")))
    implementation(platform(libs.spring.boot.dependencies))
    // 契约统一在 kortex-api：OutboxPublisher/KEvent/MessageEvents 常量落 message.api 手写契约包（本域实现）
    implementation(project(":kortex-api"))
    // DomainCache / KJson / ActorSnapshot 等平台横切；@Scheduled 配置面随 common SchedulingConfiguration
    implementation(project(":kortex-common"))
    // 表达式单栈（D2）：condition_script / EXPRESSION 接收人共用 kortex-script 求值底座
    // （N2 依赖 P3——端口表 ExpressionEvaluator 行；分派域同款直依）
    implementation(project(":kortex-script"))
    // D21：Exposed 仅运行时映射/查询 DSL（禁运行期 SchemaUtils）；starter 桥接 Spring @Transactional
    implementation(libs.exposed.spring.boot4.starter)
    implementation(libs.exposed.json)
    implementation(libs.exposed.java.time)
    implementation("org.springframework.boot:spring-boot-starter-webmvc")
    implementation("org.springframework.boot:spring-boot-starter-validation")
    implementation("org.jetbrains.kotlin:kotlin-reflect")
    // outbox 双 Gauge（堆积/FAILED——TTL 采样器；版本随 boot BOM platform 传递约束；exposition 面随治理批）
    implementation("io.micrometer:micrometer-core")
    // PGobject（jsonb 值过界）+ 测试侧 PGSimpleDataSource——驱动运行时由 app 供给
    implementation("org.postgresql:postgresql")

    testImplementation("org.jetbrains.kotlin:kotlin-test-junit5")
    testImplementation("org.junit.jupiter:junit-jupiter")
    // 单测框架迁移批（2026-12-08）：Kotest 以引擎身份接入 JUnit Platform（kotest-runner-junit6，
    // 对齐 boot BOM 供版 junit-platform 6.0.3）；JUnit Platform 与 Jupiter 引擎保留——四个
    // @SpringBootTest 的 N1–N4 IT 仍按 Jupiter 扩展装配（kotest-extensions-spring 与 spring 7
    // 不同源，不可用），Gradle test 任务本身也按 JUnit Platform 发现。断言统一 kotest-assertions-core；
    // kotlin-test-junit5 因上述未迁 IT 仍在用 kotlin.test 断言而保留。
    testImplementation(libs.kotest.runner.junit6)
    testImplementation(libs.kotest.assertions.core)
    testImplementation("org.springframework.boot:spring-boot-starter-test")
    testImplementation("org.springframework.boot:spring-boot-testcontainers")
    testImplementation("org.testcontainers:testcontainers-junit-jupiter")
    testImplementation("org.testcontainers:testcontainers-postgresql")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

// IT 建表直接执行 kortex-app 迁移 SQL 真身（出箱表随 V2、消息域随 V10 同源引用——零双源；runtime/design 批同款口径）
sourceSets {
    test {
        resources.srcDir(rootProject.file("kortex-app/src/main/resources/migrations"))
    }
}

// 覆盖门禁（目标双 100%——flow/script/design 同款；排除口径承 runtime/design 批注释）：
// domain 协议层（Table 对象 + Row 纯映射声明 + 仓——持久化接触点仅伴生 of(ResultRow)/DSL 组装，
// 行为面由 N1/N2/N3/N4 IT 真库断言承载：SKIP LOCKED 认领 / 子查询置回 / 退避序列 / 幂等 /
// Gauge 计数 / N2 规则模板 CRUD-CAS / 匹配矩阵 / 渲染回退链 / N3 认领-回写 CAS-死信 UPSERT /
// N4 审计-死信-留存批界）；core/infra（入箱 MANDATORY / afterCommit 唤醒 / 匹配编排 / 调度段序 /
// TTL 采样器 / N2 决策内核 RouteKernel-RuleMatcher / RecipientResolver 六类 / TemplateRenderer
// 三级回退 / RuleService CAS / 缓存 / N3 投递管线租约心跳-回写 CAS-退避死信 / 合并窗口 /
// InSiteChannelAdapter / N4 管理面五服务）全量覆盖；
// 数据载体（MessageRoutingEvent/Outcome/RoutedMessage 路由值对象 / MessageProperties 配置载体）
// 与 MessageClock（单行包装）按值对象同口径排除（行为面 = 消费方测试覆盖）。
kover {
    useJacoco()

    reports {
        filters {
            excludes {
                packages(
                    "dev.yidafu.kortex.message.outbox.domain",
                    "dev.yidafu.kortex.message.rule.domain",
                    "dev.yidafu.kortex.message.template.domain",
                    "dev.yidafu.kortex.message.channel.domain",
                    "dev.yidafu.kortex.message.delivery.domain",
                    "dev.yidafu.kortex.message.notification.domain",
                )
                classes(
                    "dev.yidafu.kortex.message.outbox.core.MessageClock",
                    "dev.yidafu.kortex.message.infra.MessageProperties",
                    "dev.yidafu.kortex.message.rule.core.MessageRoutingEvent",
                    "dev.yidafu.kortex.message.rule.core.MessageRoutingOutcome",
                    "dev.yidafu.kortex.message.rule.core.RoutedMessage",
                )
            }
        }

        verify {
            rule {
                bound {
                    coverageUnits = CoverageUnit.INSTRUCTION
                    aggregationForGroup = AggregationType.COVERED_PERCENTAGE
                    minValue = 100
                }
                bound {
                    coverageUnits = CoverageUnit.BRANCH
                    aggregationForGroup = AggregationType.COVERED_PERCENTAGE
                    minValue = 100
                }
            }
        }
    }
}

tasks.named("check") {
    dependsOn(tasks.koverVerify)
}
