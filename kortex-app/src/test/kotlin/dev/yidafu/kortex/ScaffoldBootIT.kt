package dev.yidafu.kortex

import dev.yidafu.kortex.common.json.KJson
import javax.sql.DataSource
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.web.server.LocalServerPort
import org.springframework.boot.testcontainers.service.connection.ServiceConnection
import org.springframework.web.client.RestClient
import org.testcontainers.containers.PostgreSQLContainer
import org.testcontainers.junit.jupiter.Container
import org.testcontainers.junit.jupiter.Testcontainers

/**
 * 空脚手架装配 IT：Boot 4.1 + Kotlin 2.4 + Exposed 1.6 starter + VT + 迁移 runner（0 脚本）+ PG 真库
 * 全链走通。域端点 IT 随首个域落码补齐。
 *
 * 注：actuator health 探针已移除——Jackson 全排除后 HealthComponent 非 @Serializable 无 converter
 * 可写（500，IT 实证）；切片 C2 起以自研 /api/health 承载（HealthController，待裁定⑩前移项）。
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    // CryptoBox 密钥 fail-fast（空值拒启——接入域 IntakeAuthConfiguration 构造校验），IT 供测试值
    properties = ["kortex.crypto.key=it-crypto-key-0123456789abcdef"],
)
@Testcontainers
class ScaffoldBootIT {
    companion object {
        // 镜像短名 postgres:19-alpine：本地经 daocloud 镜像源拉 18-alpine 占位后 tag（GA 2026-11-19 后切真 19）
        @Container
        @ServiceConnection
        val postgres: PostgreSQLContainer<*> = PostgreSQLContainer("postgres:19-alpine")
    }

    @Autowired
    lateinit var dataSource: DataSource

    @LocalServerPort
    var port: Int = 0

    private val restClient: RestClient by lazy {
        RestClient.builder().baseUrl("http://localhost:$port").build()
    }

    @Autowired
    lateinit var workOrderDispatchPort: dev.yidafu.kortex.runtime.api.WorkOrderDispatchPort

    @Autowired
    lateinit var taskAssignmentPort: dev.yidafu.kortex.dispatch.api.TaskAssignmentPort

    @Autowired
    lateinit var dispatchEventPublisher: dev.yidafu.kortex.dispatch.api.DispatchEventPublisher

    @Test
    fun `dispatch 装配换真——runtime 派单端口由 app 桥供给（stub 让位 R11-c）`() {
        assertTrue(workOrderDispatchPort is dev.yidafu.kortex.assembly.WorkOrderDispatchBridge)
    }

    /** D2 写回真实化：TaskAssignmentPort = flow 生产适配器（NoOp stub 让位）+ 出箱归一桥（尽力而为档让位） */
    @Test
    fun `任务写回端口与出箱桥装配换真（stub 让位 D2）`() {
        assertTrue(taskAssignmentPort is dev.yidafu.kortex.flow.infra.FlowTaskAssignmentAdapter)
        assertTrue(dispatchEventPublisher is dev.yidafu.kortex.assembly.dispatch.DispatchOutboxBridge)
    }

    /** S1 候选直取接线：AssignmentPort 换真 + 防静默回退（DefaultAssignmentPort fixedUsers-only 退役） */
    @Autowired
    lateinit var assignmentPort: dev.yidafu.kortex.flow.core.kernel.ports.AssignmentPort

    @Test
    fun `候选集解析端口装配换真且无缺省回退（S1）`() {
        assertTrue(assignmentPort is dev.yidafu.kortex.assembly.flow.DispatchAssignmentAdapter)
    }

    @Test
    fun `应用装配且数据源连通`() {
        dataSource.connection.use { connection ->
            connection
                .prepareStatement("SELECT 1")
                .use { ps ->
                    ps.executeQuery().use { rs -> assertTrue(rs.next()) }
                }
        }
    }

    @Test
    fun `自研 health 端点起服全链 UP（信封包装 + db 组件探测）`() {
        val body =
            restClient
                .get()
                .uri("/api/health")
                .retrieve()
                .body(String::class.java)
        val envelope = KJson.default.parseToJsonElement(body!!).jsonObject
        assertEquals(0, envelope["code"]!!.jsonPrimitive.int)
        val data = envelope["data"]!!.jsonObject
        assertEquals("UP", data["status"]!!.jsonPrimitive.content)
        assertEquals("UP", data["db"]!!.jsonPrimitive.content)
    }
}
