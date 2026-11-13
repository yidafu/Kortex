package dev.yidafu.kortex.intake.core.credential

import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.common.crypto.CryptoBox
import dev.yidafu.kortex.intake.IntakeItCfg
import dev.yidafu.kortex.intake.RecordingAuditRecorder
import dev.yidafu.kortex.intake.domain.repository.IntakeCredentialRepository
import dev.yidafu.kortex.intake.domain.table.CredentialStatus
import dev.yidafu.kortex.intake.domain.table.FieldMappingCarrier
import dev.yidafu.kortex.intake.domain.table.PayloadMappingCarrier
import dev.yidafu.kortex.intake.domain.table.PullConfigCarrier
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.web.server.LocalServerPort
import org.springframework.http.MediaType
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import org.springframework.web.client.RestClient

/*
 * I1 凭证管理面 IT（核心设计 §2-10 测试面矩阵行 2）：明文 secret 仅签发/轮换响应一次（落库行
 * 密文 enc 前缀、列表端点零回显、审计明细零明文）；状态机非法迁移 40944（REVOKED 零出边）；
 * CAS 竞态（并发 disable 同行一成功一 40944）；CONFIG 留痕（opType = INTAKE_CREDENTIAL_* 五值）；
 * 签发校验 42201 四态（人工二值 channel / 缺 payload_mapping / 开窗缺 fingerprint_fields /
 * POLL_PULL 缺 pull_config 或他通道携带）。HTTP 面走真服务器（RANDOM_PORT + RestClient——
 * 幂等切面/信封 converter 端到端真身）。
 */
@SpringBootTest(
    classes = [IntakeItCfg::class],
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = ["kortex.crypto.key=it-crypto-key-7f3a9c41d2"],
)
class IntakeCredentialIT {
    @Autowired
    private lateinit var service: IntakeCredentialService

    @Autowired
    private lateinit var repository: IntakeCredentialRepository

    @Autowired
    private lateinit var cryptoBox: CryptoBox

    @Autowired
    private lateinit var transactionManager: PlatformTransactionManager

    @Autowired
    private lateinit var auditRecorder: RecordingAuditRecorder

    @LocalServerPort
    private var port: Int = 0

    /** HTTP 交互最小载体（exchange 全量取状态与体——错误态不走默认异常路径） */
    private data class Resp(
        val status: Int,
        val body: String,
    )

    private fun client(): RestClient = RestClient.builder().baseUrl("http://127.0.0.1:$port").build()

    private fun postJson(
        path: String,
        body: String,
        headers: Map<String, String> = emptyMap(),
    ): Resp {
        var spec =
            client()
                .post()
                .uri(path)
                .contentType(MediaType.APPLICATION_JSON)
                .body(body)
        headers.forEach { (k, v) -> spec = spec.header(k, v) }
        return spec.exchange { _, response -> Resp(response.statusCode.value(), response.bodyTo(String::class.java).orEmpty()) }
    }

    private fun getJson(path: String): Resp =
        client().get().uri(path).exchange { _, response ->
            Resp(response.statusCode.value(), response.bodyTo(String::class.java).orEmpty())
        }

    // ------------------------------------------------------------------ 签发：明文一次 + 密文落库 + 零回显

    @Test
    fun `签发响应明文 secret 仅一次且落库为 enc-v1 密文`() {
        val body = issueBody(channel = "API")
        val content = performIssue(body, key = "issue-" + System.nanoTime())
        val data = Json.parseToJsonElement(content).jsonObject["data"]!!.jsonObject
        val appSecret = data["appSecret"]!!.jsonPrimitive.content
        val view = data["credential"]!!.jsonObject
        val appKey = view["appKey"]!!.jsonPrimitive.content
        // Base64url 43 字符（32 字节）明文一次给出
        assertEquals(43, appSecret.length)
        assertTrue(appKey.startsWith("ak-") && appKey.length == 23)
        // 落库行密文前缀 + 可解密回原文
        val row = inTx { repository.findByAppKey(appKey) }!!
        assertTrue(row.secretEnc.startsWith("enc:v1:"))
        assertEquals(appSecret, cryptoBox.decrypt(row.secretEnc))
        // CONFIG 留痕：opType 族 + 明细零明文 secret
        val entry = auditRecorder.entries.last { it.businessKey == appKey }
        assertEquals("INTAKE_CREDENTIAL_ISSUE", entry.action)
        assertEquals(appKey, entry.businessKey)
        assertTrue(!entry.detail.toString().contains(appSecret))
        // 审计明细记 app_key 与状态
        assertEquals(appKey, entry.detail!!["appKey"]!!.jsonPrimitive.content)
    }

