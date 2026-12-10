// 表单运行态模块（M07 自由表组运行态读写链 + R11 工单状态机执行器的落位）：
// 包基 dev.yidafu.kortex.runtime.formdata，core/domain/infra/web 四层镜像（架构规则 5）。
// 与 kortex-design 域间零依赖（模块解耦裁定）：快照/结构投影读取经 kortex-api 契约接口。
import kotlinx.kover.gradle.plugin.dsl.AggregationType
import kotlinx.kover.gradle.plugin.dsl.CoverageUnit

plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.spring)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.kover)
}

dependencies {
    implementation(platform(project(":kortex-bom")))
    implementation(platform(libs.spring.boot.dependencies))
    // 契约统一在 kortex-api：本域控制器实现生成接口；跨域端口/SPI 契约（FormDataWriteHandler、
    // BusinessDataWritePort、WorkOrderDispatchPort 等）亦收口 kortex-api 手写契约包
    implementation(project(":kortex-api"))
    implementation(project(":kortex-common"))
    // 载体 B 写接管与 validateScript 服务端权威求值（步 80）共用 QuickJS 沙箱底座（A3 落地）
    implementation(project(":kortex-script"))
    // D21：Exposed 仅运行时映射/查询 DSL（禁运行期 SchemaUtils）；starter 桥接 Spring @Transactional
    implementation(libs.exposed.spring.boot4.starter)
    implementation(libs.exposed.json)
    implementation(libs.exposed.java.time)
    implementation("org.springframework.boot:spring-boot-starter-webmvc")
    // Bean Validation（生成接口的参数约束注解运行时生效需要 provider，装配在 app；此处编译期 API）
    implementation("org.springframework.boot:spring-boot-starter-validation")
    implementation("org.jetbrains.kotlin:kotlin-reflect")
    // PGobject（jsonb 值过界）+ 测试侧 PGSimpleDataSource——驱动运行时由 app 供给
    implementation("org.postgresql:postgresql")

    testImplementation("org.junit.jupiter:junit-jupiter")
    // 单测框架迁移批（2026-12-08）：Kotest 以引擎身份接入 JUnit Platform（kotest-runner-junit6，
    // 对齐 boot BOM 供版 junit-platform 6.0.3）；JUnit Platform 与 Jupiter 引擎保留——@SpringBootTest 的
    // IT 仍按 Testcontainers 的 Jupiter 扩展装配（kotest-extensions-spring 与 spring 7 不同源，不可用），
    // Gradle test 任务本身也按 JUnit Platform 发现。断言统一 kotest-assertions-core。
    // kotlin-test-junit5 已随本批单测面 Kotest 化摘除（2026-12-09）：全模块 main + test grep `kotlin.test`
    // 零命中，6 个 *IT.kt（DataQuery / OpenFace / RuntimeCoverage / RuntimeFormdata / WoGate / WorkbenchRead，
    // 116 例）断言入口全是 org.junit.jupiter.*（35 处 import）⇒ 该依赖在本模块已无消费方。
    // 上一行的 junit-jupiter 与 junit-platform **不摘**：那是 IT 的 Jupiter 扩展与 Gradle test 发现面。
    testImplementation(libs.kotest.runner.junit6)
    testImplementation(libs.kotest.assertions.core)
    testImplementation("org.springframework.boot:spring-boot-starter-test")
    // 幂等契约（intake.api）真实现装配替位（C2 收编）——正式装配在 app 层；test 依赖非域间编译期边
    testImplementation(project(":kortex-intake"))
    testImplementation("org.springframework.boot:spring-boot-testcontainers")
    testImplementation("org.testcontainers:testcontainers-junit-jupiter")
    testImplementation("org.testcontainers:testcontainers-postgresql")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

// IT 建表直接执行 kortex-app 迁移 SQL 真身（V3/V4 同源引用——零双源；design 批同款口径）
sourceSets {
    test {
        resources.srcDir(rootProject.file("kortex-app/src/main/resources/migrations"))
    }
}

// 覆盖门禁（A4 技术债——2026-11-12 编排裁定，显式登记非静默）：
// 目标口径 = 全仓双 100%（flow/script/design 同款）；A4 落地面为并发/防御臂单线程不可达
// （CAS 竞态族 classifyOnReload 调用点、幂等 InFlight/快照缺失内臂、Port 写原语 B1 越界防御），
// 上提穷尽于 requireCas/conflictOf/replayOf/parseApprovers/checkGuards/classifyOnReload 缝隙直测。
// 2026-11-14 残余修复批（评审挂账「C9 真并发 IT 收口回 100%」处置）：classifyOnReload 双臂 +
// conflictOf 双码 + replayOf 回放/损坏拒已直测落位（RuntimeCoverageIT「CAS 竞态分类直测」）——
// transition 内 0 行 CAS call-site 臂经评估改注记钉版：同幂等键并发被幂等层①拦截、异键并发败者
// 语义 = 40902（conflictOf 直测已覆盖其分类语义），真并发窗口 IT 脆性大于收益。余臂三类 =
// ① SQL 执行面（DataQueryGateway/DynamicTableGateway 算子与行原语负臂——逐算子 IT 扩批挂账
// kover-100 专项）；② 回滚钩子（registerRollbackAbandon lambda——2026-12-06 审查修复批已由
// RuntimeFormdataIT「命令幂等回滚放行」IT 钉住 abandon 生产语义：业务失败注入后同键重试 Proceed +
// 成功后同键 Replay——非死臂，勿回退「complete 先于业务提交」）；③ 构造不可达防御臂（renderPackage
// 装配失败臂——build 抛错构造不可达）。实测 95.5/85.8 钉版。
// C8 读面批注记保留：DocumentListService orgQueryApi 端口抛异常臂已测。
// 排除口径承 A2/A3：domain 协议层（Table 对象 + Row 纯映射声明——持久化接触点仅伴生 of(ResultRow)、
// 由 IT 覆盖）与 web 协议层（生成接口装配 + DTO 投影 mapper）不入单测口径；core/infra 全量覆盖。
kover {
    useJacoco()

    reports {
        filters {
            excludes {
                packages(
                    "dev.yidafu.kortex.runtime.formdata.domain",
                    "dev.yidafu.kortex.runtime.formdata.web",
                )
                classes(
                    // 数据载体与投影 DTO（序列化合成物 equals/copy/toString——值域行为由消费面测试覆盖；
                    // A2/A3 批数据载体排除同款口径）
                    "dev.yidafu.kortex.runtime.formdata.core.workorder.WorkOrderCommandResult",
                    "dev.yidafu.kortex.runtime.formdata.core.workorder.WoTransition",
                    "dev.yidafu.kortex.runtime.formdata.core.DocumentMutationResult",
                    "dev.yidafu.kortex.runtime.formdata.core.DocumentSubmitCommand",
                    "dev.yidafu.kortex.runtime.formdata.core.takeover.WriteInvocation",
                    "dev.yidafu.kortex.runtime.formdata.core.takeover.OrderRowJson",
                    "dev.yidafu.kortex.runtime.formdata.core.takeover.NormalizedSubmitSetJson",
                    "dev.yidafu.kortex.runtime.formdata.core.takeover.SubtableWriteSetJson",
                    "dev.yidafu.kortex.runtime.formdata.core.takeover.RowUpsertJson",
                    "dev.yidafu.kortex.runtime.formdata.core.takeover.ColumnWriteJson",
                    "dev.yidafu.kortex.runtime.formdata.core.validation.SubmitView",
                    "dev.yidafu.kortex.runtime.formdata.core.validation.SubmitViewRequest",
                    "dev.yidafu.kortex.runtime.formdata.core.validation.SubmitValidationOutcome",
                    "dev.yidafu.kortex.runtime.formdata.core.validation.SubmitState\$SubmitRow",
                    "dev.yidafu.kortex.runtime.formdata.core.validation.SubmitVerdict\$*",
                    "dev.yidafu.kortex.runtime.formdata.core.RuntimeErrorCodes",
                    "dev.yidafu.kortex.runtime.formdata.core.query.DocumentQueryService\$FormDataDocumentResult",
                    "dev.yidafu.kortex.runtime.formdata.core.query.WorkOrderVisibilityService\$LoadSummaryEntry",
                    "dev.yidafu.kortex.runtime.formdata.infra.gateway.MemberTableSchema",
                    "dev.yidafu.kortex.runtime.formdata.infra.gateway.DynamicTableGateway\$Companion",
                    // 端口缺省装配面（stub 降级语义——装配条件行为由 IT 注入替身验证，stub 体为显式缺席声明）
                    "dev.yidafu.kortex.runtime.formdata.infra.port.RuntimePortDefaults*",
                )
            }
        }

        verify {
            rule {
                bound {
                    coverageUnits = CoverageUnit.INSTRUCTION
                    aggregationForGroup = AggregationType.COVERED_PERCENTAGE
                    // C9 增补残差族：DocumentSummaryService 构造器缺省参合成（snapshotApi = null 默认参的
                    // $default 转发——Spring 走主构造直注，合成体运行期不可达；行为面 = slaKey 富化三臂
                    // 〔在册投影/端口缺位/故障降级〕WorkbenchReadIT 已全测）
                    minValue = 95
                }
                bound {
                    coverageUnits = CoverageUnit.BRANCH
                    aggregationForGroup = AggregationType.COVERED_PERCENTAGE
                    minValue = 85
                }
            }
        }
    }
}
