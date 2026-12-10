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
 * 流程域分层方向守卫（2026-12-10 落地；编程 API 先于 REST 面这条口径的第一条机器执行器）。
 *
 * **牙在哪**：两条方向一起钉——流程内核 / 领域 / infra 三层**不得反向依赖 `flow.web`**（倒置），
 * 流程 web 面**不得越过编排门面直取领域层与内核**（越界）。引用即红。
 *
 * 为什么先钉这一条而不是全部：web → core 是正常形状（分批实施序把它从「直调仓 / 直调内核」逐步
 * 收窄成「只调 core 服务」），而 core → web 一旦出现就是分层倒置——内核要拿 wire DTO 或 HTTP 语义
 * 只有反向引用这一条路，且不可逆：内核从此不能脱离 REST 面复用，编程 API 与跨域消费（业务层工单域
 * 是第一个真实消费方）都无从谈起。倒置方向今天为 0，所以这条规则可以做成**全量无例外**并立即生效。
 *
 * **五条规则，全量无例外**（不写 baseline、不冻结违规数）：
 * 1. `core` / `domain` / `infra` ↛ `flow.web`（反向倒置，切片落地当天即为 0，最先钉）。
 * 2. `flow.web` ↛ `flow.domain..`（协议层直调仓 / 直读行对象）。批 4 把最后一个越界文件
 *    （`FlowDefinitionController` 的 `ProcessDefinitionRepository` / `ProcessDefRow` / `ProcessVersionRow`）
 *    收进 `core/definition/FlowDefinitionQueryService` 后清零，批 5 起效。
 * 3. `flow.web` ↛ `flow.core.kernel..`（协议层直接碰内核：`TransactionExecutor`、`ExecutionStore`、
 *    `FlowErrorCodes`，以及**命令直发**——`CommandDispatcher` 与 `KernelDeps` 都在内核包内，
 *    「web 自己 `.dispatch(`」这条越界被本规则一并覆盖，不需要单独的自检规则）。批 4 清零，批 5 起效。
 * 4. `flow.web` 不得自标 `@Transactional`：事务边界属编排责任，归 core 门面（读面一次请求一条事务、
 *    写面单事务多表写），协议层自开事务就是绕过门面的第二条路。
 * 5. `flow.web` ↛ `flow.core..` 下任何 `*Service`（批 6 起）：协议层只允许依赖单一门面 `FlowFacade`
 *    与领域数据载体，不得直取定义写 / 定义读 / 草稿 / 任务写 / 任务读 / 实例读 / 死信运维任何一个
 *    编排服务。规则 2 / 3 管住所分层，规则 5 管同层越界——「web 调多个 core 服务」正是门面要消掉的
 *    形态，不钉住就会随下一个端点重新长回来。实现类 `FlowFacadeService` 同被本规则拦下（web 认接口）。
 *
 * 规则 2 / 3 之所以等到批 5 才开：分批实施序是把「端点直调仓与内核」逐面搬进门面，中途任何时刻开都是
 * 红的；开了又加豁免等于把红线做成 baseline。**规则 4 是预防性的**（今天为 0 且规则 3 已挡住内核事务
 * 执行器），它挡的是「改用 Spring 注解绕开端口」这条规则 3 看不见的路线。
 *
 * 这里刻意**不冻结当前违规数**当棘轮：冻结违规数就是 baseline，只会让「破得更多」也变合规。
 */
