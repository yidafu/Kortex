package dev.yidafu.kortex.common.api

import kotlinx.serialization.Serializable

/**
 * API 统一响应封装（承原仓总览 §5.1）：`{ code, message, data, traceId }`。
 *
 * 成功响应经 [dev.yidafu.kortex.common.web.EnvelopeKotlinSerializationHttpMessageConverter] 写路径统一包装；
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

/** 业务错误码（五位 = 三位 HTTP 状态 + 段内序号）+ messageKey（FE i18n 稳定检索键）；随域落码在各自 api 包扩段内条目 */
data class ErrorCode(
    val code: Int,
    val messageKey: String,
)

/** 平台级错误码段位（域内错误码不在此扩——随域落码进各自 api 包，避免 common 膨胀） */
object ErrorCodes {
    val UNAUTHORIZED = ErrorCode(40101, "UNAUTHORIZED")
    val NOT_FOUND = ErrorCode(40401, "NOT_FOUND")
    val BAD_REQUEST = ErrorCode(40001, "BAD_REQUEST")
    val VALIDATION_FAILED = ErrorCode(42201, "VALIDATION_FAILED")
    val NOT_IMPLEMENTED = ErrorCode(50101, "NOT_IMPLEMENTED")
    val INTERNAL_ERROR = ErrorCode(50001, "INTERNAL_ERROR")

    // —— 40x 平台共享冲突/权限段（域内独占码不在此扩）——

    /** 状态冲突（非法迁移 / 终态操作；表单域 R11 状态机与各域状态机共用语义） */
    val STATE_CONFLICT = ErrorCode(40901, "STATE_CONFLICT")

    /** 版本冲突（乐观锁 CAS 0 行 / 幂等在途重入） */
    val VERSION_CONFLICT = ErrorCode(40902, "VERSION_CONFLICT")

    /** 幂等键摘要不一致（同 idem_key 异请求体；接入集成域 I2 段位，幂等底座暂收平台段） */
    val IDEMPOTENCY_DIGEST_MISMATCH = ErrorCode(40903, "IDEMPOTENCY_DIGEST_MISMATCH")

    /** 幂等键缺失（写操作必填面 42202；I3 开放面接线时经 [dev.yidafu.kortex.intake.api.IdempotencyPort] 缺键判定缝消费（C2 收编后契约位）） */
    val IDEMPOTENCY_KEY_MISSING = ErrorCode(42202, "IDEMPOTENCY_KEY_MISSING")

    /** 访问拒绝（角色/可见域越权） */
    val FORBIDDEN = ErrorCode(40302, "FORBIDDEN")

    /** 工单不存在（SLA 域段声明；工单工作台/表单域同码同义——businessKey 权威查无此行） */
    val WO_NOT_FOUND = ErrorCode(40490, "WO_NOT_FOUND")

    // —— 4014x / 413x AK 验签段已随 C2 收编迁出（2026-11-13）——权威面 =
    // kortex-api intake.api.IntakeErrorCodes（40140-40143/41302/40445/40944 原值承接，零新增码值）——
}
