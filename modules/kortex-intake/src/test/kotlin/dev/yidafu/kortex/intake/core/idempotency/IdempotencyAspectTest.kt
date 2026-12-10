package dev.yidafu.kortex.intake.core.idempotency

import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.common.json.KJson
import dev.yidafu.kortex.intake.api.IdempotencyBegin
import dev.yidafu.kortex.intake.api.IdempotencyPort
import dev.yidafu.kortex.intake.api.IdempotencyScope
import dev.yidafu.kortex.intake.api.Idempotent
import dev.yidafu.kortex.intake.api.model.IntakeChannel
import dev.yidafu.kortex.intake.api.model.IntakeCredentialStatus
import dev.yidafu.kortex.intake.api.model.IntakeCredentialView
import dev.yidafu.kortex.intake.infra.auth.HashingRequestWrapper
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.IsolationMode
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.types.shouldBeSameInstanceAs
import java.lang.reflect.Method
import kotlinx.datetime.Instant
import org.aspectj.lang.ProceedingJoinPoint
import org.aspectj.lang.Signature
import org.aspectj.lang.reflect.MethodSignature
import org.mockito.Mockito
import org.mockito.Mockito.`when`
import org.springframework.http.ResponseEntity
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.web.context.request.RequestContextHolder
import org.springframework.web.context.request.ServletRequestAttributes

/*
 * 幂等切面分支单测（kover 补强——HTTP 面不可达臂：非请求上下文直通/必填面缺键 42202/
 * 回放按返回型分流〔ResponseEntity 与服务级〕/快照损坏 50001/泛型返回型 50001/
 * 业务失败 abandon 重抛）。请求上下文经 RequestContextHolder 显式装配/清理。
 */
