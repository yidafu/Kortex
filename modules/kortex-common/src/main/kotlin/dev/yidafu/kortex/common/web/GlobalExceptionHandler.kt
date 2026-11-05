package dev.yidafu.kortex.common.web

import dev.yidafu.kortex.common.api.ApiEnvelope
import dev.yidafu.kortex.common.api.ErrorCodes
import dev.yidafu.kortex.common.api.FieldIssue
import java.util.UUID
import org.slf4j.LoggerFactory
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.http.converter.HttpMessageNotReadableException
import org.springframework.web.bind.MethodArgumentNotValidException
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.RestControllerAdvice
import org.springframework.web.method.annotation.HandlerMethodValidationException
import org.springframework.web.servlet.resource.NoResourceFoundException

/**
 * 全局异常处理（承原仓 GlobalExceptionHandler 语义）：所有错误返回真实线格式错误信封
 * （与成功信封同构；code 五位，messageKey 为 FE i18n 稳定检索键）。
 * handler 方法返回类型显式带泛型实参——kotlinx converter 依静态返回类型解析 serializer。
 */
@RestControllerAdvice
class GlobalExceptionHandler {
    private val log = LoggerFactory.getLogger(GlobalExceptionHandler::class.java)

    /** @Valid body 校验失败 → 42201 + 字段级明细 */
    @ExceptionHandler(MethodArgumentNotValidException::class)
    fun handleValidation(ex: MethodArgumentNotValidException): ResponseEntity<ApiEnvelope<List<FieldIssue>>> {
        val issues =
            ex.bindingResult
                .fieldErrors
                .map { FieldIssue(it.field, it.defaultMessage ?: "校验失败") }
        return envelope(
            HttpStatus.UNPROCESSABLE_ENTITY,
            ErrorCodes.VALIDATION_FAILED,
            ErrorCodes.MessageKeys.VALIDATION_FAILED,
            "请求参数校验失败",
            issues,
        )
    }

    /** 方法级参数校验失败（@RequestParam/@PathVariable 约束）→ 42201 */
    @ExceptionHandler(HandlerMethodValidationException::class)
    fun handleMethodValidation(ex: HandlerMethodValidationException): ResponseEntity<ApiEnvelope<Unit>> =
        envelope(
            HttpStatus.UNPROCESSABLE_ENTITY,
            ErrorCodes.VALIDATION_FAILED,
            ErrorCodes.MessageKeys.VALIDATION_FAILED,
            ex.message,
            null,
        )

    /** 请求体不可读（JSON 语法/形态错误）→ 40001 */
    @ExceptionHandler(HttpMessageNotReadableException::class)
    fun handleNotReadable(ex: HttpMessageNotReadableException): ResponseEntity<ApiEnvelope<Unit>> =
        envelope(
            HttpStatus.BAD_REQUEST,
            ErrorCodes.BAD_REQUEST,
            ErrorCodes.MessageKeys.BAD_REQUEST,
            "请求体不可读：${ex.cause?.message ?: ex.message}",
            null,
        )

    /** 静态资源/路径未命中 → 40401 */
    @ExceptionHandler(NoResourceFoundException::class)
    fun handleNoResource(ex: NoResourceFoundException): ResponseEntity<ApiEnvelope<Unit>> =
        envelope(
            HttpStatus.NOT_FOUND,
            ErrorCodes.NOT_FOUND,
            ErrorCodes.MessageKeys.NOT_FOUND,
            "资源不存在：${ex.resourcePath}",
            null,
        )

    /** 脚手架 TODO 占位端点（NotImplementedError）显式可辨，不落 50001 假象 */
    @ExceptionHandler(NotImplementedError::class)
    fun handleNotImplemented(ex: NotImplementedError): ResponseEntity<ApiEnvelope<Unit>> =
        envelope(
            HttpStatus.NOT_IMPLEMENTED,
            ErrorCodes.NOT_IMPLEMENTED,
            ErrorCodes.MessageKeys.NOT_IMPLEMENTED,
            "端点未实现（脚手架占位）：${ex.message}",
            null,
        )

    /** 兜底：未预期异常 → 50001，traceId 随机生成（链路追踪接入后取真实 traceId） */
    @ExceptionHandler(Exception::class)
    fun handleUnexpected(ex: Exception): ResponseEntity<ApiEnvelope<Unit>> {
        val traceId = UUID.randomUUID().toString()
        log.error("unexpected error (traceId={})", traceId, ex)
        return envelope(
            HttpStatus.INTERNAL_SERVER_ERROR,
            ErrorCodes.INTERNAL_ERROR,
            ErrorCodes.MessageKeys.INTERNAL_ERROR,
            "平台内部错误",
            null,
            traceId,
        )
    }

    private fun <T> envelope(
        status: HttpStatus,
        code: Int,
        messageKey: String,
        message: String,
        data: T?,
        traceId: String? = null,
    ): ResponseEntity<ApiEnvelope<T>> =
        ResponseEntity
            .status(status)
            .body(ApiEnvelope(code = code, message = message, data = data, traceId = traceId, messageKey = messageKey))
}
