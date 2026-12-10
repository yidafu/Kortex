import dev.detekt.gradle.Detekt
import dev.detekt.gradle.extensions.DetektExtension
import org.jetbrains.kotlin.gradle.dsl.KotlinJvmProjectExtension
import org.jetbrains.kotlin.gradle.tasks.KotlinCompile
import org.jlleitschuh.gradle.ktlint.KtlintExtension

plugins {
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.kotlin.spring) apply false
    alias(libs.plugins.kotlin.serialization) apply false
    // Spring 宿主类的 CGLIB 代理前提（Kotlin 类缺省 final）——由各模块显式 apply，清单在此单一出处
    alias(libs.plugins.kotlin.allopen) apply false
    alias(libs.plugins.spring.boot) apply false
    alias(libs.plugins.detekt) apply false
    alias(libs.plugins.ktlint) apply false
    alias(libs.plugins.openapi.generator) apply false
    alias(libs.plugins.kover) apply false
}

// Kotlin 全限定名门禁（必须继承的架构规则 6：先 import 再用短名，冲突用别名 import）。
// 执行器 = tools/fix-kotlin-fqn.py（同一支脚本两用：--apply 批量改写、--check 门禁）；
// 口径与边界写在脚本头部。确要保留的点号链进 config/fqn/allowlist.txt 逐条写理由，
// 棘轮同 500 行预算门禁——清单里失效的条目也红。
// python 解释器缺省 Windows 取 python、其余取 python3，可用 -Pfqn.python=<可执行文件> 覆盖；
// 解释器缺失时任务直接起不来 = 红（门禁无静默跳过口径）。
val fqnPython = providers.gradleProperty("fqn.python")
    .getOrElse(if (System.getProperty("os.name").lowercase().contains("windows")) "python" else "python3")
val fqnReport = layout.buildDirectory.file("fqn-check/report.txt")

tasks.register("fqnCheck", Exec::class) {
    group = "verification"
    description = "Kotlin 禁止全限定类名（架构规则 6）：代码位置上残留可 import 的点号链即红"
    workingDir = rootDir
    inputs.files(
        fileTree(rootDir) {
            include("**/*.kt")
            exclude("**/build/**", "**/.agents/**", "**/node_modules/**")
        },
        "tools/fix-kotlin-fqn.py",
        "config/fqn/allowlist.txt",
    )
    inputs.property("python", fqnPython)
    outputs.file(fqnReport)
    environment("PYTHONIOENCODING", "utf-8")
    commandLine(
        fqnPython,
        "tools/fix-kotlin-fqn.py",
        "--root", rootDir.toString(),
        "--check",
        "--report", fqnReport.get().asFile.absolutePath,
    )
    // 红要红得能自助：把「报告在哪、怎么修」写进失败信息（脚本自身的明细走 stdout + 报告文件）
    isIgnoreExitValue = true
    doLast {
        val code = executionResult.getOrNull()?.exitValue ?: -1
        if (code != 0) {
            throw GradleException(
                "Kotlin 全限定名门禁红（架构规则 6：先 import 再用短名，冲突用别名 import；脚本退出码 $code）。" +
                    "明细 = ${fqnReport.get().asFile}；修法 = python tools/fix-kotlin-fqn.py --apply 后跑 ktlintFormat，" +
                    "确要保留的点号链写进 config/fqn/allowlist.txt 并逐条给理由。",
            )
        }
    }
}

// 需要 Spring CGLIB 织入的模块白名单（口径与理由见 subprojects 内 allopen 段）；
// springProxyConfigured 记录实际命中，文件末尾断言「白名单 == 命中集」，模块改名 / 摘除即红。
// 本仓为 Kortex 核心侧，未引入需要织入的 UWOC 业务模块（上游对应白名单为 uwoc-grid / uwoc-workforce /
// uwoc-config）⇒ 白名单为空 = 核心侧维持既有行为（allopen 选项零下发，不翻转任何 @Transactional 生效面）。
val springProxyModules = emptySet<String>()
val springProxyConfigured = mutableListOf<String>()

