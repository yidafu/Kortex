package dev.yidafu.kortex.common.spi

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.withClue
import io.kotest.core.spec.IsolationMode
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.types.shouldBeInstanceOf
import io.kotest.matchers.types.shouldBeSameInstanceAs
import kotlin.annotation.Retention
import org.springframework.boot.test.context.runner.ApplicationContextRunner
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration

/*
 *  SPI 注册表单元级用例化（2026-11-14 P3 收口批——六行提案 +
 * PluginStateSource 缺省/顶替装配）。script-function-contributor 承接面（kortex-script）保持
 * 间接消费锚不变。
 */
class SpiRegistryTest :
    FunSpec({
        isolationMode = IsolationMode.InstancePerTest

        test("重复注册启动失败——错误文案含 existing 与 new 来源标签") {
            val registry = SpiRegistry(PluginStateSource { true })
            registry.register(SpiTypeKeys.FORM_DATA_WRITE, "demo-write", DemoImpl())
            val ex =
                runCatching {
                    registry.register(SpiTypeKeys.FORM_DATA_WRITE, "demo-write", DemoImpl(), SpiSource.Plugin("p1", "0.1"))
                }.exceptionOrNull()
            requireNotNull(ex)
            ex.message!! shouldContain "重复注册"
            (ex.message!!.contains("core") && ex.message!!.contains("plugin:p1:0.1")) shouldBe true
        }

        test("键格式护栏——typeKey 与注册键双参数逐项拒（大写下划线点超64空串）") {
            val registry = SpiRegistry(PluginStateSource { true })
            val invalid = listOf("Demo", "demo_key", "demo.key", "a".repeat(65), "")
            for (bad in invalid) {
                withClue("typeKey=$bad 拒") {
                    shouldThrow<IllegalArgumentException> { registry.register(bad, "demo-write", DemoImpl()) }
                }
                withClue("key=$bad 拒") {
                    shouldThrow<IllegalArgumentException> {
                        registry.register(
                            SpiTypeKeys.FORM_DATA_WRITE,
                            bad,
                            DemoImpl(),
                        )
                    }
                }
            }
            // 合法边界：64 位恰好通过
            registry.register(SpiTypeKeys.FORM_DATA_WRITE, "a".repeat(64), DemoImpl())
        }

        test("replace 升级替换——原条目移除后重登，未占键 = 直接注册") {
            val registry = SpiRegistry(PluginStateSource { true })
            val first = DemoImpl()
            val second = DemoImpl()
            registry.register(SpiTypeKeys.FORM_DATA_WRITE, "demo-write", first)
            registry.replace(SpiTypeKeys.FORM_DATA_WRITE, "demo-write", second)
            registry.lookup<DemoSpi>(SpiTypeKeys.FORM_DATA_WRITE, "demo-write")!!.implementation shouldBeSameInstanceAs second
            registry.lookup(SpiTypeKeys.FORM_DATA_WRITE).none { it.implementation === first } shouldBe true
            // 未占键 replace = 直接注册
            registry.replace(SpiTypeKeys.FORM_DATA_WRITE, "demo-write-2", second)
            registry.lookup(SpiTypeKeys.FORM_DATA_WRITE).size shouldBe 2
        }

        test("停用插件过滤——lookup 双形态与 allEnabled 跳过停用条目，Core 条目恒启用") {
            var enabled = true
            val registry = SpiRegistry { enabled }
            registry.register(SpiTypeKeys.FORM_DATA_WRITE, "core-write", DemoImpl(), SpiSource.Core)
            registry.register(SpiTypeKeys.FORM_DATA_WRITE, "plugin-write", DemoImpl(), SpiSource.Plugin("p1", "0.1"))
            registry.lookup(SpiTypeKeys.FORM_DATA_WRITE).size shouldBe 2
            registry.allEnabled().size shouldBe 2
            enabled = false
            registry
                .lookup(SpiTypeKeys.FORM_DATA_WRITE)
                .size shouldBe 1 // 停用插件条目被守卫跳过
            registry.lookup(SpiTypeKeys.FORM_DATA_WRITE).single().key shouldBe "core-write"
            registry
                .lookup<DemoSpi>(SpiTypeKeys.FORM_DATA_WRITE, "plugin-write")
                .shouldBeNull() // typeKey+key 形态同跳
            registry.allEnabled().size shouldBe 1
        }

        test("PluginStateSource 装配——缺省全启用 bean 可被自定义顶替") {
            ApplicationContextRunner()
                .withUserConfiguration(SpiRegistryConfiguration::class.java)
                .run { context ->
                    context
                        .getBean(PluginStateSource::class.java)
                        .isEnabled("anything")
                        .shouldBe(true, "缺省全启用")
                }
            // 自定义源先注册——@ConditionalOnMissingBean 评估见既有 bean 即让位（装配顺序敏感）
            ApplicationContextRunner()
                .withUserConfiguration(CustomSourceConfiguration::class.java, SpiRegistryConfiguration::class.java)
                .run { context ->
                    context
                        .getBean(PluginStateSource::class.java)
                        .isEnabled("anything")
                        .shouldBe(false, "自定义 bean 顶替生效")
                }
        }

        test("SpiTypeKeys 词表单一出处——四 typeKey 常量改词表即红") {
            SpiTypeKeys.FORM_DATA_WRITE shouldBe "form-data-write"
            SpiTypeKeys.FORM_DATA_READ shouldBe "form-data-read"
            SpiTypeKeys.SCRIPT_FUNCTION_CONTRIBUTOR shouldBe "script-function-contributor"
            SpiTypeKeys.PERMISSION_SET_PROVIDER shouldBe "permission-set-provider"
        }

        test("lookup 未备案臂——typeKey+key 查无返回 null（调用方按各自错误码拒绝的承接面）") {
            val registry = SpiRegistry(PluginStateSource { true })
            registry.lookup<DemoSpi>(SpiTypeKeys.FORM_DATA_WRITE, "never-registered").shouldBeNull()
            registry.lookup<DemoSpi>("ghost-type-key", "any").shouldBeNull()
            registry.lookup("ghost-type-key").shouldBeEmpty()
        }

        test("Since 版本标注——RUNTIME 保留且 registration since 透传") {
            Since::class.java.getAnnotation(Retention::class.java)?.value shouldBe AnnotationRetention.RUNTIME
            requireNotNull(SinceImpl::class.java.getAnnotation(Since::class.java)).version shouldBe "1.1"
            val registry = SpiRegistry(PluginStateSource { true })
            // since = 注册期显式参数（@Since 为兼容检查消费面载体，随插件批接线——此处仅载体断言）
            registry.register(SpiTypeKeys.FORM_DATA_READ, "demo-read", SinceImpl(), since = "1.1")
            val registration = registry.lookup(SpiTypeKeys.FORM_DATA_READ).single()
            registration.since shouldBe "1.1"
            registration.source shouldBeInstanceOf SpiSource.Core::class
        }
    })

private interface DemoSpi

private class DemoImpl : DemoSpi

@Since("1.1")
private class SinceImpl : DemoSpi

@Configuration(proxyBeanMethods = false)
private class CustomSourceConfiguration {
    @Bean
    fun customSource(): PluginStateSource = PluginStateSource { false }
}
