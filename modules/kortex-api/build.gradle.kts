// 统一契约模块（承原仓 kortex-api 口径）：openapi/ 为前后端接口唯一来源（spec-first，架构规则 1），
// 生成收口在本模块，域实现模块零插件配置，只实现本域生成接口。生成物不入库，每构建再生成。
// JSON 序列化统一 kotlinx.serialization（2026-11-05 裁定）：serializationLibrary=kotlinx_serialization
// 生成 @Serializable DTO（取代原仓 jackson 口径——落地验证点，见 AGENTS.md 技术栈）
import org.openapitools.generator.gradle.plugin.tasks.GenerateTask

plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.openapi.generator)
}

val domainApiBasePackages =
    mapOf(
        "design" to "dev.yidafu.kortex.design.api",
        "runtime" to "dev.yidafu.kortex.runtime.api",
        "dispatch" to "dev.yidafu.kortex.dispatch.api",
        // 切片 C2 三域（2026-11-13 注册）：audit.yaml 三读端点（A1 契约）/ intake.yaml 凭证管理面（I1）/
        // workforce.yaml W0 携带面（36 path）；骨架先行、域批落码时补全契约内容
        "audit" to "dev.yidafu.kortex.audit.api",
        "intake" to "dev.yidafu.kortex.intake.api",
        "workforce" to "dev.yidafu.kortex.workforce.api",
        // 切片 C4（2026-11-13 注册）：sla.yaml S0 携带面（14 path——策略/链 CRUD + 时限三端点 + 执行记录）
        "sla" to "dev.yidafu.kortex.sla.api",
        // N2（2026-11-17 注册）：message.yaml 管理段（rules 5 path + templates 3 path——规则/模板 CRUD
        // + 发布锁版本 + 启停；渠道/统计/审计/死信/通知中心端点随 N3/N4 批增补）
        "message" to "dev.yidafu.kortex.message.api",
    )

// oneOf + discriminator 形态的 schema：生成器跳过建模（schemaMappings 短名），指向本模块手写强类型类
// （承原仓口径——spec 供前端类型生成与文档，后端单一密封类贯穿 wire → 领域 → jsonb 边界；
// kotlinx 全仓栈下多态标注 = @JsonClassDiscriminator + @SerialName，见 ConditionNode.kt 头注）。
// oneOf 的各分支 schema 一并登记以免生成无人引用的孤儿模型；键 = 域名，值 = schema 名 → 全限定类名。
val handWrittenSchemas: Map<String, Map<String, String>> =
    mapOf(
        "dispatch" to
            mapOf(
                "ConditionNode" to "dev.yidafu.kortex.dispatch.api.ConditionNode",
                "ConditionAnd" to "dev.yidafu.kortex.dispatch.api.ConditionNode.And",
                "ConditionOr" to "dev.yidafu.kortex.dispatch.api.ConditionNode.Or",
                "ConditionNot" to "dev.yidafu.kortex.dispatch.api.ConditionNode.Not",
                "ConditionLeaf" to "dev.yidafu.kortex.dispatch.api.ConditionNode.Leaf",
            ),
        // design：DDL 变更集密封族（SchemaPlanChange oneOf 四变体 = R6 白名单四类，表单域 §4.10.4；
        // 形态同 ConditionNode——@JsonClassDiscriminator + @SerialName，见 SchemaPlanChange.kt 头注）
        "design" to
            mapOf(
                "SchemaPlanChange" to "dev.yidafu.kortex.design.api.SchemaPlanChange",
                "CreateTableChange" to "dev.yidafu.kortex.design.api.SchemaPlanChange.CreateTable",
                "AddColumnChange" to "dev.yidafu.kortex.design.api.SchemaPlanChange.AddColumn",
                "CreateIndexChange" to "dev.yidafu.kortex.design.api.SchemaPlanChange.CreateIndex",
                "AlterColumnTypeChange" to "dev.yidafu.kortex.design.api.SchemaPlanChange.AlterColumnType",
                // JsonNull preserves required explicit null even though HTTP JSON normally omits nullable fields.
                "WorkOrderDispatchRequest" to "dev.yidafu.kortex.design.api.WorkOrderDispatchRequest",
                "WorkOrderDispatchResponse" to "dev.yidafu.kortex.design.api.WorkOrderDispatchResponse",
            ),
        // message：接收人规则密封族（RecipientRule oneOf 七分支 = 六类口径，消息通知域 §2.5.9；
        // 形态同 ConditionNode——@JsonClassDiscriminator + @SerialName，见 RecipientRuleDef.kt 头注）
        "message" to
            mapOf(
                "RecipientRule" to "dev.yidafu.kortex.message.api.RecipientRuleDef",
                "RecipientRuleInitiator" to "dev.yidafu.kortex.message.api.RecipientRuleDef.Initiator",
                "RecipientRuleFixedUsers" to "dev.yidafu.kortex.message.api.RecipientRuleDef.FixedUsers",
                "RecipientRuleTaskAssignee" to "dev.yidafu.kortex.message.api.RecipientRuleDef.TaskAssignee",
                "RecipientRuleTaskCandidates" to "dev.yidafu.kortex.message.api.RecipientRuleDef.TaskCandidates",
                "RecipientRuleDispatchResult" to "dev.yidafu.kortex.message.api.RecipientRuleDef.DispatchResult",
                "RecipientRuleOrgRole" to "dev.yidafu.kortex.message.api.RecipientRuleDef.OrgRole",
                "RecipientRuleExpression" to "dev.yidafu.kortex.message.api.RecipientRuleDef.Expression",
            ),
    )

