package dev.yidafu.kortex.flow.web.mapper

import dev.yidafu.kortex.design.api.model.DefinitionDetail
import dev.yidafu.kortex.design.api.model.DefinitionPage
import dev.yidafu.kortex.design.api.model.ProcessDefinition
import dev.yidafu.kortex.design.api.model.PublishIssue
import dev.yidafu.kortex.design.api.model.PublishResult
import dev.yidafu.kortex.design.api.model.VersionDetail
import dev.yidafu.kortex.design.api.model.VersionPage
import dev.yidafu.kortex.design.api.model.VersionSummary
import dev.yidafu.kortex.flow.core.definition.CompileIssue
import dev.yidafu.kortex.flow.core.definition.CompileIssueLevel
import dev.yidafu.kortex.flow.core.definition.DefinitionDetailView
import dev.yidafu.kortex.flow.core.definition.DefinitionListItem
import dev.yidafu.kortex.flow.core.definition.DefinitionListPage
import dev.yidafu.kortex.flow.core.definition.DefinitionVersionDetail
import dev.yidafu.kortex.flow.core.definition.DefinitionVersionPage
import dev.yidafu.kortex.flow.core.definition.DefinitionVersionSummary
import dev.yidafu.kortex.flow.core.definition.PublishResult as CorePublishResult

/*
 * F1 定义面 wire 投影族（端点层与投影层分离；web 协议层 kover 排除口径按 package 生效）。
 * 只做 Domain → Wire：翻页钳制、事务边界、40412 判定都在 `FlowDefinitionQueryService`，
 * 校验口径在 `FlowDefinitionService.validate`——本文件不碰仓、不碰编译器、不碰事务执行器。
 *
 * 契约位在场而本读面无权威供给的列一律出 null，不拿别的列冒充：`createTime` / `updateTime`
 * （定义行载体不带时刻列）、`publishedBy`（版本行载体无发布人列）、`VersionDetail.ext` /
 * `flowConfig`（快照明细面，随其读端点批补）。`snapshotRef` 是协议形状（`defKey#version`），
 * 领域侧只有版本行主键；IR 永不进契约——只到 `irHash` 为止。
 */

/** 定义清单页 → wire */
internal fun definitionPageOf(page: DefinitionListPage): DefinitionPage =
    DefinitionPage(
        items = page.rows.map { it.toWire() },
        page = page.page,
        propertySize = page.size,
        total = page.total,
        totalPages = totalPages(page.total, page.size),
    )

/** 定义详情 → wire（三个版本列同取自最新已发布版本行） */
internal fun definitionDetailOf(view: DefinitionDetailView): DefinitionDetail =
    DefinitionDetail(
        defKey = view.defKey,
        name = view.name,
        categoryKey = view.categoryKey,
        description = view.description,
        status = enumOf(view.status, DefinitionDetail.Status::valueOf),
        source = enumOf(view.source, DefinitionDetail.Source::valueOf),
        latestVersion = view.latestVersion,
        createTime = null,
        updateTime = null,
        latestIrHash = view.latestIrHash,
        publishedAt = view.publishedAt?.toWireInstant(),
    )

/** 版本清单页 → wire */
internal fun versionPageOf(page: DefinitionVersionPage): VersionPage =
    VersionPage(
        items = page.rows.map { it.toWire() },
        page = page.page,
        propertySize = page.size,
        total = page.total,
        totalPages = totalPages(page.total, page.size),
    )

/** 单版本明细 → wire */
internal fun versionDetailOf(view: DefinitionVersionDetail): VersionDetail =
    VersionDetail(
        defKey = view.defKey,
        version = view.version,
        bpmnXml = view.bpmnXml,
        irHash = view.irHash,
        ext = null,
        flowConfig = null,
        snapshotRef = "${view.defKey}#${view.version}",
        compilerVersion = view.compilerVersion,
        publishedAt = view.publishedAt?.toWireInstant(),
    )

/**
 * 发布产物 → wire（`published` 恒真：编译或校验不过时核心早已按 42271 / 42304 抛错出局，
 * 走到这里的唯一含义就是「发布成了」。告警按 WARN 出，`checkId` 用固定串——发布告警是文本清单
 * （核心 `PublishResult.warnings: List<String>` 不带规则号），造一个假的规则号比承认它是文本更坏）。
 */
internal fun publishResultOf(result: CorePublishResult): PublishResult =
    PublishResult(
        published = true,
        issues =
            result.warnings.map {
                PublishIssue(checkId = "PUBLISH_WARNING", level = PublishIssue.Level.WARN, message = it, fieldKey = null)
            },
        version = result.version,
        irHash = result.irHash,
        firstPublish = result.firstPublish,
        hasInFlightInstances = result.hasInFlightInstances,
    )

/** 编译 / 绑定 issue → wire（`fieldKey` 取 `elementId`：作者面连线卡按它把 V4 问题内联到具体连线） */
internal fun CompileIssue.toWire(): PublishIssue =
    PublishIssue(
        checkId = rule,
        level = if (level == CompileIssueLevel.ERROR) PublishIssue.Level.ERROR else PublishIssue.Level.WARN,
        message = message,
        fieldKey = elementId,
    )

/** 清单项 → wire（清单页与状态变更后的回读共用同一投影——写面动作后响应的是同形的一行） */
internal fun DefinitionListItem.toWire(): ProcessDefinition =
    ProcessDefinition(
        defKey = defKey,
        name = name,
        categoryKey = categoryKey,
        description = description,
        status = enumOf(status, ProcessDefinition.Status::valueOf),
        source = enumOf(source, ProcessDefinition.Source::valueOf),
        latestVersion = latestVersion,
        draftVersionNo = draftVersionNo,
        createTime = null,
        updateTime = null,
    )

private fun DefinitionVersionSummary.toWire(): VersionSummary =
    VersionSummary(
        defKey = defKey,
        version = version,
        irHash = irHash,
        publishedAt = publishedAt?.toWireInstant(),
        publishedBy = null,
        compilerVersion = compilerVersion,
    )

// totalPages/enumOf/toWireInstant = 同包 FlowWireSupport 单源
