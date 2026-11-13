package dev.yidafu.kortex.intake.web.admin.mapper

import dev.yidafu.kortex.intake.api.model.FieldMapping
import dev.yidafu.kortex.intake.api.model.IntakeChannel
import dev.yidafu.kortex.intake.api.model.IntakeCredentialIssueRequest
import dev.yidafu.kortex.intake.api.model.IntakeCredentialIssued
import dev.yidafu.kortex.intake.api.model.IntakeCredentialPage
import dev.yidafu.kortex.intake.api.model.IntakeCredentialStatus
import dev.yidafu.kortex.intake.api.model.IntakeCredentialView
import dev.yidafu.kortex.intake.api.model.PayloadMapping
import dev.yidafu.kortex.intake.api.model.PullConfig
import dev.yidafu.kortex.intake.core.credential.IssueCredentialCommand
import dev.yidafu.kortex.intake.core.credential.IssuedCredential
import dev.yidafu.kortex.intake.domain.repository.IntakeCredentialRepository.CredentialPage
import dev.yidafu.kortex.intake.domain.table.FieldMappingCarrier
import dev.yidafu.kortex.intake.domain.table.IntakeCredentialRow
import dev.yidafu.kortex.intake.domain.table.PayloadMappingCarrier
import dev.yidafu.kortex.intake.domain.table.PullConfigCarrier
import java.time.OffsetDateTime
import kotlinx.datetime.Instant as KxInstant

/*
 * 凭证管理面 Wire↔Domain 收口（规则 5/6）：secret 永不回显——toView 零映射 secretEnc 字段；
 * 时间载体换算 = kotlinx Instant.fromEpochMilliseconds（AGENTS 技术栈定式——kotlinx-datetime
 * 0.7+ 无 java 互转扩展，毫秒精度足够展示面）。
 */

/** java.time.OffsetDateTime → kotlinx.datetime.Instant */
private fun OffsetDateTime.toKt(): KxInstant = KxInstant.fromEpochMilliseconds(toInstant().toEpochMilli())

/** 行 → 视图（secret 密文不出 domain；明文仅 [IssuedCredential.appSecret] 单通道） */
internal fun IntakeCredentialRow.toView(): IntakeCredentialView =
    IntakeCredentialView(
        id = id,
        appName = appName,
        appKey = appKey,
        status = IntakeCredentialStatus.valueOf(status.name),
        systemKey = systemKey,
        displayName = displayName,
        channel = IntakeChannel.valueOf(channel),
        versionNo = versionNo,
        createTime = createTime.toKt(),
        updateTime = updateTime.toKt(),
        payloadMapping = payloadMapping?.toWire(),
        pullConfig = pullConfig?.toWire(),
        dedupWindowSeconds = dedupWindowSeconds,
        remark = remark,
    )

/** 签发/轮换结果 → wire（appSecret 明文仅此响应一次） */
internal fun IssuedCredential.toIssuedWire(): IntakeCredentialIssued =
    IntakeCredentialIssued(
        credential = row.toView(),
        appSecret = appSecret,
    )

/** 分页装配 */
internal fun credentialPageOf(
    result: CredentialPage,
    page: Int,
    size: Int,
): IntakeCredentialPage =
    IntakeCredentialPage(
        items = result.items.map { it.toView() },
        page = page,
        propertySize = size,
        total = result.total,
        totalPages = if (result.total == 0L) 0 else ((result.total + size - 1) / size).toInt(),
    )

/** 签发入参 → 命令 */
internal fun IntakeCredentialIssueRequest.toCmd(): IssueCredentialCommand =
    IssueCredentialCommand(
        appName = appName,
        systemKey = systemKey,
        displayName = displayName,
        channel = channel.name,
        payloadMapping = payloadMapping?.toCarrier(),
        pullConfig = pullConfig?.toCarrier(),
        dedupWindowSeconds = dedupWindowSeconds,
        remark = remark,
    )

private fun PayloadMapping.toCarrier(): PayloadMappingCarrier =
    PayloadMappingCarrier(
        formKey = formKey,
        fieldMap = fieldMap.map { it.toCarrier() },
        woTypeCode = woTypeCode,
        deptCode = deptCode,
        title = title,
        businessKeyPath = businessKeyPath,
        idemKeyPath = idemKeyPath,
        fingerprintFields = fingerprintFields,
    )

private fun FieldMapping.toCarrier(): FieldMappingCarrier = FieldMappingCarrier(path = path, from = from, value = value)

private fun PullConfig.toCarrier(): PullConfigCarrier =
    PullConfigCarrier(
        endpoint = endpoint,
        cron = cron,
        listPath = listPath,
        idPath = idPath,
        cursorParam = cursorParam,
        pageSizeParam = pageSizeParam,
        method = method ?: "GET",
        pagination = pagination?.name ?: "PAGE_CURSOR",
        pageSize = pageSize,
        maxPagesPerRun = maxPagesPerRun,
        cursorPath = cursorPath,
        headerName = headerName,
        headerValue = headerValue,
    )

private fun PayloadMappingCarrier.toWire(): PayloadMapping =
    PayloadMapping(
        formKey = formKey,
        fieldMap = fieldMap.map { FieldMapping(path = it.path, from = it.from, value = it.value) },
        woTypeCode = woTypeCode,
        deptCode = deptCode,
        title = title,
        businessKeyPath = businessKeyPath,
        idemKeyPath = idemKeyPath,
        fingerprintFields = fingerprintFields,
    )

private fun PullConfigCarrier.toWire(): PullConfig =
    PullConfig(
        endpoint = endpoint,
        cron = cron,
        listPath = listPath,
        idPath = idPath,
        cursorParam = cursorParam,
        pageSizeParam = pageSizeParam,
        method = method,
        pagination = PullConfig.Pagination.valueOf(pagination),
        pageSize = pageSize,
        maxPagesPerRun = maxPagesPerRun,
        cursorPath = cursorPath,
        headerName = headerName,
        headerValue = headerValue,
    )
