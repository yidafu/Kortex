package dev.yidafu.kortex.common.web

import dev.yidafu.kortex.common.api.ApiEnvelope
import java.lang.reflect.Type
import java.nio.charset.StandardCharsets
import kotlin.reflect.full.createType
import kotlinx.serialization.KSerializer
import kotlinx.serialization.builtins.nullable
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.serializer
import org.springframework.http.HttpOutputMessage
import org.springframework.http.MediaType
import org.springframework.http.converter.KotlinSerializationStringHttpMessageConverter

/**
 * 平台信封 JSON converter（kotlinx.serialization 版统一信封的落点）。
 *
 * 为什么不用 ResponseBodyAdvice：Spring 的 converter 选择与 serializer 解析都按**方法声明的返回类型**
 * （生成接口 ResponseEntity<FormDefPage>）——advice 把返回体换成 ApiEnvelope/String 后，kotlinx
 * converter 仍拿 FormDefPage 的 serializer 去编码 String，ClassCastException（落地实证）。converter
 * 内部自编码则完全绕开声明类型：以运行时类型构造精确 serializer，包成 ApiEnvelope 后落 UTF-8 字节。
 *
 * 注册：KortexWebConfiguration#extendMessageConverters 抢位首位（canWrite 门禁与 Boot 自动装配的
 * KotlinSerializationJsonHttpMessageConverter 同为 @Serializable + application/json）。
 * 读路径（请求体 FormCreate 等）不走本 override，继承自父类按声明类型反序列化。
 */
class EnvelopeKotlinSerializationHttpMessageConverter(
    private val platformJson: Json,
) : KotlinSerializationStringHttpMessageConverter<Json>(
    platformJson,
    // Spring 7 重构后构造器不再自带默认媒体类型集（content negotiation 聚合会因空列表炸）——显式声明，
    // 与 Boot 自动装配 kotlinx converter 的同款口径
    MediaType.APPLICATION_JSON,
    MediaType.parseMediaType("application/*+json"),
) {
    // Spring 7 重构后的覆写点：框架已按声明类型解析 serializer 传入（本文不消费它），
    // 信封编码以运行时类型自解析——完全绕开声明类型/运行体断裂
    @Suppress("UNCHECKED_CAST")
    override fun writeInternal(
        body: Any,
        serializer: KSerializer<Any>,
        format: Json,
        outputMessage: HttpOutputMessage,
    ) {
        val envelopeSerializer = envelopeSerializer(body) as KSerializer<Any>
        super.writeInternal(toEnvelope(body), envelopeSerializer, format, outputMessage)
    }

    private fun toEnvelope(body: Any): ApiEnvelope<Any?> = body as? ApiEnvelope<Any?> ?: ApiEnvelope.success(body)

    @Suppress("UNCHECKED_CAST")
    private fun envelopeSerializer(body: Any): KSerializer<ApiEnvelope<Any?>> {
        val data: Any? =
            when (body) {
                is ApiEnvelope<*> -> body.data
                else -> body
            }
        val dataSerializer: KSerializer<Any?> =
            when (data) {
                null -> Unit.serializer().nullable
                else -> serializer(data::class.createType())
            } as KSerializer<Any?>
        return ApiEnvelope.serializer(dataSerializer)
    }
}
