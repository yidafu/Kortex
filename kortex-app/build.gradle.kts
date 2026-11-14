// 装配模块（承原仓 kortex-app 口径）：Spring Boot 启动类、平台迁移脚本、契约测试聚合；
// 全平台唯一可执行产物，app 只做装配不做业务（D9 多模块单体）
plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.spring)
    alias(libs.plugins.spring.boot)
}

// JSON 统一 kotlinx.serialization（2026-11-05 裁定）：Jackson 全家从本模块全配置面排除——
// starter-jackson / spring-boot-jackson 模块本身 + com.fasterxml/tools.jackson 依赖组；
// converter 面只剩自研信封 kotlinx converter（AGENTS.md 技术栈；actuator 残余依赖为落地验证点，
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
    // @ConditionalOnMissingBean 让位替换 no-op stub；V14 三表入迁移链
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
    implementation("org.springframework.boot:spring-boot-starter-webmvc") {
        // JSON 统一 kotlinx.serialization（2026-11-05 裁定）：Jackson 从 starter 链排除，
        // converter 面只剩 KotlinSerializationJsonHttpMessageConverter（Boot 4.1 检测 Json bean 自动装配）。
        // actuator 对 jackson 的残余依赖是否彻底移除为落地验证点——构建/启动期依赖树实证（AGENTS.md 技术栈）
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
    testImplementation("org.testcontainers:testcontainers-junit-jupiter")
    testImplementation("org.testcontainers:testcontainers-postgresql")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.test {
    // 迁移 runner 显式开启（默认 true，测试同生产口径——schema 真实经迁移通道建立）
    systemProperty("kortex.migration.enabled", "true")
}
