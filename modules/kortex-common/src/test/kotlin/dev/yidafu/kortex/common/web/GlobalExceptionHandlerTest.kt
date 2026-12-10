package dev.yidafu.kortex.common.web

import dev.yidafu.kortex.common.api.ApiEnvelope
import dev.yidafu.kortex.common.api.ErrorCode
import dev.yidafu.kortex.common.api.ErrorCodes
import dev.yidafu.kortex.common.api.FieldIssue
import dev.yidafu.kortex.common.api.KortexException
import io.kotest.core.spec.IsolationMode
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import java.lang.reflect.ParameterizedType
import org.springframework.context.MessageSourceResolvable
import org.springframework.context.support.DefaultMessageSourceResolvable
import org.springframework.core.MethodParameter
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpInputMessage
import org.springframework.http.HttpMethod
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.http.converter.HttpMessageNotReadableException
import org.springframework.validation.BeanPropertyBindingResult
import org.springframework.validation.FieldError
import org.springframework.validation.method.MethodValidationResult
import org.springframework.validation.method.ParameterValidationResult
import org.springframework.web.bind.MethodArgumentNotValidException
import org.springframework.web.bind.MissingRequestHeaderException
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.method.annotation.HandlerMethodValidationException
import org.springframework.web.servlet.resource.NoResourceFoundException

/*
 * 七 handler 分流矩阵直测（提案 → 缺口收口批落位，2026-11-14）：
 * 逐分支断言 HTTP 状态 + 信封 code/messageKey/data；KortexException 状态派生（含 resolve
 * 失败 500 防御臂）、messageKey 透传、兜底 traceId、平台错误码段位回归同文件收口。
 */