/**
 * 生成枚举的 wire 值兜底（2026-11-16 真缺陷修复，实证 = 建表请求 40001
 * 「PgColumnType does not contain element with name 'varchar'」）。
 *
 * 生成器（kotlin-spring 7.25）的枚举只有 Jackson `@JsonValue("varchar")` + `@JsonCreator`，而全仓 JSON 栈是
 * kotlinx.serialization（Jackson 已被排除）——kotlinx 按**枚举常量名**出/入 wire（`VARCHAR`），与契约
 * `openapi/<domain>.yaml` 的小写值（`varchar`）背离，两个方向都错：
 * - 入：前端按契约（= 生成的 TS 联合类型）发 `"varchar"` → 反序列化抛错 → 40001「请求体不可读」；
 * - 出：响应把 `"VARCHAR"` 交给前端 → 小写字面量比对全落空（类型相容矩阵判定静默失效等）。
 * 生成器不支持 `serializationLibrary=kotlinx_serialization` 的枚举分支（见上方 configOptions 注记），故生成后
 * 统一补齐：枚举类加 `@Serializable`（让插件为常量级 @SerialName 生成序列化器）+ 每个常量加
 * `@SerialName("<@JsonValue 值>")`。单一真源仍是 yaml，本步骤是纯机械转写。
 *
 * 解析形态与 `enum.mustache` 输出强耦合：生成器换形态（多行常量/行内注释/小写常量名）时未匹配即抛
 * GradleException（勿静默放过——静默 = 该枚举继续按常量名走 wire，缺陷复发且只在运行期暴露）。
 */
val enumEntryLine = Regex("^(\\s+)([A-Za-z0-9_]+)\\(\"(.*)\"\\)([,;])$")

