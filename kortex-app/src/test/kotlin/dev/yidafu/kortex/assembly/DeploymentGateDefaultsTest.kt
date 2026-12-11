package dev.yidafu.kortex.assembly

import dev.yidafu.kortex.common.actor.CurrentUserPort
import dev.yidafu.kortex.intake.api.ExternalDictPort
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.SpringBootConfiguration
import org.springframework.boot.autoconfigure.EnableAutoConfiguration
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.cloud.client.serviceregistry.AbstractAutoServiceRegistration
import org.springframework.context.ApplicationContext

/**
 * 装配根缺省部署形态门禁（2026-12-07 内网接入批口径；2026-12-08 公司接入代码迁出装配根后重写）。
 *
 * 装配根 kortex-app 里留着 **Nacos 两个 starter**（服务注册与配置获取属部署形态），本用例守的是
 * 它们在**缺省 profile 下零行为**，以及本仓（Kortex 核心侧，未引入 UWOC 业务层）不装公司端口实现：
 * ① 缺省 profile 不出现服务自动注册器——曾有的真回归：nacos-discovery 的自动注册 `@ConditionalOnMissingProperty`
 *    默认开，WebServer 一起来就按缺省 `127.0.0.1:8848` 注册，连不上即 `failFast` 把启动打死；
 * ② 缺省形态不装公司出站通道（`ExternalDictPort` 无实现）与登录态端口（`CurrentUserPort` 无实现）——
 *    本仓未引入公司内网接入面模块，二者都无供给方；后续接入时须继续保持门控关闭即整体不激活。
 *
 * RANDOM_PORT 不是排场：服务自动注册挂在 WebServer 启动事件上，`webEnvironment=NONE` 时压根不触发，
 * 曾让上面那条回归顺利过关（工程陷阱实证）。断言只取中立类型（`ExternalDictPort` /
 * `CurrentUserPort`），装配根测试代码因此也不需要 import 任何公司类型。
 */
@SpringBootConfiguration
@EnableAutoConfiguration
internal class DeploymentGateProbeApplication

@SpringBootTest(
    classes = [DeploymentGateProbeApplication::class],
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = [
        // 本探针只问「缺省开关下装了什么 bean」，不该碰任何库。
        // 排除项必须用 boot 4 的真身包名（`…jdbc.autoconfigure…` / `…liquibase.autoconfigure…`）：
        // 旧的 `org.springframework.boot.autoconfigure.jdbc.DataSourceAutoConfiguration` 在 boot 4 已挪窝，
        // 写了等于没写——数据源照装、`application.yaml` 的缺省 URL（本机 kortex2）照连。切换批之前没有
        // 执行器，连上了也不动它；Liquibase 一进装配面，这条漏排除就让探针在他人真库上跑整条 DDL 链
        // （真测实测：V1 撞 relation already exists，整类上下文加载失败）⇒ 数据源与 Liquibase 两条都排干净。
        "spring.autoconfigure.exclude=" +
            "org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration," +
            "org.springframework.boot.liquibase.autoconfigure.LiquibaseAutoConfiguration," +
            "org.jetbrains.exposed.v1.spring.boot4.autoconfigure.ExposedAutoConfiguration",
    ],
)
class DeploymentGateDefaultsTest {
    @Autowired
    lateinit var context: ApplicationContext

    @Test
    fun `缺省 profile 不注册服务到 Nacos`() {
        assertTrue(
            context.getBeanNamesForType(AbstractAutoServiceRegistration::class.java).isEmpty(),
            "缺省上下文不该有服务自动注册器：${context.getBeanNamesForType(AbstractAutoServiceRegistration::class.java).toList()}",
        )
    }

    @Test
    fun `缺省开关不装 base-service 通道与登录态端口`() {
        assertTrue(
            context.getBeanNamesForType(ExternalDictPort::class.java).isEmpty(),
            "缺省上下文不该有字典端口实现：${context.getBeanNamesForType(ExternalDictPort::class.java).toList()}",
        )
        assertTrue(
            context.getBeanNamesForType(CurrentUserPort::class.java).isEmpty(),
            "缺省上下文不该有登录态端口实现：${context.getBeanNamesForType(CurrentUserPort::class.java).toList()}",
        )
    }
}
