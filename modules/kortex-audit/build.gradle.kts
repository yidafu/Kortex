// 审计域模块（审计日志三表只追加 + 数据视角双档 + 脱敏管道）：
// 包基 dev.yidafu.kortex.audit，core（record 写入管线 / query 查询面）+ domain + infra 分层。
// 切片 C2 范围 = A1（契约 audit.yaml + kx_op_log/kx_op_detail 双表首迁移——预分配 V5__audit.sql）
// + A2（AuditRecorderImpl 写入管线 + 掩码内建三规则 + 明细上限）；A3 查询面端点实现一期顺延。
// 依赖方向 audit → {kortex-api, kortex-common} 单向；kx_form_data_change 前置建表已在 V3（平台三表）。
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
    // 契约统一在 kortex-api：本域控制器实现 audit 生成接口（A3 落地）；AuditRolePort 缺省实现域内自持
    implementation(project(":kortex-api"))
    // AuditRecorder 契约面（api/audit/，含 NoOp 缺省）落 common——本域供给真实实现
    implementation(project(":kortex-common"))
    // D21：Exposed 仅运行时映射/查询 DSL（禁运行期 SchemaUtils）；starter 桥接 Spring @Transactional
    implementation(libs.exposed.spring.boot4.starter)
    implementation(libs.exposed.json)
    implementation(libs.exposed.java.time)
    implementation("org.springframework.boot:spring-boot-starter-webmvc")
    implementation("org.springframework.boot:spring-boot-starter-validation")
    implementation("org.jetbrains.kotlin:kotlin-reflect")
    // PGobject（jsonb 值过界）+ 测试侧 PGSimpleDataSource——驱动运行时由 app 供给
    implementation("org.postgresql:postgresql")

    testImplementation("org.jetbrains.kotlin:kotlin-test-junit5")
    // IT 同事务回滚联动的业务写替身 = kx_outbox_event 真表对象（C2 收编后权威在 message 域）——
    // test 依赖非域间编译期边；正式装配在 app 层
    testImplementation(project(":kortex-message"))
    testImplementation("org.junit.jupiter:junit-jupiter")
    // 单测框架迁移批（2026-12-09）：Kotest 以引擎身份接入 JUnit Platform（kotest-runner-junit6，
    // 对齐 boot BOM 供版 junit-platform 6.0.3）；JUnit Platform 与 Jupiter 引擎保留——@SpringBootTest 的
    // AuditRecorderIT 仍按 Testcontainers 的 Jupiter 扩展装配（kotest-extensions-spring 与 spring 7 不同源，
    // 不可用），Gradle test 任务本身也按 JUnit Platform 发现。断言统一 kotest-assertions-core。
    // kotlin-test-junit5 暂留 = AuditRecorderIT（@SpringBootTest 保留族）仍用 kotlin.test 断言。
    testImplementation(libs.kotest.runner.junit6)
    testImplementation(libs.kotest.assertions.core)
    testImplementation("org.springframework.boot:spring-boot-starter-test")
    testImplementation("org.springframework.boot:spring-boot-testcontainers")
    testImplementation("org.testcontainers:testcontainers-junit-jupiter")
    testImplementation("org.testcontainers:testcontainers-postgresql")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

// IT 建表直接执行 kortex-app 迁移 SQL 真身（V8 + 平台三表 V3 同源引用——零双源；runtime/design 批同款口径）
sourceSets {
    test {
        resources.srcDir(rootProject.file("kortex-app/src/main/resources/migrations"))
    }
}

// 单测覆盖硬门禁（承 kortex-flow / kortex-design 口径）：INSTRUCTION/BRANCH 双 100%（useJacoco 同度量基线）。
// 排除口径（design 先例同款）：
// 1. domain 包：Exposed Table/Row/Repository 数据层——由本模块 Testcontainers IT 实证（V3+V8 迁移真身
//    + Row POJO of(ResultRow) 读回断言），百分比门禁不统计；
// 2. 纯常量（AuditErrorCodes——码先行登记，消费点随 A3/A7+）与数据载体（record 模型族 / AuditMaskedValue /
//    AuditRecordResult——合成物 copy$default/equals 密集，行为面 = 管线/装配测试覆盖）；
// 3. 装配缺省面（DefaultAuditRoleAdapter + AuditRoleAdapterConfiguration——降级语义由装配测试断言，
//    缺省体为显式缺席声明，同 runtime RuntimePortDefaults 先例）。
// core/record 管线（掩码判定序/截断/上限/三表写）= 手写行为代码零豁免（fail-safe 防御臂经
// builtinRules 测试缝覆盖）。
kover {
    useJacoco()

    reports {
        filters {
            excludes {
                packages(
                    "dev.yidafu.kortex.audit.domain",
                )
                classes(
                    "dev.yidafu.kortex.audit.core.AuditErrorCodes",
                    "dev.yidafu.kortex.audit.core.record.AuditRecordEntry",
                    "dev.yidafu.kortex.audit.core.record.AuditScope",
                    "dev.yidafu.kortex.audit.core.record.OpDetail",
                    "dev.yidafu.kortex.audit.core.record.FormDataChange",
                    "dev.yidafu.kortex.audit.core.record.FormDataChangeTypes",
                    "dev.yidafu.kortex.audit.core.record.BuiltinMaskKeys",
                    "dev.yidafu.kortex.audit.core.record.AuditRecordResult",
                    "dev.yidafu.kortex.audit.core.record.AuditMaskedValue",
                    "dev.yidafu.kortex.audit.core.query.DefaultAuditRoleAdapter*",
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
