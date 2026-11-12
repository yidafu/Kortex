// SLA 域模块（以 businessKey 单据为锚的独立时钟域：策略/档位/时钟 arm-disarm/超时消费/结论词表——
// SLA域核心设计 §2.1 收口裁定）：包基 dev.yidafu.kortex.sla。
// 无引擎、无实例、无任务面环境下可独立运行（端口缺位降级）；表单数据面（kortex-runtime）不夹带 SLA。
plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.spring)
    alias(libs.plugins.kotlin.serialization)
}

dependencies {
    implementation(platform(project(":kortex-bom")))
    implementation(platform(libs.spring.boot.dependencies))
    // 契约统一在 kortex-api：本域控制器实现生成接口；跨域端口（deadline 计算供给/超时事件消费）收口手写契约包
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
