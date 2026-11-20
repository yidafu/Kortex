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
import java.time.OffsetDateTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

class PublishChecksTest {
    private val now = OffsetDateTime.now()

    private fun def(woTypeCode: String? = "010203") =
        FormDefRow(1L, "f", "表单", null, null, woTypeCode, FormStatus.DRAFT, 0, false, false, FormSource.CUSTOM, 0, "t", now, "t", now)

    private fun field(
        key: String,
        dataType: String = "string",
        widget: String = "input",
        parent: String? = null,
        semanticRole: String? = null,
        groupName: String? = null,
        extJson: kotlinx.serialization.json.JsonElement? = null,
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

    private fun binding(
        fieldKey: String,
        tableName: String = "wo_x",
        columnName: String = "col",
    ): FieldBindingRow = FieldBindingRow(1L, "f", fieldKey, tableName, columnName)

    private fun registry(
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

    private fun woType(
        level: Int = 3,
        prefix: String? = "ABCD",
        status: WoTypeStatus = WoTypeStatus.ENABLED,
    ): WoTypeRow = WoTypeRow(1L, "010203", "三类", level, "010200", 0, status, prefix, WoTypeSource.CUSTOM, 0, "t", now, "t", now)

    private fun widgetRow(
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

    private fun ctx(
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

    @Test
    fun `#1 合法通过与非法拦截`() {
        assertTrue(Check01Keys().check(ctx(rows = listOf(field("ok_key")))).isEmpty())
        val issues = Check01Keys().check(ctx(rows = listOf(field("Bad"))))
        assertEquals("1", issues.first().checkId)
        assertEquals("ERROR", issues.first().level)
    }

    // ── #2 不可变 ──

    @Test
    fun `#2 上版对照`() {
        val prev = listOf(SnapshotField("a", "a", "integer", "number-input"))
        assertTrue(
            Check02Immutability()
                .check(
                    ctx(rows = listOf(field("a", dataType = "integer", widget = "number-input")), previous = prev),
                ).isEmpty(),
        )
        val issues = Check02Immutability().check(ctx(rows = listOf(field("a")), previous = prev))
        assertEquals("已发布字段 dataType 不可变：a（integer → string）", issues.single().message)
        assertTrue(Check02Immutability().check(ctx(previous = null)).isEmpty())
    }

    // ── #3/#4 绑定与前缀 ──

    @Test
    fun `#3-4 四守卫与前缀缺失`() {
        assertEquals("4", Check03Binding().check(ctx(def = def(woTypeCode = null))).single().checkId)
        assertEquals("4", Check03Binding().check(ctx(woType = null)).single().checkId)
        assertEquals("4", Check03Binding().check(ctx(woType = woType(level = 1))).single().checkId)
        assertEquals("4", Check03Binding().check(ctx(launchable = false)).single().checkId)
        assertEquals("3", Check03Binding().check(ctx(woType = woType(prefix = null))).single().checkId)
        assertTrue(Check03Binding().check(ctx()).isEmpty())
    }

    // ── #5 组件兼容 ──

    @Test
    fun `#5 组件缺失与类型不兼容`() {
        assertEquals("5", Check05WidgetCompat().check(ctx(widgetLookup = { null })).first().checkId)
        assertEquals(
            "5",
            Check05WidgetCompat()
                .check(
                    ctx(rows = listOf(field("a", dataType = "datetime")), widgetLookup = {
                        widgetRow(it, listOf("string"))
                    }),
                ).first()
                .checkId,
        )
        assertTrue(Check05WidgetCompat().check(ctx()).isEmpty())
    }

    // ── #7 子表两层 ──

    @Test
    fun `#7 子表嵌套三形态`() {
        assertEquals("7", Check07Subtable().check(ctx(rows = listOf(field("c", parent = "gone")))).first().checkId)
        assertEquals("7", Check07Subtable().check(ctx(rows = listOf(field("p"), field("c", parent = "p")))).first().checkId)
        assertEquals(
            "7",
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
                .checkId,
        )
        assertTrue(Check07Subtable().check(ctx(rows = listOf(field("s", dataType = "subtable"), field("s.c", parent = "s")))).isEmpty())
        assertTrue(Check07Subtable().check(ctx(rows = listOf(field("a")))).isEmpty())
    }

    // ── #8 条件引用 ──

    @Test
    fun `#8 条件引用存在性`() {
        val ext =
            buildJsonObject {
                put("requiredCondition", buildJsonObject { put("field", "b") })
            }
        assertTrue(Check08Conditions().check(ctx(rows = listOf(field("a", extJson = ext), field("b")))).isEmpty())
        val issues = Check08Conditions().check(ctx(rows = listOf(field("a", extJson = ext))))
        assertEquals("8", issues.single().checkId)
        assertTrue(issues.single().message.contains("条件引用字段不存在：b"))
        assertTrue(Check08Conditions().check(ctx(rows = listOf(field("a")))).isEmpty())
    }

    @Test
    fun `#8 结构形态族（数组与非字符串值与纯标量与嵌套对象）`() {
        // 数组成员 + fieldKey 引用（field 键为假、fieldKey 为真的短路侧）
        val arrayExt =
            buildJsonObject {
                put(
                    "conditions",
                    kotlinx.serialization.json.JsonArray(listOf(buildJsonObject { put("fieldKey", "gone") })),
                )
            }
        assertEquals(1, Check08Conditions().check(ctx(rows = listOf(field("a", extJson = arrayExt)))).size)
        // field 键非字符串值（数值）——不按引用收集，递归下钻到标量空集
        val numExt = buildJsonObject { put("linkage", buildJsonObject { put("field", 1) }) }
        assertTrue(Check08Conditions().check(ctx(rows = listOf(field("a", extJson = numExt)))).isEmpty())
        // 纯标量 ext（非对象——单字段键直接排除）
        assertTrue(
            Check08Conditions().check(ctx(rows = listOf(field("a", extJson = kotlinx.serialization.json.JsonPrimitive(1))))).isEmpty(),
        )
        // field 键值为对象（非原始类型）——is JsonPrimitive 假臂，下钻递归
        val objExt = buildJsonObject { put("linkage", buildJsonObject { put("field", buildJsonObject { put("field", "deep") }) }) }
        assertEquals(1, Check08Conditions().check(ctx(rows = listOf(field("a", extJson = objExt)))).size)
        // 深层嵌套对象引用 + 无关键（else 递归臂）
        val deepExt =
            buildJsonObject {
                put("linkage", buildJsonObject { put("target", buildJsonObject { put("field", "zzz") }) })
            }
        assertEquals(1, Check08Conditions().check(ctx(rows = listOf(field("a", extJson = deepExt)))).size)
    }

    // ── #10 截止标记 ──

    @Test
    fun `#10 截止标记兜底`() {
        assertEquals(
            "10",
            Check10Deadline().check(ctx(rows = listOf(field("dl", dataType = "string", semanticRole = "deadline")))).first().checkId,
        )
        assertTrue(Check10Deadline().check(ctx(rows = listOf(field("dl", dataType = "datetime", semanticRole = "deadline")))).isEmpty())
    }

    // ── #11 漂移闸 ──

    @Test
    fun `#11 漂移与状态`() {
        assertEquals("11", Check11SchemaDrift().check(ctx(entries = listOf(registry(status = TableStatus.DRAFT)))).first().checkId)
        val driftIssue = Check11SchemaDrift().check(ctx(entries = listOf(registry(drift = DriftStatus.NOT_CHECKED)))).first()
        assertTrue(driftIssue.message.contains("drift-check"))
        assertTrue(Check11SchemaDrift().check(ctx(entries = listOf(registry()))).isEmpty())
        assertTrue(Check11SchemaDrift().check(ctx(entries = emptyList())).isEmpty())
    }

    // ── #12 绑定完备性 ──

    @Test
    fun `#12 五类拦截与豁免`() {
        assertEquals("12", Check12Bindings().check(ctx(bindings = emptyList())).first().checkId) // 未绑定
        assertEquals("12", Check12Bindings().check(ctx(entries = emptyList())).first().checkId) // 表未注册
        assertEquals("12", Check12Bindings().check(ctx(entries = listOf(registry(status = TableStatus.DRAFT)))).first().checkId) // 非 ACTIVE
        assertEquals("12", Check12Bindings().check(ctx(entries = listOf(registry(owner = "other")))).first().checkId) // 跨 form_key
        assertEquals(
            "12",
            Check12Bindings().check(ctx(entries = listOf(registry(columns = listOf(ColumnDef("zzz", PgColumnType.TEXT)))))).first().checkId,
        ) // 列不存在
        assertEquals(
            "12",
            Check12Bindings().check(ctx(rows = listOf(field("a", dataType = "datetime")), entries = listOf(registry()))).first().checkId,
        ) // 类型不相容
        // subtable 字段豁免列绑定（整表绑定随绑定编辑器批定案）——其余绑定齐备即整体通过
        assertTrue(Check12Bindings().check(ctx(rows = listOf(field("a"), field("sub", dataType = "subtable")))).isEmpty())
    }

    // ── #13 块归属（R13 表单侧三条；C7 P6.3）──

    @Test
    fun `#13 空目录与未归属与引用不存在`() {
        // 目录空（layout 无 blocks 段或空数组 → ctx.blocks 空）→ 单 issue 短路
        val empty = Check13Blocks().check(ctx())
        assertEquals("13", empty.single().checkId)
        assertEquals("表单未定义内容块", empty.single().message)
        // 根级字段无 groupName → 未归属
        val unassigned = Check13Blocks().check(ctx(blocks = listOf(SnapshotBlock("main", "主区", 1))))
        assertEquals("字段未归属内容块：a", unassigned.single().message)
        assertEquals("a", unassigned.single().fieldKey)
        // groupName 不在目录 → 引用不存在
        val unknown =
            Check13Blocks().check(
                ctx(blocks = listOf(SnapshotBlock("main", "主区", 1)), rows = listOf(field("a", groupName = "ghost"))),
            )
        assertEquals("字段引用块不存在：a → ghost", unknown.single().message)
        assertEquals("a", unknown.single().fieldKey)
    }

    @Test
    fun `#13 归属齐备与子表容器整块`() {
        val blocks = listOf(SnapshotBlock("apply", "申请区", 1), SnapshotBlock("items", "明细区", 2))
        // 根级字段（主表叶子 + subtable 容器）全归属 → 通过
        assertTrue(
            Check13Blocks()
                .check(
                    ctx(
                        blocks = blocks,
                        rows = listOf(field("a", groupName = "apply"), field("sub", dataType = "subtable", groupName = "items")),
                    ),
                ).isEmpty(),
        )
        // 子表列随容器整块归属（R13-d）：叶子无 groupName 不拦、有 groupName（悬空亦然）不单独校验
        assertTrue(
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
                ).isEmpty(),
        )
    }

    @Test
    fun `issue 线形态`() {
        val issue = Check01Keys().check(ctx(rows = listOf(field("Bad")))).first()
        assertEquals("Bad", issue.fieldKey)
        assertEquals("ERROR", issue.level)
    }

    // ── #14 接管键备案（§4.5 ①发布期备案闸；C9）──

    private fun spiRegistry(vararg entries: Pair<String, Any>): SpiRegistry {
        val registry = SpiRegistry(PluginStateSource { true })
        for ((key, impl) in entries) {
            registry.register(key.substringBefore('@'), key.substringAfter('@'), impl)
        }
        return registry
    }

    private fun writeHandler(key: String): FormDataWriteHandler =
        object : FormDataWriteHandler {
            override val writeKey: String = key

            override fun write(ctx: FormDataWriteContext) = Unit
        }

    private fun readHandler(key: String): FormDataReadHandler =
        object : FormDataReadHandler {
            override val readKey: String = key

            override fun read(ctx: FormDataReadContext) = kotlinx.serialization.json.JsonObject(emptyMap())
        }

    @Test
    fun `#14 备案通过臂——声明键在 SpiRegistry 即通过`() {
        val check = Check14TakeoverKeys(spiRegistry())
        assertEquals(14, check.order)
        val registered =
            spiRegistry(
                "${SpiTypeKeys.FORM_DATA_WRITE}@demo-order-write" to writeHandler("demo-order-write"),
                "${SpiTypeKeys.FORM_DATA_READ}@demo-order-read" to readHandler("demo-order-read"),
            )
        val configured =
            ctx(def = def().copy(publishConfig = PublishConfigView(dataWriteKey = "demo.order_write", dataReadKey = "demo.order-read")))
        assertTrue(Check14TakeoverKeys(registered).check(configured).isEmpty())
    }

    @Test
    fun `#14 未备案臂——写读两侧未备案各产 ERROR（键归一同规约）`() {
        val check = Check14TakeoverKeys(spiRegistry())
        val issues =
            check.check(
                ctx(def = def().copy(publishConfig = PublishConfigView(dataWriteKey = "demo.order_write", dataReadKey = "nope.read"))),
            )
        assertEquals(2, issues.size)
        assertTrue(issues.all { it.checkId == "14" })
        assertTrue(issues.all { it.level == "ERROR" })
        assertTrue(issues.any { it.message.contains("写接管键未备案") && it.message.contains("demo-order-write") })
        assertTrue(issues.any { it.message.contains("读接管键未备案") && it.message.contains("nope-read") })
    }

    @Test
    fun `#14 无接管键跳过臂——声明全空默认通道零 issue`() {
        val check = Check14TakeoverKeys(spiRegistry())
        assertTrue(check.check(ctx(def = def())).isEmpty())
        // 仅 slaKey/escalationKey 策略声明（非 SPI 接管键）同臂跳过
        assertTrue(
            check
                .check(ctx(def = def().copy(publishConfig = PublishConfigView(slaKey = "p1", escalationKey = "e1"))))
                .isEmpty(),
        )
    }

    // ── #15 SLA 策略键存在性（§4.5 发布期存在性闸；Check14 跨域排除面姊妹闸——评审收口批）──

    /** 存在性端口桩（missing 集内键 = 未在场；其余 = 在场） */
    private fun existencePort(
        missingSla: Set<String> = emptySet(),
        missingEscalation: Set<String> = emptySet(),
    ): SlaPolicyExistencePort =
        object : SlaPolicyExistencePort {
            override fun missingSlaKeys(keys: Collection<String>): Set<String> = keys.filter { it in missingSla }.toSet()

            override fun missingEscalationKeys(keys: Collection<String>): Set<String> = keys.filter { it in missingEscalation }.toSet()
        }

    @Test
    fun `#15 双键在场通过臂——注册表命中零 issue（停用行在注册表同过——存在性非可用性）`() {
        val check = Check15SlaPolicyKeys(existencePort())
        assertEquals(15, check.order)
        assertTrue(
            check
                .check(ctx(def = def().copy(publishConfig = PublishConfigView(slaKey = "p1", escalationKey = "e1"))))
                .isEmpty(),
        )
    }

    @Test
    fun `#15 未在场臂——slaKey 与 escalationKey 查无各产 ERROR（单侧缺只产单条）`() {
        val check = Check15SlaPolicyKeys(existencePort(missingSla = setOf("p1"), missingEscalation = setOf("e1")))
        val both = check.check(ctx(def = def().copy(publishConfig = PublishConfigView(slaKey = "p1", escalationKey = "e1"))))
        assertEquals(2, both.size)
        assertTrue(both.all { it.checkId == "15" && it.level == "ERROR" })
        assertTrue(both.any { it.message.contains("SLA 策略键未在场") && it.message.contains("p1") })
        assertTrue(both.any { it.message.contains("升级链键未在场") && it.message.contains("e1") })
        val partial =
            check.check(ctx(def = def().copy(publishConfig = PublishConfigView(slaKey = "ok", escalationKey = "e1"))))
        assertEquals(1, partial.size)
        assertTrue(partial.single().message.contains("升级链键未在场"))
    }

    @Test
    fun `#15 无声明跳过臂——默认配置零 issue（接管键声明不触发本闸）`() {
        val check = Check15SlaPolicyKeys(existencePort())
        assertTrue(check.check(ctx(def = def())).isEmpty())
        assertTrue(
            check
                .check(ctx(def = def().copy(publishConfig = PublishConfigView(dataWriteKey = "demo.order_write"))))
                .isEmpty(),
        )
        // 仅 escalationKey 声明（slaKey 缺位）同走存在性判定（分支补臂）
        val escalationOnly =
            check.check(ctx(def = def().copy(publishConfig = PublishConfigView(escalationKey = "e1"))))
        assertTrue(escalationOnly.isEmpty())
    }

    @Test
    fun `#15 端口缺位 fail-closed 臂——声明键在场而 SLA 域未装配 = ERROR 不静默放行`() {
        val issues =
            Check15SlaPolicyKeys(existence = null)
                .check(ctx(def = def().copy(publishConfig = PublishConfigView(slaKey = "p1", escalationKey = "e1"))))
        assertEquals(2, issues.size)
        assertTrue(issues.all { it.checkId == "15" && it.message.contains("端口缺位") })
        // 无声明 + 端口缺位仍恒过（跳过臂优先于 fail-closed）
        assertTrue(Check15SlaPolicyKeys(existence = null).check(ctx(def = def())).isEmpty())
    }
    // ------------------------------------------------------------ #20 闸位审批键存在性（§4.11.13-二/九——todo 11 P0-1）

    private fun templatePort(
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

    @Test
    fun `#20 闸位键在场通过臂——approvalGates 数组命中已发布定义零 issue`() {
        val check = Check20GateKeys(templatePort())
        assertEquals(20, check.order)
        val config =
            PublishConfigView(
                approvalGates = listOf(GateBindingView("COMPLETION", "wo-completion-review-std")),
            )
        assertTrue(check.check(ctx(def = def().copy(publishConfig = config))).isEmpty())
    }

    @Test
    fun `#20 PRE approvalKey 不入本闸——联合发布自引用键零回归（R15-6 形态锚）`() {
        val check = Check20GateKeys(templatePort(absent = setOf("any-self-def")))
        // approvalKey = 表单自有流程 def（可能尚未发布——流程侧发布管线权威）→ 本闸跳过
        assertTrue(check.check(ctx(def = def().copy(publishConfig = PublishConfigView(approvalKey = "any-self-def")))).isEmpty())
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
        assertEquals(1, gateIssues.size)
        assertTrue(gateIssues.single().message.contains("查无此键"))
    }

    @Test
    fun `#20 三验分支臂——查无·未发布·挂起各产 ERROR 且携闸位面`() {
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
        assertEquals(2, issues.size)
        assertTrue(issues.all { it.checkId == "20" && it.level == "ERROR" && it.message.contains("ghost") })
        assertTrue(issues.all { it.message.contains("查无此键") })

        val suspended = Check20GateKeys(templatePort(suspendedKeys = setOf("sleepy")))
        val suspendedIssues =
            suspended.check(
                ctx(def = def().copy(publishConfig = PublishConfigView(approvalGates = listOf(GateBindingView("REPORT", "sleepy"))))),
            )
        assertEquals(1, suspendedIssues.size)
        assertTrue(suspendedIssues.single().message.contains("已挂起"))

        // 未发布臂（EDITING 词表态——引用存在但已发布性不满足）
        val editing = Check20GateKeys(templatePort(editingKeys = setOf("draft-def")))
        val editingIssues =
            editing.check(
                ctx(def = def().copy(publishConfig = PublishConfigView(approvalGates = listOf(GateBindingView("TRANSFER", "draft-def"))))),
            )
        assertEquals(1, editingIssues.size)
        assertTrue(editingIssues.single().message.contains("已发布"))
    }

    @Test
    fun `#20 无声明跳过臂——默认配置零 issue（SLA·接管键声明不触发本闸）`() {
        val check = Check20GateKeys(templatePort())
        assertTrue(check.check(ctx(def = def())).isEmpty())
        assertTrue(
            check
                .check(ctx(def = def().copy(publishConfig = PublishConfigView(slaKey = "p1", dataWriteKey = "demo.order_write"))))
                .isEmpty(),
        )
        // PRE approvalKey（R15-6 联合发布自引用形态）——本闸跳过（键校验权威 = 流程侧发布管线）
        assertTrue(
            check
                .check(ctx(def = def().copy(publishConfig = PublishConfigView(approvalKey = "   "))))
                .isEmpty(),
        )
    }

    @Test
    fun `#20 端口缺位 fail-closed 臂——声明键在场而 flow 域未装配 = ERROR 不静默放行`() {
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
        assertEquals(2, issues.size)
        assertTrue(issues.all { it.checkId == "20" && it.message.contains("端口缺位") })
        // 无声明 + 端口缺位仍恒过（跳过臂优先于 fail-closed）
        assertTrue(Check20GateKeys(templates = null).check(ctx(def = def())).isEmpty())
    }
}
