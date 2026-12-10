// 表达式栈平台模块（D2 单栈 QuickJS——底座 + E17 函数库缝）：
// 落位裁定（2026-11-12 A3 批）= 独立平台模块（非 kortex-common——common 只放横切内核，JNI 沙箱
// 按「common 膨胀时按面拆分」纪律独立成模块；消费方 kortex-design〔三键发布校验〕/ kortex-runtime
// 〔E6/E2 求值，A4〕/ 流程域 T1 全语法网关条件随 F2）。承原仓 kortex-platform 拆分先例。
import kotlinx.kover.gradle.plugin.dsl.AggregationType
import kotlinx.kover.gradle.plugin.dsl.CoverageUnit

plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kover)
}

dependencies {
    implementation(platform(project(":kortex-bom")))
    implementation(platform(libs.spring.boot.dependencies))
    // SpiRegistry（E17 宿主函数贡献方注册面）+ Kotlin↔Spring 装配最小面
    implementation(project(":kortex-common"))
    implementation(libs.quickjs.kt)
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.kotlinx.serialization.json)
    implementation("org.springframework:spring-context")

    testImplementation("org.junit.jupiter:junit-jupiter")
    // 单测框架迁移批（2026-12-08）：Kotest 以引擎身份接入 JUnit Platform（kotest-runner-junit6，
    // 对齐 boot BOM 供版 junit-platform 6.0.3）；JUnit Platform 与 Jupiter 引擎保留——Gradle test
    // 任务按 JUnit Platform 发现。断言统一 kotest-assertions-core；kotlin-test-junit5 随本模块
    // 测试面全量迁完退役（零 kotlin.test 残留）。
    testImplementation(libs.kotest.runner.junit6)
    testImplementation(libs.kotest.assertions.core)
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

// 单测覆盖硬门禁（kortex-flow 2026-11-10 口径 / kortex-design A2 批同款）：INSTRUCTION/BRANCH
// 双 100%（useJacoco 同度量基线）。零排除（2026-11-14 强开：HostResult 密封族 equals/copy/
// data object 合成面直测补齐，排除摘除——值域行为由求值器转换面测试 + 契约直测双覆盖）。
kover {
    useJacoco()

    reports {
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
