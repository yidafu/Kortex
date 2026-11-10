// 依赖版本对齐（承原仓 kortex-bom 口径）：平台提供库版本约束只在此收敛（版本源 = gradle/libs.versions.toml），
// 域模块经 implementation(platform(project(":kortex-bom"))) 引用后按坐标取版本。
// Kortex2 无 spring-dependency-management 插件（2026-11-05 裁定）：纯 platform() 口径，
// Gradle 冲突消解自动取高版（quickjs-kt 协程钉版补丁随之退役，表达式栈落地时验证）
plugins {
    `java-platform`
}

dependencies {
    constraints {
        // D21：Exposed 仅作运行时映射与查询 DSL，禁运行期建表（SchemaUtils）；表变迁走 Exposed Migrations
        api(libs.exposed.core)
        api(libs.exposed.jdbc)
        api(libs.exposed.spring.boot4.starter)
        api(libs.exposed.json)
        api(libs.exposed.java.time)
        // Exposed Migrations（2026-11-05 裁定，取代 Liquibase）：官方仅 diff→SQL 生成，
        // 执行器/历史表/回滚 = 自建薄 runner（kortex-common.migration）
        api(libs.exposed.migration.core)
        api(libs.exposed.migration.jdbc)
        // JSON 统一 kotlinx.serialization（2026-11-05 裁定，取代 Jackson）；时间载体 kotlinx.datetime.Instant
        api(libs.kotlinx.serialization.json)
        api(libs.kotlinx.datetime)
        // D2 表达式单栈：QuickJS 沙箱（coroutines 1.11 地板约束随库 metadata，平台面兜底钉版）
        api(libs.quickjs.kt)
        api(libs.kotlinx.coroutines.core)
        // 分派域 geo：JTS 拓扑库
        api(libs.jts.core)
    }
}
