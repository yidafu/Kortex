import dev.detekt.gradle.Detekt
import dev.detekt.gradle.extensions.DetektExtension
import org.jetbrains.kotlin.gradle.dsl.KotlinJvmProjectExtension

plugins {
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.kotlin.spring) apply false
    alias(libs.plugins.kotlin.serialization) apply false
    alias(libs.plugins.spring.boot) apply false
    alias(libs.plugins.detekt) apply false
    alias(libs.plugins.openapi.generator) apply false
}

// 多模块：各子工程 build 文件只声明插件与依赖，group / 工具链 / 编译参数等横切配置集中在此；
// 依赖版本统一经 gradle/libs.versions.toml 版本目录管理
subprojects {
    group = "dev.yidafu.Kortex2"
    version = "0.0.1-SNAPSHOT"
    description = "Kortex2"

    plugins.withType<JavaPlugin> {
        extensions.configure<JavaPluginExtension> {
            toolchain {
                languageVersion = JavaLanguageVersion.of(25)
            }
        }
    }

    plugins.withId("org.jetbrains.kotlin.jvm") {
        extensions.configure<KotlinJvmProjectExtension> {
            compilerOptions {
                // -Xannotation-default-target=param-property 自 Kotlin 2.4 起为默认语义（冗余告警），不再显式携带
                freeCompilerArgs.addAll("-Xjsr305=strict")
            }
        }

        // detekt 静态质量分析（dev.detekt 2.0 线；口径 = 默认规则集 + 根 config/detekt/detekt.yml 偏差）。
        // 过渡姿态 ignoreFailures=true（2026-11-05 裁定），随首轮基线清账转硬门禁。
        // detekt 2.0 下 plain `detekt` 任务无默认源集，真口径 = detektMain/detektTest 挂入 check 链
        apply(plugin = "dev.detekt")
        configure<DetektExtension> {
            buildUponDefaultConfig.set(true)
            config.setFrom(rootProject.files("config/detekt/detekt.yml"))
            parallel.set(true)
            ignoreFailures.set(true)
        }
        tasks.withType<Detekt>().configureEach {
            exclude { element -> element.file.absolutePath.contains("/build/generated/") }
        }
        tasks.named("check") { dependsOn("detektMain", "detektTest") }
    }

    tasks.withType<Test>().configureEach {
        useJUnitPlatform()
        // 表达式沙箱（quickjs-kt）经 JNI 装载本地库：JDK 25 受限方法告警消音（表达式栈落地前先置）
        jvmArgs("--enable-native-access=ALL-UNNAMED")
        maxHeapSize = "1g"
        // Testcontainers ryuk sidecar 挂载 applehv podman 宿主 socket（/var/folders/**）不可共享，
        // 须 override 成 VM 内规范路径（承原仓定式；缺省容器启动恒红）
        environment("TESTCONTAINERS_DOCKER_SOCKET_OVERRIDE", "/var/run/docker.sock")
    }
}
