// 分派域模块（分派调度全量重设计：六阶段管道 + 12 类原子分派器 + 规则资产 + geo/网格，分派域核心设计 §2）：
// 包基 dev.yidafu.kortex.dispatch，子域优先排布 pipeline/dispatcher/strategy/assignee/config/decision/geo。
// 端口化独立解析引擎：依赖方向 dispatch → {kortex-api, kortex-common} 单向，邻域端口实现一律装配层注入。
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
    // 契约统一在 kortex-api：本域控制器实现生成接口；消费/供给端口（workforce 五端口、
    // TaskAssignmentPort、WorkOrderDispatchPort 等）收口 kortex-api 手写契约包
    implementation(project(":kortex-api"))
    implementation(project(":kortex-common"))
    // 表达式单栈（D2）：规则条件脚本 / EXPRESSION 分派器 / 发布前置试算消费 kortex-script 求值底座
    implementation(project(":kortex-script"))
    // D21：Exposed 仅运行时映射/查询 DSL（禁运行期 SchemaUtils）；starter 桥接 Spring @Transactional
    implementation(libs.exposed.spring.boot4.starter)
    implementation(libs.exposed.json)
    implementation(libs.exposed.java.time)
    implementation("org.springframework.boot:spring-boot-starter-webmvc")
    // Bean Validation（生成接口的参数约束注解运行时生效需要 provider，装配在 app；此处编译期 API）
    implementation("org.springframework.boot:spring-boot-starter-validation")
    implementation("org.jetbrains.kotlin:kotlin-reflect")
    // geo 匹配基元：区域几何有效性校验修复 buffer(0) + PreparedGeometry 线性扫（D5 P1）
    implementation(libs.jts.core)

    testImplementation("org.springframework.boot:spring-boot-starter-test") {
        exclude(group = "com.fasterxml.jackson")
        exclude(group = "tools.jackson")
    }
    // IT：Testcontainers 真 PG（podman 口径见 AGENTS.md 环境坑；建表 = 执行迁移 SQL 真身）
    testImplementation("org.springframework.boot:spring-boot-testcontainers")
    // IT 走与生产同构的 ExposedAutoConfiguration 桥接（DataSource/TransactionTemplate 自动配置）
    testImplementation("org.springframework.boot:spring-boot-starter-jdbc") { exclude(group = "com.fasterxml.jackson") }
    testImplementation("org.jetbrains.kotlin:kotlin-test-junit5")
    testImplementation("org.junit.jupiter:junit-jupiter")
    testImplementation("org.testcontainers:testcontainers-junit-jupiter")
    testImplementation("org.testcontainers:testcontainers-postgresql")
    testImplementation("org.postgresql:postgresql")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

// 单测覆盖硬门禁（承 kortex-design A2 批口径；B-core 收口 = 技术债钉版，A4 kortex-runtime 同先例）。
// 排除口径（域内含持久化与协议层——同 kortex-design 先例）：
// 1. domain 包：Exposed Table/Row/Repository 数据层——由本模块 Testcontainers IT 实证（同 Table 对象
//    权威源），百分比门禁不统计；
// 2. web 包：控制器 = 生成接口薄协议适配（委托 core + mapper 映射），由 app 侧 IT/冒烟端到端实证；
// 3. 纯常量声明对象（零手写逻辑）。
// pipeline/dispatcher/assignee/config/core/decision/core/geo/core/geo/infra/core/infra = 手写行为代码零豁免。
//
// B-core 钉版（2026-11-12，INSTRUCTION 98.77 / BRANCH 91.69 / LINE 99.95——130 用例：61 纯函数 + 69 管道 IT）：
// 残差两类（逐臂核对后不可达/不可归因）：
// A. 内联标准库合成探针（minByOrNull/maxByOrNull/firstOrNull/runCatching 等内联体比较臂）——无源行
//    归因（LINE 仅 1 行未覆盖），黑盒注入不可触达（GeoJSON 解析扫射 14 形实测仅 -1 指令）；
// B. 结构性防御死臂（创建面校验保证不变量后运行期不可达）：ancestorChain 跨列表父守卫（42251 前置
//    拒绝跨列表父）、roundRobin 计数器键外值回落（pickAndIncrement 候选域内取最小恒成员）、
//    matchByAdminCode 空码复检（repo 层已滤空码）。
// 挂账：B-finish 批随内联热点重构（显式循环替换 minByOrNull 族）复评升 100/100。
kover {
    useJacoco()

    reports {
        filters {
            excludes {
                packages(
                    "dev.yidafu.kortex.dispatch.config.domain",
                    "dev.yidafu.kortex.dispatch.decision.domain",
                    "dev.yidafu.kortex.dispatch.geo.domain",
                    "dev.yidafu.kortex.dispatch.pipeline.domain",
                    "dev.yidafu.kortex.dispatch.config.web",
                    "dev.yidafu.kortex.dispatch.decision.web",
                    "dev.yidafu.kortex.dispatch.geo.web",
                    "dev.yidafu.kortex.dispatch.pipeline.web",
                )
                classes(
                    // 纯常量声明（零手写逻辑；错误码行为面 = 服务/控制器抛点已全测）
                    "dev.yidafu.kortex.dispatch.core.DispatchErrorCodes",
                )
            }
        }

        verify {
            rule {
                bound {
                    coverageUnits = CoverageUnit.INSTRUCTION
                    aggregationForGroup = AggregationType.COVERED_PERCENTAGE
                    minValue = 98
                }
                bound {
                    coverageUnits = CoverageUnit.BRANCH
                    aggregationForGroup = AggregationType.COVERED_PERCENTAGE
                    minValue = 91
                }
            }
        }
    }
}

// IT 建表直接执行 kortex-app 迁移 SQL 真身（V7__*.sql 同源引用——零双源；
// 生产通道 = app MigrationRunner，一致性由 app 侧 IT 同文件建表后全链走查）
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
