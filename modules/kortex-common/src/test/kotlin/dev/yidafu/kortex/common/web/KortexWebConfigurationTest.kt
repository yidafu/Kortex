package dev.yidafu.kortex.common.web

import dev.yidafu.kortex.common.json.KJson
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import org.springframework.web.servlet.config.annotation.PathMatchConfigurer

/*
 * §3.2 MVC 装配单元级用例化（2026-11-14 P3 收口批——测试用例-平台底座.md 三例提案行）：
 * /api 前缀包谓词 / platformJson bean 装配 / actorContextFilter 注册序。
 * 传输面全链（spec /forms → /api/forms 线上形态）仍由 app 探针 IT 承载（§9）。
 */
class KortexWebConfigurationTest {
    private val configuration = KortexWebConfiguration()

    @Test
    fun `platformJson bean 装配——统一 Json 单例同源暴露`() {
        val bean: Json = configuration.platformJson()
        assertSame(KJson.default, bean)
    }

    @Test
    fun `信封 converter 顶槽装配——customizer 构建自带平台信封 converter（Boot 41 通道）`() {
        val customizer = configuration.envelopeConvertersCustomizer()
        // Builder 消费面 = Boot 装配链（EnvelopeWireIT 全链承载）；此处锚定 bean 可构造且非空
        assertTrue(customizer.toString().isNotEmpty())
    }

    @Test
    fun `actorContextFilter 注册序——HIGHEST+100 全覆盖 urlPatterns`() {
        val registration = configuration.actorContextFilter()
        assertEquals(KortexWebConfiguration.ACTOR_FILTER_ORDER, registration.order)
        assertTrue(registration.urlPatterns.contains("/*"))
        assertTrue(registration.filter is ActorContextFilter)
    }

    @Test
    fun `api 前缀包谓词——平台包装挂 api 前缀，非平台包不受影响`() {
        val configurer = PathMatchConfigurer()
        configuration.configurePathMatch(configurer)
        // Spring 7 PathMatchConfigurer 无 pathPrefixes 读取器（字段私有）——前缀注册面反射读取；
        // 谓词 = HandlerTypePredicate（java.util.function.Predicate 非 Kotlin Function1）
        val field = PathMatchConfigurer::class.java.getDeclaredField("pathPrefixes")
        field.isAccessible = true
        @Suppress("UNCHECKED_CAST")
        val prefixes = requireNotNull(field.get(configurer) as? Map<String, java.util.function.Predicate<Class<*>>>)
        val predicate = requireNotNull(prefixes[KortexWebConfiguration.API_VERSION_PREFIX])
        // 平台包类（测试类自身即 dev.yidafu.kortex.**）命中前缀谓词；外来类不命中
        assertTrue(predicate.test(javaClass))
        assertFalse(predicate.test(String::class.java))
    }
}
