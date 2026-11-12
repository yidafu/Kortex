// 表达式栈平台模块（D2 单栈 QuickJS——表单域核心设计 §4.3-24 底座 + §4.13.2 E17 函数库缝）：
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

    testImplementation("org.jetbrains.kotlin:kotlin-test-junit5")
    testImplementation("org.junit.jupiter:junit-jupiter")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

// 单测覆盖硬门禁（kortex-flow 2026-11-10 口径 / kortex-design A2 批同款）：INSTRUCTION/BRANCH
// 双 100%（useJacoco 同度量基线）。排除口径仅一类：数据载体类合成物（HostResult 密封族
// copy$default/equals——值域行为由求值器转换面测试覆盖）。
kover {
    useJacoco()

    reports {
        filters {
            excludes {
                classes(
                    "dev.yidafu.kortex.script.HostResult\$*",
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
