package dev.yidafu.kortex.assembly.nacos

import com.alibaba.nacos.api.NacosFactory
import com.alibaba.nacos.api.naming.pojo.Instance
import java.util.Properties
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.autoconfigure.SpringBootApplication
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.web.server.LocalServerPort
import org.springframework.core.env.ConfigurableEnvironment

/**
 * Nacos 注册与配置获取探针（2026-12-07 批 · 可行性 spike 判据 2/3 的断言化，非门禁用例）。
 *
 * 装配口径：激活**生产同款** `nacos` profile（`application-nacos.yaml`），本用例不复制一份接线——
 * 探针验的就是生产配置；数据源与 Exposed 自动装配排除（探针只关心云接入面，不碰库）。
 *
 * 证明面：
 * ① `spring.config.import=optional:nacos:<dataId>` 的配置正文真的进了 Environment（property source 命名含 dataId）；
 * ② 实例以 `spring.cloud.nacos.discovery.service` 为名注册到目标 namespace，且端口 = 实际 web 端口。
 *
 * 环境依赖：真连 Nacos server 并在其 namespace 下注册临时实例（ephemeral，上下文关闭即注销），
 * 故默认禁用。共享配置中心的可用性不得成为本仓退出码——CI 无 Nacos 时整类 skip。
 *
 * 开启：`KORTEX_NACOS_PROBE=true` + `KORTEX_NACOS_SERVER_ADDR` / `NACOS_USERNAME` / `NACOS_PASSWORD`
 * / `KORTEX_NACOS_NAMESPACE` / `KORTEX_NACOS_DATA_ID`（dataId 须为服务端**已存在**者，探针只读不写配置）。
 */
@SpringBootTest(
    classes = [NacosRegistrationConfigProbeTest.ProbeApplication::class],
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = [
        "spring.profiles.active=nacos",
        "spring.autoconfigure.exclude=" +
            "org.springframework.boot.autoconfigure.jdbc.DataSourceAutoConfiguration," +
            "org.jetbrains.exposed.v1.spring.boot4.autoconfigure.ExposedAutoConfiguration",
    ],
)
@EnabledIfEnvironmentVariable(
    named = "KORTEX_NACOS_PROBE",
    matches = "true",
    disabledReason = "需 KORTEX_NACOS_PROBE=true 且给定可达 Nacos（会在目标 namespace 注册临时实例）",
)
class NacosRegistrationConfigProbeTest {
    /** 探针装配根：只扫本包，不加载 Kortex 域 bean（域 bean 需数据源，与云接入面无关） */
    @SpringBootApplication(scanBasePackageClasses = [NacosRegistrationConfigProbeTest::class])
    internal class ProbeApplication

    @Autowired
    lateinit var environment: ConfigurableEnvironment

    @LocalServerPort
    var port: Int = 0

    @Test
    fun `nacos 配置正文进入 Environment 且实例注册可见`() {
        val dataId = System.getenv("KORTEX_NACOS_DATA_ID") ?: error("探针需 KORTEX_NACOS_DATA_ID")
        val sourceNames = environment.propertySources.map { it.name }
        assertTrue(
            sourceNames.any { it.contains(dataId) },
            "配置未进 Environment：dataId=$dataId，现有 property sources=$sourceNames",
        )

        // 值级断言（给定探针键时）：不止「有这个名字的 property source」，而是正文的键真被解析并可取
        val probeKey = System.getenv("KORTEX_NACOS_PROBE_KEY")
        if (!probeKey.isNullOrBlank()) {
            val expected = System.getenv("KORTEX_NACOS_PROBE_VALUE")
            assertEquals(
                expected,
                environment.getProperty(probeKey),
                "Nacos 正文的键未生效：key=$probeKey（期望 $expected）",
            )
        }

        val serviceName = environment.getProperty("spring.cloud.nacos.discovery.service")
        val group = environment.getProperty("spring.cloud.nacos.discovery.group") ?: "DEFAULT_GROUP"
        val naming = NacosFactory.createNamingService(serverProperties())
        try {
            // healthyOnly=false：临时实例注册后须等首个心跳（5s）才转 healthy，本断言要的是「在册」不是「健康」
            // 轮询上限 15s：注册经 gRPC 异步落服务端，避免把时序抖动画成红灯
            val deadline = System.currentTimeMillis() + REGISTER_WAIT_MILLIS
            var hosts = emptyList<Instance>()
            do {
                hosts = naming.getAllInstances(serviceName, group, false)
                if (hosts.any { it.port == port }) break
                Thread.sleep(POLL_INTERVAL_MILLIS)
            } while (System.currentTimeMillis() < deadline)
            assertTrue(
                hosts.any { it.port == port },
                "Nacos 未见本进程实例：service=$serviceName port=$port，实际=$hosts",
            )
        } finally {
            naming.shutDown()
        }
    }

    private fun serverProperties(): Properties {
        val addr = System.getenv("KORTEX_NACOS_SERVER_ADDR") ?: error("探针需 KORTEX_NACOS_SERVER_ADDR")
        return Properties().apply {
            setProperty("serverAddr", addr)
            // 两个键都设：naming 客户端读 `namespace`、config 客户端读 `namespaceId`（实测只设后者时
            // 查询落 public 命名空间 → 实例查不到）
            System.getenv("KORTEX_NACOS_NAMESPACE")?.let {
                setProperty("namespace", it)
                setProperty("namespaceId", it)
            }
            System.getenv("NACOS_USERNAME")?.let { setProperty("username", it) }
            System.getenv("NACOS_PASSWORD")?.let { setProperty("password", it) }
        }
    }

    companion object {
        /** 注册等待上限与轮询间隔（gRPC 异步注册 + 服务端落库延迟） */
        private const val REGISTER_WAIT_MILLIS = 15_000L

        private const val POLL_INTERVAL_MILLIS = 500L
    }
}
