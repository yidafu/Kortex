// 表单设计域模块壳（M03 表单子系统 + M04 表结构治理 + M05 节点表单绑定的落位）：
// 域内分层 core/domain/infra/web 四层镜像（架构规则 5），包基 dev.yidafu.kortex.design.modeling.form。
// 空脚手架（2026-11-05 用户裁定）：本模块零源码，仅备齐依赖面，域代码随 M03 落码直接填入。
plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.spring)
    alias(libs.plugins.kotlin.serialization)
}

dependencies {
    implementation(platform(project(":kortex-bom")))
    implementation(platform(libs.spring.boot.dependencies))
    // 契约统一在 kortex-api：本域控制器实现生成接口（架构规则 1）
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

    testImplementation("org.jetbrains.kotlin:kotlin-test-junit5")
    testImplementation("org.junit.jupiter:junit-jupiter")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}
