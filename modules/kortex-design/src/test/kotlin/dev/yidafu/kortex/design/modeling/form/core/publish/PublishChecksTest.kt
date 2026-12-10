package dev.yidafu.kortex.design.modeling.form.core.publish

import dev.yidafu.kortex.common.spi.PluginStateSource
import dev.yidafu.kortex.common.spi.SpiRegistry
import dev.yidafu.kortex.common.spi.SpiTypeKeys
import dev.yidafu.kortex.design.api.model.DriftStatus
import dev.yidafu.kortex.design.api.model.PgColumnType
import dev.yidafu.kortex.design.api.model.TableRole
import dev.yidafu.kortex.design.api.model.TableStatus
import dev.yidafu.kortex.design.modeling.form.core.snapshot.SnapshotBlock
import dev.yidafu.kortex.design.modeling.form.core.snapshot.SnapshotField
import dev.yidafu.kortex.design.modeling.form.domain.table.FieldBindingRow
import dev.yidafu.kortex.design.modeling.form.domain.table.FormDefRow
import dev.yidafu.kortex.design.modeling.form.domain.table.FormFieldRow
import dev.yidafu.kortex.design.modeling.form.domain.table.FormSource
import dev.yidafu.kortex.design.modeling.form.domain.table.FormStatus
import dev.yidafu.kortex.design.modeling.form.domain.table.FormWidgetRow
import dev.yidafu.kortex.design.modeling.form.domain.table.WidgetSource
import dev.yidafu.kortex.design.modeling.form.domain.table.WidgetStatus
import dev.yidafu.kortex.design.modeling.table.domain.table.ColumnDef
import dev.yidafu.kortex.design.modeling.table.domain.table.TableRegistryRow
import dev.yidafu.kortex.design.modeling.table.domain.table.TableStructure
import dev.yidafu.kortex.design.wotype.domain.table.WoTypeRow
import dev.yidafu.kortex.design.wotype.domain.table.WoTypeSource
import dev.yidafu.kortex.design.wotype.domain.table.WoTypeStatus
import dev.yidafu.kortex.flow.api.ApprovalTemplateReadPort
import dev.yidafu.kortex.flow.api.ApprovalTemplateRef
import dev.yidafu.kortex.runtime.api.FormDataReadContext
import dev.yidafu.kortex.runtime.api.FormDataReadHandler
import dev.yidafu.kortex.runtime.api.FormDataWriteContext
import dev.yidafu.kortex.runtime.api.FormDataWriteHandler
import dev.yidafu.kortex.runtime.api.GateBindingView
import dev.yidafu.kortex.runtime.api.PublishConfigView
import dev.yidafu.kortex.sla.api.SlaPolicyExistencePort
import io.kotest.core.spec.IsolationMode
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import java.time.OffsetDateTime
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

