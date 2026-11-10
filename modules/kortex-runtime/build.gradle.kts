// 表单运行态模块（M07 §12 自由表组运行态读写链 + R11 工单状态机执行器的落位，表单域核心设计 §4）：
// 包基 dev.yidafu.kortex.runtime.formdata，core/domain/infra/web 四层镜像（架构规则 5）。
// 与 kortex-design 域间零依赖（模块解耦裁定）：快照/结构投影读取经 kortex-api 契约接口。
plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.spring)
    alias(libs.plugins.kotlin.serialization)
}

dependencies {
    implementation(platform(project(":kortex-bom")))
    implementation(platform(libs.spring.boot.dependencies))
    // 契约统一在 kortex-api：本域控制器实现生成接口；跨域端口/SPI 契约（FormDataWriteHandler、
    // BusinessDataWritePort、WorkOrderDispatchPort 等）亦收口 kortex-api 手写契约包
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
