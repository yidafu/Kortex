package dev.yidafu.kortex.arch

import com.tngtech.archunit.core.domain.JavaClasses
import com.tngtech.archunit.core.importer.ClassFileImporter
import com.tngtech.archunit.core.importer.ImportOption
import com.tngtech.archunit.lang.ArchRule
import com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses
import io.kotest.core.spec.IsolationMode
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

/**
 * design 四子域单向门禁（模块化设计 §4.1 裁定 + 批 2 落码；§7 规则 9）。
 *
 * **裁定的形状**：design 不拆 Gradle 模块（联合发布是同一本地事务内跨子域写，拆模块就把本地事务变成
 * 跨模块事务，而端口不传事务；dict 9 文件 / wotype 7 文件也低于模块税门槛）。要做的不是拆，是把
 * **子域反向 import 清零**：`modeling.table` / `dict` / `wotype` 三个子域一律不得依赖
 * `modeling.form`，依赖方向恒为 form → 兄弟子域。
 *
 * **怎么清的**：三个子域各自声明自己需要 form 的那一小块读面（端口接口在消费方），实现在
 * form 侧 `modeling/form/infra/bridge/SubdomainPortsBridge.kt` 就近装配——
 * `FormBindingLookupPort`（table：DDL 影响面反查 + M04 版本聚合）、`DictReferenceProbe`（dict：停用引用清单）、
 * `WoTypeBoundFormPort`（wotype：R10 单值绑定）。40428 `WOTYPE_NOT_FOUND` 同时随子域归位到
 * `wotype.core.WoTypeErrorCodes`（原寄放 form 的错误码对象正是 wotype → form 的最后一条反向边）。
 *
 * **牙在哪**：三条方向各自全量无例外（不写 baseline、不冻结违规数）。今天全为 0，所以规则可以立即生效；
 * 将来若要真拆模块，这三条方向就是拆分前必须保持的不变量。
 *
 * vacuity 闸（同 `FlowLayeringDependencyTest` / `CompanyDependencyBoundaryTest` 口径）：包名漂移、
 * design 被摘出装配根类路径、或扫描根写错时，`noClasses` 会「零违规」地空转。故主动证明四件事：
 * 四侧都有类、被禁的目标包非空、form → 三个兄弟子域今天**确实存在**依赖边（正向面接线没断），
 * 以及用同形反向探针规则证明扫描器**看得见**跨子域边（探针红得起来，零违规才算结论）。
 */
class DesignSubdomainDependencyTest : FunSpec() {
    init {
        isolationMode = IsolationMode.InstancePerTest

        test("表结构子域不得依赖表单子域") {
            subdomainMustNotDependOnFormRule(TABLE_PACKAGE, "table").check(productionClasses())
        }

        test("字典子域不得依赖表单子域") {
            subdomainMustNotDependOnFormRule(DICT_PACKAGE, "dict").check(productionClasses())
        }

        test("工单类型子域不得依赖表单子域") {
            subdomainMustNotDependOnFormRule(WOTYPE_PACKAGE, "wotype").check(productionClasses())
        }

        test("四侧都有类且 form → 兄弟子域的正向边被解析 门禁不是空转") {
            val classes = productionClasses()
            val form = classes.filter { it.packageName.startsWith(FORM_PREFIX) }
            form.isNotEmpty().shouldBe(true, "类路径上看不到 $FORM_PREFIX* 的类——design 模块是否还挂在装配根依赖上？（门禁空转）")
            listOf(TABLE_PREFIX, DICT_PREFIX, WOTYPE_PREFIX).forEach { prefix ->
                classes.any { it.packageName.startsWith(prefix) }.shouldBe(
                    true,
                    "类路径上看不到 $prefix* 的类——规则禁的是一侧不存在的依赖（门禁空转）",
                )
            }
            // 正向面：form 侧适配器（bridge）今天必然依赖三个兄弟子域的端口接口——三条边都要在
            val formToSiblings =
                form
                    .filter { clazz ->
                        clazz.directDependenciesFromSelf.any { dep ->
                            listOf(TABLE_PREFIX, DICT_PREFIX, WOTYPE_PREFIX).any { dep.targetClass.packageName.startsWith(it) }
                        }
                    }.map { it.name }
            formToSiblings.isNotEmpty().shouldBe(
                true,
                "form 侧无任何类依赖兄弟子域——端口适配器接线漏了或包名漂移，反向 import 清零没有可替换的缝",
            )
            // 探针：把方向反过来写成同形规则，今天必然存在的 form → table 边必须让它报红
            val probeViolated =
                runCatching {
                    noClasses()
                        .that()
                        .resideInAPackage(FORM_PACKAGE)
                        .should()
                        .dependOnClassesThat()
                        .resideInAPackage(TABLE_PACKAGE)
                        .because("探针规则——form → table 今天本就存在")
                        .check(classes)
                }.isFailure
            probeViolated.shouldBe(true, "探针规则不红 = 扫描器看不见 design 子域之间的依赖边，三条规则的「零违规」不算结论")
        }
    }

    /** 三条规则同形：只换被保护子域的包，判定路径完全一致（探针红 = 这条判定有牙） */
    private fun subdomainMustNotDependOnFormRule(
        subdomainPackage: String,
        subdomainName: String,
    ): ArchRule =
        noClasses()
            .that()
            .resideInAPackage(subdomainPackage)
            .should()
            .dependOnClassesThat()
            .resideInAPackage(FORM_PACKAGE)
            .because(
                "design 子域单向（模块化设计 §4.1）：$subdomainName ↛ form——需要 form 的读面时，端口接口声明在" +
                    "$subdomainName 侧、实现在 form 侧，反向 import 一旦长回来，将来真要拆模块就得先造三层端口",
            )

    private fun productionClasses(): JavaClasses = ClassFileImporter(importOptions()).importPackages(DESIGN_ROOT)

    private fun importOptions(): List<ImportOption> =
        listOf(
            ImportOption.DoNotIncludeTests(),
            ImportOption { location -> !location.contains("/build/generated/") },
        )

    private companion object {
        private const val DESIGN_ROOT = "dev.yidafu.kortex.design"

        private const val FORM_PACKAGE = "dev.yidafu.kortex.design.modeling.form.."
        private const val TABLE_PACKAGE = "dev.yidafu.kortex.design.modeling.table.."
        private const val DICT_PACKAGE = "dev.yidafu.kortex.design.dict.."
        private const val WOTYPE_PACKAGE = "dev.yidafu.kortex.design.wotype.."

        /** vacuity 闸用的包名前缀（`packageName` 是不带 `..` 的实包名） */
        private const val FORM_PREFIX = "dev.yidafu.kortex.design.modeling.form"
        private const val TABLE_PREFIX = "dev.yidafu.kortex.design.modeling.table"
        private const val DICT_PREFIX = "dev.yidafu.kortex.design.dict"
        private const val WOTYPE_PREFIX = "dev.yidafu.kortex.design.wotype"
    }
}
