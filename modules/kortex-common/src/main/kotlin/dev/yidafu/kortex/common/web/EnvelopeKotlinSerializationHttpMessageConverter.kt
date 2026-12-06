package dev.yidafu.kortex.common.web

import dev.yidafu.kortex.common.api.ApiEnvelope
import kotlinx.serialization.KSerializer
import kotlinx.serialization.builtins.nullable
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.serializer
import org.springframework.core.ResolvableType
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
    // Unit 写臂开闸（ResponseEntity<Unit> PUT 族）：kotlin.Unit 无 @Serializable 注解，父类类型谓词
    // canWrite 恒拒 → 选不到 converter → HttpMessageNotWritableException → 50001（P6.1 E2E/信封 IT
    // 双实证）。声明类型 Unit 时短路放行——writeInternal 走 Unit 臂落 data:null 信封。
    override fun canWrite(
        elementType: ResolvableType,
        targetClass: Class<*>,
        contentType: MediaType?,
    ): Boolean = elementType.toClass() == Unit::class.java || super.canWrite(elementType, targetClass, contentType)

    override fun canWrite(
        clazz: Class<*>,
        mediaType: MediaType?,
    ): Boolean = clazz == Unit::class.java || super.canWrite(clazz, mediaType)

    // Spring 7 重构后的覆写点：**消费框架按声明类型解析好的 serializer 形参**（泛型实参保全——此前以
    // 运行时 data::class.createType() 自解析会丢 List<T> 类型实参，GET 列表族全线 50001，P6.1 E2E
    // 首跑炸出）；Unit 声明信封 data 恒 null 不造值。
    @Suppress("UNCHECKED_CAST")
    override fun writeInternal(
        body: Any,
        serializer: KSerializer<Any>,
        format: Json,
        outputMessage: HttpOutputMessage,
    ) {
        if (body is ApiEnvelope<*>) {
            // 已是信封原样透传（@ExceptionHandler 返回形态）——数据 serializer 不能走运行时
            // createType()（泛型类如 List<FieldIssue> 抛「declares 1 type parameters」→ 处理器内
            // 二次失败 → /error LinkedHashMap 无 converter → 50001 二次包装，实证）；防御性
            // JsonElement 递归 walker 编码（形状无损——错误信封只含标量/集合）。
            val dataElement: JsonElement? = toElement(body.data)
            super.writeInternal(
                ApiEnvelope(body.code, body.message, dataElement, body.traceId, body.messageKey),
                ApiEnvelope.serializer(JsonElement.serializer().nullable) as KSerializer<Any>,
                format,
                outputMessage,
            )
            return
        }
        val isUnit = serializer.descriptor.serialName == "kotlin.Unit" || body is Unit
        val data: Any? = if (isUnit) null else body
        val dataSerializer = (if (isUnit) Unit.serializer() else serializer).nullable
        super.writeInternal(
            ApiEnvelope.success(data),
            ApiEnvelope.serializer(dataSerializer) as KSerializer<Any>,
            format,
            outputMessage,
        )
    }

    /** 运行时形状 walker（无类型信息安全编码——信封透传支路专用，主支路走声明类型 serializer） */
    private fun toElement(value: Any?): JsonElement =
        when (value) {
            null -> {
                JsonNull
            }

            is JsonElement -> {
                value
            }

            is Map<*, *> -> {
                buildJsonObject {
                    value.forEach { (k, v) -> put(k.toString(), toElement(v)) }
                }
            }

            is List<*> -> {
                buildJsonArray {
                    value.forEach { add(toElement(it)) }
                }
            }

            is String -> {
                JsonPrimitive(value)
            }

            is Boolean -> {
                JsonPrimitive(value)
            }

            is Number -> {
                JsonPrimitive(value)
            }

            else -> {
                // @Serializable 载荷（如 FieldIssue）按**运行时类**取生成器编码——此前 reified<Any>
                // 取不到序列化器即静默落 toString，42201 data 变成 ["FieldIssue(field=…, message=…)"]，
                // 字段级明细在线上不可解析（FE 无法逐字段/逐节点回显）。
                @Suppress("UNCHECKED_CAST")
                val runtime =
                    runCatching { platformJson.serializersModule.serializer(value.javaClass) as KSerializer<Any> }
                        .getOrNull()
                runtime
                    ?.let { serializer -> runCatching { platformJson.encodeToJsonElement(serializer, value) }.getOrNull() }
                    ?: JsonPrimitive(value.toString())
            }
        }
}
