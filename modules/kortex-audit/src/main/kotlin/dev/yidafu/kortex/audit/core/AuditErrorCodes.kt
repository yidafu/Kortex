package dev.yidafu.kortex.audit.core

import dev.yidafu.kortex.common.api.ErrorCode

/*
 * 审计域错误码（审计域核心设计 §2-8 逐码清单；域段 4040x/4090x——原仓让段裁定沿用，
 * 40400/40402 避开 common 40401 NOT_FOUND）。A1+A2 批 = 契约/常量先行登记：
 * 消费点随 A3（查询面 40400）/ A7+（归档批 40402/40900）落码；page/size 越界复用
 * common 段 42201（ErrorCodes.VALIDATION_FAILED）。
 */

/** 域错误码常量（HTTP 状态 = 五位码前三位；messageKey = FE i18n 稳定检索键） */
object AuditErrorCodes {
    /** 日志/导出任务不存在或不在数据视角内（越权与不存在同码不区分——防枚举） */
    val LOG_NOT_FOUND = ErrorCode(40400, "AUDIT_LOG_NOT_FOUND")

    /** 归档批次不存在（A7+ restore 消费） */
    val ARCHIVE_BATCH_NOT_FOUND = ErrorCode(40402, "AUDIT_ARCHIVE_BATCH_NOT_FOUND")

    /** 批次状态不允许该操作（仅 DROPPED 可恢复；校验仅 ARCHIVED/DROPPED——A7+ run/restore 消费） */
    val ARCHIVE_BATCH_STATE = ErrorCode(40900, "AUDIT_ARCHIVE_BATCH_STATE")
}
