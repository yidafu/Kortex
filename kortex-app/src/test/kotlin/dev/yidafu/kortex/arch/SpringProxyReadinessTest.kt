package dev.yidafu.kortex.arch

import com.tngtech.archunit.core.domain.JavaClass
import com.tngtech.archunit.core.domain.JavaClasses
import com.tngtech.archunit.core.domain.JavaMethod
import com.tngtech.archunit.core.domain.JavaModifier
import com.tngtech.archunit.core.importer.ClassFileImporter
import com.tngtech.archunit.core.importer.ImportOption
import io.kotest.assertions.withClue
import io.kotest.core.spec.IsolationMode
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe

/**
 * Spring 代理装配前提守卫：Kotlin 类与成员缺省 final，而 Spring 的 `@Transactional` / `@Cacheable` /
 * `@Async` 在**没有接口可走 JDK 代理时**要靠子类化（CGLIB）织入——类 final 则子类建不出来，方法 final
 * 则子类建得出来但那个方法覆写不了。两种 final 的后果不同，且都不可接受：
 *
 *  · **类 final**：装配期直接 `Cannot subclass final class …`，整个上下文起不来（红得早，代价最小）；
 *  · **方法 final**：上下文**照常启动**，Advice 静默不织入。而 Spring 的 CGLIB 代理由 objenesis 绕过
 *    构造器创建 ⇒ 代理实例自己的字段全是 null，final 方法恰好在**代理自身**上执行 ⇒ 运行期第一次调用
 *    就 NPE 在「仓库字段为 null」上。装配面门禁、启动自检、健康检查一概看不见这件事。
 *
 * 第二条是 2026-12-10 真库 IT 首跑实测到的形态：只给类补 `open` 而成员仍 final 时，注入到的
 * `GridService$$SpringCGLIB$$0` 能建出来、`AopUtils.isCglibProxy` 为真，但 `service.createVersion(…)`
 * 直接 NPE 在 `this.versions == null`——Advice 没跑，方法体跑在没被赋过值的代理上。**「开放类」只解决
 * 第一条，「开放成员」才解决第二条**；构建里的 allopen 插件是「类 + 其成员」一起开，而它只认**类级**注解
 * （方法级 `@Transactional` 不是它的触发点），故 `@Bean` 登记、类上原本没有任何注解的服务须自带类级
 * 织入注解，或由构建脚本的模块白名单供给编译选项。
 *
 * **两条规则，全量无例外**（不写 baseline、不冻结违规数）：
 * 1. 有 Spring 织入理由（类或方法带织入注解）的类，不得是 final；
 * 2. 这些类里被织入的那些方法，不得是 final。
 *
 * 扫描面是 Kortex 核心包根（本仓未引入 UWOC 业务层），不按「已配好 allopen 的模块」收口：白名单只管编译选项给谁，
 * 而这条不变量的成立与否取决于**谁有织入理由**。新模块 / 新服务漏配时，本守卫在它第一次进类路径时就红，
 * 而不是等它的 IT 在无容器宿主上第一次跑通——后者可能像这里一样拖两周、且以 NPE 的形态出现。
 *
 * 判定用 ArchUnit 的导入面 + 直接断言修饰符，不用规则 DSL：这里的判据是「类的修饰符」与「方法修饰符」
 * 两个谓词，套 `classes().should()` 反而要自造 `DescribedPredicate`，直白写法更容易核对。
 */
