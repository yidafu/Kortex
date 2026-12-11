// 表单设计域模块（M03 表单子系统 + M04 表结构治理 + M05 节点表单绑定的落位）：
// 域内分层 core/domain/infra/web 四层镜像（架构规则 5），双子域包基（R6 切子域优先）：
//   dev.yidafu.kortex.design.modeling.form  —— 表单子域（随 P2/A2 落码）
//   dev.yidafu.kortex.design.modeling.table ——表结构子域（2026-11-12 P6.2 全栈提前批落码）
//   + 顶级子域 dict / wotype（随元数据批次落码）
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
    // 契约统一在 kortex-api：本域控制器实现生成接口（架构规则 1）
    implementation(project(":kortex-api"))
    implementation(project(":kortex-common"))
    // 表达式单栈（D2）：发布校验 #9 三键编译 + 零值试算消费 kortex-script 求值底座（A3 批接线）
    implementation(project(":kortex-script"))
    // D21：Exposed 仅运行时映射/查询 DSL（禁运行期 SchemaUtils）；starter 桥接 Spring @Transactional
    implementation(libs.exposed.spring.boot4.starter)
    implementation(libs.exposed.json)
    implementation(libs.exposed.java.time)
    implementation("org.springframework.boot:spring-boot-starter-webmvc")
    // Bean Validation（生成接口的参数约束注解运行时生效需要 provider，装配在 app；此处编译期 API）
    implementation("org.springframework.boot:spring-boot-starter-validation")
    implementation("org.jetbrains.kotlin:kotlin-reflect")

    testImplementation("org.springframework.boot:spring-boot-starter-test") {
        exclude(group = "com.fasterxml.jackson")
        exclude(group = "tools.jackson")
    }
    // IT：Testcontainers 真 PG（podman 口径见环境坑；建表走 Table 对象同源 SchemaUtils，
    // 生产通道 = kortex-app Liquibase changelog 应用迁移 SQL——两路同源于 Table 对象权威，非双源）
    testImplementation("org.springframework.boot:spring-boot-testcontainers")
    // IT 走与生产同构的 ExposedAutoConfiguration 桥接（DataSource/TransactionTemplate 自动配置）
    testImplementation("org.springframework.boot:spring-boot-starter-jdbc") { exclude(group = "com.fasterxml.jackson") }
    testImplementation("org.jetbrains.kotlin:kotlin-test-junit5")
    testImplementation("org.junit.jupiter:junit-jupiter")
    // 单测框架迁移批（2026-12-08）：Kotest 以引擎身份接入 JUnit Platform（kotest-runner-junit6，
    // 对齐 boot BOM 供版 junit-platform 6.0.3）；JUnit Platform 与 Jupiter 引擎保留——@SpringBootTest 的
    // IT 仍按 Testcontainers 的 Jupiter 扩展装配（kotest-extensions-spring 与 spring 7 不同源，不可用），
    // Gradle test 任务本身也按 JUnit Platform 发现。断言统一 kotest-assertions-core。
    testImplementation(libs.kotest.runner.junit6)
    testImplementation(libs.kotest.assertions.core)
    testImplementation("org.testcontainers:testcontainers-junit-jupiter")
    testImplementation("org.testcontainers:testcontainers-postgresql")
    testImplementation("org.postgresql:postgresql")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

