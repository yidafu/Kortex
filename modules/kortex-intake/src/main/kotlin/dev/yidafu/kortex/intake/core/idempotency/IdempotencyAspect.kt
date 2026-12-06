package dev.yidafu.kortex.intake.core.idempotency

import dev.yidafu.kortex.common.actor.ActorContext
import dev.yidafu.kortex.common.api.ErrorCodes
import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.common.json.KJson
import dev.yidafu.kortex.intake.api.IdempotencyBegin
import dev.yidafu.kortex.intake.api.IdempotencyPort
import dev.yidafu.kortex.intake.api.IdempotencyScope
import dev.yidafu.kortex.intake.api.Idempotent
import dev.yidafu.kortex.intake.infra.auth.HashingRequestWrapper
import jakarta.servlet.http.HttpServletRequest
import java.lang.reflect.ParameterizedType
import java.lang.reflect.Type
import kotlin.reflect.KClassifier
import kotlin.reflect.KType
import kotlin.reflect.full.createType
import kotlinx.serialization.KSerializer
import kotlinx.serialization.serializer
import org.aspectj.lang.ProceedingJoinPoint
import org.aspectj.lang.annotation.Around
import org.aspectj.lang.annotation.Aspect
import org.aspectj.lang.reflect.MethodSignature
import org.slf4j.LoggerFactory
import org.springframework.core.Ordered
import org.springframework.core.annotation.Order
import org.springframework.http.ResponseEntity
import org.springframework.stereotype.Component
import org.springframework.web.context.request.RequestContextHolder
import org.springframework.web.context.request.ServletRequestAttributes

/**
 * 幂等切面（核心设计 §2-4-3 消费矩阵——凭证管理端点族 GENERIC 建议携带；/open/form-data 与
 * /intake/push 的创建幂等不挂切面：判定单点在表单域步序）：@Idempotent(scope) 写路径进入——
 * ① 必填面（DOCUMENT_CREATE / DOCUMENT_UPDATE）缺 Idempotency-Key → 42202（GENERIC 缺键直通）；
 * ② 摘要 = method + path + 全 body 流式 SHA-256（[HashingRequestWrapper] 携键才包装，
 *    摘要相等蕴含整个 body 相等）；③ 首次放行 → complete 回写快照（业务失败 abandon）；
 * ④ Replay 按方法返回型反序列化（ResponseEntity 保留首 httpStatus；损坏 = 50001）；
 * ⑤ Conflict → 40903。
 *
 * @Order(HIGHEST_PRECEDENCE + 10) = 位于事务拦截器之外（+10 为精确语义：纯 HIGHEST 会抢
 * AspectJ ExposeInvocationInterceptor 前面致参数绑定失败 500）——begin/complete/abandon 三短事务
 * 真正独立于业务事务（proceed 返回即业务事务已提交，§2-4-2 order 语义承原仓）。
 */
