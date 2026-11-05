package dev.yidafu.kortex.common.api

import kotlinx.serialization.Serializable

/**
 * API 统一响应封装（承原仓总览 §5.1）：`{ code, message, data, traceId }`。
 *
 * 成功响应经 [dev.yidafu.kortex.common.web.ResponseEnvelopeAdvice] 统一包装；
 * 错误路径由全局异常处理器返回同构信封并携带 messageKey（错误码稳定标识，FE i18n 检索键）。
 * 序列化统一 kotlinx.serialization（KJson 单例，2026-11-05 裁定取代 Jackson）：
 * explicitNulls=false → nullable 字段 null 时零线格式扰动，对齐 OpenAPI optional 语义。
 */
@Serializable
data class ApiEnvelope<T>(
    val code: Int,
    val message: String,
    val data: T? = null,
    val traceId: String? = null,
    /** 错误码稳定标识（= ErrorCode.messageKey）；成功信封恒 null 且不序列化（explicitNulls=false） */
    val messageKey: String? = null,
) {
    companion object {
        /** 成功码 0：五位错误码 = 三位 HTTP 状态 + 段内序号，成功段 0（承原仓口径） */
        const val SUCCESS_CODE = 0

        fun <T> success(
            data: T? = null,
            traceId: String? = null,
        ): ApiEnvelope<T> = ApiEnvelope(SUCCESS_CODE, "OK", data, traceId)
    }
}

/** 校验失败字段级明细单项（common.yaml FieldIssue 同构；仅 42201 data 承载） */
@Serializable
data class FieldIssue(
    val field: String,
    val message: String,
)

/** 错误码段位（五位 = 三位 HTTP 状态 + 段内序号；随域落码在各自 api 包扩段内条目） */
object ErrorCodes {
    const val UNAUTHORIZED = 40101
    const val NOT_FOUND = 40401
    const val BAD_REQUEST = 40001
    const val VALIDATION_FAILED = 42201
    const val NOT_IMPLEMENTED = 50101
    const val INTERNAL_ERROR = 50001

    /** 错误码稳定标识（messageKey 常量名） */
    object MessageKeys {
        const val UNAUTHORIZED = "UNAUTHORIZED"
        const val NOT_FOUND = "NOT_FOUND"
        const val BAD_REQUEST = "BAD_REQUEST"
        const val VALIDATION_FAILED = "VALIDATION_FAILED"
        const val NOT_IMPLEMENTED = "NOT_IMPLEMENTED"
        const val INTERNAL_ERROR = "INTERNAL_ERROR"
    }
}
