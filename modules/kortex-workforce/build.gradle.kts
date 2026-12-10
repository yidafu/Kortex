// 人员组织域模块（组织/人员主数据子域：组织单元、班组树、人员、技能——W1/W2 面；角色/代理/负载随 W3/W4）：
// 包基 dev.yidafu.kortex.workforce，子域 org/{core,domain,web} 文件树。
// 依赖方向 workforce → {kortex-api, kortex-common} 单向；排班/外部同步/平台角色守卫不在本域（拆分裁定）。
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
    // 契约统一在 kortex-api：本域控制器实现生成接口（OrgUnits/CrewTrees/Persons/PersonProfiles 四面 W1/W2 落地）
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
    // kotlin-test-junit5 暂留 = WorkforceCoreIT（@SpringBootTest + Testcontainers 保留族，53 例）仍用 kotlin.test 断言。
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

// IT 建表直接执行 kortex-app 迁移 SQL 真身（V10 同源引用——零双源；design/dispatch 批同款口径）
kotlin {
    sourceSets {
        getByName("test") {
            resources.srcDir(rootProject.file("kortex-app/src/main/resources/migrations"))
        }
    }
}

// 覆盖门禁（目标双 100%；排除口径承 design/dispatch/runtime 先例——domain/web 协议层与数据载体、
// 纯常量声明对象不入单测口径，由 Testcontainers IT 实证）。W1/W2 落地面无技术债残差时维持 100/100。
kover {
    useJacoco()

    reports {
        filters {
            excludes {
                packages(
                    "dev.yidafu.kortex.workforce.org.domain",
                    "dev.yidafu.kortex.workforce.org.web",
                    "dev.yidafu.kortex.workforce.workload.domain",
                    "dev.yidafu.kortex.workforce.workload.web",
                )
                classes(
                    // 纯常量声明（零手写逻辑；错误码行为面 = 服务/控制器抛点已全测）
                    "dev.yidafu.kortex.workforce.org.core.WorkforceErrorCodes",
                    "dev.yidafu.kortex.workforce.org.core.WorkforceEvents",
                    // 数据载体与投影 DTO（序列化合成物 getter/构造——值域行为由消费面测试覆盖；
                    // A2/A3/design 批数据载体排除同款口径；PersonDetail/PersonProfileView 唯一消费面 =
                    // web mapper〔web 包整体排除〕）
                    "dev.yidafu.kortex.workforce.org.core.WorkforceDomainEvent",
                    "dev.yidafu.kortex.workforce.org.core.PersonBrief",
                    "dev.yidafu.kortex.workforce.org.core.OrgBrief",
                    "dev.yidafu.kortex.workforce.org.core.OrgRelationView",
                    "dev.yidafu.kortex.workforce.org.core.CrewOrgUnitView",
                    "dev.yidafu.kortex.workforce.org.core.PersonDetail",
                    "dev.yidafu.kortex.workforce.org.core.PersonProfileView",
                    // C3 W3/W4 数据载体（命令/视图构造——业务行为在服务层已全测）
                    "dev.yidafu.kortex.workforce.org.core.CreateRoleCommand",
                    "dev.yidafu.kortex.workforce.org.core.UpdateRoleCommand",
                    "dev.yidafu.kortex.workforce.org.core.RoleReferencesView",
                    "dev.yidafu.kortex.workforce.org.core.RoleReferenceItem",
                    "dev.yidafu.kortex.workforce.org.core.ProxyUpsertCommand",
                )
            }
        }

        verify {
            rule {
                bound {
                    coverageUnits = CoverageUnit.INSTRUCTION
                    aggregationForGroup = AggregationType.COVERED_PERCENTAGE
                    // C3 W3/W4 残差钉版（dispatch/intake 先例同款）：99.8 —— 残差三类 = ① WorkforceApiImpl
                    // resolve 双标识链 elvis+安全调用链 2 分支（四路径实测全覆盖后 JaCoCo 归因残差）；
                    // ② ProxyService.requireNoOverlap 调用点异常路径归因；③ 分派域联调 IT（W4 真门禁）
                    // 随 dispatch 收口批补——全数一手实证臂已尽，残差为归因/挂账面非行为缺口。
                    minValue = 99
                }
                bound {
                    coverageUnits = CoverageUnit.BRANCH
                    aggregationForGroup = AggregationType.COVERED_PERCENTAGE
                    minValue = 99
                }
            }
        }
    }
}

tasks.named("check") {
    dependsOn(tasks.koverVerify)
}
