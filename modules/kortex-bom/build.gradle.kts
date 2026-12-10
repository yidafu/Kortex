// 依赖版本对齐（承原仓 kortex-bom 口径）：平台提供库版本约束只在此收敛（版本源 = gradle/libs.versions.toml），
// 域模块经 implementation(platform(project(":kortex-bom"))) 引用后按坐标取版本。
// Kortex 无 spring-dependency-management 插件（2026-11-05 裁定）：纯 platform 口径，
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
        // 单测框架 Kotest（2026-12-08 迁移批）：以 BOM 作 platform 约束整棵 Kotest 依赖树取版，
        // 子模块 testImplementation 只写坐标不写版本。运行器口径 = kotest-runner-junit6
        // （对齐 boot BOM 供版 junit-platform 6.0.3）；JUnit Platform 保留——Testcontainers 的
        // Jupiter 扩展与 Gradle test 任务都走 JUnit Platform，Kotest 只是多挂一个引擎。
        api(platform(libs.kotest.bom))
    }
}
