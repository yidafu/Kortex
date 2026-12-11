package dev.yidafu.kortex.design.modeling.form.web.mapper

import dev.yidafu.kortex.design.api.WORK_ORDER_DISPATCH_NODE_KEY
import dev.yidafu.kortex.design.api.model.DispatchRef
import dev.yidafu.kortex.design.api.model.FlowFormBlock
import dev.yidafu.kortex.design.api.model.FlowFormDetail
import dev.yidafu.kortex.design.api.model.FlowFormReadinessStep
import dev.yidafu.kortex.design.api.model.FlowFormSummary
import dev.yidafu.kortex.design.api.model.NodeBindingBlock
import dev.yidafu.kortex.design.api.model.NodeBindingView
import dev.yidafu.kortex.design.api.model.NodeDispatchStep
import dev.yidafu.kortex.design.api.model.NodeDispatchView
import dev.yidafu.kortex.design.api.model.ProcessLinkView
import dev.yidafu.kortex.design.api.model.TableGroupEntry
import dev.yidafu.kortex.design.api.model.TableGroupView
import dev.yidafu.kortex.design.api.model.WorkOrderDispatchRef
import dev.yidafu.kortex.design.api.model.WorkOrderDispatchSpec
import dev.yidafu.kortex.design.modeling.form.core.flowform.FlowFormAggregate
import dev.yidafu.kortex.design.modeling.form.core.flowform.FlowFormReadService
import dev.yidafu.kortex.design.modeling.form.core.flowform.GroupEntryProjection
import dev.yidafu.kortex.design.modeling.form.core.flowform.ProcessLinkProjection
import dev.yidafu.kortex.design.modeling.form.core.flowform.ReadinessStep
import dev.yidafu.kortex.dispatch.api.DispatchDslSpec
import dev.yidafu.kortex.dispatch.api.DispatchDslStep
import dev.yidafu.kortex.flow.api.NodeRuleRef
import java.time.OffsetDateTime
import kotlinx.datetime.Instant
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/*
 * 流程表单 Wire↔Domain 映射收口（架构规则 5/6：web/mapper 一层收编——R15-1 聚合读投影面；
 * 时间载体换算 = kotlinx Instant.fromEpochMilliseconds 平台定式）。
 */

private fun OffsetDateTime.toKotlinInstant(): Instant = Instant.fromEpochMilliseconds(toInstant().toEpochMilli())

/** 表组成员投影 → Wire（registry 查无 = 悬空引用——status MISSING / structureVersion null） */
fun GroupEntryProjection.toWire(): TableGroupEntry =
    TableGroupEntry(
        tableName = row.tableName,
        role = row.role.name,
        sortNo = row.sortNo,
        status = registry?.status?.name ?: "MISSING",
        parentTableName = row.parentTableName,
        joinColumn = row.joinColumn,
        displayName = row.displayName,
        structureVersion = registry?.currentStructureVersion,
        ownerFormKey = registry?.ownerFormKey,
    )

// 版本号 = 表组草稿行集体乐观锁（空表组 0）——出参缺口曾是前端恒 0 起、二次保存必 40902 的根因
fun List<GroupEntryProjection>.toTableGroupView(): TableGroupView =
    TableGroupView(
        tables = map { it.toWire() },
        versionNo = firstOrNull()?.row?.versionNo ?: 0L,
    )

fun List<ReadinessStep>.toWire(): List<FlowFormReadinessStep> =
    map {
        FlowFormReadinessStep(
            step = it.step.toString(),
            ready = it.ready,
            reason = it.reason,
            note = it.note,
        )
    }

/** 聚合详情 → Wire（R15-3：nodeBindings/nodeDispatchers 真投影——两服务读通道直供） */
fun FlowFormAggregate.toDetail(): FlowFormDetail =
    FlowFormDetail(
        summary =
            FlowFormSummary(
                formKey = def.formKey,
                name = def.name,
                woTypeCode = def.woTypeCode,
                processDefKey = processDefKey,
                status = FlowFormReadService.statusOf(latestReleaseVersion),
                latestReleaseVersion = latestReleaseVersion,
                updatedAt = def.updateTime.toKotlinInstant(),
            ),
        tableGroup = tableGroup.toTableGroupView(),
        blocks =
            blocks.map {
                FlowFormBlock(blockKey = it.blockKey, title = it.title, sortNo = it.sortNo)
            },
        processDraftVersionNo = processDraftVersionNo,
        nodeBindings = nodeBindings,
        nodeDispatchers = nodeDispatchers.toNodeDispatchViews(),
        workOrderDispatch = def.woDispatchSpec?.toWorkOrderDispatchSpec(),
        readiness = readiness.toWire(),
        processDraft = processDraft,
    )

/** DSL 载体 → 线格式分派视图（DispatchDslSpec 单源直投影——逐字段同构；config 线格式必填，缺省落 JsonNull） */
fun DispatchDslSpec.toNodeDispatchView(): NodeDispatchView =
    NodeDispatchView(
        nodeKey = nodeKey,
        steps = steps.map(DispatchDslStep::toWire),
        multiPersonStrategy = multiPersonStrategy,
        fallbackChain = fallbackChain,
        condition = condition,
        enabled = enabled,
    )

fun List<DispatchDslSpec>.toNodeDispatchViews(): List<NodeDispatchView> = map { it.toNodeDispatchView() }

private fun DispatchDslStep.toWire(): NodeDispatchStep =
    NodeDispatchStep(dispatcher = dispatcher, op = op, runIf = runIf, config = config ?: JsonNull)

