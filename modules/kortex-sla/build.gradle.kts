// SLA 域模块（以 businessKey 单据为锚的独立时钟域：策略/档位/时钟 arm-disarm/超时消费/结论词表——
//  收口裁定）：包基 dev.yidafu.kortex.sla。
// 无引擎、无实例、无任务面环境下可独立运行（端口缺位降级）；表单数据面（kortex-runtime）不夹带 SLA。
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
    // 契约统一在 kortex-api：本域控制器实现生成接口；跨域端口（SlaDocumentReadPort）收口手写契约包
    implementation(project(":kortex-api"))
    implementation(project(":kortex-common"))
    // D21：Exposed 仅运行时映射/查询 DSL（禁运行期 SchemaUtils）；starter 桥接 Spring @Transactional
    implementation(libs.exposed.spring.boot4.starter)
    implementation(libs.exposed.json)
    implementation(libs.exposed.java.time)
    implementation("org.springframework.boot:spring-boot-starter-webmvc")
    implementation("org.springframework.boot:spring-boot-starter-validation")
    implementation("org.jetbrains.kotlin:kotlin-reflect")

    testImplementation("org.jetbrains.kotlin:kotlin-test-junit5")
    testImplementation("org.junit.jupiter:junit-jupiter")
    // 单测框架迁移批（2026-12-08）：Kotest 以引擎身份接入 JUnit Platform（kotest-runner-junit6，
    // 对齐 boot BOM 供版 junit-platform 6.0.3）；JUnit Platform 与 Jupiter 引擎保留——@SpringBootTest 的
    // IT 仍按 Testcontainers 的 Jupiter 扩展装配（kotest-extensions-spring 与 spring 7 不同源，不可用），
    // Gradle test 任务本身也按 JUnit Platform 发现。断言统一 kotest-assertions-core。
    testImplementation(libs.kotest.runner.junit6)
    testImplementation(libs.kotest.assertions.core)
    testImplementation("org.springframework.boot:spring-boot-starter-test")
    // IT：Testcontainers 真 PG（podman 口径见环境坑；建表 = 执行迁移 SQL 真身）
    testImplementation("org.springframework.boot:spring-boot-testcontainers")
    testImplementation("org.springframework.boot:spring-boot-starter-jdbc")
    testImplementation("org.testcontainers:testcontainers-junit-jupiter")
    testImplementation("org.testcontainers:testcontainers-postgresql")
    testImplementation("org.postgresql:postgresql")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

// IT 建表直接执行 kortex-app 迁移 SQL 真身（V14 同源引用——零双源；workforce 批同款口径）
kotlin {
    sourceSets {
        getByName("test") {
            resources.srcDir(rootProject.file("kortex-app/src/main/resources/migrations"))
        }
    }
}

// 覆盖门禁（口径承 workforce/design 先例——domain/web 协议层与数据载体、纯常量声明对象不入单测口径，
// 行为面由纯 JVM 单测 + Testcontainers IT 实证）。
kover {
    useJacoco()

    reports {
        filters {
            excludes {
                packages(
                    "dev.yidafu.kortex.sla.policy.domain",
                    "dev.yidafu.kortex.sla.policy.web",
                    "dev.yidafu.kortex.sla.clock.domain",
                    "dev.yidafu.kortex.sla.clock.web",
                )
                classes(
                    // 纯常量声明（零手写逻辑；错误码行为面 = 服务/控制器抛点已全测）
                    "dev.yidafu.kortex.sla.policy.core.SlaErrorCodes",
                    // 数据载体（构造/序列化合成物——值域行为由消费面测试覆盖；workforce 批数据载体排除同款口径）
                    "dev.yidafu.kortex.sla.policy.core.SlaPolicyUpsertCommand",
                    "dev.yidafu.kortex.sla.policy.core.EscalationPolicyUpsertCommand",
                    "dev.yidafu.kortex.sla.core.SlaEvent",
                )
            }
        }

        verify {
            rule {
                bound {
                    coverageUnits = CoverageUnit.INSTRUCTION
                    aggregationForGroup = AggregationType.COVERED_PERCENTAGE
                    // C4 S0-S2 残差钉版（dispatch 98.77/intake 98.38 先例同款）：97 —— 残差四族（单线程
                    // 不可达/载体前置拒绝，非行为缺口）：① 服务层 insertOf UQ 兜底 catch 臂 ×2（先查与插入
                    // 并发间隙单线程不可达——rethrowKeyConflict/EscalationKeyConflict 纯函数双臂 +
                    // raw-SQL 23505 实证兜底）；② SlaSpecValidator.validatePause false 臂（SlaPauseSpec
                    // 载体 init require 构造期先拒——毒化载荷进不到服务层）；③ advanceWorking >3660 饱和 /
                    // 口径解析 micro 臂（Pure 测已证其功能本体）；④ rowOf/actorKey 归因 micro。
                    // 8b 批（2026-11-21 S3/S4/S6 + ⑤ 首响段）扩域复核：实测 97.43/89.83 达钉版——
                    // S3 频控/守卫/幂等面、S4 DOC+TASK 轮四件套、S6 TTO 时钟全链 IT 覆盖（SlaUrgeEscalationTaskIT
                    // 29 用例）；残差 = 50 页游标上限臂（需 1 万行级数据集）/ CAS 竞态败者臂（单线程不可达）/
                    // 幂等 complete-abandon 端口缺位臂（同 provider 不可变）。C9 首响族（arm/disarm/
                    // expectedResponseAt + SlaProjectionPort 投影面 + ⑤ 段）全测零残差，钉位不变
                    minValue = 97
                }
                bound {
                    coverageUnits = CoverageUnit.BRANCH
                    aggregationForGroup = AggregationType.COVERED_PERCENTAGE
                    minValue = 89
                }
            }
        }
    }
}

tasks.named("check") {
    dependsOn(tasks.koverVerify)
}