    @Test
    fun `列表端点零 secret 回显`() {
        val content = performIssue(issueBody(channel = "API"), key = "list-" + System.nanoTime())
        val data = Json.parseToJsonElement(content).jsonObject["data"]!!.jsonObject
        val appSecret = data["appSecret"]!!.jsonPrimitive.content
        val appKey = data["credential"]!!.jsonObject["appKey"]!!.jsonPrimitive.content
        val list = getJson("/api/intake/credentials?page=1&size=50")
        assertEquals(200, list.status)
        // 响应体不含 appSecret 字段与明文值；也不含密文值
        assertTrue(!list.body.contains("appSecret"))
        assertTrue(!list.body.contains(appSecret))
        assertTrue(!list.body.contains("enc:v1:"))
        val page = Json.parseToJsonElement(list.body).jsonObject["data"]!!.jsonObject
        assertTrue(page["items"]!!.jsonArray.size >= 1)
        // 本签发行视图字段集（secret 字段缺席；null 可选项不落线格式——explicitNulls=false）
        val ours = page["items"]!!.jsonArray.map { it.jsonObject }.first { it["appKey"]!!.jsonPrimitive.content == appKey }
        assertEquals(
            setOf(
                "id",
                "appName",
                "appKey",
                "status",
                "systemKey",
                "displayName",
                "channel",
                "versionNo",
                "createTime",
                "updateTime",
                "payloadMapping",
                "remark",
            ),
            ours.keys,
        )
    }

    // ------------------------------------------------------------------ 状态机 + CAS

    @Test
    fun `状态机迁移矩阵与 REVOKED 零出边 40944`() {
        val id = issueViaService(channel = "API").row.id
        // ACTIVE → disable → DISABLED；再 disable（无出边）→ 40944
        assertEquals(CredentialStatus.DISABLED, service.disable(id).status)
        assertConflict { service.disable(id) }
        // DISABLED → enable → ACTIVE；ACTIVE → revoke → REVOKED
        assertEquals(CredentialStatus.ACTIVE, service.enable(id).status)
        assertEquals(CredentialStatus.REVOKED, service.revoke(id).status)
        // REVOKED 终态零出边：一切迁移 40944
        assertConflict { service.disable(id) }
        assertConflict { service.enable(id) }
        assertConflict { service.revoke(id) }
        assertConflict { service.rotate(id) }
    }

    @Test
    fun `并发 disable 同行一成功一 40944`() {
        val id = issueViaService(channel = "API").row.id
        val pool = Executors.newFixedThreadPool(2)
        val ready = CountDownLatch(2)
        val go = CountDownLatch(1)
        val outcomes: List<Future<Boolean>> =
            (1..2).map {
                pool.submit<Boolean> {
                    ready.countDown()
                    go.await()
                    runCatching { service.disable(id) }.isSuccess
                }
            }
        ready.await()
        go.countDown()
        val results = outcomes.map { it.get(10, TimeUnit.SECONDS) }
        pool.shutdown()
        assertEquals(listOf(true, false).sorted(), results.sorted())
        // 行终态恰为 DISABLED + version_no 单次自增
        val row = inTx { repository.findById(id) }!!
        assertEquals(CredentialStatus.DISABLED, row.status)
        assertEquals(1L, row.versionNo)
    }

    // ------------------------------------------------------------------ 轮换

    @Test
    fun `轮换旧吊销同名新签发一事务且响应新明文`() {
        val issued = issueViaService(channel = "API")
        val oldRow = issued.row
        val rotated = service.rotate(oldRow.id)
        assertEquals(CredentialStatus.REVOKED, inTx { repository.findById(oldRow.id) }!!.status)
        val newRow = rotated.row
        assertNotEquals(oldRow.appKey, newRow.appKey)
        assertEquals(oldRow.appName, newRow.appName)
        assertEquals(oldRow.systemKey, newRow.systemKey)
        assertEquals(CredentialStatus.ACTIVE, newRow.status)
        assertTrue(newRow.remark!!.startsWith("rotated from " + oldRow.appKey))
        // 新明文可解密；旧明文不再等于新明文
        assertEquals(rotated.appSecret, cryptoBox.decrypt(newRow.secretEnc))
        assertNotEquals(issued.appSecret, rotated.appSecret)
        // 留痕：REVOKE（rotate 面）+ ISSUE + ROTATE 五值族齐
        val actions = auditRecorder.entries.filter { it.businessKey == oldRow.appKey || it.businessKey == newRow.appKey }.map { it.action }
        assertTrue("INTAKE_CREDENTIAL_REVOKE" in actions)
        assertTrue("INTAKE_CREDENTIAL_ISSUE" in actions)
        assertTrue("INTAKE_CREDENTIAL_ROTATE" in actions)
    }

