package dev.yidafu.kortex.design.modeling.form.core.publish

import dev.yidafu.kortex.design.api.WORK_ORDER_DISPATCH_NODE_KEY
import dev.yidafu.kortex.design.api.model.NodeBindingBlock
import dev.yidafu.kortex.design.api.model.NodeBindingView
import dev.yidafu.kortex.design.modeling.form.core.port.ScriptEvaluator
import dev.yidafu.kortex.design.modeling.form.core.snapshot.SnapshotBlock
import dev.yidafu.kortex.design.modeling.form.core.spec.FieldKeySpecs
import dev.yidafu.kortex.design.modeling.form.domain.table.FormDefRow
import dev.yidafu.kortex.design.modeling.form.domain.table.FormFieldRow
import dev.yidafu.kortex.design.modeling.form.domain.table.FormSource
import dev.yidafu.kortex.design.modeling.form.domain.table.FormStatus
import dev.yidafu.kortex.design.modeling.form.domain.table.FormTableGroupRow
import dev.yidafu.kortex.design.modeling.form.domain.table.TableGroupRole
import dev.yidafu.kortex.dispatch.api.DispatchDslSpec
import dev.yidafu.kortex.dispatch.api.DispatchDslStep
import dev.yidafu.kortex.dispatch.api.DispatcherTypeRegistryPort
import io.kotest.assertions.withClue
import io.kotest.core.spec.IsolationMode
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import java.time.OffsetDateTime
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/*
 *  节点绑定 / 节点分派单测（R15-3——六臂 + 八臂逐条正负例；step 定位 5/6、
 * nodeKey/blockKey 定位断言）。独立表单零回归口径：表组空或未绑流程（userTasks 空）= 双检查跳过。
 */