fun annotateEnumWireValues(outputRoot: Any) {
    val enumFiles =
        fileTree(outputRoot)
            .matching { include("**/model/*.kt") }
            .files
            .filter { "enum class " in it.readText() }
    enumFiles.forEach { file ->
        val rewritten = mutableListOf<String>()
        var annotated = 0
        file.readLines().forEach { line ->
            val m = enumEntryLine.find(line)
            if (m == null) {
                rewritten += line
            } else {
                annotated++
                rewritten += "${m.groupValues[1]}@kotlinx.serialization.SerialName(\"${m.groupValues[3]}\")"
                rewritten += line
            }
        }
        val classIdx = rewritten.indexOfFirst { it.trimStart().startsWith("enum class ") }
        val alreadySerializable = classIdx > 0 && "Serializable" in rewritten[classIdx - 1]
        if (annotated == 0) {
            // 无「常量名("值")」形态：要么本文件枚举已被生成器换形态，要么是非 enum 误捕——一律失败暴露
            throw GradleException("枚举 wire 值转写未命中任何常量：${file.path}（enum.mustache 形态变化，需同步正则）")
        }
        if (!alreadySerializable) {
            val indent = rewritten[classIdx].takeWhile { it == ' ' }
            rewritten.add(classIdx, "$indent@kotlinx.serialization.Serializable")
        }
        file.writeText(rewritten.joinToString("\n") + "\n")
    }
}

// date-time 一律钉成 java.time.Instant（UTC 瞬时，与领域行载体一致）；自由形态对象
// （type: object 无 properties）钉成 kotlinx JsonElement（kotlinx 侧对应 Jackson ObjectNode 的 JSON 树载体）。
// 映射值须用短名 + importMappings 给出全限定名：带点号的值会被当 model 名 sanitize
val openApiGenerateTasks =
    domainApiBasePackages.map { (domain, basePackage) ->
        tasks.register<GenerateTask>("openApiGenerate${domain.replaceFirstChar { it.uppercase() }}") {
            generatorName.set("kotlin-spring")
            inputSpec.set(rootProject.file("openapi/$domain.yaml").absolutePath)
            outputDir.set(
                layout.buildDirectory
                    .dir("generated/openapi/$domain")
                    .get()
                    .asFile.absolutePath,
            )
            apiPackage.set("$basePackage.rest")
            modelPackage.set("$basePackage.model")
            cleanupOutput.set(true)
            typeMappings.set(
                mapOf(
                    // date-time 钉 kotlinx.datetime.Instant（UTC 瞬时；自带 @Serializable——java.time.Instant
                    // 在 kotlinx serialization 无插件内置 serializer，编译实证）；自由形态对象（type: object
                    // 无 properties）钉 kotlinx JsonElement（对应原仓 Jackson ObjectNode 的 JSON 树载体）；
                    // 无 format 的 number 生成器缺省出 BigDecimal（kotlinx 无内置 serializer）——钉 Double
                    // （坐标/评分等标量场景足够；高精度列走字符串契约，本仓 spec 无此形态）。
                    // 映射值必须用短名，全限定名走 importMappings——带点号的值会被当 model 名 sanitize
                    // 成 KotlinxdatetimeInstant（原仓同款坑）
                    "DateTime" to "Instant",
                    "object" to "JsonElement",
                    "number" to "Double",
                ),
            )
            val handWritten = handWrittenSchemas[domain].orEmpty()
            importMappings.set(
                mapOf(
                    "JsonElement" to "kotlinx.serialization.json.JsonElement",
                    "Instant" to "kotlinx.datetime.Instant",
                    // typeMappings 值都会被生成器补 import——基础类型也要给全限定名（缺省输出裸 import Double 即崩）
                    "Double" to "kotlin.Double",
                ) + handWritten.values.associateBy { fqn -> fqn.substringAfterLast('.') },
            )
            schemaMappings.set(handWritten.mapValues { (_, fqn) -> fqn.substringAfterLast('.') })
            configOptions.set(
                mapOf(
                    "interfaceOnly" to "true",
                    "skipDefaultInterface" to "true",
                    "useTags" to "true",
                    "useSpringBoot4" to "true",
                    "useBeanValidation" to "true",
                    "documentationProvider" to "none",
                    // kotlin-spring 生成器 7.25 不支持 serializationLibrary=kotlinx_serialization（静默回退
                    // Jackson 注解，落地实证）——经 additionalModelTypeAnnotations 给全部模型补 @Serializable，
                    // 运行时由 KotlinSerializationJsonHttpMessageConverter 消费；生成物里的 Jackson 注解为
                    // 编译期惰性标注（jackson-annotations compileOnly，converter 面无 Jackson，运行时被忽略）。
                    // AGENTS.md 技术栈"kotlinx_serialization 生成"裁定的落地口径
                    "serializationLibrary" to "kotlinx_serialization",
                    "additionalModelTypeAnnotations" to "@kotlinx.serialization.Serializable",
                    "enumPropertyNaming" to "UPPERCASE",
                    "dateLibrary" to "java8",
                ),
            )
            // 生成器附带的支撑类不要：DefaultExceptionHandler 与平台 GlobalExceptionHandler/信封语义冲突，
            // ApiUtil/Exceptions 仅 skipDefaultInterface=false 场景使用；EnumConverterConfiguration 生成在
            // org.openapitools.configuration（不在 dev.yidafu.kortex 组件扫描基包，运行时不装配）——随生成删除
            doLast {
                fileTree(outputDir.get())
                    .matching {
                        include(
                            "**/ApiUtil.kt",
                            "**/Exceptions.kt",
                            "**/DefaultExceptionHandler.kt",
                            "**/EnumConverterConfiguration.kt",
                        )
                    }.forEach { it.delete() }
                // 枚举 wire 值对齐契约（kotlinx @SerialName——见 annotateEnumWireValues 头注）
                annotateEnumWireValues(outputDir.get())
            }
        }
    }