class PublishChecksTest :
    FunSpec({
        isolationMode = IsolationMode.InstancePerTest

        val now = OffsetDateTime.now()

        fun def(woTypeCode: String? = "010203") =
            FormDefRow(1L, "f", "表单", null, null, woTypeCode, FormStatus.DRAFT, 0, false, false, FormSource.CUSTOM, 0, "t", now, "t", now)

        fun field(
            key: String,
            dataType: String = "string",
            widget: String = "input",
            parent: String? = null,
            semanticRole: String? = null,
            groupName: String? = null,
            extJson: JsonElement? = null,
        ): FormFieldRow =
            FormFieldRow(
                1L,
                "f",
                key,
                parent,
                key,
                dataType,
                widget,
                false,
                false,
                false,
                null,
                true,
                semanticRole,
                "NONE",
                0,
                groupName,
                false,
                extJson,
                0,
                "t",
                now,
                "t",
                now,
            )

        fun binding(
            fieldKey: String,
            tableName: String = "wo_x",
            columnName: String = "col",
        ): FieldBindingRow = FieldBindingRow(1L, "f", fieldKey, tableName, columnName)

        fun registry(
            tableName: String = "wo_x",
            status: TableStatus = TableStatus.ACTIVE,
            drift: DriftStatus = DriftStatus.CONSISTENT,
            owner: String? = "f",
            columns: List<ColumnDef> = listOf(ColumnDef("col", PgColumnType.VARCHAR, length = 64)),
        ): TableRegistryRow =
            TableRegistryRow(
                1L,
                tableName,
                null,
                status,
                TableRole.MAIN,
                false,
                1,
                owner,
                TableStructure(columns),
                drift,
                null,
                0,
                "t",
                now,
                now,
            )

        fun woType(
            level: Int = 3,
            prefix: String? = "ABCD",
            status: WoTypeStatus = WoTypeStatus.ENABLED,
        ): WoTypeRow = WoTypeRow(1L, "010203", "三类", level, "010200", 0, status, prefix, WoTypeSource.CUSTOM, 0, "t", now, "t", now)

        fun widgetRow(
            key: String,
            dataTypes: List<String> = listOf("string"),
        ): FormWidgetRow =
            FormWidgetRow(
                1L,
                key,
                key,
                null,
                null,
                null,
                0,
                dataTypes,
                null,
                null,
                null,
                null,
                WidgetSource.BUILTIN,
                null,
                WidgetStatus.ENABLED,
                0,
                "t",
                now,
                "t",
                now,
            )

        fun ctx(
            def: FormDefRow = def(),
            rows: List<FormFieldRow> = listOf(field("a")),
            bindings: List<FieldBindingRow> = listOf(binding("a")),
            entries: List<TableRegistryRow> = listOf(registry()),
            woType: WoTypeRow? = woType(),
            launchable: Boolean = true,
            widgetLookup: (String) -> FormWidgetRow? = { widgetRow(it) },
            previous: List<SnapshotField>? = null,
            blocks: List<SnapshotBlock> = emptyList(),
        ) = PublishContext(def, rows, bindings, entries, woType, launchable, widgetLookup, previous, blocks)

        // ── #1 键合法 ──
        test("#1 合法通过与非法拦截") {
            (Check01Keys().check(ctx(rows = listOf(field("ok_key")))).isEmpty()) shouldBe true
            val issues = Check01Keys().check(ctx(rows = listOf(field("Bad"))))
            (issues.first().checkId) shouldBe ("1")
            (issues.first().level) shouldBe ("ERROR")
        }

        // ── #2 不可变 ──
        test("#2 上版对照") {
            val prev = listOf(SnapshotField("a", "a", "integer", "number-input"))
            (
                Check02Immutability()
                    .check(
                        ctx(rows = listOf(field("a", dataType = "integer", widget = "number-input")), previous = prev),
                    ).isEmpty()
            ) shouldBe true
            val issues = Check02Immutability().check(ctx(rows = listOf(field("a")), previous = prev))
            (issues.single().message) shouldBe ("已发布字段 dataType 不可变：a（integer → string）")
            (Check02Immutability().check(ctx(previous = null)).isEmpty()) shouldBe true
        }

        // ── #3/#4 绑定与前缀 ──
        test("#3-4 四守卫与前缀缺失") {
            (Check03Binding().check(ctx(def = def(woTypeCode = null))).single().checkId) shouldBe ("4")
            (Check03Binding().check(ctx(woType = null)).single().checkId) shouldBe ("4")
            (Check03Binding().check(ctx(woType = woType(level = 1))).single().checkId) shouldBe ("4")
            (Check03Binding().check(ctx(launchable = false)).single().checkId) shouldBe ("4")
            (Check03Binding().check(ctx(woType = woType(prefix = null))).single().checkId) shouldBe ("3")
            (Check03Binding().check(ctx()).isEmpty()) shouldBe true
        }

        // ── #5 组件兼容 ──
        test("#5 组件缺失与类型不兼容") {
            (Check05WidgetCompat().check(ctx(widgetLookup = { null })).first().checkId) shouldBe ("5")
            (
                Check05WidgetCompat()
                    .check(
                        ctx(rows = listOf(field("a", dataType = "datetime")), widgetLookup = { widgetRow(it, listOf("string")) }),
                    ).first()
                    .checkId
            ) shouldBe ("5")
            (Check05WidgetCompat().check(ctx()).isEmpty()) shouldBe true
        }

        // ── #7 子表两层 ──
        test("#7 子表嵌套三形态") {
            (Check07Subtable().check(ctx(rows = listOf(field("c", parent = "gone")))).first().checkId) shouldBe ("7")
            (Check07Subtable().check(ctx(rows = listOf(field("p"), field("c", parent = "p")))).first().checkId) shouldBe ("7")
            (
                Check07Subtable()
                    .check(
                        ctx(
                            rows =
                                listOf(
                                    field("s", dataType = "subtable"),
                                    field("s.c1", dataType = "subtable", parent = "s"),
                                    field("s.c1.d", parent = "s.c1"),
                                ),
                        ),
                    ).first()
                    .checkId
            ) shouldBe ("7")
            (
                Check07Subtable()
                    .check(
                        ctx(rows = listOf(field("s", dataType = "subtable"), field("s.c", parent = "s"))),
                    ).isEmpty()
            ) shouldBe true
            (Check07Subtable().check(ctx(rows = listOf(field("a")))).isEmpty()) shouldBe true
        }

        // ── #8 条件引用 ──
        test("#8 条件引用存在性") {
            val ext =
                buildJsonObject {
                    put("requiredCondition", buildJsonObject { put("field", "b") })
                }
            (Check08Conditions().check(ctx(rows = listOf(field("a", extJson = ext), field("b")))).isEmpty()) shouldBe true
            val issues = Check08Conditions().check(ctx(rows = listOf(field("a", extJson = ext))))
            (issues.single().checkId) shouldBe ("8")
            (issues.single().message.contains("条件引用字段不存在：b")) shouldBe true
            (Check08Conditions().check(ctx(rows = listOf(field("a")))).isEmpty()) shouldBe true
        }
        test("#8 结构形态族（数组与非字符串值与纯标量与嵌套对象）") {
            // 数组成员 + fieldKey 引用（field 键为假、fieldKey 为真的短路侧）
            val arrayExt =
                buildJsonObject {
                    put(
                        "conditions",
                        JsonArray(listOf(buildJsonObject { put("fieldKey", "gone") })),
                    )
                }
            (Check08Conditions().check(ctx(rows = listOf(field("a", extJson = arrayExt)))).size) shouldBe (1)
            // field 键非字符串值（数值）——不按引用收集，递归下钻到标量空集
            val numExt = buildJsonObject { put("linkage", buildJsonObject { put("field", 1) }) }
            (Check08Conditions().check(ctx(rows = listOf(field("a", extJson = numExt)))).isEmpty()) shouldBe true
            // 纯标量 ext（非对象——单字段键直接排除）
            (Check08Conditions().check(ctx(rows = listOf(field("a", extJson = JsonPrimitive(1))))).isEmpty()) shouldBe true
            // field 键值为对象（非原始类型）——is JsonPrimitive 假臂，下钻递归
            val objExt = buildJsonObject { put("linkage", buildJsonObject { put("field", buildJsonObject { put("field", "deep") }) }) }
            (Check08Conditions().check(ctx(rows = listOf(field("a", extJson = objExt)))).size) shouldBe (1)
            // 深层嵌套对象引用 + 无关键（else 递归臂）
            val deepExt =
                buildJsonObject {
                    put("linkage", buildJsonObject { put("target", buildJsonObject { put("field", "zzz") }) })
                }
            (Check08Conditions().check(ctx(rows = listOf(field("a", extJson = deepExt)))).size) shouldBe (1)
        }

        // ── #10 截止标记 ──
        test("#10 截止标记兜底") {
            (
                Check10Deadline()
                    .check(
                        ctx(rows = listOf(field("dl", dataType = "string", semanticRole = "deadline"))),
                    ).first()
                    .checkId
            ) shouldBe ("10")
            (
                Check10Deadline()
                    .check(
                        ctx(rows = listOf(field("dl", dataType = "datetime", semanticRole = "deadline"))),
                    ).isEmpty()
            ) shouldBe true
        }

        // ── #11 漂移闸 ──
        test("#11 漂移与状态") {
            (Check11SchemaDrift().check(ctx(entries = listOf(registry(status = TableStatus.DRAFT)))).first().checkId) shouldBe ("11")
            val driftIssue = Check11SchemaDrift().check(ctx(entries = listOf(registry(drift = DriftStatus.NOT_CHECKED)))).first()
            (driftIssue.message.contains("drift-check")) shouldBe true
            (Check11SchemaDrift().check(ctx(entries = listOf(registry()))).isEmpty()) shouldBe true
            (Check11SchemaDrift().check(ctx(entries = emptyList())).isEmpty()) shouldBe true
        }

        // ── #12 绑定完备性 ──
        test("#12 五类拦截与豁免") {
            (Check12Bindings().check(ctx(bindings = emptyList())).first().checkId) shouldBe ("12") // 未绑定
            (Check12Bindings().check(ctx(entries = emptyList())).first().checkId) shouldBe ("12") // 表未注册
            // 非 ACTIVE
            (Check12Bindings().check(ctx(entries = listOf(registry(status = TableStatus.DRAFT)))).first().checkId) shouldBe ("12")
            (Check12Bindings().check(ctx(entries = listOf(registry(owner = "other")))).first().checkId) shouldBe ("12") // 跨 form_key
            (
                Check12Bindings()
                    .check(ctx(entries = listOf(registry(columns = listOf(ColumnDef("zzz", PgColumnType.TEXT))))))
                    .first()
                    .checkId
            ) shouldBe ("12") // 列不存在
            (
                Check12Bindings()
                    .check(ctx(rows = listOf(field("a", dataType = "datetime")), entries = listOf(registry())))
                    .first()
                    .checkId
            ) shouldBe ("12") // 类型不相容
            // subtable 字段豁免列绑定（整表绑定随绑定编辑器批定案）——其余绑定齐备即整体通过
            (Check12Bindings().check(ctx(rows = listOf(field("a"), field("sub", dataType = "subtable")))).isEmpty()) shouldBe true
        }

        // ── #13 块归属（R13 表单侧三条；C7 P6.3）──
        test("#13 空目录与未归属与引用不存在") {
            // 目录空（layout 无 blocks 段或空数组 → ctx.blocks 空）→ 单 issue 短路
            val empty = Check13Blocks().check(ctx())
            (empty.single().checkId) shouldBe ("13")
            (empty.single().message) shouldBe ("表单未定义内容块")
            // 根级字段无 groupName → 未归属
            val unassigned = Check13Blocks().check(ctx(blocks = listOf(SnapshotBlock("main", "主区", 1))))
            (unassigned.single().message) shouldBe ("字段未归属内容块：a")
            (unassigned.single().fieldKey) shouldBe ("a")
            // groupName 不在目录 → 引用不存在
            val unknown =
                Check13Blocks().check(
                    ctx(blocks = listOf(SnapshotBlock("main", "主区", 1)), rows = listOf(field("a", groupName = "ghost"))),
                )
            (unknown.single().message) shouldBe ("字段引用块不存在：a → ghost")
            (unknown.single().fieldKey) shouldBe ("a")
        }
        test("#13 归属齐备与子表容器整块") {
            val blocks = listOf(SnapshotBlock("apply", "申请区", 1), SnapshotBlock("items", "明细区", 2))
            // 根级字段（主表叶子 + subtable 容器）全归属 → 通过
            Check13Blocks()
                .check(
                    ctx(
                        blocks = blocks,
                        rows = listOf(field("a", groupName = "apply"), field("sub", dataType = "subtable", groupName = "items")),
                    ),
                ).isEmpty() shouldBe true
            // 子表列随容器整块归属（R13-d）：叶子无 groupName 不拦、有 groupName（悬空亦然）不单独校验
            Check13Blocks()
                .check(
                    ctx(
                        blocks = blocks,
                        rows =
                            listOf(
                                field("sub", dataType = "subtable", groupName = "items"),
                                field("sub.c", parent = "sub"),
                                field("sub.d", parent = "sub", groupName = "gone"),
                            ),
                    ),
                ).isEmpty() shouldBe true
        }
        test("issue 线形态") {
            val issue = Check01Keys().check(ctx(rows = listOf(field("Bad")))).first()
            (issue.fieldKey) shouldBe ("Bad")
            (issue.level) shouldBe ("ERROR")
        }

        // ── 接管键备案（①发布期备案闸；C9）──

        fun spiRegistry(vararg entries: Pair<String, Any>): SpiRegistry {
            val registry = SpiRegistry(PluginStateSource { true })
            for ((key, impl) in entries) {
                registry.register(key.substringBefore('@'), key.substringAfter('@'), impl)
            }
            return registry
        }

        fun writeHandler(key: String): FormDataWriteHandler =
            object : FormDataWriteHandler {
                override val writeKey: String = key

                override fun write(ctx: FormDataWriteContext) = Unit
            }

        fun readHandler(key: String): FormDataReadHandler =
            object : FormDataReadHandler {
                override val readKey: String = key

                override fun read(ctx: FormDataReadContext) = JsonObject(emptyMap())
            }
        test("#14 备案通过臂——声明键在 SpiRegistry 即通过") {
            val check = Check14TakeoverKeys(spiRegistry())
            (check.order) shouldBe (14)
            val registered =
                spiRegistry(
                    "${SpiTypeKeys.FORM_DATA_WRITE}@demo-order-write" to writeHandler("demo-order-write"),
                    "${SpiTypeKeys.FORM_DATA_READ}@demo-order-read" to readHandler("demo-order-read"),
                )
            val configured =
                ctx(def = def().copy(publishConfig = PublishConfigView(dataWriteKey = "demo.order_write", dataReadKey = "demo.order-read")))
            (Check14TakeoverKeys(registered).check(configured).isEmpty()) shouldBe true
        }
        test("#14 未备案臂——写读两侧未备案各产 ERROR（键归一同规约）") {
            val check = Check14TakeoverKeys(spiRegistry())
            val issues =
                check.check(
                    ctx(def = def().copy(publishConfig = PublishConfigView(dataWriteKey = "demo.order_write", dataReadKey = "nope.read"))),
                )
            (issues.size) shouldBe (2)
            (issues.all { it.checkId == "14" }) shouldBe true
            (issues.all { it.level == "ERROR" }) shouldBe true
            (issues.any { it.message.contains("写接管键未备案") && it.message.contains("demo-order-write") }) shouldBe true
            (issues.any { it.message.contains("读接管键未备案") && it.message.contains("nope-read") }) shouldBe true
        }
        test("#14 无接管键跳过臂——声明全空默认通道零 issue") {
            val check = Check14TakeoverKeys(spiRegistry())
            (check.check(ctx(def = def())).isEmpty()) shouldBe true
            // 仅 slaKey/escalationKey 策略声明（非 SPI 接管键）同臂跳过
            (
                check
                    .check(ctx(def = def().copy(publishConfig = PublishConfigView(slaKey = "p1", escalationKey = "e1"))))
                    .isEmpty()
            ) shouldBe true
        }

        // ── SLA 策略键存在性（发布期存在性闸；Check14 跨域排除面姊妹闸——评审收口批）──

        /** 存在性端口桩（missing 集内键 = 未在场；其余 = 在场） */
        fun existencePort(
            missingSla: Set<String> = emptySet(),
            missingEscalation: Set<String> = emptySet(),
        ): SlaPolicyExistencePort =
            object : SlaPolicyExistencePort {
                override fun missingSlaKeys(keys: Collection<String>): Set<String> = keys.filter { it in missingSla }.toSet()

                override fun missingEscalationKeys(keys: Collection<String>): Set<String> = keys.filter { it in missingEscalation }.toSet()
            }
        test("#15 双键在场通过臂——注册表命中零 issue（停用行在注册表同过——存在性非可用性）") {
            val check = Check15SlaPolicyKeys(existencePort())
            (check.order) shouldBe (15)
            (
                check
                    .check(ctx(def = def().copy(publishConfig = PublishConfigView(slaKey = "p1", escalationKey = "e1"))))
                    .isEmpty()
            ) shouldBe true
        }
        test("#15 未在场臂——slaKey 与 escalationKey 查无各产 ERROR（单侧缺只产单条）") {
            val check = Check15SlaPolicyKeys(existencePort(missingSla = setOf("p1"), missingEscalation = setOf("e1")))
            val both = check.check(ctx(def = def().copy(publishConfig = PublishConfigView(slaKey = "p1", escalationKey = "e1"))))
            (both.size) shouldBe (2)
            (both.all { it.checkId == "15" && it.level == "ERROR" }) shouldBe true
            (both.any { it.message.contains("SLA 策略键未在场") && it.message.contains("p1") }) shouldBe true
            (both.any { it.message.contains("升级链键未在场") && it.message.contains("e1") }) shouldBe true
            val partial =
                check.check(ctx(def = def().copy(publishConfig = PublishConfigView(slaKey = "ok", escalationKey = "e1"))))
            (partial.size) shouldBe (1)
            (partial.single().message.contains("升级链键未在场")) shouldBe true
        }
        test("#15 无声明跳过臂——默认配置零 issue（接管键声明不触发本闸）") {
            val check = Check15SlaPolicyKeys(existencePort())
            (check.check(ctx(def = def())).isEmpty()) shouldBe true
            (
                check
                    .check(ctx(def = def().copy(publishConfig = PublishConfigView(dataWriteKey = "demo.order_write"))))
                    .isEmpty()
            ) shouldBe true
            // 仅 escalationKey 声明（slaKey 缺位）同走存在性判定（分支补臂）
            val escalationOnly =
                check.check(ctx(def = def().copy(publishConfig = PublishConfigView(escalationKey = "e1"))))
            (escalationOnly.isEmpty()) shouldBe true
        }
        test("#15 端口缺位 fail-closed 臂——声明键在场而 SLA 域未装配 = ERROR 不静默放行") {
            val issues =
                Check15SlaPolicyKeys(existence = null)
                    .check(ctx(def = def().copy(publishConfig = PublishConfigView(slaKey = "p1", escalationKey = "e1"))))
            (issues.size) shouldBe (2)
            (issues.all { it.checkId == "15" && it.message.contains("端口缺位") }) shouldBe true
            // 无声明 + 端口缺位仍恒过（跳过臂优先于 fail-closed）
            (Check15SlaPolicyKeys(existence = null).check(ctx(def = def())).isEmpty()) shouldBe true
        }
        // ------------------------------------------------------------ 闸位审批键存在性（P0-1 批）

        fun templatePort(
            suspendedKeys: Set<String> = emptySet(),
            absent: Set<String> = emptySet(),
            editingKeys: Set<String> = emptySet(),
        ): ApprovalTemplateReadPort =
            object : ApprovalTemplateReadPort {
                override fun templateRefOf(defKey: String): ApprovalTemplateRef? =
                    when {
                        defKey in absent -> null
                        else -> ApprovalTemplateRef(defKey, if (defKey in editingKeys) "EDITING" else "PUBLISHED", defKey in suspendedKeys)
                    }
            }
        test("#20 闸位键在场通过臂——approvalGates 数组命中已发布定义零 issue") {
            val check = Check20GateKeys(templatePort())
            (check.order) shouldBe (20)
            val config =
                PublishConfigView(
                    approvalGates = listOf(GateBindingView("COMPLETION", "wo-completion-review-std")),
                )
            (check.check(ctx(def = def().copy(publishConfig = config))).isEmpty()) shouldBe true
        }
        test("#20 PRE approvalKey 不入本闸——联合发布自引用键零回归（R15-6 形态锚）") {
            val check = Check20GateKeys(templatePort(absent = setOf("any-self-def")))
            // approvalKey = 表单自有流程 def（可能尚未发布——流程侧发布管线权威）→ 本闸跳过
            (check.check(ctx(def = def().copy(publishConfig = PublishConfigView(approvalKey = "any-self-def")))).isEmpty()) shouldBe true
            // approvalGates 数组照常三验（闸位面全额——查无即 ERROR，不因 PRE 键在场而豁免）
            val gateIssues =
                check.check(
                    ctx(
                        def =
                            def().copy(
                                publishConfig =
                                    PublishConfigView(
                                        approvalKey = "any-self-def",
                                        approvalGates = listOf(GateBindingView("COMPLETION", "any-self-def")),
                                    ),
                            ),
                    ),
                )
            (gateIssues.size) shouldBe (1)
            (gateIssues.single().message.contains("查无此键")) shouldBe true
        }
        test("#20 三验分支臂——查无·未发布·挂起各产 ERROR 且携闸位面") {
            val check = Check20GateKeys(templatePort(absent = setOf("ghost-a", "ghost-b")))
            val config =
                PublishConfigView(
                    approvalGates =
                        listOf(
                            GateBindingView("COMPLETION", "ghost-a"),
                            GateBindingView("TERMINATION", "ghost-b"),
                        ),
                )
            val issues = check.check(ctx(def = def().copy(publishConfig = config)))
            (issues.size) shouldBe (2)
            (issues.all { it.checkId == "20" && it.level == "ERROR" && it.message.contains("ghost") }) shouldBe true
            (issues.all { it.message.contains("查无此键") }) shouldBe true

            val suspended = Check20GateKeys(templatePort(suspendedKeys = setOf("sleepy")))
            val suspendedIssues =
                suspended.check(
                    ctx(def = def().copy(publishConfig = PublishConfigView(approvalGates = listOf(GateBindingView("REPORT", "sleepy"))))),
                )
            (suspendedIssues.size) shouldBe (1)
            (suspendedIssues.single().message.contains("已挂起")) shouldBe true

            // 未发布臂（EDITING 词表态——引用存在但已发布性不满足）
            val editing = Check20GateKeys(templatePort(editingKeys = setOf("draft-def")))
            val editingIssues =
                editing.check(
                    ctx(
                        def =
                            def().copy(
                                publishConfig = PublishConfigView(approvalGates = listOf(GateBindingView("TRANSFER", "draft-def"))),
                            ),
                    ),
                )
            (editingIssues.size) shouldBe (1)
            (editingIssues.single().message.contains("已发布")) shouldBe true
        }
        test("#20 无声明跳过臂——默认配置零 issue（SLA·接管键声明不触发本闸）") {
            val check = Check20GateKeys(templatePort())
            (check.check(ctx(def = def())).isEmpty()) shouldBe true
            (
                check
                    .check(ctx(def = def().copy(publishConfig = PublishConfigView(slaKey = "p1", dataWriteKey = "demo.order_write"))))
                    .isEmpty()
            ) shouldBe true
            // PRE approvalKey（R15-6 联合发布自引用形态）——本闸跳过（键校验权威 = 流程侧发布管线）
            (
                check
                    .check(ctx(def = def().copy(publishConfig = PublishConfigView(approvalKey = "   "))))
                    .isEmpty()
            ) shouldBe true
        }
        test("#20 端口缺位 fail-closed 臂——声明键在场而 flow 域未装配 = ERROR 不静默放行") {
            val issues =
                Check20GateKeys(templates = null)
                    .check(
                        ctx(
                            def =
                                def().copy(
                                    publishConfig =
                                        PublishConfigView(
                                            approvalGates =
                                                listOf(
                                                    GateBindingView("COMPLETION", "gate-def"),
                                                    GateBindingView("REPORT", "gate-def-2"),
                                                ),
                                        ),
                                ),
                        ),
                    )
            (issues.size) shouldBe (2)
            (issues.all { it.checkId == "20" && it.message.contains("端口缺位") }) shouldBe true
            // 无声明 + 端口缺位仍恒过（跳过臂优先于 fail-closed）
            (Check20GateKeys(templates = null).check(ctx(def = def())).isEmpty()) shouldBe true
        }
    })
