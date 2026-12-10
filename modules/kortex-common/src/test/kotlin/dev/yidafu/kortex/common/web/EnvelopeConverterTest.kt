package dev.yidafu.kortex.common.web

import dev.yidafu.kortex.common.api.ApiEnvelope
import dev.yidafu.kortex.common.json.KJson
import io.kotest.core.spec.IsolationMode
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets
import kotlinx.serialization.Serializable
import org.springframework.core.ResolvableType
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpOutputMessage
import org.springframework.http.MediaType

/*
 *  信封 converter 单元级用例化（2026-11-14 P3 收口批——五例提案行）：
 * 运行时类型包装 / 已是信封透传 / null-Unit data / 多态返回体 / 媒体类型面。
 * 传输面全链（/api 信封线格式、ResponseEntity<Unit> 族）仍由 kortex-app EnvelopeWireIT 承载。
 */
class EnvelopeConverterTest :
    FunSpec({
        isolationMode = IsolationMode.InstancePerTest

        val converter = EnvelopeKotlinSerializationHttpMessageConverter(KJson.default)

        fun writeBody(
            body: Any,
            type: ResolvableType = ResolvableType.forInstance(body),
        ): String {
            val out = CapturingOutput()
            converter.write(body, type, MediaType.APPLICATION_JSON, out, emptyMap<String, Any>())
            return String(out.bytes.toByteArray(), StandardCharsets.UTF_8)
        }

        test("成功响应运行时类型包装——子类实例按运行时类型编码进 data") {
            val json = writeBody(WireShape.Alpha(7))
            val envelope = KJson.default.parseToJsonElement(json).toString()
            envelope shouldContain "\"code\":0"
            envelope shouldContain "\"data\":{\"x\":7}"
        }

        test("已是信封原样透传——不二次包装（错误路径与成功路径同构前提）") {
            // 泛型信封声明类型（production 语义 = handler 返回类型驱动的 serializer 解析——无泛型实参的
            // 裸运行时类无 serializer 可解析，正是信封 converter 以声明类型入参的设计前提）
            val declaredType = ResolvableType.forClassWithGenerics(ApiEnvelope::class.java, ResolvableType.forClass(Unit::class.java))
            val json = writeBody(ApiEnvelope<Unit>(code = 42201, message = "校验失败", messageKey = "VALIDATION_FAILED"), declaredType)
            val envelope = KJson.default.parseToJsonElement(json).toString()
            envelope shouldContain "\"code\":42201"
            envelope.contains("\"data\":{\"code\"") shouldBe false
        }

        test("null-Unit data 编码——Unit 声明信封 data 恒 null 不造值") {
            writeBody(Unit) shouldBe """{"code":0,"message":"OK"}"""
        }

        test("多态返回体——sealed 族子类运行时类型编码不落基类默认") {
            val alpha = writeBody(WireShape.Alpha(1) as WireShape)
            alpha shouldContain "\"x\":1" // 子类 Alpha 形态
            val beta = writeBody(WireShape.Beta("s") as WireShape)
            beta shouldContain "\"y\":\"s\"" // 子类 Beta 形态
            // 同一声明基类下两子类形态互异——泛型擦除场景下若落同一 serializer 即不成立
            (!alpha.contains("\"y\"") && !beta.contains("\"x\"")) shouldBe true
        }

        test("媒体类型面——json 与 plus-json 双媒体类型声明（Spring 7 构造器显式）") {
            val supported = converter.supportedMediaTypes
            supported.contains(MediaType.APPLICATION_JSON) shouldBe true
            supported.any { it.type == "application" && it.subtype.endsWith("+json") && it.isWildcardSubtype } shouldBe true
        }
    })

/** 捕获信封字节的输出桩（headers + UTF-8 body 缓冲） */
private class CapturingOutput : HttpOutputMessage {
    val bytes = ByteArrayOutputStream()

    override fun getHeaders(): HttpHeaders = HttpHeaders()

    override fun getBody(): ByteArrayOutputStream = bytes
}

@Serializable
private sealed interface WireShape {
    @Serializable
    data class Alpha(
        val x: Int,
    ) : WireShape

    @Serializable
    data class Beta(
        val y: String,
    ) : WireShape
}