class FlowLayeringDependencyTest : FunSpec() {
    init {
        isolationMode = IsolationMode.InstancePerTest

        test("流程内核与领域层不得依赖流程 web 面") {
            innerLayersMustNotDependOnWebRule().check(productionClasses())
        }

        /** 规则 2：协议层不得直调仓或直读行对象——读面与写面都只认 core 门面（批 4 清零，批 5 起效） */
        test("流程 web 面不得依赖领域层") {
            webMustNotDependOnRule(FLOW_DOMAIN_PACKAGE, "协议层直调 Repository 或直读 *Row 行对象 = 绕过 core 门面").check(productionClasses())
        }

        /** 规则 3：协议层不得直接碰内核（事务执行器 / 执行树 / 命令直发 / 域错误码都在内核包内） */
        test("流程 web 面不得依赖流程内核") {
            webMustNotDependOnRule(FLOW_KERNEL_PACKAGE, "协议层直取内核端口、直发命令或自取域错误码 = 编排责任漏进 REST 面").check(productionClasses())
        }

        /** 规则 4：事务边界属编排责任，归 core 门面；协议层自标 `@Transactional` 就是绕过门面的第二条路 */
        test("流程 web 面不得自标 Transactional") {
            noClasses()
                .that()
                .resideInAPackage(FLOW_WEB_PACKAGE)
                .should()
                .beAnnotatedWith(SPRING_TRANSACTIONAL)
                .because("读面一次请求一条事务、写面单事务多表写，边界由 core 门面持有（经 TransactionExecutor 端口）")
                .check(productionClasses())
        }

        /** 规则 5：协议层只认单一门面 `FlowFacade`，不得直取 core 下任何编排服务（实现类也不算） */
        test("流程 web 面不得直取 core 编排服务") {
            webMustNotDependOnCoreServiceRule("协议层直取任一 core 编排服务 = 绕过 FlowFacade，单一对外接口退化成别名").check(productionClasses())
        }

        /**
         * vacuity 闸（同 `CompanyDependencyBoundaryTest` 口径）：包名漂移、flow 模块被摘出装配根类路径、
         * 或扫描根写错时，上面的 `noClasses` 规则会「零违规」地空转。故主动证明五件事：
         * 被保护侧有类、被禁侧有类、**被禁的目标包里确实有类**（不然规则 2 / 3 / 5 禁的是空包）、
         * 每个 web 控制器都真的依赖单一门面 `FlowFacade`（规则 5 的正向面），
         * 以及两条**今天确实存在**的 web → core 边必须让同形探针规则**报红**——包谓词与按名谓词
         * 各一条，探针红得起来，才说明「web 不直取服务」是扫描器真看见的零，而不是看不见。
         */
        test("两侧都有类且跨边依赖被解析 门禁不是空转") {
            val classes = productionClasses()
            val inner = classes.filter { it.packageName.startsWith(FLOW_INNER_PREFIX) }
            val web = classes.filter { it.packageName.startsWith(FLOW_WEB_PREFIX) }
            inner.isNotEmpty().shouldBe(true, "类路径上看不到 $FLOW_INNER_PREFIX* 的类——flow 模块是否还挂在装配根依赖上？（门禁空转）")
            web.isNotEmpty().shouldBe(true, "类路径上看不到 $FLOW_WEB_PREFIX 的类——web 面是否整包搬走？（门禁空转）")
            classes
                .any { it.packageName.startsWith(FLOW_DOMAIN_PREFIX) }
                .shouldBe(true, "类路径上看不到 $FLOW_DOMAIN_PREFIX* 的类——规则 2 禁的是空包（门禁空转）")
            classes
                .any { it.packageName.startsWith(FLOW_KERNEL_PREFIX) }
                .shouldBe(true, "类路径上看不到 $FLOW_KERNEL_PREFIX* 的类——规则 3 禁的是空包（门禁空转）")
            listOf(FLOW_TASK_PREFIX, FLOW_DEFINITION_PREFIX, FLOW_SCHEDULER_PREFIX).forEach { prefix ->
                classes
                    .any { it.packageName.startsWith(prefix) }
                    .shouldBe(true, "类路径上看不到 $prefix* 的类——规则 5 的禁面已漂移（门禁空转）")
            }
            classes
                .any { it.packageName.startsWith(FLOW_INNER_PREFIX) && it.simpleName.endsWith("Service") }
                .shouldBe(true, "类路径上看不到 core 编排服务——规则 5 禁的是空集（门禁空转）")
            // 正向面：每个 web 控制器都只经单一门面触达 core（规则 5 的补集断言——零直取不等于「一个都没接」）
            val controllers = web.filter { it.simpleName.endsWith("Controller") }
            controllers.isNotEmpty().shouldBe(true, "web 面没有控制器类——门面接线未被检验（门禁空转）")
            val unfacaded =
                controllers
                    .filterNot { clazz -> clazz.directDependenciesFromSelf.any { it.targetClass.name == FLOW_FACADE_CLASS } }
                    .map { it.name }
            unfacaded
                .isNotEmpty()
                .shouldBe(false, "web 控制器未依赖单一门面 $FLOW_FACADE_CLASS：$unfacaded——接口退化或接线漏了")
            val webToInner =
                web
                    .filter { clazz ->
                        clazz.directDependenciesFromSelf.any { it.targetClass.packageName.startsWith(FLOW_INNER_PREFIX) }
                    }.map { it.name }
            webToInner.isNotEmpty().shouldBe(
                true,
                "flow.web 内无任何类依赖内层包——扫描面或包名已漂移，上面的规则正在空转",
            )
            // 探针一（包谓词）：禁一条今天必然存在的边（web 端点调 core 门面），同形规则必须报红
            val packageProbeViolated =
                runCatching { webMustNotDependOnRule(FLOW_CORE_PACKAGE, "探针规则——web 调 core 门面今天本就存在").check(classes) }
                    .isFailure
            packageProbeViolated.shouldBe(true, "探针规则不红 = 扫描器看不见 web → core 的依赖边，规则 2 / 3 的「零违规」不算结论")
            // 探针二（按名谓词）：规则 5 用的是类名匹配，须单独证明该谓词看得见 edge（web 依赖门面接口）
            val nameProbeViolated =
                runCatching {
                    noClasses()
                        .that()
                        .resideInAPackage(FLOW_WEB_PACKAGE)
                        .should()
                        .dependOnClassesThat()
                        .haveNameMatching(FLOW_FACADE_PATTERN)
                        .because("探针规则——web 依赖门面接口今天本就存在")
                        .check(classes)
                }.isFailure
            nameProbeViolated.shouldBe(true, "按名匹配的依赖谓词不红 = 规则 5 的「零直取」不算结论")
        }
    }

