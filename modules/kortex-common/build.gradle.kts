// 平台公共内核：统一 Json 单例 / API 信封与全局异常处理 / /api 路径前缀装配 /
// 审计列基接口 / Exposed Migrations 自建薄 runner。域内不建 common/ 杂物包（架构规则 5），
// 平台级横切收敛在此。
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
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.exposed.core)
    // 平台自有表（幂等/发件箱/审计壳）jsonb 列与 timestamptz 列载体 + JDBC DSL（幂等/发件箱仓储）
    implementation(libs.exposed.jdbc)
    implementation(libs.exposed.json)
    implementation(libs.exposed.java.time)
    // 幂等 begin/complete 独立短事务注解（@Transactional REQUIRES_NEW，SpringTransactionManager 桥接）
    implementation("org.springframework:spring-tx")
    implementation("org.springframework.boot:spring-boot-starter-webmvc")
    // Boot 4 模块化拆分：converter 定制通道（ServerHttpMessageConvertersCustomizer）独立模块
    implementation("org.springframework.boot:spring-boot-http-converter")
    implementation("org.springframework.boot:spring-boot-starter-validation")
    implementation("org.jetbrains.kotlin:kotlin-reflect")

    testImplementation("org.jetbrains.kotlin:kotlin-test-junit5")
    testImplementation("org.junit.jupiter:junit-jupiter")
    // 单测框架迁移批（2026-12-08）：Kotest 以引擎身份接入 JUnit Platform（kotest-runner-junit6），
    // JUnit 5 平台与 Jupiter 引擎保留——本模块 Testcontainers 真 PG 的 MigrationRunnerOrderIT 走
    // Jupiter 扩展；Gradle test 任务本身也按 JUnit Platform 发现。断言统一 kotest-assertions-core。
    testImplementation(libs.kotest.runner.junit6)
    testImplementation(libs.kotest.assertions.core)
    //  单元级用例化（2026-11-14 P3 收口批）：MockHttpServletRequest/Response
    // （filter 面）+ ApplicationContextRunner（@ConditionalOnMissingBean 缺省/顶替面）
    testImplementation("org.springframework:spring-test")
    testImplementation("org.springframework.boot:spring-boot-test")
    // ApplicationContextRunner 断言载体（AssertableApplicationContext 的 AssertProvider 超型需在 classpath）
    testImplementation("org.assertj:assertj-core")
    // IT：Testcontainers 真 PG（迁移执行序回归锚——挂账收口；
    // podman 口径承环境坑）
    testImplementation("org.testcontainers:testcontainers-junit-jupiter")
    testImplementation("org.testcontainers:testcontainers-postgresql")
    testImplementation("org.postgresql:postgresql")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

// 覆盖门禁（挂账③——2026-11-14 缺口收口批落位；口径承 kortex-sla/dispatch 先例：
// 纯常量与数据载体、域外承载面排除；行为面 = 纯 JVM 单测 + Testcontainers IT 实证）。
kover {
    useJacoco()

    reports {
        filters {
            excludes {
                packages(
                    // CryptoBox——底座语义用例承载 = kortex-intake IntakeAuthPureTest（
                    // sha256Hex 负字节行经 CryptoBoxPureTest 常驻锚——算法族双实现一致性）
                    "dev.yidafu.kortex.common.crypto",
                )
                classes(
                    // 传输胶水剩余臂（P3 收口批后回归排除口径——单元级五例已落覆盖主写路径，余臂 =
                    // app 传输面专有：canWrite Unit 门（ResponseEntity<Unit> 族选择路径）+ 信封透传
                    // walker 非 null 臂（错误信封 FieldIssue 形态）+ customizer Builder 消费臂——
                    // 承载 = kortex-app EnvelopeWireIT / DevSeedBootIT）
                    "dev.yidafu.kortex.common.web.EnvelopeKotlinSerializationHttpMessageConverter",
                    "dev.yidafu.kortex.common.web.KortexWebConfiguration",
                    // PG 执行面缺省值 lambda（default(...) 值函数仅 INSERT 执行时调用——各域 IT 承载）
                    "dev.yidafu.kortex.common.db.table.FormDataChangeTable",
                    // 健康探针端点类（纯函数面 HealthControllerKt 直测在测；端点 bean 面 = app 探针
                    // ScaffoldBootIT /api/health 全链承载）
                    "dev.yidafu.kortex.common.web.HealthController",
                    "dev.yidafu.kortex.common.web.HealthController*",
                    "dev.yidafu.kortex.common.web.HealthStatus",
                    "dev.yidafu.kortex.common.web.HealthStatus*",
                    // 数据载体与纯常量声明（kortex-sla SlaEvent/SlaErrorCodes 排除同款口径）
                    "dev.yidafu.kortex.common.api.ApiEnvelope",
                    "dev.yidafu.kortex.common.api.ApiEnvelope*",
                    "dev.yidafu.kortex.common.api.FieldIssue",
                    "dev.yidafu.kortex.common.api.FieldIssue*",
                    "dev.yidafu.kortex.common.api.ErrorCode",
                    "dev.yidafu.kortex.common.api.ErrorCodes",
                    "dev.yidafu.kortex.common.api.KortexException*",
                    // 登录态投影（2026-12-08 公司登录态接入批）：12 字段纯数据载体，合成成员
                    // （equals/hashCode/copy/componentN×12）无行为面——端口默认方法 require() 不在此列，
                    // 由 CurrentUserPortTest 两臂直测；消费面承载 = kortex-app assembly.auth 用例
                    "dev.yidafu.kortex.common.actor.LoginUser",
                )
            }
        }

        verify {
            rule {
                bound {
                    coverageUnits = CoverageUnit.INSTRUCTION
                    aggregationForGroup = AggregationType.COVERED_PERCENTAGE
                    // P3 收口批（2026-11-14 残余修复批——单元级全数落位后重实测钉版 95/85；
                    // 2026-11-15 复核：实测 95.66/86.05，BRANCH 余量仅 1.05pt 故不上调，原注「95/86」是笔误）：
                    // 行为面 = KJson 三开关与 carrier 往返 + GlobalExceptionHandler 七 handler 矩阵
                    // + MigrationRunner（数值序回归锚 IT 七例 / 版本号纯函数）+ 健康探针纯函数面
                    // + converter 写路径五例（运行时包装/信封透传 walker/Unit 臂/多态/媒体类型）
                    // + MVC 装配四例（前缀谓词/bean/filter 注册序/customizer 可构造）
                    // + actor 双 filter 生命周期矩阵（MockHttpServletRequest——最小载体五例 + 解析六臂）
                    // + SpiRegistry 七行 + AuditRecorder 端口壳三例 + AuditColumns 三例
                    // + SchedulingConfiguration 装配开关。残差 = 死防御臂/合成物：
                    // applyScript requireNotNull(filename)（Resource 解析器恒供名）、GEH message/默认值
                    // null 回落 micro 臂、run() 资源名异常臂、SpiRegistry check/replace 竞态 micro 臂、
                    // 数据载体合成成员（AuditEntry/ActorSnapshot equals-copy）——排除面三类随上注
                    minValue = 95
                }
                bound {
                    coverageUnits = CoverageUnit.BRANCH
                    aggregationForGroup = AggregationType.COVERED_PERCENTAGE
                    minValue = 85
                }
            }
        }
    }
}

tasks.named("check") {
    dependsOn(tasks.koverVerify)
}
