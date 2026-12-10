package dev.yidafu.kortex.arch

import com.tngtech.archunit.core.domain.JavaClasses
import com.tngtech.archunit.core.importer.ClassFileImporter
import com.tngtech.archunit.core.importer.ImportOption
import com.tngtech.archunit.lang.ArchRule
import com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses
import dev.yidafu.kortex.common.actor.CurrentUserPort
import io.kotest.core.spec.IsolationMode
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

/**
 * 公司依赖边界门禁（2026-12-08 公司登录态接入批建立）。
 *
 * 本仓为 Kortex 核心侧，**未引入** UWOC 业务层与公司内网接入面模块（`modules/uwoc-*`），
 * 故公司 SDK 类型在类路径上不存在；本门禁保留为未来接入时的方向守卫，并继续钉住中立端口签名：
 * 1. **公司 SDK 类型（`com.hzwaterit.base..` / `com.hzwaterit.common..`）只允许出现在
 *    `com.hzwaterit.uwoc.intranet..`**——若后续引入内网接入面，公司 import 越界即红。
 * 2. **Kortex 核心不得依赖 UWOC**（`dev.yidafu.kortex..` → `com.hzwaterit.uwoc..` 单向禁止）。
 * 3. **中立端口签名不引用公司类型**——`CurrentUserPort` 一旦把公司登录态类型写进签名，
 *    业务侧就被公司 SDK 绑死，公司 SDK 换版不再是「换一个模块」的事。
 *
 * 覆盖面说明：`kortex-*` 域模块类路径上没有公司 jar（编译期即挡），本门禁的牙主要咬在
 * 「未来 uwoc-* 模块想省事直接 import 公司类型」这条唯一合法的越界路上。
 */
class CompanyDependencyBoundaryTest : FunSpec() {
    init {
        isolationMode = IsolationMode.InstancePerTest

        test("公司类型只出现在 uwoc-intranet 内") {
            companySdkBoundaryRule().check(productionClasses())
        }

        test("Kortex 核心不依赖 UWOC 业务层") {
            coreMustNotDependOnUwocRule().check(productionClasses())
        }

        test("登录态端口签名不引用公司类型") {
            // 端口在 kortex-common（编译期就不依赖公司 jar），此断言防的是「图省事把公司登录态类型写进端口签名」
            val leaked =
                CurrentUserPort::class.java.methods
                    .flatMap { method -> listOf(method.returnType) + method.parameterTypes.asList() }
                    .map { it.name }
                    .filter { isCompanySdkClass(it) }
            leaked.isEmpty().shouldBe(true, "端口签名泄漏公司类型：$leaked")
        }
    }

    /**
     * 包级无环**不在本门禁内**（试过一次即撤）：`slices matching dev.yidafu.kortex.(*)..` 把
     * `kortex-api` 里的手写端口包（`dev.yidafu.kortex.<域>.api`）与该域模块内部包算成同一切片，
     * 于是 design→flow.api→…→design 这类合法端口引用被判成环（10 处，2026-12-08 实测）。
     * 切片按 Gradle 模块切才是这条纪律的正确形状，随架构域单独立项，不夹带在本批。
     */
    private fun companySdkBoundaryRule(): ArchRule =
        noClasses()
            .that()
            .resideOutsideOfPackage(INTRANET_PACKAGE)
            .should()
            .dependOnClassesThat()
            .resideInAnyPackage(COMPANY_BASE_PACKAGE, COMPANY_COMMON_PACKAGE)
            .because("公司 SDK 类型止步于 uwoc-intranet（公司内网接入面唯一落点），业务与端口面只认中立类型")

    private fun coreMustNotDependOnUwocRule(): ArchRule =
        noClasses()
            .that()
            .resideInAPackage(KORTEX_PACKAGE)
            .should()
            .dependOnClassesThat()
            .resideInAPackage(UWOC_PACKAGE)
            .because("依赖方向单向：核心不感知业务层，装配根对 UWOC 只做依赖登记与包扫描，不 import 其类型")

    private fun productionClasses(): JavaClasses = ClassFileImporter(importOptions()).importPackages(KORTEX_ROOT)

    private fun importOptions(): List<ImportOption> =
        listOf(
            ImportOption.DoNotIncludeTests(),
            ImportOption { location -> !location.contains("/build/generated/") },
        )

    private fun isCompanySdkClass(className: String): Boolean =
        className.startsWith(COMPANY_BASE_PACKAGE_PREFIX) || className.startsWith(COMPANY_COMMON_PACKAGE_PREFIX)

    private companion object {
        private const val KORTEX_ROOT = "dev.yidafu.kortex"
        private const val KORTEX_PACKAGE = "dev.yidafu.kortex.."
        private const val UWOC_PACKAGE = "com.hzwaterit.uwoc.."

        /** 内网接入面模块（公司 SDK 唯一合法消费者） */
        private const val INTRANET_PACKAGE = "com.hzwaterit.uwoc.intranet.."

        /**
         * 公司 SDK 的两个包根（按 jar 实测顶层包钉死，不是拍脑袋写 `com.hzwaterit..`——
         * 那会把我们自己的 `com.hzwaterit.uwoc` 一起圈进去，规则自相矛盾）。
         */
        private const val COMPANY_BASE_PACKAGE = "com.hzwaterit.base.."
        private const val COMPANY_COMMON_PACKAGE = "com.hzwaterit.common.."
        private const val COMPANY_BASE_PACKAGE_PREFIX = "com.hzwaterit.base."
        private const val COMPANY_COMMON_PACKAGE_PREFIX = "com.hzwaterit.common."
    }
}