    private fun innerLayersMustNotDependOnWebRule(): ArchRule =
        noClasses()
            .that()
            .resideInAnyPackage(FLOW_CORE_PACKAGE, FLOW_DOMAIN_PACKAGE, FLOW_INFRA_PACKAGE)
            .should()
            .dependOnClassesThat()
            .resideInAPackage(FLOW_WEB_PACKAGE)
            .because("分层方向单向：内核只暴露编程 API、由协议面消费；core/domain/infra 反向引用 web = 分层倒置，内核不再可脱离 REST 面复用")

    /** 规则 2 / 3 与探针规则同形：只换被禁目标包，禁的语义与判定路径完全一致（探针红 = 这条判定有牙） */
    private fun webMustNotDependOnRule(
        forbiddenPackage: String,
        reason: String,
    ): ArchRule =
        noClasses()
            .that()
            .resideInAPackage(FLOW_WEB_PACKAGE)
            .should()
            .dependOnClassesThat()
            .resideInAPackage(forbiddenPackage)
            .because(reason)

    /**
     * 规则 5：按**类名**而不是包禁——core 下的数据载体（`*View` / `*Command` / 领域词表）是门面签名的一部分，
     * 协议层必须能 import 它们；越界的是「直取编排服务」。判据 = `core..` 下以 `Service` 结尾的类，
     * 实现类 `FlowFacadeService` 同被拦下（web 认接口，不认实现）。
     */
    private fun webMustNotDependOnCoreServiceRule(reason: String): ArchRule =
        noClasses()
            .that()
            .resideInAPackage(FLOW_WEB_PACKAGE)
            .should()
            .dependOnClassesThat()
            .haveNameMatching(FLOW_CORE_SERVICE_PATTERN)
            .because(reason)

    private fun productionClasses(): JavaClasses = ClassFileImporter(importOptions()).importPackages(FLOW_ROOT)

    private fun importOptions(): List<ImportOption> =
        listOf(
            ImportOption.DoNotIncludeTests(),
            ImportOption { location -> !location.contains("/build/generated/") },
        )

    private companion object {
        private const val FLOW_ROOT = "dev.yidafu.kortex.flow"

        /** 受保护的内层三包（内核 / 领域 / 基础设施）——与 `flow.web` 同级的其余包一律不得引用协议面 */
        private const val FLOW_CORE_PACKAGE = "dev.yidafu.kortex.flow.core.."
        private const val FLOW_DOMAIN_PACKAGE = "dev.yidafu.kortex.flow.domain.."
        private const val FLOW_INFRA_PACKAGE = "dev.yidafu.kortex.flow.infra.."

        private const val FLOW_WEB_PACKAGE = "dev.yidafu.kortex.flow.web.."

        /** 内核子包单独禁一条：它与 `core.definition` / `core.task` 这些编排门面同层但不同物——门面可被协议面消费，内核不行 */
        private const val FLOW_KERNEL_PACKAGE = "dev.yidafu.kortex.flow.core.kernel.."

        /** vacuity 闸用的包名前缀（`packageName` 是不带 `..` 的实包名） */
        private const val FLOW_INNER_PREFIX = "dev.yidafu.kortex.flow.core"
        private const val FLOW_WEB_PREFIX = "dev.yidafu.kortex.flow.web"
        private const val FLOW_DOMAIN_PREFIX = "dev.yidafu.kortex.flow.domain"
        private const val FLOW_KERNEL_PREFIX = "dev.yidafu.kortex.flow.core.kernel"
        private const val FLOW_TASK_PREFIX = "dev.yidafu.kortex.flow.core.task"
        private const val FLOW_DEFINITION_PREFIX = "dev.yidafu.kortex.flow.core.definition"
        private const val FLOW_SCHEDULER_PREFIX = "dev.yidafu.kortex.flow.core.scheduler"

        /** 规则 5 的按名判据：`core..` 下以 `Service` 结尾的类（含门面实现类） */
        private const val FLOW_CORE_SERVICE_PATTERN = "dev\\.yidafu\\.kortex\\.flow\\.core\\..*Service"

        /** 单一门面的类型名与探针形态（web 依赖门面接口是规则 5 允许且要求的唯一 core 边） */
        private const val FLOW_FACADE_CLASS = "dev.yidafu.kortex.flow.core.facade.FlowFacade"
        private const val FLOW_FACADE_PATTERN = "dev\\.yidafu\\.kortex\\.flow\\.core\\.facade\\..*FlowFacade"

        /** 按名匹配，不引 Spring 事务类进本测试的编译面 */
        private const val SPRING_TRANSACTIONAL = "org.springframework.transaction.annotation.Transactional"
    }
}