class Check18Check19Test :
    FunSpec({
        isolationMode = IsolationMode.InstancePerTest

        val now = OffsetDateTime.now()

        // ------------------------------------------------------------ ctx 供源

        fun def(formKey: String = "ff_a") =
            FormDefRow(1L, formKey, "表单", null, null, "20100", FormStatus.DRAFT, 0, false, false, FormSource.CUSTOM, 0, "t", now, "t", now)

        fun groupRow(tableName: String) =
            FormTableGroupRow(1L, "ff_a", tableName, TableGroupRole.MAIN, null, null, tableName, 0, 1, "t", now, "t", now)

        fun field(key: String): FormFieldRow =
            FormFieldRow(
                1L,
                "ff_a",
                key,
                null,
                key,
                "string",
                "input",
                false,
                false,
                false,
                null,
                true,
                null,
                "NONE",
                0,
                null,
                false,
                null,
                0,
                "t",
                now,
                "t",
                now,
            )

        fun ctx(
            userTasks: List<String> = emptyList(),
            nodeBindings: List<NodeBindingView> = emptyList(),
            dispatchSpecs: List<DispatchDslSpec> = emptyList(),
            blocks: List<SnapshotBlock> = listOf(SnapshotBlock("basic", "基本信息", 0), SnapshotBlock("detail", "明细", 1)),
            fields: List<FormFieldRow> = listOf(field("amount")),
            tableGroup: List<FormTableGroupRow> = listOf(groupRow("wo_main")),
            woDispatchSpec: DispatchDslSpec? = null,
        ) = PublishContext(
            def = def().copy(woDispatchSpec = woDispatchSpec),
            rows = fields,
            bindings = emptyList(),
            tableEntries = emptyList(),
            woType = null,
            woTypeLaunchable = true,
            enabledWidget = { null },
            previousFields = null,
            blocks = blocks,
            tableGroup = tableGroup,
            userTasks = userTasks,
            nodeBindings = nodeBindings,
            nodeDispatchSpecs = dispatchSpecs,
        )

        fun binding(
            nodeKey: String,
            vararg blocks: Pair<String, String>,
        ) = NodeBindingView(nodeKey, "userTask", blocks.map { NodeBindingBlock(it.first, it.second) })

        fun spec(
            nodeKey: String,
            steps: List<DispatchDslStep> =
                listOf(
                    DispatchDslStep(dispatcher = "PERSON", op = "REPLACE", runIf = "ALWAYS", config = buildJsonObject { put("user", "a") }),
                ),
            multiPersonStrategy: String? = "RR",
            fallbackChain: List<String>? = listOf("REGION", "SUPERIOR"),
            condition: JsonElement? = null,
            enabled: Boolean = true,
        ) = DispatchDslSpec(nodeKey, steps, multiPersonStrategy, fallbackChain, condition, enabled)

        // ── #18 节点绑定（step="5"）──
        test("#18 独立表单跳过——表组空或未绑流程双臂零回归") {
            // 全量绑定（basic+detail 两块均被引用）+ 分派在场 → 双检查零 issue
            val withTasks =
                ctx(
                    userTasks = listOf("n1"),
                    nodeBindings = listOf(binding("n1", "basic" to "EDIT", "detail" to "VIEW")),
                    dispatchSpecs = listOf(spec("n1")),
                )
            (Check18NodeBindings().check(withTasks).isEmpty()) shouldBe true
            (Check19NodeDispatch(FakeScripts(), null).check(withTasks).isEmpty()) shouldBe true
            // 表组空（独立表单）= 跳过
            val independent =
                PublishContext(
                    def = def(),
                    rows = emptyList(),
                    bindings = emptyList(),
                    tableEntries = emptyList(),
                    woType = null,
                    woTypeLaunchable = true,
                    enabledWidget = { null },
                    previousFields = null,
                    blocks = emptyList(),
                    tableGroup = emptyList(),
                    userTasks = listOf("n1"),
                )
            (Check18NodeBindings().check(independent).isEmpty()) shouldBe true
            (Check19NodeDispatch(FakeScripts(), null).check(independent).isEmpty()) shouldBe true
            // 表组在场但未绑流程（userTasks 空）= 跳过（|| 右臂）
            (Check18NodeBindings().check(ctx(userTasks = emptyList())).isEmpty()) shouldBe true
        }
        test("#18 六臂——未绑块与空数组与块不在目录与模式非法") {
            val issues =
                Check18NodeBindings().check(
                    ctx(
                        userTasks = listOf("n1", "n2", "n3"),
                        nodeBindings = listOf(binding("n1", "ghost_block" to "WEIRD"), binding("n2")),
                    ),
                )
            (Check18NodeBindings().order) shouldBe (18)
            (issues.any { it.message.contains("用户任务节点未绑块") && it.nodeKey == "n3" && it.step == "5" }) shouldBe true
            (issues.any { it.message.contains("空数组") && it.nodeKey == "n2" }) shouldBe true
            (issues.any { it.message.contains("引用块不在块目录") && it.nodeKey == "n1" && it.blockKey == "ghost_block" }) shouldBe true
            (issues.any { it.message.contains("模式非法") && it.blockKey == "ghost_block" }) shouldBe true
            (issues.all { it.checkId == "18" }) shouldBe true
        }
        test("#18 未绑定块 WARN——仅 START 与 HISTORY 可见提示非错误") {
            val issues =
                Check18NodeBindings().check(
                    ctx(userTasks = listOf("n1"), nodeBindings = listOf(binding("n1", "basic" to "VIEW"))),
                )
            val orphan = issues.filter { it.level == "WARN" }
            (orphan.size) shouldBe (1)
            (orphan[0].blockKey) shouldBe ("detail")
            (orphan[0].message.contains("未被任何节点绑定")) shouldBe true
            withClue("绑定完整时零 ERROR：$issues") { (issues.none { it.level == "ERROR" }) shouldBe true }
        }

        // ── #19 节点分派（step="6"）──
        test("#19 独立表单跳过——未绑流程零回归") {
            (Check19NodeDispatch(FakeScripts(), null).check(ctx(userTasks = emptyList())).isEmpty()) shouldBe true
        }
        test("#19 工单族校验不依赖任务节点且仅接受主段变量") {
            val check = Check19NodeDispatch(FakeScripts(), FakeRegistryTypes(setOf("person")))
            val formFields =
                listOf(
                    field("amount"),
                    field("lines").copy(dataType = FieldKeySpecs.DATA_TYPE_SUBTABLE),
                    field("rowAmount").copy(parentFieldKey = "lines"),
                    field("retired").copy(deprecated = true),
                )
            val base = spec(WORK_ORDER_DISPATCH_NODE_KEY)
            val allowed =
                base.copy(
                    condition =
                        buildJsonObject {
                            put("script", "return form.title && form.priority && form.deadlineAt && form.woTypeCode && form.amount")
                        },
                )
            (check.check(ctx(fields = formFields, woDispatchSpec = allowed)).isEmpty()) shouldBe true
            val denied = base.copy(condition = buildJsonObject { put("script", "return form.lines || form.rowAmount || form.retired") })
            val issues = check.check(ctx(fields = formFields, woDispatchSpec = denied))
            (issues.size) shouldBe (3)
            (issues.all { it.step == "6" && it.nodeKey == null && it.message.contains("变量越界") }) shouldBe true
            (check.checkWorkOrder(base, formFields).isEmpty()) shouldBe true
            val tree =
                base.copy(
                    condition =
                        buildJsonObject {
                            put("op", "eq")
                            put("var", "amount")
                            put("value", 2)
                        },
                )
            (check.checkWorkOrder(tree, formFields).isEmpty()) shouldBe true
            val nonObject = base.copy(condition = buildJsonArray {})
            val nonObjectIssue = check.checkWorkOrder(nonObject, formFields).single()
            (nonObjectIssue.message.contains("条件须为")) shouldBe true
            val numericScript = base.copy(condition = buildJsonObject { put("script", 1) })
            val numericIssue = check.checkWorkOrder(numericScript, formFields).single()
            (numericIssue.message.contains("字符串脚本")) shouldBe true
            val malformed = base.copy(condition = buildJsonObject { put("script", buildJsonArray {}) }, enabled = false)
            val malformedIssues = check.checkWorkOrder(malformed, formFields)
            (malformedIssues.size) shouldBe (2)
            (malformedIssues.any { it.message.contains("不可停用") }) shouldBe true
            (malformedIssues.any { it.message.contains("字符串脚本") }) shouldBe true
        }
        test("#19 无分派配置——缺 spec 与禁用 spec 与空 steps 三形态") {
            val check = Check19NodeDispatch(FakeScripts(), null)
            (check.order) shouldBe (19)
            val missing = check.check(ctx(userTasks = listOf("n1", "n2"), dispatchSpecs = listOf(spec("n1"))))
            (missing.single().message.contains("无分派配置")) shouldBe true
            (missing.single().nodeKey) shouldBe ("n2")
            (missing.single().step) shouldBe ("6")
            val disabled = check.check(ctx(userTasks = listOf("n1"), dispatchSpecs = listOf(spec("n1", enabled = false))))
            (disabled.single().message.contains("无分派配置")) shouldBe true
            val emptySteps = check.check(ctx(userTasks = listOf("n1"), dispatchSpecs = listOf(spec("n1", steps = emptyList()))))
            (emptySteps.single().message.contains("无分派配置")) shouldBe true
        }
        test("#19 validateSpec 单源——op 非法与 INTERSECT 首步与多人策略与兜底链与 config 非 object") {
            val bad =
                spec(
                    "n1",
                    steps =
                        listOf(
                            DispatchDslStep(
                                dispatcher = "PERSON",
                                op = "INTERSECT",
                                runIf = "ALWAYS",
                                config = buildJsonObject { put("user", "a") },
                            ),
                            DispatchDslStep(dispatcher = "PERSON", op = "XOR", runIf = "SOMETIMES", config = JsonPrimitive("oops")),
                        ),
                    multiPersonStrategy = "BOSS",
                    fallbackChain = listOf("MOON"),
                )
            val issues = Check19NodeDispatch(FakeScripts(), null).check(ctx(userTasks = listOf("n1"), dispatchSpecs = listOf(bad)))
            val messages = issues.map { it.message }
            withClue("实际：$messages") { (messages.any { it.contains("INTERSECT") }) shouldBe true }
            (messages.any { it.contains("op 非法") }) shouldBe true
            (messages.any { it.contains("runIf 非法") }) shouldBe true
            (messages.any { it.contains("多人策略非法") }) shouldBe true
            (messages.any { it.contains("兜底链非法") }) shouldBe true
            (messages.any { it.contains("config 须为 object") }) shouldBe true
            (issues.all { it.checkId == "19" && it.level == "ERROR" }) shouldBe true
        }
        test("#19 条件编译与变量越界——compile 注入与字段引用集") {
            val compileFail =
                spec("n1", condition = buildJsonObject { put("script", "return ===") })
            val issues = Check19NodeDispatch(FakeScripts(), null).check(ctx(userTasks = listOf("n1"), dispatchSpecs = listOf(compileFail)))
            (issues.any { it.message.contains("脚本编译失败") }) shouldBe true
            val outOfBound =
                spec("n1", condition = buildJsonObject { put("script", "return form.nosuch > 1") })
            val bound = Check19NodeDispatch(FakeScripts(), null).check(ctx(userTasks = listOf("n1"), dispatchSpecs = listOf(outOfBound)))
            (bound.any { it.message.contains("变量越界") }) shouldBe true
            // 白名单内变量 = 通过（字段键 amount）
            val okScript = spec("n1", condition = buildJsonObject { put("script", "return form.amount > 1") })
            val ok = Check19NodeDispatch(FakeScripts(), null).check(ctx(userTasks = listOf("n1"), dispatchSpecs = listOf(okScript)))
            withClue("白名单内变量零 issue：$ok") { (ok.isEmpty()) shouldBe true }
        }
        test("#19 分派器类型注册臂——未注册拦与注册表缺位降级跳过") {
            val unknown =
                spec("n1", steps = listOf(DispatchDslStep(dispatcher = "TELEPORT", config = buildJsonObject { put("user", "a") })))
            val gated =
                Check19NodeDispatch(
                    FakeScripts(),
                    FakeRegistryTypes(setOf("person")),
                ).check(ctx(userTasks = listOf("n1"), dispatchSpecs = listOf(unknown)))
            (gated.any { it.message.contains("未注册/停用") }) shouldBe true
            val degraded = Check19NodeDispatch(FakeScripts(), null).check(ctx(userTasks = listOf("n1"), dispatchSpecs = listOf(unknown)))
            withClue("注册表缺位 = 臂跳过") { (degraded.none { it.message.contains("未注册/停用") }) shouldBe true }
            // 归一小写连字符命中：ORG → org
            val org = spec("n1", steps = listOf(DispatchDslStep(dispatcher = "ORG", config = buildJsonObject { put("orgKey", "d") })))
            val pass =
                Check19NodeDispatch(
                    FakeScripts(),
                    FakeRegistryTypes(setOf("org")),
                ).check(ctx(userTasks = listOf("n1"), dispatchSpecs = listOf(org)))
            withClue("实际：$pass") { (pass.none { it.level == "ERROR" }) shouldBe true }
        }
        test("#19 兜底链全空 ERROR——动态来源空兜底拒绝发布（S1 接线收紧）") {
            val noFallback = spec("n1", fallbackChain = null)
            val issues =
                Check19NodeDispatch(FakeScripts(), null).check(ctx(userTasks = listOf("n1"), dispatchSpecs = listOf(noFallback)))
            val error = issues.filter { it.level == "ERROR" }
            (error.size) shouldBe (1)
            (error[0].nodeKey) shouldBe ("n1")
            withClue("文案带修复指引：${error[0].message}") { (error[0].message.contains("兜底链")) shouldBe true }
            // 空链（非 null）同臂——isNullOrEmpty 空集形态
            val emptyChain = spec("n1", fallbackChain = emptyList())
            val emptyIssues =
                Check19NodeDispatch(FakeScripts(), null).check(ctx(userTasks = listOf("n1"), dispatchSpecs = listOf(emptyChain)))
            (emptyIssues.count { it.level == "ERROR" }) shouldBe (1)
        }
        test("#19 兜底链全空——静态非空来源静默，动态来源仍拦截") {
            val check = Check19NodeDispatch(FakeScripts(), null)
            // 指名人员非空：候选由配置确定，兜底链空属正常 → 无 issue
            val staticPerson =
                spec(
                    "n1",
                    steps =
                        listOf(
                            DispatchDslStep(
                                dispatcher = "PERSON",
                                config = buildJsonObject { put("usernames", buildJsonArray { add("demo-alice") }) },
                            ),
                        ),
                    fallbackChain = null,
                )
            val silent = check.check(ctx(userTasks = listOf("n1"), dispatchSpecs = listOf(staticPerson)))
            withClue("静态非空来源不应拦截：$silent") { (silent.none { it.level == "ERROR" }) shouldBe true }
            // 多项全过 = all 循环回边（单项样本不触达——kover 分支位）
            val multiPass =
                spec(
                    "n1",
                    steps =
                        listOf(
                            DispatchDslStep(
                                dispatcher = "PERSON",
                                config =
                                    buildJsonObject {
                                        put(
                                            "usernames",
                                            buildJsonArray {
                                                add("demo-alice")
                                                add("demo-bob")
                                            },
                                        )
                                    },
                            ),
                        ),
                    fallbackChain = null,
                )
            withClue("多项全非空白 = 静态") {
                (
                    check.check(ctx(userTasks = listOf("n1"), dispatchSpecs = listOf(multiPass))).none {
                        it.level ==
                            "ERROR"
                    }
                ) shouldBe
                    true
            }
            // 动态检索（org）：候选可能耗尽 → 仍拦截（ERROR）
            val dynamic =
                spec(
                    "n1",
                    steps = listOf(DispatchDslStep(dispatcher = "ORG", config = buildJsonObject { put("orgKey", "kx-ops") })),
                    fallbackChain = null,
                )
            (check.check(ctx(userTasks = listOf("n1"), dispatchSpecs = listOf(dynamic))).count { it.level == "ERROR" }) shouldBe (1)
            // 评审 F4 摘除 fieldKey 死键臂：分派器 configSchema 无此键消费方 → 保守按可耗尽告警（不再静默）
            val fieldRef =
                spec(
                    "n1",
                    steps = listOf(DispatchDslStep(dispatcher = "EXPRESSION", config = buildJsonObject { put("fieldKey", "amount") })),
                    fallbackChain = null,
                )
            val fieldIssues =
                check.check(
                    ctx(
                        userTasks = listOf("n1"),
                        dispatchSpecs = listOf(fieldRef),
                        fields = listOf(field("amount").copy(requiredFlag = true)),
                    ),
                )
            withClue("死键不再静默：$fieldIssues") { (fieldIssues.count { it.level == "ERROR" }) shouldBe (1) }
            // 评审 F3 收窄：数组含空白串项 = 形态垃圾，保守告警
            val blankItem =
                spec(
                    "n1",
                    steps =
                        listOf(
                            DispatchDslStep(
                                dispatcher = "PERSON",
                                config =
                                    buildJsonObject {
                                        put(
                                            "usernames",
                                            buildJsonArray {
                                                add("demo-alice")
                                                add(" ")
                                            },
                                        )
                                    },
                            ),
                        ),
                    fallbackChain = null,
                )
            withClue("空白串项保守告警") {
                (
                    check.check(ctx(userTasks = listOf("n1"), dispatchSpecs = listOf(blankItem))).count {
                        it.level ==
                            "ERROR"
                    }
                ) shouldBe
                    (1)
            }
            // 评审 F3 探针收口（kover 分支位）：config 缺省 null → 可耗尽告警
            val nullConfig = spec("n1", steps = listOf(DispatchDslStep(dispatcher = "ORG")), fallbackChain = null)
            withClue("null config 可耗尽") {
                (
                    check.check(ctx(userTasks = listOf("n1"), dispatchSpecs = listOf(nullConfig))).count {
                        it.level ==
                            "ERROR"
                    }
                ) shouldBe
                    (1)
            }
            // target_username 字符串标量双臂：非空白 = 静态静默 / 空白 = 保守告警
            val scalarTarget =
                spec(
                    "n1",
                    steps = listOf(DispatchDslStep(dispatcher = "PERSON", config = buildJsonObject { put("target_username", "demo-bob") })),
                    fallbackChain = null,
                )
            withClue("非空白标量指名 = 静态") {
                (
                    check.check(ctx(userTasks = listOf("n1"), dispatchSpecs = listOf(scalarTarget))).none {
                        it.level ==
                            "ERROR"
                    }
                ) shouldBe
                    true
            }
            val blankTarget =
                spec(
                    "n1",
                    steps = listOf(DispatchDslStep(dispatcher = "PERSON", config = buildJsonObject { put("target_username", " ") })),
                    fallbackChain = null,
                )
            withClue("空白标量保守告警") {
                (
                    check.check(ctx(userTasks = listOf("n1"), dispatchSpecs = listOf(blankTarget))).count {
                        it.level ==
                            "ERROR"
                    }
                ) shouldBe
                    (1)
            }
            // usernames 空数组 = isNotEmpty 臂 false → 可耗尽告警
            val emptyArray =
                spec(
                    "n1",
                    steps =
                        listOf(
                            DispatchDslStep(dispatcher = "PERSON", config = buildJsonObject { put("usernames", buildJsonArray { }) }),
                        ),
                    fallbackChain = null,
                )
            withClue("空数组可耗尽") {
                (check.check(ctx(userTasks = listOf("n1"), dispatchSpecs = listOf(emptyArray))).count { it.level == "ERROR" }) shouldBe
                    (1)
            }
            // 数组含非字符串元素（对象项——API 直写形态）→ 保守告警
            val objectItem =
                spec(
                    "n1",
                    steps =
                        listOf(
                            DispatchDslStep(
                                dispatcher = "PERSON",
                                config = buildJsonObject { put("usernames", buildJsonArray { add(buildJsonObject { }) }) },
                            ),
                        ),
                    fallbackChain = null,
                )
            withClue("对象项保守告警") {
                (
                    check.check(ctx(userTasks = listOf("n1"), dispatchSpecs = listOf(objectItem))).count {
                        it.level ==
                            "ERROR"
                    }
                ) shouldBe
                    (1)
            }
            // 数组含 JSON null 项（contentOrNull 空）→ 保守告警
            val nullItem =
                spec(
                    "n1",
                    steps =
                        listOf(
                            DispatchDslStep(
                                dispatcher = "PERSON",
                                config =
                                    buildJsonObject {
                                        put(
                                            "usernames",
                                            buildJsonArray { add(JsonNull) },
                                        )
                                    },
                            ),
                        ),
                    fallbackChain = null,
                )
            withClue("JSON null 项保守告警") {
                (
                    check.check(ctx(userTasks = listOf("n1"), dispatchSpecs = listOf(nullItem))).count {
                        it.level ==
                            "ERROR"
                    }
                ) shouldBe
                    (1)
            }
            // JSON null 标量值（JsonNull 也是 JsonPrimitive——contentOrNull 空 = 保守告警）
            val nullScalar =
                spec(
                    "n1",
                    steps =
                        listOf(
                            DispatchDslStep(dispatcher = "PERSON", config = buildJsonObject { put("target_username", JsonNull) }),
                        ),
                    fallbackChain = null,
                )
            withClue("JSON null 标量保守告警") {
                (
                    check.check(ctx(userTasks = listOf("n1"), dispatchSpecs = listOf(nullScalar))).count {
                        it.level ==
                            "ERROR"
                    }
                ) shouldBe
                    (1)
            }
            // usernames 值为 JSON 对象（既非数组亦非标量——API 直写形态）→ 保守告警
            val objectValue =
                spec(
                    "n1",
                    steps =
                        listOf(
                            DispatchDslStep(
                                dispatcher = "PERSON",
                                config = buildJsonObject { put("usernames", buildJsonObject { }) },
                            ),
                        ),
                    fallbackChain = null,
                )
            withClue("对象值保守告警") {
                (
                    check.check(ctx(userTasks = listOf("n1"), dispatchSpecs = listOf(objectValue))).count {
                        it.level ==
                            "ERROR"
                    }
                ) shouldBe
                    (1)
            }
        }
    })

// ------------------------------------------------------------ fakes

/** 编译 fake（"return ===" 判编译失败——与 #9 求值底座同缝形态） */
private class FakeScripts : ScriptEvaluator {
    override fun compile(script: String): String? = if (script.contains("===")) "语法错误" else null

    override fun evaluate(
        script: String,
        variables: Map<String, Any?>,
    ): Any? = null
}

/** 分派器类型注册 fake（归一后小写连字符集） */
private class FakeRegistryTypes(
    private val keys: Set<String>,
) : DispatcherTypeRegistryPort {
    override fun registered(): Set<String> = keys
}
