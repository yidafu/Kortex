package dev.yidafu.kortex.common.web

import dev.yidafu.kortex.common.json.KJson
import io.kotest.assertions.withClue
import io.kotest.core.spec.IsolationMode
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import io.kotest.matchers.types.shouldBeSameInstanceAs
import java.lang.reflect.Proxy
import java.util.function.Predicate
import kotlinx.serialization.json.Json
import org.springframework.http.MediaType
import org.springframework.web.servlet.config.annotation.PathMatchConfigurer

/*
 *  MVC 装配单元级用例化（2026-11-14 P3 收口批——三例提案行）：
 * /api 前缀包谓词 / platformJson bean 装配 / actorContextFilter 注册序。
 * 传输面全链（spec /forms → /api/forms 线上形态）仍由 app 探针 IT 承载。
 */
class KortexWebConfigurationTest :
    FunSpec({
        isolationMode = IsolationMode.InstancePerTest

        val configuration = KortexWebConfiguration()

        test("platformJson bean 装配——统一 Json 单例同源暴露") {
            val bean: Json = configuration.platformJson()
            bean shouldBeSameInstanceAs KJson.default
        }

        test("信封 converter 顶槽装配——customizer 向 Builder 注册平台信封 converter（Boot 41 通道）") {
            val customizer = configuration.envelopeConvertersCustomizer()
            // ServerBuilder 是 spring-web 7 的接口——动态代理记录 customizer 的注册动作。
            // 旧断言 `customizer.toString().isNotEmpty()` 对任何对象恒真，证明不了顶槽装配。
            val customize = customizer::class.java.methods.first { it.name == "customize" && !it.isBridge }
            val builderType = customize.parameterTypes.single()
            val registered = mutableListOf<Any?>()
            val builder =
                Proxy.newProxyInstance(
                    builderType.classLoader,
                    arrayOf(builderType),
                ) { _, method, args ->
                    if (method.name == "withKotlinSerializationJsonConverter") {
                        registered += args?.firstOrNull()
                    }
                    null
                }
            customize.invoke(customizer, builder)
            registered.size shouldBe 1 // customizer 必须恰好顶一次 kotlin-serialization 槽
            val converter =
                requireNotNull(registered.single() as? EnvelopeKotlinSerializationHttpMessageConverter) {
                    "顶槽的必须是平台信封 converter，实际 ${registered.single()?.javaClass?.name}"
                }
            // 平台 Json 单例同源（与 platformJson bean 断言互证）；Spring 7 构造器不再自带媒体类型
            val jsonField = EnvelopeKotlinSerializationHttpMessageConverter::class.java.getDeclaredField("platformJson")
            jsonField.isAccessible = true
            withClue("信封 converter 须复用平台 Json 单例") {
                jsonField.get(converter) shouldBeSameInstanceAs KJson.default
            }
            converter.supportedMediaTypes
                .contains(MediaType.APPLICATION_JSON)
                .shouldBe(true, "顶槽 converter 必须声明 application/json")
        }

        test("actorContextFilter 注册序——HIGHEST+100 全覆盖 urlPatterns") {
            val registration = configuration.actorContextFilter()
            registration.order shouldBe KortexWebConfiguration.ACTOR_FILTER_ORDER
            registration.urlPatterns.contains("/*") shouldBe true
            registration.filter shouldBeInstanceOf ActorContextFilter::class
        }

        test("api 前缀包谓词——平台包装挂 api 前缀，非平台包不受影响") {
            val configurer = PathMatchConfigurer()
            configuration.configurePathMatch(configurer)
            // Spring 7 PathMatchConfigurer 无 pathPrefixes 读取器（字段私有）——前缀注册面反射读取；
            // 谓词 = HandlerTypePredicate（java.util.function.Predicate 非 Kotlin Function1）
            val field = PathMatchConfigurer::class.java.getDeclaredField("pathPrefixes")
            field.isAccessible = true
            @Suppress("UNCHECKED_CAST")
            val prefixes = requireNotNull(field.get(configurer) as? Map<String, Predicate<Class<*>>>)
            val predicate = requireNotNull(prefixes[KortexWebConfiguration.API_VERSION_PREFIX])
            // 平台包类（测试类自身即 dev.yidafu.kortex.**）命中前缀谓词；外来类不命中
            predicate.test(KortexWebConfigurationTest::class.java) shouldBe true
            predicate.test(String::class.java) shouldBe false
        }
    })
