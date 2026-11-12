// BPMN 2.0 XML → IR 编译器（流程引擎核心设计 §2.4 两段式之独立编译期模块，FL9）：
// 仅发布路径装配（publish 路径经 kortex-flow 的 ProcessCompilerPort 接入，app 组装）；
// kortex-flow 内核零 parser 依赖（依赖审计双断言口径 §2.11）。
// 解析路线 = 自写 DOM 解析器（JDK javax.xml，零第三方 parser 依赖——待裁定②「converter 库 vs 自写」
// 按本实现落定自写档：T0 子集 11 元素自写成本低于引 flowable-bpmn-model 组合重验）；
// 解析安全基线 = DOCTYPE 禁收（disallow-doctype-decl）+ 外部实体禁用 + secure processing。
// 纯 Kotlin + kotlinx：零 Spring/Exposed 依赖。
import kotlinx.kover.gradle.plugin.dsl.AggregationType
import kotlinx.kover.gradle.plugin.dsl.CoverageUnit

plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.kover)
}

dependencies {
    implementation(platform(project(":kortex-bom")))
    // IR 类型（ProcessIr）+ V4 单点翻译器（UelTranslator）+ 编译端口 API——内核模块无反向依赖
    implementation(project(":kortex-flow"))
    implementation(libs.kotlinx.serialization.json)

    testImplementation("org.jetbrains.kotlin:kotlin-test-junit5")
    testImplementation("org.junit.jupiter:junit-jupiter")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

// 单测覆盖硬门禁（同 kortex-flow 口径：JaCoCo 引擎，INSTRUCTION/BRANCH 双 100%）。
// 排除口径（reports 级过滤器，报告与校验同源）——仅数据载体合成物，手写行为代码零豁免：
// ParsedProcess / ParsedNode / ParsedFlow / KortexNodeExt / UnknownElement / Emission 为纯数据类，
// copy$default / componentN / equals/hashCode/toString 等编译器合成物随类一并排除（kortex-flow 同款先例）。
kover {
    useJacoco()

    reports {
        filters {
            excludes {
                classes(
                    "dev.yidafu.kortex.flow.compiler.ParsedProcess",
                    "dev.yidafu.kortex.flow.compiler.ParsedNode",
                    "dev.yidafu.kortex.flow.compiler.ParsedFlow",
                    "dev.yidafu.kortex.flow.compiler.KortexNodeExt",
                    "dev.yidafu.kortex.flow.compiler.UnknownElement",
                    "dev.yidafu.kortex.flow.compiler.Emission",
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
