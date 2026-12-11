// 接入集成域模块（多源接入的凭证/验签/幂等/去重底座）：
// 包基 dev.yidafu.kortex.intake，core（credential/idempotency/ingest/dedup/pull）+ domain + infra + web。
// 切片 C2 范围 = I1（kx_intake_credential 表——预分配 V6__intake.sql + IntakeCredentialService 六操作
// + OpenApiAuthFilter 验签链 + CryptoBox 密文落库）+ I2（IdempotencyPort 收编：契约 kortex-api intake.api
// + IdempotencyPortImpl 本域实现）；I3 开放面/I4 推/I5 拉一期顺延。
// 依赖方向 intake → {kortex-api, kortex-common} 单向；common 旧 idempotency 包的物理迁移由集线批统一执行。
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
    // 契约统一在 kortex-api：本域控制器实现 intake 生成接口（凭证管理面）；IdempotencyPort 契约手写包 intake.api
    implementation(project(":kortex-api"))
    // CryptoBox（AES-GCM enc:v1:）+ ActorContext + ServletErrorEnvelopeWriter 信封线格式对齐——平台横切
    implementation(project(":kortex-common"))
    // D21：Exposed 仅运行时映射/查询 DSL（禁运行期 SchemaUtils）；starter 桥接 Spring @Transactional
    implementation(libs.exposed.spring.boot4.starter)
    implementation(libs.exposed.json)
    implementation(libs.exposed.java.time)
    implementation("org.springframework.boot:spring-boot-starter-webmvc")
    implementation("org.springframework.boot:spring-boot-starter-validation")
    // @Idempotent 切面（IdempotencyAspect @Aspect 织入；Boot 4 无 starter-aop——aspectjweaver 随
    // boot BOM 供版直采，spring-aop 经 spring-context 传递）
    implementation("org.aspectj:aspectjweaver")
    implementation("org.jetbrains.kotlin:kotlin-reflect")
    // PGobject（jsonb 值过界）+ 测试侧 PGSimpleDataSource——驱动运行时由 app 供给
    implementation("org.postgresql:postgresql")

    testImplementation("org.jetbrains.kotlin:kotlin-test-junit5")
    testImplementation("org.junit.jupiter:junit-jupiter")
    // 单测框架迁移批（2026-12-09）：Kotest 以引擎身份接入 JUnit Platform（kotest-runner-junit6，
    // 对齐 boot BOM 供版 junit-platform 6.0.3）；JUnit Platform 与 Jupiter 引擎保留——本模块 3 个
    // @SpringBootTest IT 仍按 Testcontainers 的 Jupiter 扩展装配（kotest-extensions-spring 按 spring 5.3.39
    // 编译，与本仓 spring 7 不同源，不可用）。断言统一 kotest-assertions-core，版本走 libs + kortex-bom。
    // kotlin-test-junit5 暂留 = 保留族 IT 仍用 kotlin.test 断言。
    testImplementation(libs.kotest.runner.junit6)
    testImplementation(libs.kotest.assertions.core)
    testImplementation("org.springframework.boot:spring-boot-starter-test")
    testImplementation("org.springframework.boot:spring-boot-testcontainers")
    testImplementation("org.testcontainers:testcontainers-junit-jupiter")
    testImplementation("org.testcontainers:testcontainers-postgresql")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

// IT 建表直接执行 kortex-app 迁移 SQL 真身（V9 + 平台幂等表 V3 同源引用——零双源；runtime/design 批同款口径）
sourceSets {
    test {
        resources.srcDir(rootProject.file("kortex-app/src/main/resources/migrations"))
    }
}

// 覆盖门禁（承 runtime/design/dispatch 先例口径）：
// 排除 = 1. domain 包（Exposed Table/Row/Repository 数据层——由本模块 Testcontainers IT 实证，
// 百分比门禁不统计）；2. web 包（控制器 = 生成接口薄协议适配 + mapper 投影，端到端由 IT/MockMvc 实证）；
// 3. 数据载体与纯常量（值域行为由消费面测试覆盖——A2/A3 批同款口径）。
// core/infra 手写行为代码零豁免。
kover {
    useJacoco()

    reports {
        filters {
            excludes {
                packages(
                    "dev.yidafu.kortex.intake.domain",
                    "dev.yidafu.kortex.intake.web",
                )
                classes(
                    // 数据载体（序列化合成物 equals/copy/toString——值域行为由消费面测试覆盖）
                    "dev.yidafu.kortex.intake.core.credential.IssueCredentialCommand",
                    "dev.yidafu.kortex.intake.core.credential.IssuedCredential",
                    "dev.yidafu.kortex.intake.infra.auth.OpenAuthHeaders",
                    "dev.yidafu.kortex.intake.infra.auth.OpenAuthRequest",
                    "dev.yidafu.kortex.intake.infra.auth.VerifiedCredential",
                    "dev.yidafu.kortex.intake.infra.auth.Verification\$*",
                    "dev.yidafu.kortex.intake.infra.auth.OpenApiAuthSettings",
                    "dev.yidafu.kortex.intake.core.idempotency.IdempotencyPortImpl\$*",
                )
            }
        }

        verify {
            rule {
                bound {
                    coverageUnits = CoverageUnit.INSTRUCTION
                    aggregationForGroup = AggregationType.COVERED_PERCENTAGE
                    // 2026-11-15 覆盖率棘轮：实测 98.38%，95 → 97（留 1.38pt 余量，不贴实测值钉）。
                    // 门槛只许升不许降；tools/check-kover-ratchet.mjs 在 pnpm gate 里守此基线。
                    minValue = 97
                }
                bound {
                    coverageUnits = CoverageUnit.BRANCH
                    aggregationForGroup = AggregationType.COVERED_PERCENTAGE
                    minValue = 90
                }
            }
        }
    }
}

tasks.named("check") {
    dependsOn(tasks.koverVerify)
}

// 覆盖实绩钉版（2026-11-13 C2：INSTRUCTION 98.38 / BRANCH 91.04——43 用例：26 IT + 17 单测）。
// 残差（逐臂核对后不可达/防御性死臂，未入排除清单）：
// A. 服务层回读防御臂——issue/requireTransition 落库后 `findById ?: throw` 的 null 支路
//    （同事务刚写入行不可能消失）；
// B. ServletErrorEnvelopeWriter message `?:` 平台空安全臂（KortexException 构造面非空保证，
//    Throwable.getMessage 平台类型不可证非空）；
// C. IdempotencyCleanupJob `deleted != null` 空值臂（deleteExpired 返回型非空 + REQUIRES_NEW 短事务）。
// 挂账：随 I3/I4 真并发与快照反序列化漂移用例补评升 100/100。

// IT 内存面：三条 IT 共享单一 Boot 上下文（RANDOM_PORT × Tomcat × Exposed 桥——TestContext 缓存
// 复用，见 src/test IntakeItSupport），根 1g 上限实测偏紧——本模块测试 JVM 上抬 3g
tasks.withType<Test>().configureEach {
    maxHeapSize = "3g"
}
