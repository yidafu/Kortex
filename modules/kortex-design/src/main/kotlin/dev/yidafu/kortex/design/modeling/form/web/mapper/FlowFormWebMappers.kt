package dev.yidafu.kortex.design.modeling.form.web.mapper

import dev.yidafu.kortex.design.api.model.FlowFormBlock
import dev.yidafu.kortex.design.api.model.FlowFormDetail
import dev.yidafu.kortex.design.api.model.FlowFormReadinessStep
import dev.yidafu.kortex.design.api.model.FlowFormSummary
import dev.yidafu.kortex.design.api.model.NodeDispatchStep
import dev.yidafu.kortex.design.api.model.NodeDispatchView
import dev.yidafu.kortex.design.api.model.ProcessLinkView
import dev.yidafu.kortex.design.api.model.TableGroupEntry
import dev.yidafu.kortex.design.api.model.TableGroupView
import dev.yidafu.kortex.design.modeling.form.core.flowform.FlowFormAggregate
import dev.yidafu.kortex.design.modeling.form.core.flowform.FlowFormReadService
import dev.yidafu.kortex.design.modeling.form.core.flowform.GroupEntryProjection
import dev.yidafu.kortex.design.modeling.form.core.flowform.ProcessLinkProjection
import dev.yidafu.kortex.design.modeling.form.core.flowform.ReadinessStep
import dev.yidafu.kortex.dispatch.api.DispatchDslSpec
import java.time.OffsetDateTime
import kotlinx.datetime.Instant
import kotlinx.serialization.json.JsonNull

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

fun List<GroupEntryProjection>.toTableGroupView(): TableGroupView = TableGroupView(tables = map { it.toWire() })

fun List<ReadinessStep>.toWire(): List<FlowFormReadinessStep> =
    map { FlowFormReadinessStep(step = it.step.toString(), ready = it.ready, reason = it.reason) }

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
        readiness = readiness.toWire(),
        processDraft = processDraft,
    )

/** DSL 载体 → 线格式分派视图（DispatchDslSpec 单源直投影——逐字段同构；config 线格式必填，缺省落 JsonNull） */
fun DispatchDslSpec.toNodeDispatchView(): NodeDispatchView =
    NodeDispatchView(
        nodeKey = nodeKey,
        steps =
            steps.map {
                NodeDispatchStep(dispatcher = it.dispatcher, op = it.op, runIf = it.runIf, config = it.config ?: JsonNull)
            },
        multiPersonStrategy = multiPersonStrategy,
        fallbackChain = fallbackChain,
        condition = condition,
        enabled = enabled,
    )

fun List<DispatchDslSpec>.toNodeDispatchViews(): List<NodeDispatchView> = map { it.toNodeDispatchView() }

/** 流程绑定投影 → 线格式视图（#5——ref = flow.api ProcessDefRef 单源） */
fun ProcessLinkProjection.toWire(): ProcessLinkView =
    ProcessLinkView(
        formKey = formKey,
        processDefKey = ref.processDefKey,
        name = ref.name,
        processVersion = ref.latestVersion,
        status = ref.status,
    )