class IdempotencyAspectTest :
    FunSpec({
        isolationMode = IsolationMode.InstancePerTest

        test("包装器缺席回退空体摘要（不静默绕过冲突判定）") {
            val port = StubPort(beginOutcome = IdempotencyBegin.FirstTime("11"))
            val aspect = IdempotencyAspect(port)
            val m = method("serviceLike")
            // 非 HashingRequestWrapper 请求（摘要过滤器缺席的非标准分发路径）——回退空 body 摘要
            val plain = MockHttpServletRequest("POST", "/api/intake/credentials")
            plain.addHeader("Idempotency-Key", "k-plain")
            plain.setContent("""{"b":1}""".toByteArray())
            RequestContextHolder.setRequestAttributes(ServletRequestAttributes(plain))
            try {
                aspect.around(joinPointOf(m) { view() }, annotationOf(m))
                port.completed shouldHaveSize 1
            } finally {
                RequestContextHolder.resetRequestAttributes()
            }
        }

        test("回放点非方法签名防御臂 50001") {
            withRequest("k-def") {
                val port = StubPort(beginOutcome = IdempotencyBegin.Replay("""{"id":1}""", 200))
                val aspect = IdempotencyAspect(port)
                val joinPoint = Mockito.mock(ProceedingJoinPoint::class.java)
                `when`(joinPoint.signature).thenReturn(Mockito.mock(Signature::class.java))
                val m = method("controllerLike")
                shouldThrow<KortexException> { aspect.around(joinPoint, annotationOf(m)) }.errorCode.code shouldBe 50001
            }
        }

        test("非请求上下文直通") {
            val port = StubPort()
            val aspect = IdempotencyAspect(port)
            val joinPoint = joinPointOf(method("serviceLike")) { "raw" }
            aspect.around(joinPoint, annotationOf(method("serviceLike"))) shouldBe "raw"
            port.completed.shouldBeEmpty()
        }

        test("必填面缺键 42202 与 GENERIC 缺键直通") {
            val aspect = IdempotencyAspect(StubPort())
            // DOCUMENT_CREATE 缺键 → 42202
            withRequest(null) {
                shouldThrow<KortexException> {
                    aspect.around(
                        joinPointOf(method("requiredLike")) { view() },
                        annotationOf(method("requiredLike")),
                    )
                }.errorCode
                    .code shouldBe 42202
            }
            // GENERIC 缺键 → 直通 proceed
            withRequest(null) {
                aspect.around(joinPointOf(method("serviceLike")) { "ok" }, annotationOf(method("serviceLike"))) shouldBe "ok"
            }
        }

        test("FirstTime 放行回写快照与业务失败 abandon 重抛") {
            val port = StubPort(beginOutcome = IdempotencyBegin.FirstTime("7"))
            val aspect = IdempotencyAspect(port)
            val m = method("controllerLike")
            withRequest("k1") {
                val response = aspect.around(joinPointOf(m) { ResponseEntity.ok(view()) }, annotationOf(m)) as ResponseEntity<*>
                response.statusCode.value() shouldBe 200
                port.completed shouldHaveSize 1
                port.completed[0].first shouldBe "7"
                port.completed[0].third shouldBe 200
                port.completed[0].second shouldContain "\"appKey\":\"ak-x\""
            }
            // 业务失败 → abandon + 原异常重抛。生产抛点 IdempotencyAspect.kt:78-80（catch Throwable →
            // port.abandon → throw ex）零包装零错误码面——故钉「同一实例原样重抛」，防改写成新造同文案异常
            withRequest("k2") {
                val failure = IllegalStateException("boom")
                val ex =
                    shouldThrow<IllegalStateException> {
                        aspect.around(
                            joinPointOf(m) { throw failure },
                            annotationOf(m),
                        )
                    }
                ex shouldBeSameInstanceAs failure
                ex.message shouldBe "boom"
                port.abandoned shouldBe listOf("7")
            }
        }

        test("Replay 按返回型分流与快照损坏 50001") {
            val snapshot = KJson.default.encodeToString(IntakeCredentialView.serializer(), view())
            // ResponseEntity 级：保留首 httpStatus + 反序列化 body
            withRequest("k3") {
                val replay = IdempotencyBegin.Replay(snapshot, 201)
                val m = method("controllerLike")
                val port = StubPort(beginOutcome = replay)
                val response = IdempotencyAspect(port).around(joinPointOf(m) { error("不可达") }, annotationOf(m)) as ResponseEntity<*>
                response.statusCode.value() shouldBe 201
                response.body shouldBe view()
            }
            // 服务级（非 ResponseEntity）：反序列化为方法返回型原值返回
            withRequest("k4") {
                val port = StubPort(beginOutcome = IdempotencyBegin.Replay(snapshot, 200))
                val m = method("serviceLike")
                IdempotencyAspect(port).around(joinPointOf(m) { error("不可达") }, annotationOf(m)) shouldBe view()
            }
            // 快照损坏 → 50001
            withRequest("k5") {
                val port = StubPort(beginOutcome = IdempotencyBegin.Replay("{not-json", 200))
                val m = method("controllerLike")
                shouldThrow<KortexException> {
                    IdempotencyAspect(port).around(joinPointOf(m) { error("不可达") }, annotationOf(m))
                }.errorCode
                    .code shouldBe 50001
            }
            // 泛型返回型（类型擦除非 Class 形态）→ 50001（快照/返回型漂移防御）
            withRequest("k6") {
                val port = StubPort(beginOutcome = IdempotencyBegin.Replay("[]", 200))
                val m = method("genericListLike")
                shouldThrow<KortexException> {
                    IdempotencyAspect(port).around(joinPointOf(m) { error("不可达") }, annotationOf(m))
                }.errorCode
                    .code shouldBe 50001
            }
        }

        test("Conflict 翻 40903 与空体快照 null 载体") {
            withRequest("k7") {
                val port = StubPort(beginOutcome = IdempotencyBegin.Conflict)
                val m = method("serviceLike")
                shouldThrow<KortexException> { IdempotencyAspect(port).around(joinPointOf(m) { view() }, annotationOf(m)) }
                    .errorCode
                    .code shouldBe 40903
            }
            // ResponseEntity 空 body → 快照 null 占位（httpStatusOf 缺省 200 分流）
            withRequest("k8") {
                val port = StubPort(beginOutcome = IdempotencyBegin.FirstTime("9"))
                val m = method("nullBodyLike")
                IdempotencyAspect(port).around(joinPointOf(m) { ResponseEntity.ok().body<IntakeCredentialView>(null) }, annotationOf(m))
                port.completed[0].second shouldBe "null"
                port.completed[0].third shouldBe 200
            }
        }
    })

