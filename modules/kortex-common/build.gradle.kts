// 平台公共内核：统一 Json 单例 / API 信封与全局异常处理 / /api 路径前缀装配 /
// 审计列基接口 / Exposed Migrations 自建薄 runner。域内不建 common/ 杂物包（架构规则 5），
// 平台级横切收敛在此。
plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.spring)
    alias(libs.plugins.kotlin.serialization)
}

dependencies {
    implementation(platform(project(":kortex-bom")))
    implementation(platform(libs.spring.boot.dependencies))
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.exposed.core)
    implementation("org.springframework.boot:spring-boot-starter-webmvc")
    // Boot 4 模块化拆分：converter 定制通道（ServerHttpMessageConvertersCustomizer）独立模块
    implementation("org.springframework.boot:spring-boot-http-converter")
    implementation("org.springframework.boot:spring-boot-starter-validation")
    implementation("org.jetbrains.kotlin:kotlin-reflect")

    testImplementation("org.jetbrains.kotlin:kotlin-test-junit5")
    testImplementation("org.junit.jupiter:junit-jupiter")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}
