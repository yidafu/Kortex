// 人员组织域模块（组织/人员主数据子域：组织单元、班组树、人员、角色、技能、代理、负载快照——
// 人员组织域核心设计 §2；分派域五端口的真实供给方）：
// 包基 dev.yidafu.kortex.workforce，子域 org/crews/person/role/skill/workload 按该文 §2.4.5 文件树。
// 依赖方向 workforce → {kortex-api, kortex-common} 单向；排班/外部同步/平台角色守卫不在本域（拆分裁定）。
plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.spring)
    alias(libs.plugins.kotlin.serialization)
}

dependencies {
    implementation(platform(project(":kortex-bom")))
    implementation(platform(libs.spring.boot.dependencies))
    // 契约统一在 kortex-api：本域控制器实现生成接口；五端口（分派域消费）收口 kortex-api 手写契约包
    implementation(project(":kortex-api"))
    implementation(project(":kortex-common"))
    // D21：Exposed 仅运行时映射/查询 DSL（禁运行期 SchemaUtils）；starter 桥接 Spring @Transactional
    implementation(libs.exposed.spring.boot4.starter)
    implementation(libs.exposed.json)
    implementation(libs.exposed.java.time)
    implementation("org.springframework.boot:spring-boot-starter-webmvc")
    implementation("org.springframework.boot:spring-boot-starter-validation")
    implementation("org.jetbrains.kotlin:kotlin-reflect")

    testImplementation("org.jetbrains.kotlin:kotlin-test-junit5")
    testImplementation("org.junit.jupiter:junit-jupiter")
    testImplementation("org.springframework.boot:spring-boot-starter-test")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}
