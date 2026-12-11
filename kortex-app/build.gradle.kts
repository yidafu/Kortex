// 装配模块（承原仓 kortex-app 口径）：Spring Boot 启动类、平台迁移脚本、契约测试聚合；
// 全平台唯一可执行产物，app 只做装配不做业务（D9 多模块单体）
plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.spring)
    alias(libs.plugins.spring.boot)
}

// JSON 统一 kotlinx.serialization（2026-11-05 裁定）：Jackson 全家从本模块全配置面排除——
// starter-jackson / spring-boot-jackson 模块本身 + com.fasterxml/tools.jackson 依赖组；
// converter 面只剩自研信封 kotlinx converter（actuator 残余依赖为落地验证点，
// 启动/IT 实证——本轮验证通过即"能彻底移除"）
configurations.all {
    exclude(group = "com.fasterxml.jackson")
    exclude(group = "tools.jackson")
    exclude(module = "spring-boot-starter-jackson")
    exclude(module = "spring-boot-jackson")
}

dependencies {
    implementation(platform(project(":kortex-bom")))
    implementation(platform(libs.spring.boot.dependencies))
    // Nacos 服务注册与配置获取（2026-12-07 批）：Spring Cloud + Spring Cloud Alibaba BOM 供版，
    // 两个 starter 只入装配根（kortex-app）——服务发现/配置属**部署形态**，域模块与 uwoc-* 不感知。
    // Jackson 边界：nacos-client 硬依赖 com.fasterxml.jackson.core（上方 configurations.all 排除的是
    // group 精确匹配 "com.fasterxml.jackson"，匹配不到 ".core"，故随传递依赖自然进入）；
    // 守住的边界是 Boot 的 Jackson MVC 模块（starter-jackson / spring-boot-jackson 仍排除）
    // → converter 面继续 kotlinx-only，该不变量由 app 级线格式测（EnvelopeWireIT/RestResultWireIT）钉住。
    //
    // 2026-12-08 裁定：**base-service 接入与公司登录态代码不在装配根**——OpenFeign/LoadBalancer、
    // 两个 hzwaterit 公司 jar 及其补齐面（hutool / bcprov / jackson datatype×3 / commons-lang3）
    // 全部迁往 uwoc-intranet（包根 com.hzwaterit.uwoc.intranet）。装配根因此零公司代码：
    // 边界由 arch/CompanyDependencyBoundaryTest 机器钉住（含「Kortex 不 import UWOC」方向守卫）。
    implementation(platform(libs.spring.cloud.dependencies))
    implementation(platform(libs.spring.cloud.alibaba.dependencies))
    implementation(libs.nacos.discovery.starter)
    implementation(libs.nacos.config.starter)

    // 全模块汇入：域实现经 kortex-api 互调（架构规则 5），app 只装配
    implementation(project(":kortex-api"))
    implementation(project(":kortex-common"))
    implementation(project(":kortex-design"))
    implementation(project(":kortex-script"))
    implementation(project(":kortex-runtime"))
    // 切片 C2 平台底座三域装配（2026-11-13）：审计写入管线 / 接入凭证验签与幂等底座 / 消息出箱——
    // OutboxPublisher/IdempotencyPort 实现供给自本批起由装配层绑定（common 暂收面已收编迁出）
    implementation(project(":kortex-audit"))
    implementation(project(":kortex-intake"))
    implementation(project(":kortex-message"))
    implementation(project(":kortex-workforce"))
    // 切片 C4 SLA 域装配（2026-11-13）：SlaDocumentClockPort 真实现经 RuntimePortDefaults
    // @ConditionalOnMissingBean 让位替换 no-op stub；V8 SLA 三表入迁移链
    implementation(project(":kortex-sla"))
    // 切片 C9 dispatch 装配换真（R11-c 收尾）：WorkOrderDispatchAdapter 扫描生效替换 stub 落池
    // （RuntimePortDefaults @ConditionalOnMissingBean 让位——kortex-runtime 依赖 dispatch.api 已入，
    //  app 汇入本模块即适配器 bean 供给）
    implementation(project(":kortex-dispatch"))
    // 切片 D 流程域装配（F1+F2+R11-f 审批桥）：内核 + 编译器经 app 组装（域间零编译依赖，
    // ProcessCompilerPort 实现模块 kortex-flow-compiler 仅发布路径入 classpath——内核零 parser 依赖）
    implementation(project(":kortex-flow"))
    implementation(project(":kortex-flow-compiler"))
    // D21：Exposed 仅运行时映射/查询 DSL；starter 桥接 Spring @Transactional
    implementation(libs.exposed.spring.boot4.starter)
    implementation(libs.exposed.json)
    implementation(libs.exposed.java.time)
    // 表变迁唯一执行器 = Liquibase（2026-12-11 裁定，取代 Exposed Migrations + 自建薄 runner）：
    // 只入装配根（迁移链 migrations/ + changelog 是装配根资产，域模块零 Liquibase 依赖）。
    // 版本随 boot BOM（4.1.2 → liquibase-core 5.0.4）；starter 带出 spring-boot-liquibase 自动配置
    // + jdbc 面。liquibase-core 依赖面实测零 Jackson（pom 取证：snakeyaml / commons-* / opencsv /
    // jaxb-api），与本模块 Jackson 全排除不冲突；changelog 用 YAML ⇒ 不触发 JAXB 与 XSD 离线校验面。
    implementation("org.springframework.boot:spring-boot-starter-liquibase")
    implementation("org.springframework.boot:spring-boot-starter-webmvc") {
        // JSON 统一 kotlinx.serialization（2026-11-05 裁定）：Jackson 从 starter 链排除，
        // converter 面只剩 KotlinSerializationJsonHttpMessageConverter（Boot 4.1 检测 Json bean 自动装配）。
        // actuator 对 jackson 的残余依赖是否彻底移除为落地验证点——构建/启动期依赖树实证
        exclude(group = "com.fasterxml.jackson")
        exclude(group = "tools.jackson")
    }
    implementation("org.springframework.boot:spring-boot-starter-validation") {
        exclude(group = "com.fasterxml.jackson")
        exclude(group = "tools.jackson")
    }
    // actuator 暂缓引入（2026-11-05 空脚手架落地实证）：health 端点响应模型非 @Serializable，
    // Jackson 全排除后无 converter 可写 → 500；观测面落码时自研 /api/health 或重估最小 Jackson 面
    implementation("org.jetbrains.kotlin:kotlin-reflect")
    runtimeOnly("org.postgresql:postgresql")

    testImplementation("org.springframework.boot:spring-boot-starter-webmvc-test") {
        exclude(group = "com.fasterxml.jackson")
        exclude(group = "tools.jackson")
    }
    testImplementation("org.springframework.boot:spring-boot-testcontainers")
    testImplementation("org.jetbrains.kotlin:kotlin-test-junit5")
    // 单测框架迁移批（2026-12-08）：Kotest 以引擎身份接入 JUnit Platform（kotest-runner-junit6，
    // 对齐 boot BOM 供版 junit-platform 6.0.3）；JUnit Platform 与 Jupiter 引擎保留——Testcontainers
    // 的 Jupiter 扩展与 Gradle test 任务都按 JUnit Platform 发现。断言统一 kotest-assertions-core。
    // 本模块保留 kotlin-test-junit5：8 个 @SpringBootTest 的 *IT.kt 与两个 Spring 装配面单测仍写 JUnit。
    testImplementation(libs.kotest.runner.junit6)
    testImplementation(libs.kotest.assertions.core)
    // 后端架构守卫（ArchUnit JVM）：生产主源码单文件行数预算门禁——arch/SourceFileLineBudgetTest
    // 消费，随 test 进 check 链；例外走测试内棘轮清单逐条写拆分理由
    testImplementation(libs.archunit)
    testImplementation("org.testcontainers:testcontainers-junit-jupiter")
    testImplementation("org.testcontainers:testcontainers-postgresql")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.test {
    // 迁移通道显式开启（默认 true，测试同生产口径——schema 真实经 Liquibase 迁移建立）
    systemProperty("spring.liquibase.enabled", "true")
    // 行数门禁源码根锚点：arch/SourceFileLineBudgetTest 以此定位手写主源码树
    systemProperty("kortex.repo.root", rootDir.absolutePath)
}

// 单 JAR 打包（tools/package.sh，2026-11-26）：前端 Vite 产物（apps/web/dist）并入 bootJar
// classpath:/static——前后端同源单进程部署，/api 前缀不变，api-client baseUrl 同源相对形态开箱即用。
// 仅 -Pkortex.webInclude=true 时并入：缺省构建零变化（双链互不感知纪律保持）；dist 由打包脚本
// 先跑 pnpm build 产出，Gradle 不感知前端构建链（不调 pnpm，只取产物）。SPA 路由回退见
// assembly/web/SpaFallbackConfiguration（classpath 缺 index.html 时整体不激活——bootRun 纯后端形态零扰动）
val webInclude = providers.gradleProperty("kortex.webInclude").getOrElse("false").toBoolean()
tasks.processResources {
    if (webInclude) {
        from(rootProject.layout.projectDirectory.dir("apps/web/dist")) {
            into("static")
        }
    }
}
