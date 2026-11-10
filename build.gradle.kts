import dev.detekt.gradle.Detekt
import dev.detekt.gradle.extensions.DetektExtension
import org.jetbrains.kotlin.gradle.dsl.KotlinJvmProjectExtension
import org.jlleitschuh.gradle.ktlint.KtlintExtension

plugins {
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.kotlin.spring) apply false
    alias(libs.plugins.kotlin.serialization) apply false
    alias(libs.plugins.spring.boot) apply false
    alias(libs.plugins.detekt) apply false
    alias(libs.plugins.ktlint) apply false
    alias(libs.plugins.openapi.generator) apply false
    alias(libs.plugins.kover) apply false
}

// 多模块：各子工程 build 文件只声明插件与依赖，group / 工具链 / 编译参数等横切配置集中在此；
// 依赖版本统一经 gradle/libs.versions.toml 版本目录管理
subprojects {
    group = "dev.yidafu.kortex2"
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

        // ktlint 门禁（硬门禁，承原仓口径）：凡挂 kotlin jvm 的模块自动生效，格式口径只认仓库根
        // .editorconfig，Gradle 侧零配置；ktlint*Check 默认已并入 check 任务链，违规即 check 红。
        // 生成目录（kortex-api openapi 产物）不进 ktlint：重生成即冲掉，格式化是假功；
        // 并声明 ktlint 实任务排在 openApiGenerate* 之后（Gradle 9 隐式依赖校验）
        apply(plugin = "org.jlleitschuh.gradle.ktlint")
        configure<KtlintExtension> {
            filter {
                // exclude 的字符串模式按源根相对路径匹配，盖不住 build/ 下的生成目录，必须走绝对路径断言
                exclude { element -> element.file.absolutePath.contains("/build/generated/") }
            }
        }
        tasks.matching { it.name.startsWith("runKtlint") }.configureEach {
            mustRunAfter(tasks.matching { it.name.startsWith("openApiGenerate") })
        }

        // detekt 静态质量分析（dev.detekt 2.0 线；口径 = 默认规则集 + 根 config/detekt/detekt.yml 偏差，
        // 每条偏差写明理由，不留 baseline 黑箱）。硬门禁（2026-11-05 承原仓批13 口径）：
        // detekt 2.0 下 plain `detekt` 任务无默认源集，真口径 = detektMain/detektTest 挂入 check 链；
        // 生成目录不进分析，理由同上 ktlint
        apply(plugin = "dev.detekt")
        configure<DetektExtension> {
            buildUponDefaultConfig.set(true)
            config.setFrom(rootProject.files("config/detekt/detekt.yml"))
            parallel.set(true)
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