    // ------------------------------------------------------------------ 签发校验 42201 四态

    @Test
    fun `签发校验 fail-fast 42201 四态`() {
        // ① 人工二值 channel（服务面——wire 枚举已封闭机器四值，人工值仅服务层防御可达）
        assertValidation { issueViaService(channel = "PHONE") }
        // ② 缺 payload_mapping（form_key 必填承载）
        assertValidation {
            service.issue(baseCommand(channel = "API").copy(payloadMapping = null))
        }
        // ③ 开窗凭证缺 fingerprint_fields
        assertValidation {
            service.issue(baseCommand(channel = "API").copy(dedupWindowSeconds = 300))
        }
        // ④ POLL_PULL 缺 pull_config / 他通道携带 pull_config
        assertValidation { issueViaService(channel = "POLL_PULL") }
        assertValidation {
            service.issue(baseCommand(channel = "API").copy(pullConfig = pullConfig()))
        }
        // 负值去重窗
        assertValidation {
            service.issue(baseCommand(channel = "API").copy(dedupWindowSeconds = -1))
        }
        // 开窗 + fingerprint_fields 齐备 → 放行（windowOpen 与 isNullOrEmpty 组合真值臂）
        run {
            val issued =
                service.issue(
                    baseCommand(channel = "IOT_ALARM").copy(
                        payloadMapping = PayloadMappingCarrier(formKey = "it-form", fingerprintFields = listOf("$.device_id")),
                        dedupWindowSeconds = 300,
                    ),
                )
            assertEquals("IOT_ALARM", issued.row.channel)
            assertEquals(300, issued.row.dedupWindowSeconds)
        }
        // formKey 空白（mapping 在但 form_key 缺值）
        assertValidation {
            service.issue(baseCommand(channel = "API").copy(payloadMapping = PayloadMappingCarrier(formKey = " ")))
        }
        // POLL_PULL endpoint/cron 空白
        assertValidation {
            service.issue(
                baseCommand(channel = "POLL_PULL").copy(
                    payloadMapping = PayloadMappingCarrier("it-form"),
                    pullConfig = pullConfig().copy(endpoint = " ", cron = " "),
                ),
            )
        }
        // POLL_PULL 全量配置放行（拉通道关窗——fingerprint_fields 可空）
        val pullIssued =
            service.issue(
                baseCommand(channel = "POLL_PULL").copy(
                    payloadMapping = PayloadMappingCarrier("it-form"),
                    pullConfig = pullConfig(),
                ),
            )
        assertEquals("POLL_PULL", pullIssued.row.channel)
        assertEquals("https://source.example/list", pullIssued.row.pullConfig!!.endpoint)
    }

    // ------------------------------------------------------------------ 管理端点 HTTP 面 + 幂等切面

