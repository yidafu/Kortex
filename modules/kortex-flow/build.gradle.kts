// 流程引擎域模块（自建 BPMN 2.0 子集解释器——流程引擎核心设计.md 权威）：
// 本切片 = core/kernel 纯 JVM 内核（§2.5.5 文件级落位：command/engine/eval/event 四包 + 端口），
// 持久化/调度器/解析器随 F2+ 批次落（内核经 ExecutionStore 端口对接，Exposed 实现不入本模块）。
// 纯 Kotlin + kotlinx：零 Spring/Exposed 依赖（内核组件全无状态，模块解耦裁定替换边界不变）。
import kotlinx.kover.gradle.plugin.dsl.AggregationType
import kotlinx.kover.gradle.plugin.dsl.CoverageUnit

plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.kover)
}

dependencies {
    implementation(platform(project(":kortex-bom")))
    // 平台底座复用：IdempotencyPort（I2 幂等键命令）、KEvent/OutboxPublisher（事件载荷）、
    // KortexException/ErrorCode（五位错误码信封语义）
    implementation(project(":kortex-common"))
    // 幂等/发件箱契约自 C2 收编起物理落 kortex-api 手写契约包（intake.api / message.api）
    implementation(project(":kortex-api"))
    implementation(libs.kotlinx.datetime)
    implementation(libs.kotlinx.serialization.json)

    testImplementation("org.jetbrains.kotlin:kotlin-test-junit5")
    testImplementation("org.junit.jupiter:junit-jupiter")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

// 单测覆盖硬门禁（2026-11-10 用户目标：单测 100% 覆盖含异常分支）——Kover 覆盖率工具
// 指令级 + 分支级双 100% 校验（koverVerify 挂 check 链，跳过门禁 = 未完成口径同 ktlint/detekt）。
// 引擎选型 = useJacoco()：与换代前 JaCoCo 0.8.13 门禁同一度量基线，INSTRUCTION/BRANCH 计数
// 语义逐位一致（Kover 自有引擎以行覆盖为主，指令计数语义不同）。
// 排除口径（reports 级过滤器，报告与校验同源）——仅两类，手写行为代码零豁免：
// 1. ir 包：IR 纯数据声明 + kotlinx.serialization 插件生成物密集（serializer/copy$default/componentN），
//    序列化行为由 IrRoundTrip 类测试独立覆盖；
// 2. 编译器合成物：$WhenMappings（enum when 查表）、$$serializer、$DefaultImpls（接口默认方法桥）、
//    copy$default（数据类默认参拷贝分发）——数据载体类含此合成物，一并排除：
//    FlowCommand$* 子类 / KernelDeps / CommandReceipt / TimeoutJobPayload / engine 行对象族 /
//    CancelSet / InstanceSnapshot / CrossOutcome / InstanceBinding / DockResult$DefaultImpls。
kover {
    useJacoco()

    reports {
        filters {
            excludes {
                packages("dev.yidafu.kortex.flow.core.definition.ir")
                classes(
                    "dev.yidafu.kortex.flow.core.kernel.command.FlowCommand\$*",
                    "dev.yidafu.kortex.flow.core.kernel.command.KernelDeps",
                    "dev.yidafu.kortex.flow.core.kernel.command.CommandReceipt",
                    "dev.yidafu.kortex.flow.core.kernel.TimeoutJobPayload",
                    "dev.yidafu.kortex.flow.core.kernel.engine.ExecutionRow",
                    "dev.yidafu.kortex.flow.core.kernel.engine.ActivityInstRow",
                    "dev.yidafu.kortex.flow.core.kernel.engine.TaskRow",
                    "dev.yidafu.kortex.flow.core.kernel.engine.JobRow",
                    "dev.yidafu.kortex.flow.core.kernel.engine.HiActivityRow",
                    "dev.yidafu.kortex.flow.core.kernel.engine.HiTaskRow",
                    "dev.yidafu.kortex.flow.core.kernel.engine.HiJobRow",
                    "dev.yidafu.kortex.flow.core.kernel.engine.TransitionLogRow",
                    "dev.yidafu.kortex.flow.core.kernel.engine.CancelSet",
                    "dev.yidafu.kortex.flow.core.kernel.engine.InstanceSnapshot",
                    "dev.yidafu.kortex.flow.core.kernel.engine.CrossOutcome",
                    "dev.yidafu.kortex.flow.core.kernel.engine.InstanceBinding",
                    "dev.yidafu.kortex.flow.core.kernel.engine.DockResult\$DefaultImpls",
                    // ProcessCompilerPort API 载体（2026-11-12 编译器模块批新增——同数据载体口径）
                    "dev.yidafu.kortex.flow.core.definition.CompileIssue",
                    "dev.yidafu.kortex.flow.core.definition.CompilerOptions",
                    "dev.yidafu.kortex.flow.core.definition.CompilationOutcome",
                    // 纯枚举声明零手写逻辑：synthetic clinit / values / valueOf 非行为面
                    "dev.yidafu.kortex.flow.core.definition.CompileIssueLevel",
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