kotlin {
    sourceSets {
        getByName("main") {
            domainApiBasePackages.keys.forEach { domain ->
                kotlin.srcDir(layout.buildDirectory.dir("generated/openapi/$domain/src/main/kotlin"))
            }
        }
    }
}

// 域任务串行执行：openapi-generator 在 daemon 进程内运行，多域并行挤爆 Metaspace（承原仓定式）
openApiGenerateTasks.zipWithNext().forEach { (prev, next) ->
    next.configure { mustRunAfter(prev) }
}

// 插件自带的裸名 openApiGenerate 是未配置 generatorName 的默认任务（裸跑即
// "generator name must be specified"）：清空其动作，改造为域生成任务的聚合入口
tasks.named("openApiGenerate") {
    actions = emptyList()
    dependsOn(openApiGenerateTasks)
}

tasks.named("compileKotlin") {
    dependsOn(openApiGenerateTasks)
}

dependencies {
    // 生成 DTO 为 @Serializable：serialization-json 必须以 api 传递给消费模块（编译期注解处理已由
    // 本模块 kotlin-serialization 插件完成，消费侧只需运行时/类型面）；时间载体 kotlinx-datetime 同理
    api(libs.kotlinx.serialization.json)
    api(libs.kotlinx.datetime)
    // 手写契约包的横切类型引用（C2 批：message.api 的 KEvent 载体引用 common.actor.ActorSnapshot；
    // 方向 = api → common，不违反「common 不反向依赖 api」裁定，以 api 传递因消费方经 KEvent 透见类型）
    api(project(":kortex-common"))
    // 生成接口/模型的 jakarta 校验注解（版本随 boot BOM platform 传递约束）
    implementation(platform(libs.spring.boot.dependencies))
    compileOnly("jakarta.validation:jakarta.validation-api")
    // 生成模型的 Jackson 注解（生成器固定输出，运行时被 kotlinx converter 忽略——仅编译期符号）
    compileOnly("com.fasterxml.jackson.core:jackson-annotations")
    // 生成的 controller 接口引用 Spring web 注解（@RequestMapping 等）——仅接口形态，运行时由域模块提供
    compileOnly("org.springframework:spring-web")
    compileOnly("org.springframework:spring-context")
}