    @Test
    fun `管理端点六操作 HTTP 面与幂等回放`() {
        // 签发（幂等键建议携带——同键同 body 重放首响应）
        val idemKey = "mgmt-" + System.nanoTime()
        val body = issueBody(channel = "API")
        val first = performIssue(body, key = idemKey)
        val replay = performIssue(body, key = idemKey)
        assertEquals(
            Json.parseToJsonElement(first).jsonObject["data"],
            Json.parseToJsonElement(replay).jsonObject["data"],
        )
        val appKey =
            Json
                .parseToJsonElement(
                    first,
                ).jsonObject["data"]!!
                .jsonObject["credential"]!!
                .jsonObject["appKey"]!!
                .jsonPrimitive.content
        val id = inTx { repository.findByAppKey(appKey) }!!.id
        // 缺幂等键的 GENERIC 直通（建议非必填）
        val noKey = performIssue(issueBody(channel = "API"), key = null)
        assertTrue(noKey.contains("appSecret"))
        // 同键异 body → 40903
        run {
            val resp =
                postJson(
                    "/api/intake/credentials",
                    issueBody(channel = "IOT_ALARM", dedupWindow = 300),
                    mapOf(
                        "X-Actor-Id" to "admin",
                        "Idempotency-Key" to idemKey,
                    ),
                )
            assertEquals(409, resp.status)
            val envelope = Json.parseToJsonElement(resp.body).jsonObject
            assertEquals(40903, envelope["code"]!!.jsonPrimitive.content.toInt())
        }
        // disable/enable/revoke HTTP 面
        assertEquals("DISABLED", postAction(id, "disable", "status"))
        assertEquals("ACTIVE", postAction(id, "enable", "status"))
        assertEquals("REVOKED", postAction(id, "revoke", "status"))
        // REVOKED 再操作 → 40944 信封
        run {
            val resp = postJson("/api/intake/credentials/$id/enable", "", mapOf("X-Actor-Id" to "admin"))
            assertEquals(409, resp.status)
            val envelope = Json.parseToJsonElement(resp.body).jsonObject
            assertEquals(40944, envelope["code"]!!.jsonPrimitive.content.toInt())
            assertEquals("OPEN_CREDENTIAL_STATE_CONFLICT", envelope["messageKey"]!!.jsonPrimitive.content)
        }
        // rotate HTTP 面
        val rotId = issueViaService(channel = "API").row.id
        val rotateResponse = postJson("/api/intake/credentials/$rotId/rotate", "", mapOf("X-Actor-Id" to "admin"))
        assertEquals(200, rotateResponse.status)
        assertTrue(rotateResponse.body.contains("appSecret"))
    }

    // ------------------------------------------------------------------ 辅助

    /** 测试侧仓储读收口（仓不发起新事务——直调须自带事务上下文；execute 返回可空经 unchecked 收敛回 T） */
    @Suppress("UNCHECKED_CAST")
    private fun <T> inTx(block: () -> T): T = TransactionTemplate(transactionManager).execute { block() } as T

    private fun baseCommand(channel: String): IssueCredentialCommand =
        IssueCredentialCommand(
            appName = "it-app",
            systemKey = "it-system",
            displayName = "IT 系统",
            channel = channel,
            payloadMapping =
                PayloadMappingCarrier(
                    formKey = "it-form",
                    fieldMap = listOf(FieldMappingCarrier(path = "title", from = "$.t")),
                ),
            pullConfig = null,
            dedupWindowSeconds = null,
            remark = null,
        )

    private fun pullConfig(): PullConfigCarrier =
        PullConfigCarrier(
            endpoint = "https://source.example/list",
            cron = "0 */5 * * * *",
            listPath = "$.items",
            idPath = "$.id",
            cursorParam = "cursor",
            pageSizeParam = "size",
        )

    private fun issueViaService(channel: String): IssuedCredential = service.issue(baseCommand(channel))

    private fun issueBody(
        channel: String = "API",
        dedupWindow: Int? = null,
    ): String {
        val fingerprint = if (dedupWindow != null) """, "fingerprintFields": ["$.device_id"]""" else ""
        val window = if (dedupWindow != null) "\"dedupWindowSeconds\": $dedupWindow," else ""
        return """
            {"appName": "http-app", "systemKey": "http-system", "displayName": "HTTP 系统",
             "channel": "$channel",
             "payloadMapping": {"formKey": "it-form", "fieldMap": [{"path": "title", "from": "$.t"}]$fingerprint},
             $window
             "remark": "it"}
            """.trimIndent()
    }

    private fun performIssue(
        body: String,
        key: String?,
    ): String {
        val headers =
            buildMap {
                put("X-Actor-Id", "admin")
                if (key != null) put("Idempotency-Key", key)
            }
        val resp = postJson("/api/intake/credentials", body, headers)
        assertEquals(200, resp.status)
        return resp.body
    }

    private fun postAction(
        id: Long,
        action: String,
        field: String,
    ): String {
        val resp = postJson("/api/intake/credentials/$id/$action", "", mapOf("X-Actor-Id" to "admin"))
        assertEquals(200, resp.status)
        return Json
            .parseToJsonElement(resp.body)
            .jsonObject["data"]!!
            .jsonObject[field]!!
            .jsonPrimitive.content
    }

    private fun assertConflict(block: () -> Unit) {
        val ex = assertThrows<KortexException> { block() }
        assertEquals(40944, ex.errorCode.code)
    }

    private fun assertValidation(block: () -> Unit) {
        val ex = assertThrows<KortexException> { block() }
        assertEquals(42201, ex.errorCode.code)
        assertTrue(!ex.issues.isNullOrEmpty())
    }
}
