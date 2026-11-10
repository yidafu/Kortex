package dev.yidafu.kortex.common.api

/**
 * 平台业务异常（承原仓 KortexException 语义）：携带五位错误码 + messageKey，
 * 经全局异常处理器映射为同构错误信封（HTTP 状态 = code 前三位）。
 * 域内错误码随域落码在各自 api 包声明 ErrorCode 常量后抛本异常，平台不重编不包装。
 */
class KortexException(
    val errorCode: ErrorCode,
    message: String,
    val issues: List<FieldIssue>? = null,
) : RuntimeException(message) {
    /** HTTP 状态 = 五位码前三位（40901 → 409） */
    val httpStatus: Int get() = errorCode.code / HTTP_STATUS_DIVISOR

    companion object {
        /** 五位错误码 = 三位 HTTP 状态 + 段内序号 */
        const val HTTP_STATUS_DIVISOR = 100
    }
}
