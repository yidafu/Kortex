package dev.yidafu.kortex.intake.infra.auth

import dev.yidafu.kortex.common.api.ApiEnvelope
import dev.yidafu.kortex.common.api.FieldIssue
import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.common.json.KJson
import jakarta.servlet.http.HttpServletResponse
import kotlinx.serialization.builtins.ListSerializer
import org.springframework.http.MediaType

/**
 * Servlet 通道错误信封直写（核心设计 §2-2-1；承原仓 ServletErrorEnvelopeWriter 语义）：
 * OpenApiAuthFilter 为原生 servlet 过滤器（先于 DispatcherServlet，GlobalExceptionHandler
 * 异常机制覆盖不到）——错误信封线格式与 common GlobalExceptionHandler 逐字段一致
 * （{code, message, data, traceId, messageKey}；KJson 单例序列化，explicitNulls=false 与
 * 成功/错误信封同构）。单份收口：过滤器双闸超限 / 验签拒绝 / 未预期异常兜底三出口共用。
 */
internal object ServletErrorEnvelopeWriter {
    fun write(
        response: HttpServletResponse,
        ex: KortexException,
    ) {
        response.status = ex.httpStatus
        response.contentType = MediaType.APPLICATION_JSON_VALUE
        response.characterEncoding = "UTF-8"
        val body =
            ApiEnvelope(
                code = ex.errorCode.code,
                message = ex.message ?: ex.errorCode.messageKey,
                data = ex.issues,
                traceId = null,
                messageKey = ex.errorCode.messageKey,
            )
        val serializer = ApiEnvelope.serializer(ListSerializer(FieldIssue.serializer()))
        response.writer.use { it.write(KJson.default.encodeToString(serializer, body)) }
    }
}