class SpringProxyReadinessTest : FunSpec() {
    init {
        isolationMode = IsolationMode.InstancePerTest

        test("有 Spring 织入理由的类不得是 final") {
            val hosts = wovenHosts()
            withClue("类路径上一个织入宿主都没有 = 扫描根漂移，下面的「零违规」不算结论") {
                hosts.isNotEmpty().shouldBe(true)
            }
            val finalHosts = hosts.filter { it.isFinalClass() }.map { it.name }
            withClue(
                "final 类让 Spring 建不出 CGLIB 子类，装配期直接 Cannot subclass final class。" +
                    "修法：给类补一个类级织入注解（方法级不算触发点），让 allopen 连成员一起放开；" +
                    "新建需要织入的模块还要进根构建的 springProxyModules 白名单",
            ) {
                finalHosts.shouldBeEmpty()
            }
        }

        test("被 Spring 织入的方法不得是 final") {
            val finalMethods =
                wovenHosts().flatMap { host ->
                    host
                        .methods
                        .filter { method -> method.isWovenMethod() && method.isFinalMethod() }
                        .map { method -> "${host.name}#${method.name}" }
                }
            withClue(
                "final 方法覆写不了 ⇒ Advice 静默不织入，方法体跑在 objenesis 造出来的代理上（自身字段全 null）" +
                    "⇒ 运行期 NPE。修法同上一条：类级织入注解 + allopen 把成员一起放开；" +
                    "只补 `open class` 是半个修法，挡不住这一条",
            ) {
                finalMethods.shouldBeEmpty()
            }
        }

        // vacuity 闸（同 FlowLayeringDependencyTest 与 CompanyDependencyBoundaryTest 的口径）：
        // 逐名点出装配实测暴露过这条问题的类——它们在扫描结果里缺席就说明类路径或包名漂移，
        // 上面两条规则的「零违规」来自看不见，而不是问题不存在。
        test("宿主集合非空且点名到已知的织入宿主 门禁不是空转") {
            val hosts = wovenHosts()
            withClue("扫描面里看不到已知的织入宿主——模块被摘出装配根类路径？（门禁空转）") {
                BEAN_REGISTERED_HOSTS.forEach { expected ->
                    hosts.any { it.name == expected }.shouldBe(true)
                }
            }
            // 探针：这些宿主的成员里必须扫得到「带织入注解的方法」，否则规则 2 禁的是空集
            val wovenMethodCount = hosts.sumOf { host -> host.methods.count { it.isWovenMethod() } }
            withClue("一个被织入方法都没扫到 = 注解按名匹配失效（包名或注解搬家），规则 2 正在空转") {
                (wovenMethodCount > 0).shouldBe(true)
            }
        }
    }

    /** 全仓两包根的生产类（测试替身不进：它们不经容器装配，final 是常态且无害） */
    private fun productionClasses(): JavaClasses = ClassFileImporter(importOptions()).importPackages(*SCANNED_ROOTS.toTypedArray())

    /** 有 Spring 织入理由的类：类上或任一方法上带织入注解（口径与构建里的 allopen 清单一致） */
    private fun wovenHosts(): List<JavaClass> =
        productionClasses()
            .filter { clazz ->
                WEAVE_ANNOTATIONS.any { clazz.isAnnotatedWith(it) } || clazz.methods.any { it.isWovenMethod() }
            }.toList()

    private fun JavaClass.isFinalClass(): Boolean = modifiers.contains(JavaModifier.FINAL)

    private fun JavaMethod.isFinalMethod(): Boolean = modifiers.contains(JavaModifier.FINAL)

    private fun JavaMethod.isWovenMethod(): Boolean = WEAVE_ANNOTATIONS.any { isAnnotatedWith(it) }

    private fun importOptions(): List<ImportOption> =
        listOf(
            ImportOption.DoNotIncludeTests(),
            ImportOption { location -> !location.contains("/build/generated/") },
        )

    private companion object {
        /** 全仓两包根：白名单管编译选项给谁，本守卫管谁有织入理由，两者口径不重合即红 */
        private val SCANNED_ROOTS = listOf("dev.yidafu.kortex")

        /**
         * 织入理由注解（按名匹配，不把 Spring 事务 / 缓存 / 调度类引进本测试的编译面）。
         * 口径 = 构建脚本 allopen `opens` 清单里的注解族；stereotype 族不在此列——它们开的是类，
         * 而本守卫要问的是「为什么要子类化这个类」，答案只会是下面三个织入语义。
         */
        private val WEAVE_ANNOTATIONS =
            listOf(
                "org.springframework.transaction.annotation.Transactional",
                "org.springframework.cache.annotation.Cacheable",
                "org.springframework.scheduling.annotation.Async",
            )

        /** 已知织入宿主（核心侧 @Service + @Transactional 方法）：扫描结果里缺席即说明类路径或包名漂移 */
        private val BEAN_REGISTERED_HOSTS =
            listOf(
                "dev.yidafu.kortex.design.modeling.form.core.FormPublishService",
                "dev.yidafu.kortex.runtime.formdata.core.workorder.WorkOrderCommandService",
            )
    }
}