// 多模块：各子工程 build 文件只声明插件与依赖，group / 工具链 / 编译参数等横切配置集中在此；
// 依赖版本统一经 gradle/libs.versions.toml 版本目录管理
subprojects {
    group = "dev.yidafu.kortex2"
    version = "0.0.1-SNAPSHOT"
    description = "Kortex"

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
                // exclude 的字符串模式按源根相对路径匹配，盖不住 build/ 下的生成目录，必须走绝对路径断言。
                // 用 invariantSeparatorsPath 而非 absolutePath：Windows 上 absolutePath 是反斜杠，
                // "/build/generated/" 字面量永不命中 → 排除静默失效、生成码被 lint 判红（2026-12-07 Windows 实证）
                exclude { element -> element.file.invariantSeparatorsPath.contains("/build/generated/") }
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
            // 同 ktlint：分隔符无关，否则 Windows 上生成目录排除失效
            exclude { element -> element.file.invariantSeparatorsPath.contains("/build/generated/") }
        }
        tasks.named("check") { dependsOn("detektMain", "detektTest") }

        // 全限定名门禁：仓级任务 :fqnCheck（见文件头），每个 Kotlin 模块的 check 都挂它，
        // 一次构建内 Gradle 只执行一遍；单独跑某模块的 check/build 也拦得住
        tasks.named("check") { dependsOn(":fqnCheck") }
    }

    // Spring 代理前提（2026-12-10 装配期炸裂批）：Kotlin 类与成员缺省 final，而事务 / 缓存 / 异步 Advice
    // 要靠 CGLIB 子类化宿主类**并覆写其方法**才能织入——两半各炸一次，表现完全不同：
    // **类 final** ⇒ 子类建不出来，装配期直接 `Cannot subclass final class ...`，ApplicationContext 起不来；
    // **成员 final** ⇒ 子类建得出来但那方法没被织入，Advice **静默缺席**，方法体跑在 objenesis 绕过构造器
    // 造的零字段代理上 ⇒ 运行期第一次调用就 NPE 在「仓库字段为 null」，装配期门禁与启动自检一概看不见。
    // 本仓此前没有任何开放机制：uwoc-grid / uwoc-workforce 首次真容器实跑先炸第一半，只补 `open class`
    // 之后炸第二半（模块开关缺省关 ⇒ 两条都长期不可见）。
    //
    // 为什么范围写在根上而不是各模块 plugins 块：allopen 的 Gradle 插件一旦进构建脚本 classpath，
    // KGP 就以「compiler plugin 支持插件」身份把它自动应用到**每个** Kotlin 模块，模块侧挂与不挂都一样
    // （实测 :kortex-common 也收到了选项）。真正决定织入与否的是**选项**——故范围 = 下面的模块白名单，
    // 其余模块零选项 = 插件零效果；白名单按横切配置集中口径收在根，并有失效条目即红的断言兜底。
    //
    // 为什么不给全部模块开：开 allopen 会把「final 宿主类上的 @Transactional 此前被 CGLIB 整体跳过」
    // 变成「事务真的生效」——那是运行时行为翻转。kortex-* 侧同类形态目前**没有装配期失败证据**
    // （47 个 @SpringBootTest 面 + E2E 全绿），无证据不翻转；要开另立批次跑全量门禁。
    //
    // 清单只列**会让类成为代理目标**的注解：stereotype（被扫描的 bean）+ 织入理由（事务 / 缓存 / 异步）
    // + Configuration（full-mode 需子类化）。前四项与 `kotlin.spring` 的开放集**重叠**——那插件早已随各模块应用，
    // 实测 kortex-design 106 个顶层类：带 stereotype 的 76 个里 75 个非 final，无 stereotype 的 30 个全 final。
    // 重叠是刻意的冗余（不依赖它，见下），真正的不变量是下一条。
    // 边界（插件语义，不是遗漏）：allopen 与 kotlin.spring 都只认**类上**的注解，且都是**类连成员一起**开放；
    // 而 CGLIB 真正要覆写的是**成员**，所以单写 `open class` 不够（成员照旧 final ⇒ 落进上面第二半）。
    // 经 @Bean 工厂方法登记、类身上一个注解都没有的宿主，须自补一个**类级**织入注解作触发点
    // （见 GridService / GridMatcher / UwocGridDirectoryImpl / WorkforceProxyService 的类注释）——
    // 插件不认方法级注解，方法级 `@Transactional` 永远不会触发开放。
    // 定式 = plugins.withId：subprojects{} 的动作先于各子项目自身 plugins 块执行，那时 Kotlin 侧的
    // 扩展与任务都还没注册（实测直接 configure 报 "Extension ... does not exist"）。
    //
    // 落点 = **Kotlin 编译任务**的 compilerOptions（项目级 `kotlin { compilerOptions { } }` 同样有效，
    // 但detekt 两侧都中招，见下），并配套把该选项从 **detekt 任务**的输入里摘掉：
    // detekt 2.0-alpha.6 会把 KotlinCompile 的 freeCompilerArgs 原样转交它自己的 CLI 解析器，
    // 解析器表示不了 `-P` ⇒ `Invalid argument: -P plugin:org.jetbrains.kotlin.allopen:opens=…`，
    // 三模块的 detektMain/detektTest 直接起不来（2026-12-10 全量门禁实测：选项挂项目级、挂编译任务
    // 两种落点都中招，故剥离只能做在 detekt 任务的输入上）。摘它不丢任何东西：该选项只改**产物字节码的
    // 可继承性**（把带注解的类与成员写成 open），detekt 分析的是源码 PSI，既不加载 Kotlin 编译器插件
    // 也不读字节码；kotlinc 侧照常完整收到该选项。
    plugins.withId("org.jetbrains.kotlin.plugin.allopen") {
        if (name in springProxyModules) {
            springProxyConfigured += name
            plugins.withId("org.jetbrains.kotlin.jvm") {
                tasks.withType<KotlinCompile>().configureEach {
                    compilerOptions.freeCompilerArgs.add(
                        "-P plugin:org.jetbrains.kotlin.allopen:opens=" +
                            listOf(
                                "org.springframework.stereotype.Component",
                                "org.springframework.stereotype.Service",
                                "org.springframework.stereotype.Repository",
                                "org.springframework.web.bind.annotation.RestController",
                                "org.springframework.context.annotation.Configuration",
                                "org.springframework.transaction.annotation.Transactional",
                                "org.springframework.cache.annotation.Cacheable",
                                "org.springframework.scheduling.annotation.Async",
                            ).joinToString(","),
                    )
                }
                // detekt 侧把该选项摘掉（2026-12-10 全量门禁实测）：dev.detekt 2.0-alpha.6 的 Detekt 任务
                // 从 **KotlinCompile 任务**拷贝 freeCompilerArgs（实测把选项挂到项目级扩展同样中招），
                // 而它的 CLI 解析器表示不了 `-P` ⇒ `Invalid argument: -P plugin:…opens=…`，
                // 三模块 detektMain/detektTest 直接起不来。这里按项目级参数重设 detekt 的分析参数：
                // 这三个模块没有任何自有编译参数（实测 grep 全仓 = 只有根上的 -Xjsr305=strict），
                // 故 detekt 拿到的集合与本批之前**逐字相同**，不是放宽也不是绕过。
                // 摘它不丢分析口径：该选项只改产物字节码的可继承性，detekt 读源码 PSI，既不加载
                // Kotlin 编译器插件也不读字节码；「宿主类与成员不得 final」这条由
                // kortex-app 的 SpringProxyReadinessTest 在真实产物类路径上机器钉，不靠 detekt。
                extensions.findByType(KotlinJvmProjectExtension::class.java)
                    ?.compilerOptions?.freeCompilerArgs
                    ?.let { projectArgs ->
                        tasks.withType<Detekt>().configureEach {
                            freeCompilerArgs.set(
                                projectArgs.map { args ->
                                    args.filterNot { it.startsWith("-P plugin:org.jetbrains.kotlin.allopen:") }
                                },
                            )
                        }
                    }
            }
        }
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

    // 覆盖率门禁与报告同源（2026-11-15 测试可信度审查修复）：
    // koverVerify 消费二进制 .kover artifact，而 XML 报告在任务 UP-TO-DATE 时不刷新——实测磁盘
    // report.xml 早于源码改动、停在 99.95%（design 阈值 100）却仍判绿，强制 --rerun-tasks 后才是
    // 100.00%。令 koverXmlReport 每次重生成并挂入 check 链，且排在 verify 之前，保证「人读报告」
    // 与「门禁结论」基于同一次测试产物；CI 另以干净构建消除 test 任务的 UP-TO-DATE 缓存。
    plugins.withId("org.jetbrains.kotlinx.kover") {
        tasks.matching { it.name == "koverXmlReport" }.configureEach {
            outputs.upToDateWhen { false }
        }
        tasks.matching { it.name == "koverVerify" }.configureEach {
            mustRunAfter("koverXmlReport")
        }
        tasks.named("check") {
            dependsOn("koverXmlReport")
        }
    }
}

// 织入白名单失效即红：白名单里的模块改名 / 摘除后，配置会静默停发——事务 Advice 退回「装配期炸」，
// 而构建仍然绿。这里把「白名单 == 实际命中」钉成配置期失败，不留静默退化面。
// 挂在 projectsEvaluated：根脚本先于子项目配置结束，直接在脚本尾部断言会拿到空集。
gradle.projectsEvaluated {
    require(springProxyConfigured.toSet() == springProxyModules) {
        "allopen 织入白名单失配：白名单 $springProxyModules，实际命中 $springProxyConfigured——" +
            "模块改名 / 摘除后须同步本清单（否则 Spring 代理前提静默失效）"
    }
}
