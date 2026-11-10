// 分派域模块（分派调度全量重设计：六阶段管道 + 12 类原子分派器 + 规则资产 + geo/网格，分派域核心设计 §2）：
// 包基 dev.yidafu.kortex.dispatch，子域优先排布 pipeline/dispatcher/strategy/assignee/config/decision/geo。
// 端口化独立解析引擎：依赖方向 dispatch → {kortex-api, kortex-common} 单向，邻域端口实现一律装配层注入。
plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.spring)
    alias(libs.plugins.kotlin.serialization)
}

dependencies {
    implementation(platform(project(":kortex-bom")))
    implementation(platform(libs.spring.boot.dependencies))
    // 契约统一在 kortex-api：本域控制器实现生成接口；消费/供给端口（五 workforce 端口、
    // TaskAssignmentPort、WorkOrderDispatchPort 等）收口 kortex-api 手写契约包
    implementation(project(":kortex-api"))
    implementation(project(":kortex-common"))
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

    testImplementation("org.jetbrains.kotlin:kotlin-test-junit5")
    testImplementation("org.junit.jupiter:junit-jupiter")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}
