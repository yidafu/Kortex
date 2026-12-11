// 分派域模块（分派调度全量重设计：六阶段管道 + 12 类原子分派器 + 规则资产 + geo/网格）：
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
    // IT：Testcontainers 真 PG（podman 口径见环境坑；建表 = 执行迁移 SQL 真身）
    testImplementation("org.springframework.boot:spring-boot-testcontainers")
    // IT 走与生产同构的 ExposedAutoConfiguration 桥接（DataSource/TransactionTemplate 自动配置）
    testImplementation("org.springframework.boot:spring-boot-starter-jdbc") { exclude(group = "com.fasterxml.jackson") }
    // D2 写回真实化 IT：TaskAssignmentPort 生产适配器真身（kortex-flow 任务面所有方，
    // 测试域依赖先例 = kortex-audit→kortex-message / kortex-runtime→kortex-intake testImplementation）
    testImplementation(project(":kortex-flow"))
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

// 单测覆盖硬门禁（承 kortex-design A2 批口径；2026-11-14 强开批：B-core 钉版 98/91 上收双百）。
// 排除口径（域内含持久化与协议层——同 kortex-design 先例）：
// 1. domain 包：Exposed Table/Row/Repository 数据层——由本模块 Testcontainers IT 实证（同 Table 对象
//    权威源），百分比门禁不统计；
// 2. web 包：控制器 = 生成接口薄协议适配（委托 core + mapper 映射），由 app 侧 IT/冒烟端到端实证；
// 3. 纯常量声明对象（零手写逻辑）。
// pipeline/dispatcher/assignee/config/core/decision/core/geo/core/geo/infra/core/infra = 手写行为代码零豁免。
//
// 强开批（2026-11-14，双百落法）：
// A. 结构性死臂消除（重构 10 处）：RrCounter 取最小显式循环化〔minByOrNull 内联合成臂 + getValue
//    fail-fast 变体被 8 线程并发首轮实测打死 2 线程——并发缺行窗口（re-read 快照早于 ensureRow 提交）
//    回归「缺行视 0」仓层契约，稀疏表仓子类纯测试钉窗口〕/ Registrar 双重检查锁改幂等惰性单飞 /
//    OrgSuperiorResolver takeIf+orEmpty 链改显式空防 / MultiPerson RR 域外回落改 fail-fast first{} /
//    Capacity minOf 显式化 / RuleResolver 结构化树 runCatching 摘除（全函数无异常出口）/
//    AdminCodeGeoMatcher 仓层投影 AdminCodeRegion 非空码承载（core 层免空防）+ 坐标二次查库改同列表
//    内存取 / RegionMapping 投影区划码二次回落摘除（dualString 已含回落——永假冗余）/ parseGeometry
//    与 TargetExpander when-String 改表驱动（哈希合成臂不可覆盖）。
// B. 余臂补测（纯 JVM 四文件 + IT 五用例）：画像缺位/树内停用班组/非字符串投影/圆心别名三形态/
//    跨列表父与缺父脏数据守卫（raw SQL 漂移注入）/停用规则计数/沙箱变量与写回缺位/任务缺位纠偏重派/
//    发布校验 geo 双问题聚合/poolKey ORG·CREW·片区缺位/兜底降级不透传。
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

// IT 建表直接执行 kortex-app 迁移 SQL 真身（V7__*.sql 同源引用——零双源；
// 生产通道 = kortex-app Liquibase changelog，一致性由 app 侧 IT 同文件建表后全链走查）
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