class GlobalExceptionHandlerTest :
    FunSpec({
        isolationMode = IsolationMode.InstancePerTest

        val handler = GlobalExceptionHandler()
        // 校验类异常需要一个真实 MethodParameter 承载体——dummyHandler（类体成员）反射取签名
        val handlerMethod = GlobalExceptionHandlerTest::class.java.getDeclaredMethod("dummyHandler", SampleBody::class.java)

        test("MethodArgumentNotValid 分支——42201 携字段级明细") {
            val bindingResult = BeanPropertyBindingResult(SampleBody(), "sampleBody")
            bindingResult.rejectValue("name", "NotBlank", "不能为空")
            val parameter = MethodParameter(handlerMethod, 0)
            val response = handler.handleValidation(MethodArgumentNotValidException(parameter, bindingResult))

            response.statusCode shouldBe HttpStatus.UNPROCESSABLE_ENTITY
            response.body?.code shouldBe 42201
            response.body?.messageKey shouldBe "VALIDATION_FAILED"
            val issues = response.body?.data.orEmpty()
            issues.size shouldBe 1
            issues.first().field shouldBe "name"
            issues.first().message shouldBe "不能为空"
        }

        test("HandlerMethodValidation 分支——42201 同码") {
            val error = DefaultMessageSourceResolvable(arrayOf("sample.name.NotBlank"), "不能为空")
            val unwrapAdapter = { resolvable: MessageSourceResolvable, _: Class<*> ->
                resolvable.defaultMessage ?: resolvable.codes?.firstOrNull().orEmpty()
            }
            val validationResult =
                ParameterValidationResult(
                    MethodParameter(handlerMethod, 0),
                    SampleBody(),
                    listOf(error),
                    null,
                    null,
                    null,
                    unwrapAdapter,
                )
            val result = MethodValidationResult.create(SampleBody(), handlerMethod, listOf(validationResult))
            val response = handler.handleMethodValidation(HandlerMethodValidationException(result))
            response.statusCode shouldBe HttpStatus.UNPROCESSABLE_ENTITY
            response.body?.code shouldBe 42201
            response.body?.messageKey shouldBe "VALIDATION_FAILED"
        }

        test("MissingRequestHeader 分支——40101 认证面") {
            val parameter = MethodParameter(handlerMethod, 0)
            val response = handler.handleMissingHeader(MissingRequestHeaderException("X-Actor-Id", parameter))
            response.statusCode shouldBe HttpStatus.UNAUTHORIZED
            response.body?.code shouldBe 40101
            response.body?.messageKey shouldBe "UNAUTHORIZED"
        }

        test("HttpMessageNotReadable 分支——40001") {
            val ex =
                HttpMessageNotReadableException(
                    "bad json",
                    object : HttpInputMessage {
                        override fun getHeaders(): HttpHeaders = HttpHeaders()

                        override fun getBody() = ByteArray(0).inputStream()
                    },
                )
            val response = handler.handleNotReadable(ex)
            response.statusCode shouldBe HttpStatus.BAD_REQUEST
            response.body?.code shouldBe 40001
            response.body?.messageKey shouldBe "BAD_REQUEST"
        }

        test("MethodArgumentNotValid 分支——defaultMessage 缺席回落固定文案") {
            val bindingResult = BeanPropertyBindingResult(SampleBody(), "sampleBody")
            bindingResult.addError(FieldError("sampleBody", "name", null, false, null, null, null))
            val parameter = MethodParameter(handlerMethod, 0)
            val response = handler.handleValidation(MethodArgumentNotValidException(parameter, bindingResult))
            response.body?.code shouldBe 42201
            response.body
                ?.data
                ?.first()
                ?.message shouldBe "校验失败"
        }

        test("HttpMessageNotReadable 分支——cause 在场时 message 携原因") {
            val ex =
                HttpMessageNotReadableException(
                    "bad json",
                    RuntimeException("broken token"),
                    object : HttpInputMessage {
                        override fun getHeaders(): HttpHeaders = HttpHeaders()

                        override fun getBody() = ByteArray(0).inputStream()
                    },
                )
            val response = handler.handleNotReadable(ex)
            response.statusCode shouldBe HttpStatus.BAD_REQUEST
            requireNotNull(response.body?.message) shouldContain "broken token"
        }

        test("NoResourceFound 分支——40401 携资源路径") {
            val response = handler.handleNoResource(NoResourceFoundException(HttpMethod.GET, "/api/missing", "missing.js"))
            response.statusCode shouldBe HttpStatus.NOT_FOUND
            response.body?.code shouldBe 40401
            response.body?.messageKey shouldBe "NOT_FOUND"
            requireNotNull(response.body?.message) shouldContain "missing.js"
        }

        test("NotImplementedError 分支——50101 显式可辨不落 50001 假象") {
            val response = handler.handleNotImplemented(NotImplementedError("待 C1 落码"))
            response.statusCode shouldBe HttpStatus.NOT_IMPLEMENTED
            response.body?.code shouldBe 50101
            response.body?.messageKey shouldBe "NOT_IMPLEMENTED"
        }

        test("KortexException 分支——按码映射 HTTP 状态与 messageKey 与 issues 透传") {
            val ex = KortexException(ErrorCodes.STATE_CONFLICT, "非法迁移", listOf(FieldIssue("status", "终态")))
            val response = handler.handleKortex(ex)
            response.statusCode shouldBe HttpStatus.CONFLICT
            response.body?.code shouldBe 40901
            response.body?.messageKey shouldBe "STATE_CONFLICT"
            response.body?.message shouldBe "非法迁移"
            response.body
                ?.data
                ?.first()
                ?.message shouldBe "终态"
        }

        test("KortexException 分支——无法 resolve 的状态回退 500 防御臂") {
            val ex = KortexException(ErrorCode(99999, "SEGMENT_MISS"), "段位未定义")
            val response = handler.handleKortex(ex)
            response.statusCode shouldBe HttpStatus.INTERNAL_SERVER_ERROR
            response.body?.code shouldBe 99999
        }

        test("兜底分支——50001 携随机 traceId") {
            val response: ResponseEntity<ApiEnvelope<Unit>> = handler.handleUnexpected(RuntimeException("boom"))
            response.statusCode shouldBe HttpStatus.INTERNAL_SERVER_ERROR
            response.body?.code shouldBe 50001
            response.body?.messageKey shouldBe "INTERNAL_ERROR"
            response.body?.traceId.shouldNotBeNull()
        }

        test("handler 返回类型显式泛型实参——kotlinx converter 静态类型取 serializer 约束") {
            val rawReturn =
                handler::class.java.methods
                    .filter { it.isAnnotationPresent(ExceptionHandler::class.java) }
                    .filter { it.genericReturnType == ResponseEntity::class.java || it.genericReturnType !is ParameterizedType }
            rawReturn.isEmpty().shouldBe(
                true,
                "handler 返回类型必须带泛型实参（裸 ResponseEntity 会被 kotlinx converter 依静态类型解析失败）",
            )
            val unparameterizedEnvelope =
                handler::class.java.methods
                    .filter { it.isAnnotationPresent(ExceptionHandler::class.java) }
                    .mapNotNull { (it.genericReturnType as? ParameterizedType)?.actualTypeArguments?.first() }
                    .filter { it !is ParameterizedType }
            unparameterizedEnvelope.isEmpty().shouldBe(true, "信封类型必须参数化（裸 ApiEnvelope 同理拒绝）")
        }

        test("平台错误码段位回归——五位前三位与段内序号无撞（ErrorCodes 常量锚）") {
            val platformCodes =
                listOf(
                    ErrorCodes.UNAUTHORIZED,
                    ErrorCodes.NOT_FOUND,
                    ErrorCodes.BAD_REQUEST,
                    ErrorCodes.VALIDATION_FAILED,
                    ErrorCodes.NOT_IMPLEMENTED,
                    ErrorCodes.INTERNAL_ERROR,
                    ErrorCodes.STATE_CONFLICT,
                    ErrorCodes.VERSION_CONFLICT,
                    ErrorCodes.IDEMPOTENCY_DIGEST_MISMATCH,
                    ErrorCodes.IDEMPOTENCY_KEY_MISSING,
                    ErrorCodes.FORBIDDEN,
                    ErrorCodes.WO_NOT_FOUND,
                )
            platformCodes.forEach { code ->
                code.messageKey.isNotBlank().shouldBe(true, "messageKey 非空（FE i18n 稳定检索键）：${code.code}")
                code.code
                    .toString()
                    .length
                    .shouldBe(5, "五位码形态：${code.messageKey}")
            }
            // 前三位 → HTTP 派生 + 同前缀段内序号唯一
            platformCodes
                .groupBy { it.code / 100 }
                .forEach { (prefix, codes) ->
                    (prefix in 100..599).shouldBe(true, "HTTP 状态段位：$prefix")
                    val suffixes = codes.map { it.code % 100 }
                    suffixes
                        .distinct()
                        .size
                        .shouldBe(suffixes.size, "同前缀段内序号无撞：prefix=$prefix")
                }
        }
    }) {
    private class SampleBody {
        var name: String = ""
    }

    @Suppress("unused")
    private fun dummyHandler(body: SampleBody): String = body.name
}