// 单测覆盖硬门禁（承 kortex-flow 2026-11-10 口径）：INSTRUCTION/BRANCH 双 100%（useJacoco 同度量基线）。
// 排除口径（比 flow 先例收窄——本域含持久化与协议层）：
// 1. domain 包：Exposed Table/Row/Repository 数据层——由本模块 Testcontainers IT 实证（同 Table 对象
//    权威源），百分比门禁不统计（IT 亦计入 Kover，但门禁口径以单测可控行为面为准）；
// 2. web 包：控制器 = 生成接口薄协议适配（委托 core + mapper 映射），由 app 侧 IT/冒烟端到端实证；
// 3. 编译器合成物（$WhenMappings/$$serializer/$DefaultImpls/copy$default）——零手写行为。
// core/infra（diff 引擎/白名单/状态机/DDL 渲染/相容矩阵/seed）= 手写行为代码零豁免。
kover {
    useJacoco()

    reports {
        filters {
            excludes {
                packages(
                    "dev.yidafu.kortex.design.modeling.table.domain",
                    "dev.yidafu.kortex.design.modeling.form.domain",
                    "dev.yidafu.kortex.design.modeling.table.web",
                    "dev.yidafu.kortex.design.modeling.form.web",
                    "dev.yidafu.kortex.design.wotype.domain",
                    // C1 收口（2026-11-13）：domain/web 协议层同口径排除（DictWoTypeIT 承载实证）
                    "dev.yidafu.kortex.design.dict.domain",
                    "dev.yidafu.kortex.design.dict.web",
                    "dev.yidafu.kortex.design.wotype.web",
                )
                // 纯常量声明（零手写逻辑）与数据载体类（合成物密集：copy$default/equals——flow 先例同口径；
                // 行为面 = 服务/diff/渲染/校验/读回已全测）
                classes(
                    "dev.yidafu.kortex.design.modeling.table.core.TableErrorCodes",
                    "dev.yidafu.kortex.design.modeling.table.core.LiveColumn",
                    "dev.yidafu.kortex.design.modeling.table.core.LiveIndex",
                    "dev.yidafu.kortex.design.modeling.table.core.LiveStructure",
                    "dev.yidafu.kortex.design.modeling.table.core.SchemaPlanService\$PlanDetail",
                    "dev.yidafu.kortex.design.modeling.table.core.TableModelService\$*",
                    // CurrentSchemaReader：JDBC 资源管理 use-lambda 的 JaCoCo 仪器分支为结构噪音
                    // （close/finally 半分支不可造）；行为面 = 全链 IT 真库读回实证 + parseType 全枚举单测
                    "dev.yidafu.kortex.design.modeling.table.infra.introspect.CurrentSchemaReader",
                    // A2 批同口径：form 子域纯常量与 @Serializable 载体（SnapshotField/FormSnapshot/
                    // SnapshotPayload/BindingEntry/FieldSaveCmd/FieldFingerprint/BuiltinWidgetSeed）
                    // + 值对象嵌套类（CreateCmd/MetaUpdateCmd/VersionSummary/事件载荷——合成
                    // getter/copy$default 密集，行为面 = 服务/装配/词表已全测）
                    "dev.yidafu.kortex.design.modeling.form.core.FormErrorCodes",
                    // C1：dict/wotype 纯常量错误码对象（A2 同口径）
                    "dev.yidafu.kortex.design.dict.core.DictErrorCodes",
                    "dev.yidafu.kortex.design.wotype.core.WoTypeErrorCodes",
                    // C1：聚合面数据载体（消费方 web 层排除——getter 面由 DictWoTypeIT 断言承载，
                    // 合成 getter/copy 密集同 A2 快照族口径）
                    "dev.yidafu.kortex.design.wotype.core.WoTypeNodeDto",
                    "dev.yidafu.kortex.design.wotype.core.WoTypeNodeDto\$*",
                    "dev.yidafu.kortex.design.wotype.core.WoTypeBoundFormDto",
                    "dev.yidafu.kortex.design.dict.core.DictItemNodeDto",
                    "dev.yidafu.kortex.design.dict.core.DictItemNodeDto\$*",
                    "dev.yidafu.kortex.design.modeling.form.core.snapshot.SnapshotField",
                    "dev.yidafu.kortex.design.modeling.form.core.snapshot.FormSnapshot",
                    "dev.yidafu.kortex.design.modeling.form.core.snapshot.SnapshotPayload",
                    "dev.yidafu.kortex.design.modeling.form.core.snapshot.BindingEntry",
                    "dev.yidafu.kortex.design.modeling.form.core.snapshot.BindingEntry\$*",
                    // C7 P6.3：R13 块目录快照成员（同上口径——@Serializable 载体 + copy/serializer 合成物）
                    "dev.yidafu.kortex.design.modeling.form.core.snapshot.SnapshotBlock",
                    "dev.yidafu.kortex.design.modeling.form.core.snapshot.SnapshotBlock\$*",
                    "dev.yidafu.kortex.design.modeling.form.core.snapshot.SnapshotPayload\$*",
                    "dev.yidafu.kortex.design.modeling.form.core.spec.FieldSaveCmd",
                    "dev.yidafu.kortex.design.modeling.form.core.spec.FieldKeySpecs\$FieldFingerprint",
                    "dev.yidafu.kortex.design.modeling.form.infra.seed.BuiltinWidgetSeed",
                    "dev.yidafu.kortex.design.modeling.form.core.FormDefService\$*",
                    "dev.yidafu.kortex.design.modeling.form.core.FormPublishService\$*",
                    "dev.yidafu.kortex.design.modeling.form.core.FormVersionQueryService\$*",
                    "dev.yidafu.kortex.design.modeling.form.core.binding.FieldBindingService\$*",
                    "dev.yidafu.kortex.design.modeling.form.core.event.FormDomainEvent\$*",
                    // R15-1：流程表单聚合读数据载体（同上口径——纯投影载体 copy/serializer 合成物密集，
                    // 行为面 = FlowFormReadService.readinessOf/statusOf/mainCountOf 纯函数全测 + IT 真库
                    // 聚合走查；Companion 纯函数不排除、入双百门禁）
                    "dev.yidafu.kortex.design.modeling.form.core.flowform.FlowFormAggregate",
                    "dev.yidafu.kortex.design.modeling.form.core.flowform.FlowFormAggregate\$*",
                    "dev.yidafu.kortex.design.modeling.form.core.flowform.GroupEntryProjection",
                    "dev.yidafu.kortex.design.modeling.form.core.flowform.GroupEntryProjection\$*",
                    "dev.yidafu.kortex.design.modeling.form.core.flowform.ReadinessStep",
                    "dev.yidafu.kortex.design.modeling.form.core.flowform.ReadinessStep\$*",
                    // R15-2：表组/块生成数据载体（同上口径——纯数据 + copy/serializer 合成物；
                    // 行为面 = BlockPlanner 纯函数全测 + TableGroupService 单测 + IT 真库走查）
                    "dev.yidafu.kortex.design.modeling.form.core.snapshot.SnapshotTableGroupEntry",
                    "dev.yidafu.kortex.design.modeling.form.core.snapshot.SnapshotTableGroupEntry\$*",
                    "dev.yidafu.kortex.design.modeling.form.core.flowform.PlannedField",
                    "dev.yidafu.kortex.design.modeling.form.core.flowform.PlannedField\$*",
                    "dev.yidafu.kortex.design.modeling.form.core.flowform.PlannedBinding",
                    "dev.yidafu.kortex.design.modeling.form.core.flowform.PlannedBinding\$*",
                    "dev.yidafu.kortex.design.modeling.form.core.flowform.BlockGenerationPlan",
                    "dev.yidafu.kortex.design.modeling.form.core.flowform.BlockGenerationPlan\$*",
                    "dev.yidafu.kortex.design.modeling.form.core.flowform.BlockPlanInput",
                    "dev.yidafu.kortex.design.modeling.form.core.flowform.BlockPlanInput\$*",
                    "dev.yidafu.kortex.design.modeling.form.core.flowform.PlatformFieldDef",
                    "dev.yidafu.kortex.design.modeling.form.core.flowform.PlatformFieldDef\$*",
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

// IT 建表直接执行 kortex-app 迁移 SQL 真身（V1__*.sql 同源引用——零双源；
// 生产通道 = kortex-app Liquibase changelog（migrations/db.changelog-master.yaml 逐条登记），
// 一致性由 app 侧 IT 同文件建表后全链走查；本模块只取 SQL 文件裸执行，不引 Liquibase）
kotlin {
    sourceSets {
        getByName("test") {
            resources.srcDir(rootProject.file("kortex-app/src/main/resources/migrations"))
        }
    }
}

tasks.named("check") {
    dependsOn(tasks.koverVerify)
}