/** 固定内部键仅供编译；草稿协议不暴露为 BPMN 节点。 */
fun WorkOrderDispatchSpec.toDsl(): DispatchDslSpec =
    DispatchDslSpec(
        nodeKey = WORK_ORDER_DISPATCH_NODE_KEY,
        steps = steps.map { DispatchDslStep(it.dispatcher, it.op, it.runIf, it.config) },
        multiPersonStrategy = multiPersonStrategy,
        fallbackChain = fallbackChain,
        condition = condition,
    )

fun DispatchDslSpec.toWorkOrderDispatchSpec(): WorkOrderDispatchSpec =
    WorkOrderDispatchSpec(
        steps = steps.map(DispatchDslStep::toWire),
        multiPersonStrategy = multiPersonStrategy,
        fallbackChain = fallbackChain,
        condition = condition,
    )

fun NodeRuleRef.toWire(): WorkOrderDispatchRef =
    WorkOrderDispatchRef(
        ruleKey = ruleKey,
        ruleVersion = ruleVersion,
        multiPersonStrategy = multiPersonStrategy,
        fallbackChain = fallbackChain,
    )

/** 流程绑定投影 → 线格式视图（#5——ref = flow.api ProcessDefRef 单源） */
fun ProcessLinkProjection.toWire(): ProcessLinkView =
    ProcessLinkView(
        formKey = formKey,
        processDefKey = ref.processDefKey,
        name = ref.name,
        processVersion = ref.latestVersion,
        status = ref.status,
    )

// ------------------------------------------------------------ R15-4 发布面投影（release manifest jsonb 段 → wire）

/** release manifest tableGroup 数组段 → TableGroupView（快照段无 status/owner——发布闸 #16 已保证 ACTIVE 才发，冻结时点投影） */
fun releaseTableGroupOf(segment: JsonElement): TableGroupView =
    TableGroupView(
        versionNo = 0L, // 冻结快照无草稿版本语义（只读视图，不参与 CAS）
        tables =
            (segment as? JsonArray)
                ?.map { entry ->
                    val o = entry.jsonObject
                    TableGroupEntry(
                        tableName = requireNotNull(o["tableName"]).jsonPrimitive.content,
                        role = requireNotNull(o["role"]).jsonPrimitive.content,
                        sortNo = o["sortNo"]?.jsonPrimitive?.intOrNull ?: 0,
                        status = STATUS_SNAPSHOT_ACTIVE,
                        parentTableName = o["parentTableName"]?.jsonPrimitive?.contentOrNull,
                        joinColumn = o["joinColumn"]?.jsonPrimitive?.contentOrNull,
                        displayName = o["displayName"]?.jsonPrimitive?.contentOrNull,
                        structureVersion = o["structureVersion"]?.jsonPrimitive?.intOrNull,
                        ownerFormKey = o["ownerFormKey"]?.jsonPrimitive?.contentOrNull,
                    )
                }.orEmpty(),
    )

/** release manifest blocks 数组段 → FlowFormBlock 序（title 缺省回落 blockKey——R13 装配恒有 title，防御投影） */
fun releaseBlocksOf(segment: JsonElement): List<FlowFormBlock> =
    (segment as? JsonArray)
        ?.map { entry ->
            val o = entry.jsonObject
            val blockKey = requireNotNull(o["blockKey"]).jsonPrimitive.content
            FlowFormBlock(
                blockKey = blockKey,
                title = o["title"]?.jsonPrimitive?.contentOrNull ?: blockKey,
                sortNo = o["sortNo"]?.jsonPrimitive?.intOrNull ?: 0,
            )
        }.orEmpty()

/** release manifest nodeBindings 数组段 → NodeBindingView 序（nodeType 恒 userTask——草稿集锚） */
fun releaseNodeBindingsOf(segment: JsonElement): List<NodeBindingView> =
    (segment as? JsonArray)
        ?.map { entry ->
            val o = entry.jsonObject
            NodeBindingView(
                nodeKey = requireNotNull(o["nodeKey"]).jsonPrimitive.content,
                nodeType = NODE_TYPE_USER_TASK_WIRE,
                blocks =
                    (o["blocks"] as? JsonArray)
                        ?.map { b ->
                            val bo = b.jsonObject
                            NodeBindingBlock(
                                blockKey = requireNotNull(bo["blockKey"]).jsonPrimitive.content,
                                mode = requireNotNull(bo["mode"]).jsonPrimitive.content,
                            )
                        }.orEmpty(),
            )
        }.orEmpty()

/** release manifest dispatchRefs 数组段 → DispatchRef 序 */
fun releaseDispatchRefsOf(segment: JsonElement): List<DispatchRef> =
    (segment as? JsonArray)
        ?.map { entry ->
            val o = entry.jsonObject
            DispatchRef(
                nodeKey = requireNotNull(o["nodeKey"]).jsonPrimitive.content,
                ruleKey = requireNotNull(o["ruleKey"]).jsonPrimitive.content,
                ruleVersion = requireNotNull(o["ruleVersion"]).jsonPrimitive.int,
                multiPersonStrategy = o["multiPersonStrategy"]?.jsonPrimitive?.contentOrNull,
                fallbackChain = (o["fallbackChain"] as? JsonArray)?.map { it.jsonPrimitive.content },
            )
        }.orEmpty()

/** 投影节点类型恒值（草稿集锚 = BPMN userTask——与 NodeBindingService 词表值同源） */
private const val NODE_TYPE_USER_TASK_WIRE = "userTask"

/** manifest 冻结时点 ACTIVE 投影（发布闸 #16 保证——快照段无 status 列） */
private const val STATUS_SNAPSHOT_ACTIVE = "ACTIVE"