@Aspect
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 10)
class IdempotencyAspect(
    private val port: IdempotencyPort,
) {
    private val log = LoggerFactory.getLogger(IdempotencyAspect::class.java)

    @Around("@annotation(idempotent)")
    fun around(
        joinPoint: ProceedingJoinPoint,
        idempotent: Idempotent,
    ): Any? {
        val attributes =
            RequestContextHolder.getRequestAttributes() as? ServletRequestAttributes
                ?: return joinPoint.proceed()
        val request = attributes.request
        val idemKey = request.getHeader(HEADER_KEY)?.trim().orEmpty()
        if (idemKey.isEmpty()) {
            if (idempotent.scope != IdempotencyScope.GENERIC) {
                throw KortexException(ErrorCodes.IDEMPOTENCY_KEY_MISSING, "缺少幂等键（Idempotency-Key）")
            }
            // GENERIC 缺键：建议携带，缺省直通
            return joinPoint.proceed()
        }
        val actorId = ActorContext.get()?.username ?: SYSTEM_ACTOR
        val requestHash = IdempotencyPort.requestHash(request.method, request.requestURI, bodyDigest(request))
        return when (val begin = port.begin(idemKey, actorId, idempotent.scope, requestHash)) {
            is IdempotencyBegin.FirstTime -> {
                try {
                    val response = joinPoint.proceed()
                    port.complete(begin.recordId, snapshotOf(response), httpStatusOf(response))
                    response
                } catch (ex: Throwable) {
                    port.abandon(begin.recordId)
                    throw ex
                }
            }

            is IdempotencyBegin.Replay -> {
                log.debug("幂等命中回放：key={} actor={} status={}", idemKey, actorId, begin.httpStatus)
                replayOf(joinPoint, begin, idemKey)
            }

            IdempotencyBegin.Conflict -> {
                throw KortexException(ErrorCodes.IDEMPOTENCY_DIGEST_MISMATCH, "幂等键冲突（同键异摘要或处理中）")
            }
        }
    }

    // ------------------------------------------------------------------ 内部

    /**
     * 回放按方法返回型分流：ResponseEntity 控制器级保留首 httpStatus + 反序列化 body；
     * 其余（服务级业务载体）反序列化为方法返回型原值返回——CGLIB 代理边界按方法签名 checkcast，
     * 统一回放 ResponseEntity 必崩 ClassCastException（原仓 U5 审查同口径）。快照由本切面同型
     * 序列化写入，反序列化失败 = 快照损坏/类型漂移内部错误 50001。
     */
    private fun replayOf(
        joinPoint: ProceedingJoinPoint,
        begin: IdempotencyBegin.Replay,
        idemKey: String,
    ): Any? {
        val signature =
            joinPoint.signature as? MethodSignature
                ?: throw KortexException(ErrorCodes.INTERNAL_ERROR, message = "幂等回放点非方法切面：$idemKey")
        val genericReturnType = signature.method.genericReturnType
        if (genericReturnType is ParameterizedType && genericReturnType.rawType == ResponseEntity::class.java) {
            val body = decodeSnapshot(genericReturnType.actualTypeArguments[0], begin, idemKey) ?: return null
            return ResponseEntity.status(begin.httpStatus).body(body)
        }
        return decodeSnapshot(genericReturnType, begin, idemKey)
    }

    private fun decodeSnapshot(
        type: Type,
        begin: IdempotencyBegin.Replay,
        idemKey: String,
    ): Any? =
        runCatching {
            KJson.default.decodeFromString(serializerOf(type), begin.responseSnapshot)
        }.getOrElse { ex ->
            log.error("幂等回放快照反序列化失败（快照损坏或返回型漂移）key={} type={}", idemKey, type, ex)
            throw KortexException(ErrorCodes.INTERNAL_ERROR, message = "幂等回放快照损坏：$idemKey")
        }

    /** 返回型 → kotlinx serializer（@Serializable 生成模型经 kotlin-reflect KType 解析；非类形态 = 内部错误） */
    @Suppress("UNCHECKED_CAST")
    private fun serializerOf(type: Type): KSerializer<Any> {
        val kType: KType =
            when (val classifier: KClassifier? = (type as? Class<*>)?.kotlin) {
                null -> throw IllegalArgumentException("非类返回型：$type")
                else -> classifier.createType()
            }
        return serializer(kType) as KSerializer<Any>
    }

    /** 快照 = 响应体 data 面单源序列化（ResponseEntity 取 body——null body 与空返回同落 null 占位；KJson 键序稳定） */
    private fun snapshotOf(response: Any?): String {
        val body: Any? = if (response is ResponseEntity<*>) response.body else response
        if (body == null) return NULL_SNAPSHOT
        return KJson.default.encodeToString(serializerOf(body.javaClass), body)
    }

    private fun httpStatusOf(response: Any?): Int = (response as? ResponseEntity<*>)?.statusCode?.value() ?: DEFAULT_HTTP_STATUS

    /** body 摘要源（包装器缺席 = 非 /api 前缀分发路径——回退空 body 摘要，不得静默绕过冲突判定） */
    private fun bodyDigest(request: HttpServletRequest): String =
        (request as? HashingRequestWrapper)?.bodyDigest() ?: HashingRequestWrapper.EMPTY_BODY_DIGEST

    private companion object {
        const val HEADER_KEY = "Idempotency-Key"
        const val SYSTEM_ACTOR = "SYSTEM"
        const val DEFAULT_HTTP_STATUS = 200
        const val NULL_SNAPSHOT = "null"
    }
}
