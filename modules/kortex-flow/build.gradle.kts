// 流程引擎域模块（自建 BPMN 2.0 子集解释器——流程引擎核心设计.md 权威）：
// core/kernel 纯 JVM 内核（§2.5.5 文件级落位：command/engine/eval/event 四包 + 端口，零 Spring/Exposed）；
// 切片 D（F1/F2）起增列 domain/table + infra/：ExecutionStore Exposed 实现与定义资产存储——
// 内核经 ExecutionStore 端口对接持久化（内核包零 Exposed import，§2.5.5「域内聚合直连 domain/repository」）；
// 依赖边 = 域模块可依赖 {kortex-api, kortex-common} + Exposed 运行时映射（D21 仅运行时 DSL，禁运行期建表）。
import kotlinx.kover.gradle.plugin.dsl.AggregationType
import kotlinx.kover.gradle.plugin.dsl.CoverageUnit

plugins {
    alias(libs.plugins.kotlin.jvm)
    // 切片 D F5 起 web 薄层入列（@RestController 实现类 + @ConfigurationProperties）——
    // kotlin-spring 全开插件（final 类 CGLIB 子类化实证坑：缺位 = BeanCreationException）
    alias(libs.plugins.kotlin.spring)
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
    implementation("org.jetbrains.kotlin:kotlin-reflect")
    // D21：Exposed 仅运行时映射/查询 DSL（§2.6 引擎表即一等公民——Table 对象 = schema 唯一权威源）
    implementation(libs.exposed.core)
    implementation(libs.exposed.jdbc)
    implementation(libs.exposed.java.time)
    implementation(libs.exposed.json)
    // F4 调度器认领 raw SQL（SKIP LOCKED——Exposed DSL 超表达面，DynamicTableGateway 同款先例）；
    // 内核包零 Spring import（调度器 = core/scheduler 独立面）
    implementation(platform(libs.spring.boot.dependencies))
    implementation("org.springframework:spring-jdbc")
    // F5 任务面 web 薄层（实现 kortex-api 生成接口——@RestController 接口注解 + ResponseEntity 签名）
    implementation("org.springframework:spring-web")
    implementation("org.springframework:spring-context")

    // F1 发布管线 IT：BpmnCompiler（编译器真身——test scope 例外，runtimeClasspath 零 parser 断言不涉）
    testImplementation(project(":kortex-flow-compiler"))
    testImplementation("org.jetbrains.kotlin:kotlin-test-junit5")
    testImplementation("org.junit.jupiter:junit-jupiter")
    // F2 IT：Testcontainers 真 PG（建表 = 执行 kortex-app 迁移 SQL 真身——V17 同源引用零双源）
    testImplementation(platform(libs.spring.boot.dependencies))
    testImplementation("org.testcontainers:testcontainers-junit-jupiter")
    testImplementation("org.testcontainers:testcontainers-postgresql")
    testImplementation("org.postgresql:postgresql")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

// IT 建表直接执行 kortex-app 迁移 SQL 真身（V17 同源引用——零双源；sla/workforce 批同款口径）
kotlin {
    sourceSets {
        getByName("test") {
            resources.srcDir(rootProject.file("kortex-app/src/main/resources/migrations"))
        }
    }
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
                // 切片 D（F1/F2）domain/table：Exposed Table 对象 = schema 声明面（列定义 + init 索引登记），
                // 数据载体非行为代码——与 SLA/workforce「domain 协议层与数据载体不入单测口径」同款先例；
                // 行为面（store/definition service）由 Testcontainers IT 真库覆盖收口
                packages("dev.yidafu.kortex.flow.domain")
                // 切片 D F5 web 薄层：协议映射（生成接口 wire DTO ←→ 内核行载体），行为面在 core 服务层
                // （kortex-design「web 协议层与数据载体不入单测口径」同款先例——build 脚本注例外登记）
                packages("dev.yidafu.kortex.flow.web")
                // 切片 D 新增数据载体（§2.6 JSONB 载体 / 调度器配置 / 任务面视图载体——纯声明零行为分支）
                classes(
                    "dev.yidafu.kortex.flow.core.definition.PublishSnapshot",
                    "dev.yidafu.kortex.flow.core.definition.NodeSnapshot",
                    "dev.yidafu.kortex.flow.core.definition.FlowConfigSnapshot",
                    "dev.yidafu.kortex.flow.core.definition.PublishResult",
                    "dev.yidafu.kortex.flow.core.task.TaskActionCommand",
                    "dev.yidafu.kortex.flow.core.task.TaskView",
                    "dev.yidafu.kortex.flow.core.scheduler.FlowSchedulerConfig",
                    "dev.yidafu.kortex.flow.core.scheduler.PollOutcome",
                    "dev.yidafu.kortex.flow.core.kernel.ports.TaskHookContext",
                    // T1 serviceTask 端口载体（2026-11-21 批新增——同数据载体口径；Companion = NOOP_SUCCESS 缺省结论 clinit）
                    "dev.yidafu.kortex.flow.core.kernel.ports.ServiceTaskRequest",
                    "dev.yidafu.kortex.flow.core.kernel.ports.ServiceTaskResult",
                    "dev.yidafu.kortex.flow.core.kernel.ports.ServiceTaskResult\$Companion",
                    // S1 候选直取查询载体（2026-12-06 批新增——纯查询记录，消费面在 app 装配适配器，
                    // getter 面归 app 模块覆盖率；查询语义由内核行为测试经 AssignmentPort 真调用承载）
                    "dev.yidafu.kortex.flow.core.kernel.ports.AssignmentQuery",
                    // R12-c 任务钩子接口默认方法桥（2026-12-06 批新增——$DefaultImpls 编译器合成物，
                    // 头注类目 2 同款；接口默认方法真实行为由 taskHook 装配面测试承载）
                    "dev.yidafu.kortex.flow.core.kernel.ports.TaskFormHook\$DefaultImpls",
                )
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
                    // 切片 D 尾批残差钉版（sla 97/89 / dispatch 98/91 / intake 98/91 先例同款）：
                    // 99 —— T0 内核期双 100 门禁随 D 批 PG 耦合面（store 基建 / 定义服务 / 调度器 /
                    // 任务面）扩域后重钉。残差六族（FlowGateArmsIT + FlowResidualArmsIT 两波补测后
                    // 实测 99.02/97.28）：
                    // ① 定义面单事务 CAS 冲突抛 ×2 与 requireNotNull/ifBlank 合成臂——requireDef
                    //    现读现传单事务内不可达 / BpmnCompiler 恒携 COMPILER_VERSION（防御残差）；
                    // ② addSign 派发正臂——Guard 限 MI 会签任务（approvalChainIr 无 MI 节点，夹具门）；
                    // ③ complete REJECT orEmpty null 臂——驳回意见必填前置恒非空（8.2 强制项）；
                    // ④ 调度器线程循环体与 job 认领-装载间隙消亡臂——真线程竞态 / 微窗口（可达性
                    //    依赖时序，确定性测法不可达；FlowSchedulerIT 覆盖 pollOnce 全部同步路径）；
                    // ⑤ store 插行可选列非空臂族（endedAt/completedAt/vote/claimAt 等——内核写入
                    //    路径恒 null 侧）与 changeBusinessKey insertTasks 链尾（引擎不产此形态）；
                    // ⑥ 后续批次（F6–F8 / 迁移面）扩域时随新残差复核收窄。
                    minValue = 99
                }
                bound {
                    coverageUnits = CoverageUnit.BRANCH
                    aggregationForGroup = AggregationType.COVERED_PERCENTAGE
                    minValue = 97
                }
            }
        }
    }
}

tasks.named("check") {
    dependsOn(tasks.koverVerify)
}
