package dev.yidafu.kortex.common.spi

import kotlin.annotation.Retention
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import org.springframework.boot.test.context.runner.ApplicationContextRunner
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration

/*
 * §5.1 SPI 注册表单元级用例化（2026-11-14 P3 收口批——测试用例-平台底座.md 六行提案 +
 * PluginStateSource 缺省/顶替装配）。§7.2 script-function-contributor 承接面（kortex-script）保持
 * 间接消费锚不变。
 */
class SpiRegistryTest {
    interface DemoSpi

    private class DemoImpl : DemoSpi

    @Since("1.1")
    private class SinceImpl : DemoSpi

    @Test
    fun `重复注册启动失败——错误文案含 existing 与 new 来源标签`() {
        val registry = SpiRegistry(PluginStateSource { true })
        registry.register(SpiTypeKeys.FORM_DATA_WRITE, "demo-write", DemoImpl())
        val ex =
            runCatching {
                registry.register(SpiTypeKeys.FORM_DATA_WRITE, "demo-write", DemoImpl(), SpiSource.Plugin("p1", "0.1"))
            }.exceptionOrNull()
        requireNotNull(ex)
        assertTrue(ex.message!!.contains("重复注册"))
        assertTrue(ex.message!!.contains("core") && ex.message!!.contains("plugin:p1:0.1"))
    }

    @Test
    fun `键格式护栏——typeKey 与注册键双参数逐项拒（大写下划线点超64空串）`() {
        val registry = SpiRegistry(PluginStateSource { true })
        val invalid = listOf("Demo", "demo_key", "demo.key", "a".repeat(65), "")
        for (bad in invalid) {
            assertTrue(
                runCatching { registry.register(bad, "demo-write", DemoImpl()) }.exceptionOrNull() is IllegalArgumentException,
                "typeKey=$bad 拒",
            )
            assertTrue(
                runCatching {
                    registry.register(
                        SpiTypeKeys.FORM_DATA_WRITE,
                        bad,
                        DemoImpl(),
                    )
                }.exceptionOrNull() is IllegalArgumentException,
                "key=$bad 拒",
            )
        }
        // 合法边界：64 位恰好通过
        registry.register(SpiTypeKeys.FORM_DATA_WRITE, "a".repeat(64), DemoImpl())
    }

    @Test
    fun `replace 升级替换——原条目移除后重登，未占键 = 直接注册`() {
        val registry = SpiRegistry(PluginStateSource { true })
        val first = DemoImpl()
        val second = DemoImpl()
        registry.register(SpiTypeKeys.FORM_DATA_WRITE, "demo-write", first)
        registry.replace(SpiTypeKeys.FORM_DATA_WRITE, "demo-write", second)
        assertSame(second, registry.lookup<DemoSpi>(SpiTypeKeys.FORM_DATA_WRITE, "demo-write")!!.implementation)
        assertTrue(registry.lookup(SpiTypeKeys.FORM_DATA_WRITE).none { it.implementation === first })
        // 未占键 replace = 直接注册
        registry.replace(SpiTypeKeys.FORM_DATA_WRITE, "demo-write-2", second)
        assertEquals(2, registry.lookup(SpiTypeKeys.FORM_DATA_WRITE).size)
    }

    @Test
    fun `停用插件过滤——lookup 双形态与 allEnabled 跳过停用条目，Core 条目恒启用`() {
        var enabled = true
        val registry = SpiRegistry { enabled }
        registry.register(SpiTypeKeys.FORM_DATA_WRITE, "core-write", DemoImpl(), SpiSource.Core)
        registry.register(SpiTypeKeys.FORM_DATA_WRITE, "plugin-write", DemoImpl(), SpiSource.Plugin("p1", "0.1"))
        assertEquals(2, registry.lookup(SpiTypeKeys.FORM_DATA_WRITE).size)
        assertEquals(2, registry.allEnabled().size)
        enabled = false
        assertEquals(1, registry.lookup(SpiTypeKeys.FORM_DATA_WRITE).size, "停用插件条目被守卫跳过")
        assertEquals("core-write", registry.lookup(SpiTypeKeys.FORM_DATA_WRITE).single().key)
        assertNull(registry.lookup<DemoSpi>(SpiTypeKeys.FORM_DATA_WRITE, "plugin-write"), "typeKey+key 形态同跳")
        assertEquals(1, registry.allEnabled().size)
    }

    @Test
    fun `PluginStateSource 装配——缺省全启用 bean 可被自定义顶替`() {
        ApplicationContextRunner()
            .withUserConfiguration(SpiRegistryConfiguration::class.java)
            .run { context ->
                assertEquals(true, context.getBean(PluginStateSource::class.java).isEnabled("anything"), "缺省全启用")
            }
        // 自定义源先注册——@ConditionalOnMissingBean 评估见既有 bean 即让位（装配顺序敏感）
        ApplicationContextRunner()
            .withUserConfiguration(CustomSourceConfiguration::class.java, SpiRegistryConfiguration::class.java)
            .run { context ->
                assertEquals(false, context.getBean(PluginStateSource::class.java).isEnabled("anything"), "自定义 bean 顶替生效")
            }
    }

    @Test
    fun `SpiTypeKeys 词表单一出处——四 typeKey 常量改词表即红`() {
        assertEquals("form-data-write", SpiTypeKeys.FORM_DATA_WRITE)
        assertEquals("form-data-read", SpiTypeKeys.FORM_DATA_READ)
        assertEquals("script-function-contributor", SpiTypeKeys.SCRIPT_FUNCTION_CONTRIBUTOR)
        assertEquals("permission-set-provider", SpiTypeKeys.PERMISSION_SET_PROVIDER)
    }

    @Test
    fun `lookup 未备案臂——typeKey+key 查无返回 null（调用方按各自错误码拒绝的承接面）`() {
        val registry = SpiRegistry(PluginStateSource { true })
        assertNull(registry.lookup<DemoSpi>(SpiTypeKeys.FORM_DATA_WRITE, "never-registered"))
        assertNull(registry.lookup<DemoSpi>("ghost-type-key", "any"))
        assertTrue(registry.lookup("ghost-type-key").isEmpty())
    }

    @Test
    fun `Since 版本标注——RUNTIME 保留且 registration since 透传`() {
        assertEquals(AnnotationRetention.RUNTIME, Since::class.java.getAnnotation(Retention::class.java)?.value)
        assertEquals("1.1", requireNotNull(SinceImpl::class.java.getAnnotation(Since::class.java)).version)
        val registry = SpiRegistry(PluginStateSource { true })
        // since = 注册期显式参数（@Since 为兼容检查消费面载体，随插件批接线——此处仅载体断言）
        registry.register(SpiTypeKeys.FORM_DATA_READ, "demo-read", SinceImpl(), since = "1.1")
        val registration = registry.lookup(SpiTypeKeys.FORM_DATA_READ).single()
        assertEquals("1.1", registration.since)
        assertIs<SpiSource.Core>(registration.source)
    }
}

@Configuration(proxyBeanMethods = false)
private class CustomSourceConfiguration {
    @Bean
    fun customSource(): PluginStateSource = PluginStateSource { false }
}
