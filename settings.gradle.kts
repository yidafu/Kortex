// Kortex2 构建入口：后端 Gradle 多模块（表单子系统全栈重实现，模块布局镜像原仓——
// 入口 kortex-app 留仓库根，其余模块居 modules/，Gradle 项目名保持 :kortex-* 不变）。
// 前端 pnpm workspace 同置仓库根，两条构建链互不感知（见仓库根 package.json / pnpm-workspace.yaml）。

pluginManagement {
    repositories {
        maven("https://mirrors.cloud.tencent.com/nexus/repository/gradle-plugins/")
        gradlePluginPortal()
    }
}

// 依赖源统一下沉 settings，全模块共享（腾讯镜像为主，mavenCentral 兜底；口径承原仓）
dependencyResolutionManagement {
    repositories {
        maven("https://mirrors.cloud.tencent.com/nexus/repository/maven-public/")
        mavenCentral()
    }
}

plugins {
    // JDK 25 toolchain 自动供给兜底（本机 homebrew openjdk@25 经 gradle.properties
    // installations.paths 直采；CI 等无本机 JDK 25 的环境由 foojay resolver 自动下载）
    id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0"
}

rootProject.name = "Kortex2"

val moduleDirs =
    listOf(
        "kortex-bom",
        "kortex-common",
        "kortex-api",
        "kortex-design",
        "kortex-runtime",
        "kortex-dispatch",
        "kortex-flow",
        "kortex-flow-compiler",
        "kortex-script",
        "kortex-workforce",
        "kortex-sla",
        // 切片 C2 平台底座三域（2026-11-13 注册）：审计（A1+A2）/ 接入集成（I1+I2）/ 消息（N1 出箱升全）
        "kortex-audit",
        "kortex-intake",
        "kortex-message",
    )
for (name in moduleDirs) {
    include(":$name")
    project(":$name").projectDir = file("modules/$name")
}

include(":kortex-app")