// ---------- 夹具与辅助（文件级私有 = 原类成员的等价搬移，不依赖 spec 作用域） ----------

/** 切面标注夹具（真实注解实例 + 反射方法签名——回放分流按返回型取） */
private class Fixture {
    @Idempotent(IdempotencyScope.GENERIC)
    fun controllerLike(): ResponseEntity<IntakeCredentialView> = ResponseEntity.ok(view())

    @Idempotent(IdempotencyScope.DOCUMENT_CREATE)
    fun requiredLike(): ResponseEntity<IntakeCredentialView> = ResponseEntity.ok(view())

    @Idempotent(IdempotencyScope.GENERIC)
    fun serviceLike(): IntakeCredentialView = view()

    @Idempotent(IdempotencyScope.GENERIC)
    fun genericListLike(): List<IntakeCredentialView> = listOf(view())

    @Idempotent(IdempotencyScope.GENERIC)
    fun nullBodyLike(): ResponseEntity<IntakeCredentialView> = ResponseEntity.ok().body(null)
}

/** 判定可控端口桩（记录 complete/abandon 调用） */
private class StubPort(
    var beginOutcome: IdempotencyBegin = IdempotencyBegin.Conflict,
) : IdempotencyPort {
    val completed = mutableListOf<Triple<String, String, Int>>()
    val abandoned = mutableListOf<String>()

    override fun begin(
        idemKey: String,
        actorId: String,
        scope: IdempotencyScope,
        requestHash: String,
    ): IdempotencyBegin = beginOutcome

    override fun complete(
        recordId: String,
        responseSnapshot: String,
        httpStatus: Int,
    ) {
        completed += Triple(recordId, responseSnapshot, httpStatus)
    }

    override fun abandon(recordId: String) {
        abandoned += recordId
    }
}

private fun joinPointOf(
    method: Method,
    proceed: () -> Any?,
): ProceedingJoinPoint {
    val signature = Mockito.mock(MethodSignature::class.java)
    `when`(signature.method).thenReturn(method)
    val joinPoint = Mockito.mock(ProceedingJoinPoint::class.java)
    `when`(joinPoint.signature).thenReturn(signature)
    `when`(joinPoint.proceed()).thenAnswer { proceed() }
    return joinPoint
}

private fun annotationOf(method: Method): Idempotent = method.getAnnotation(Idempotent::class.java)

private fun withRequest(
    idemKey: String?,
    block: () -> Unit,
) {
    val request = MockHttpServletRequest("POST", "/api/intake/credentials")
    if (idemKey != null) request.addHeader("Idempotency-Key", idemKey)
    request.setContent("""{"b":1}""".toByteArray())
    RequestContextHolder.setRequestAttributes(ServletRequestAttributes(HashingRequestWrapper(request)))
    try {
        block()
    } finally {
        RequestContextHolder.resetRequestAttributes()
    }
}

private fun method(name: String): Method = Fixture::class.java.getDeclaredMethod(name).also { it.isAccessible = true }

/** 夹具视图（切面快照序列化载体） */
private fun view() =
    IntakeCredentialView(
        id = 1L,
        appName = "a",
        appKey = "ak-x",
        status = IntakeCredentialStatus.ACTIVE,
        systemKey = "s",
        displayName = "d",
        channel = IntakeChannel.API,
        versionNo = 0L,
        createTime = Instant.fromEpochMilliseconds(0),
        updateTime = Instant.fromEpochMilliseconds(0),
    )
