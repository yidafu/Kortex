package dev.yidafu.kortex.common.web

import dev.yidafu.kortex.common.json.KJson
import kotlinx.serialization.json.Json
import org.springframework.boot.http.converter.autoconfigure.ServerHttpMessageConvertersCustomizer
import org.springframework.boot.web.servlet.FilterRegistrationBean
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.core.Ordered
import org.springframework.web.method.HandlerTypePredicate
import org.springframework.web.servlet.config.annotation.PathMatchConfigurer
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer

/**
 * 平台 MVC 装配：
 * - 平台包（dev.yidafu.kortex.**）控制器统一挂 /api 前缀（承原仓口径）——spec 路径 /forms → 线上 /api/forms，
 *   actuator 等非平台包不受影响
 * - 暴露统一 Json bean（Boot 4.1 检测到 Json 自动装配 kotlinx converter 的探测条件）
 * - 自研信封 converter 顶掉 kotlin-serialization json converter 槽位（见
 *   [EnvelopeKotlinSerializationHttpMessageConverter] 类 KDoc——ResponseBodyAdvice 在 kotlinx 链路下
 *   会因声明类型/运行体断裂而炸，包装收口在 converter 写路径；经 Boot ServerHttpMessageConvertersCustomizer
 *   通道装配，content negotiation 媒体类型面保持完整）
 */
@Configuration
class KortexWebConfiguration : WebMvcConfigurer {
    @Bean
    fun platformJson(): Json = KJson.default

    @Bean
    fun envelopeConvertersCustomizer(): ServerHttpMessageConvertersCustomizer =
        ServerHttpMessageConvertersCustomizer { builder ->
            builder.withKotlinSerializationJsonConverter(EnvelopeKotlinSerializationHttpMessageConverter(KJson.default))
        }

    /** X-Actor-Id → ActorContext 装配（平台统一身份头，auth 面落码前最小载体） */
    @Bean
    fun actorContextFilter(): FilterRegistrationBean<ActorContextFilter> {
        val registration = FilterRegistrationBean(ActorContextFilter())
        registration.addUrlPatterns("/*")
        registration.order = ACTOR_FILTER_ORDER
        return registration
    }

    override fun configurePathMatch(configurer: PathMatchConfigurer) {
        configurer.addPathPrefix(API_VERSION_PREFIX, HandlerTypePredicate.forBasePackage(PLATFORM_PACKAGE_PREFIX))
    }

    companion object {
        const val API_VERSION_PREFIX = "/api"
        const val PLATFORM_PACKAGE_PREFIX = "dev.yidafu.kortex"

        /** 身份过滤器先于业务链（HIGHEST_PRECEDENCE + 100，留并发上下文装饰余量） */
        const val ACTOR_FILTER_ORDER = Ordered.HIGHEST_PRECEDENCE + 100
    }
}
