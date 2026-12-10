package dev.yidafu.kortex.audit

import dev.yidafu.kortex.audit.api.AuditRolePort
import dev.yidafu.kortex.audit.api.model.AuditLogType as WireAuditLogType
import dev.yidafu.kortex.audit.api.model.DataScope
import dev.yidafu.kortex.audit.core.query.AuditQueryService
import dev.yidafu.kortex.audit.core.record.AuditLogType
import dev.yidafu.kortex.audit.core.record.AuditMaskingPipeline
import dev.yidafu.kortex.audit.core.record.AuditRecordEntry
import dev.yidafu.kortex.audit.core.record.AuditRecordResult
import dev.yidafu.kortex.audit.core.record.AuditRecorderImpl
import dev.yidafu.kortex.audit.core.record.AuditScope
import dev.yidafu.kortex.audit.core.record.BuiltinMaskKeys
import dev.yidafu.kortex.audit.core.record.FormDataChange
import dev.yidafu.kortex.audit.core.record.MASK_ALL_RULE_KEY
import dev.yidafu.kortex.audit.core.record.OpDetail
import dev.yidafu.kortex.audit.core.record.OpResult
import dev.yidafu.kortex.audit.domain.repository.FormDataChangeRepository
import dev.yidafu.kortex.audit.domain.repository.OpDetailRepository
import dev.yidafu.kortex.audit.domain.repository.OpLogRepository
import dev.yidafu.kortex.audit.domain.table.FormDataChangeRow
import dev.yidafu.kortex.audit.domain.table.OpDetailRow
import dev.yidafu.kortex.audit.domain.table.OpDetailTable
import dev.yidafu.kortex.audit.domain.table.OpLogRow
import dev.yidafu.kortex.audit.domain.table.OpLogTable
import dev.yidafu.kortex.audit.web.AuditController
import dev.yidafu.kortex.common.actor.ActorSnapshot
import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.common.api.audit.AuditEntry
import dev.yidafu.kortex.common.db.table.FormDataChangeTable
import dev.yidafu.kortex.message.outbox.domain.table.OutboxEventTable
import java.time.OffsetDateTime
import java.time.ZoneOffset
import javax.sql.DataSource
import kotlinx.datetime.Instant
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.postgresql.ds.PGSimpleDataSource
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.SpringBootConfiguration
import org.springframework.boot.autoconfigure.EnableAutoConfiguration
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.transaction.IllegalTransactionStateException
import org.springframework.transaction.annotation.EnableTransactionManagement
import org.springframework.transaction.annotation.Transactional
import org.springframework.web.context.request.RequestContextHolder
import org.springframework.web.context.request.ServletRequestAttributes
import org.testcontainers.containers.PostgreSQLContainer
import org.testcontainers.utility.DockerImageName

/*
 * A2 写入管线全链 IT（测试要点 A2 行）：真 PG（Testcontainers）执行
 * V3 + V8 迁移真身；断言对象 = 同事务回滚联动（双向原子）/ MANDATORY 负例 / 掩码 fail-safe
 * 原值不存在性 / 明细上限 2000 截断计数 / 通用记录缝最小面 / 请求环境三元组 / 值截断边界。
 * 业务写代理 = kx_outbox_event 行（平台表——回滚联动断言锚）；断言一律按本用例唯一标记收敛
 * （JUnit 方法序不保证，禁全表 count）。
 */
@SpringBootTest(classes = [AuditRecorderIT.Cfg::class], webEnvironment = SpringBootTest.WebEnvironment.NONE)
class AuditRecorderIT {
    companion object {
        private val pg = PostgreSQLContainer(DockerImageName.parse("postgres:19-alpine"))

        init {
            pg.start()
        }
    }

    @Autowired
    private lateinit var recorder: AuditRecorderImpl

    @Autowired
    private lateinit var harness: TxHarness

    @Autowired
    private lateinit var queryService: AuditQueryService

    @Autowired
    private lateinit var rolePort: TestAuditRole

    @Autowired
    private lateinit var controller: AuditController

    @Test
    fun `同事务回滚联动 - 业务异常三表零残留`() {
        val tag = "ROLLBACK-BIZ"
        val entry =
            richEntry(
                opType = "IT_$tag",
                details = listOf(OpDetail(fieldPath = "marker_$tag", changeType = "UPDATE", valueType = "STRING", afterValue = "v")),
                dataChanges = listOf(changeOf("col_$tag", afterValue = "v1")),
            )

        // 登记（作弊审查）：本行抛出方是测试壳 TxHarness.recordThenThrow 自身的 error("biz-fail-$tag")
        // （本文件 :595），非生产抛点、无错误码面 → 仅钉异常类型（类型即语义），不补期望值；待 IT 实跑校准
        assertThrows<IllegalStateException> { harness.recordThenThrow(entry, tag) }

        assertEquals(0L, outboxCount(tag))
        assertTrue(opLogs("IT_$tag").isEmpty())
        assertEquals(0L, inTx { OpDetailTable.selectAll().where { OpDetailTable.fieldPath eq "marker_$tag" }.count() })
        assertEquals(0L, inTx { FormDataChangeTable.selectAll().where { FormDataChangeTable.columnName eq "col_$tag" }.count() })
    }

    @Test
    fun `record 内异常 - 业务写同回滚（原子双向）`() {
        val tag = "ROLLBACK-RECORD"
        // tableName 超列宽（varchar 128）→ Exposed 客户端列宽校验即抛（IllegalArgumentException）
        // → 变更批量 INSERT 崩 → 同事务业务写与主日志一并回滚
        val entry =
            richEntry(
                opType = "IT_$tag",
                details = listOf(OpDetail(fieldPath = "marker_$tag", changeType = "UPDATE", valueType = "STRING", afterValue = "v")),
                dataChanges = listOf(FormDataChange(tableName = "T".repeat(200), rowKey = "r", columnName = "c_$tag", afterValue = "v")),
            )

        // 登记（作弊审查）：抛出方 = Exposed 客户端列宽校验（tableName 超 varchar(128)，见本用例 :118-119 注），
        // 生产侧零错误码面且文案出自 Exposed 库 → 仅钉异常类型；待 IT 实跑校准（回滚面由下方零残留断言承载）
        assertThrows<IllegalArgumentException> { harness.record(entry, tag) }

        assertEquals(0L, outboxCount(tag))
        assertTrue(opLogs("IT_$tag").isEmpty())
        assertEquals(0L, inTx { OpDetailTable.selectAll().where { OpDetailTable.fieldPath eq "marker_$tag" }.count() })
    }

    @Test
    fun `MANDATORY 无事务上下文 - 双面入口均抛事务边界负例`() {
        // 抛点 = AuditRecorderImpl.kt:45 / :71 的 @Transactional(propagation = MANDATORY) 无事务负例，
        // IllegalTransactionStateException 文案出自 Spring 事务层（本仓无码面）→ 类型即语义，不编 message
        assertThrows<IllegalTransactionStateException> { recorder.record(richEntry(opType = "IT_NO_TX_RICH")) }
        assertThrows<IllegalTransactionStateException> { recorder.record(AuditEntry(action = "IT_NO_TX_MIN", actor = "zhangsan")) }
    }

    @Test
    fun `掩码 fail-safe - 未知键哨兵键均全掩且原值不存在`() {
        val tag = "MASK-FAILSAFE"
        val entry =
            richEntry(
                opType = "IT_$tag",
                errorMessage = "sanitized-message（调用方自净通道）",
                dataChanges =
                    listOf(
                        FormDataChange(
                            tableName = "t1",
                            rowKey = "r1",
                            columnName = "phone",
                            beforeValue = "13812345678",
                            afterValue = "13912345678",
                            maskRuleKey = BuiltinMaskKeys.PHONE,
                        ),
                        FormDataChange(
                            tableName = "t1",
                            rowKey = "r1",
                            columnName = "email",
                            afterValue = "zhang.san@example.com",
                            maskRuleKey = BuiltinMaskKeys.EMAIL,
                        ),
                        FormDataChange(
                            tableName = "t1",
                            rowKey = "r1",
                            columnName = "secret",
                            afterValue = "SECRET-ALL",
                            maskRuleKey = BuiltinMaskKeys.ALL,
                        ),
                        FormDataChange(
                            tableName = "t1",
                            rowKey = "r1",
                            columnName = "custom",
                            afterValue = "PLAINTEXT-UNKNOWN",
                            maskRuleKey = "custom-rule",
                        ),
                        FormDataChange(
                            tableName = "t1",
                            rowKey = "r1",
                            columnName = "meta",
                            afterValue = "PLAINTEXT-SENTINEL",
                            maskRuleKey = MASK_ALL_RULE_KEY,
                        ),
                        FormDataChange(tableName = "t1", rowKey = "r1", columnName = "public", afterValue = "PUBLIC-PLAIN"),
                    ),
                details =
                    listOf(
                        OpDetail(
                            fieldPath = "opinion_$tag",
                            changeType = "UPDATE",
                            valueType = "STRING",
                            afterValue = "PLAINTEXT-SENTINEL",
                            maskRuleKey = MASK_ALL_RULE_KEY,
                        ),
                        // 判定序 6 补臂：before 掩码 ∧ after 直通（null）→ 行级 masked=true
                        OpDetail(
                            fieldPath = "partial_$tag",
                            changeType = "UPDATE",
                            valueType = "STRING",
                            beforeValue = "PLAINTEXT-SENTINEL",
                            maskRuleKey = MASK_ALL_RULE_KEY,
                        ),
                    ),
            )

        val result = harness.record(entry, tag)
        val changes = dataChanges(result.opLogId)
        assertEquals(6, changes.size)

        // 原值不存在性：before/after 全值扫描不含任何敏感明文（原仓验收 6）
        val storedValues = changes.flatMap { listOfNotNull(it.beforeValue, it.afterValue) }
        listOf("13812345678", "13912345678", "zhang.san@example.com", "SECRET-ALL", "PLAINTEXT-UNKNOWN", "PLAINTEXT-SENTINEL")
            .forEach { plaintext -> assertFalse(storedValues.any { it.contains(plaintext) }) }
        // 掩码形态与 masked 位（判定序 6：行级 before ∨ after）
        assertTrue(storedValues.any { it == "138****5678" })
        assertTrue(storedValues.any { it == "139****5678" })
        assertTrue(storedValues.any { it == "z***@example.com" })
        assertEquals(3, storedValues.count { it == AuditMaskingPipeline.ALL_PLACEHOLDER })
        assertTrue("PUBLIC-PLAIN" in storedValues) // 无键 = 非敏感直存
        assertEquals(5, changes.count { it.masked })
        assertFalse(changes.first { it.columnName == "public" }.masked)
        // 明细行哨兵 → *** + masked；error_msg = 唯一无映射通道（自净原文照落）
        val opinionDetail = opDetails(result.opLogId).first { it.fieldPath == "opinion_$tag" }
        val partialDetail = opDetails(result.opLogId).first { it.fieldPath == "partial_$tag" }
        assertEquals(AuditMaskingPipeline.ALL_PLACEHOLDER, opinionDetail.afterValue)
        assertTrue(opinionDetail.masked)
        assertEquals(AuditMaskingPipeline.ALL_PLACEHOLDER, partialDetail.beforeValue)
        assertNull(partialDetail.afterValue)
        assertTrue(partialDetail.masked)
        assertEquals("sanitized-message（调用方自净通道）", opLogs("IT_$tag").single().errorMsg)
    }

    @Test
    fun `明细上限 - 2001 行 dataChanges 落 2000 加截断计数`() {
        val tag = "DETAIL-LIMIT"
        val over = (1..AuditRecorderImpl.DETAIL_LIMIT + 1).map { i -> changeOf("col_${tag}_$i", afterValue = "v$i") }
        // businessKey = null → dataChanges business_key 兜底空串（orEmpty 臂）
        val entry = richEntry(opType = "IT_$tag", businessKey = null, dataChanges = over)

        val result = harness.record(entry, tag)

        assertEquals(AuditRecorderImpl.DETAIL_LIMIT, result.changesWritten)
        assertEquals(1, result.changesTruncated)
        val stored = dataChanges(result.opLogId)
        assertEquals(AuditRecorderImpl.DETAIL_LIMIT, stored.size) // batch 50 分片路径随 2000 行全量覆盖
        assertTrue(stored.all { it.columnName.startsWith("col_${tag}_") })
        assertTrue(stored.all { it.businessKey.isEmpty() })
    }

    @Test
    fun `通用记录缝最小面 - logType 推导与 payload 明细行`() {
        harness.recordMinimal(
            AuditEntry(
                action = "WO_DISPATCH",
                businessKey = "WO-MIN-1",
                actor = "zhangsan",
                detail = buildJsonObject { put("pool", "P1") },
                traceId = "trace-min-1",
            ),
            "MIN-FACE",
        )
        harness.recordMinimal(AuditEntry(action = "FORM_DATA_UPDATE", actor = " "), "MIN-FACE-BLANK")

        val dispatched = opLogs("WO_DISPATCH").single()
        assertEquals(AuditLogType.DOCUMENT_OP.name, dispatched.logType)
        assertEquals("zhangsan", dispatched.actorKey)
        assertEquals("USER", dispatched.actorSource)
        assertEquals("trace-min-1", dispatched.traceId)
        assertEquals("WO-MIN-1", dispatched.businessKey)
        val payload = opDetails(dispatched.id).single()
        assertEquals("payload", payload.fieldPath)
        assertEquals("JSON", payload.valueType)
        assertTrue(payload.afterValue!!.contains("\"pool\":\"P1\""))
        assertFalse(payload.masked)

        // 空 actor → SYSTEM 兜底（actor_source 同步 SYSTEM）；detail null → 零明细行
        val blank = opLogs("FORM_DATA_UPDATE").single()
        assertEquals(AuditRecorderImpl.SYSTEM_ACTOR_KEY, blank.actorKey)
        assertEquals("SYSTEM", blank.actorSource)
        assertEquals(AuditRecorderImpl.SYSTEM_ACTOR_KEY, blank.actorName)
        assertTrue(opDetails(blank.id).isEmpty())
    }

    @Test
    fun `机器主体与 actor 快照 - sys 前缀落 SYSTEM 源且三元组留空`() {
        val tag = "SYS-ACTOR"
        harness.record(richEntry(opType = "IT_$tag", actor = ActorSnapshot(username = "sys:alarm", personId = "p-9", name = null)), tag)

        val row = opLogs("IT_$tag").single()
        assertEquals("sys:alarm", row.actorKey)
        assertEquals("SYSTEM", row.actorSource)
        assertEquals("sys:alarm", row.actorName) // name 缺失兜底 actorKey
        assertEquals("p-9", row.actorId)
        assertEquals("DEFAULT", row.tenantId)
        assertNull(row.ip) // 无请求上下文 → 三元组留空（异步路径同形）
        assertNull(row.sourceSystem)
        assertNull(row.userAgent)
    }

    @Test
    fun `请求环境三元组 - 请求上下文装配与 remoteAddr 兜底`() {
        try {
            val request =
                MockHttpServletRequest().apply {
                    addHeader("X-Forwarded-For", "10.0.0.9")
                    addHeader("X-Source-System", "hotline-gw")
                    addHeader("User-Agent", "kortex-it-ua")
                }
            RequestContextHolder.setRequestAttributes(ServletRequestAttributes(request))
            harness.record(richEntry(opType = "IT_REQ_CTX"), "REQ-CTX")

            RequestContextHolder.resetRequestAttributes()
            RequestContextHolder.setRequestAttributes(ServletRequestAttributes(MockHttpServletRequest())) // 无 XFF → remoteAddr 兜底
            harness.record(richEntry(opType = "IT_REQ_NO_XFF"), "REQ-NO-XFF")
        } finally {
            RequestContextHolder.resetRequestAttributes()
        }

        val ctxRow = opLogs("IT_REQ_CTX").single()
        assertEquals("10.0.0.9", ctxRow.ip)
        assertEquals("hotline-gw", ctxRow.sourceSystem)
        assertEquals("kortex-it-ua", ctxRow.userAgent)
        val noXffRow = opLogs("IT_REQ_NO_XFF").single()
        assertEquals("127.0.0.1", noXffRow.ip) // MockHttpServletRequest remoteAddr 缺省（?: 右臂）
        assertNull(noXffRow.sourceSystem)
        assertNull(noXffRow.userAgent)
    }

    @Test
    fun `值截断 - 超 4000 落库 take 4000 加尾标记`() {
        val tag = "TRUNCATE-VALUE"
        val longValue = "x".repeat(AuditRecorderImpl.VALUE_LIMIT + 100)
        val entry = richEntry(opType = "IT_$tag", dataChanges = listOf(changeOf("col_$tag", afterValue = longValue)))

        val result = harness.record(entry, tag)

        val stored = dataChanges(result.opLogId).single()
        val truncatedValue = requireNotNull(stored.afterValue)
        assertEquals(AuditRecorderImpl.VALUE_LIMIT + "…[truncated]".length, truncatedValue.length)
        assertTrue(truncatedValue.endsWith("…[truncated]"))
        assertFalse(stored.masked)
    }

    @Test
    fun `失败结果与表单上下文 - FAILURE 落库且快照齐全`() {
        val tag = "FAILURE-FACE"
        harness.record(
            richEntry(
                opType = "IT_$tag",
                result = OpResult.FAILURE,
                errorMessage = "boom".repeat(200), // 800 字符 → 500 截断（唯一无映射通道）
                traceId = "trace-fail",
                businessKey = "BK-FAIL",
            ),
            tag,
        )

        val row = opLogs("IT_$tag").single()
        assertEquals("FAILURE", row.opResult)
        assertEquals(AuditRecorderImpl.ERROR_MSG_LIMIT, row.errorMsg!!.length)
        assertEquals("trace-fail", row.traceId)
        assertEquals("BK-FAIL", row.businessKey)
        assertEquals("form-x", row.formKey)
        assertEquals(3, row.formVersion)
        assertEquals(row.createBy, row.updateBy) // 只追加：update_* 恒等 create_*
        assertEquals(row.createTime, row.updateTime)
    }

    // ---------- A3 查询面 ----------

    @Test
    fun `A3 查询面 - 参与视角只读本人且越权详情 40400、审计员全量`() {
        val tag = "A3-QUERY"
        val own =
            harness.record(
                richEntry(
                    opType = "IT_$tag",
                    actor = ActorSnapshot(username = "zhangsan", personId = "p-1", name = "张三"),
                    traceId = "trace-a3",
                    businessKey = "BK-A3",
                    details = listOf(OpDetail(fieldPath = "f", changeType = "UPDATE", valueType = "STRING", afterValue = "v")),
                    dataChanges = listOf(changeOf("c_a3", afterValue = "v")),
                ),
                tag,
            )
        val other =
            harness.record(
                richEntry(
                    opType = "IT_${tag}_OTHER",
                    actor = ActorSnapshot(username = "lisi", personId = "p-2", name = "李四"),
                    traceId = "trace-a3",
                    businessKey = "BK-A3-OTHER",
                ),
                "$tag-OTHER",
            )

        rolePort.auditor = false
        val participant =
            queryService.page(
                page = 1,
                size = 20,
                keyword = null,
                businessKey = null,
                actorId = null,
                logType = null,
                opType = null,
                traceId = "trace-a3",
                createdFrom = null,
                createdTo = null,
                actor = "zhangsan",
            )
        assertEquals(listOf(own.opLogId), participant.items.map { it.id })
        assertEquals(DataScope.PARTICIPANT, participant.dataScope)
        // 详情：本人可读（含明细/变更），他人同 40400（防枚举）
        val detail = queryService.detail(own.opLogId, "zhangsan")
        assertEquals(1, detail.details.size)
        assertEquals(1, detail.dataChanges.size)
        val notFound = assertThrows<KortexException> { queryService.detail(other.opLogId, "zhangsan") }
        assertEquals(40400, notFound.errorCode.code)
        val absent = assertThrows<KortexException> { queryService.detail(999_999L, "zhangsan") }
        assertEquals(40400, absent.errorCode.code)
        // trace：参与视角只回本人
        assertEquals(listOf(own.opLogId), queryService.trace("trace-a3", "zhangsan").map { it.id })
        // 控制器薄装配三读（覆盖生成接口实现面——不扩排除换绿）
        val controllerPage =
            controller
                .listOperationLogs(
                    "zhangsan",
                    1,
                    20,
                    null,
                    null,
                    null,
                    WireAuditLogType.FORM_DATA,
                    null,
                    "trace-a3",
                    null,
                    null,
                ).body!!
        assertEquals(listOf(own.opLogId), controllerPage.items.map { it.id })
        // logType 缺省分支（生成接口可选参数 null 透传）
        controller.listOperationLogs("zhangsan", 1, 20, null, null, null, null, null, "trace-a3", null, null)
        assertEquals(
            own.opLogId,
            controller
                .getOperationLog("zhangsan", own.opLogId)
                .body!!
                .log.id,
        )
        assertEquals(listOf(own.opLogId), controller.listTraceLogs("zhangsan", "trace-a3").body!!.map { it.id })
        assertTrue(queryService.trace("trace-none-9f3a", "zhangsan").isEmpty())

        rolePort.auditor = true
        val full = queryService.page(1, 20, null, null, null, null, null, "trace-a3", null, null, "zhangsan")
        assertEquals(setOf(own.opLogId, other.opLogId), full.items.map { it.id }.toSet())
        assertEquals(DataScope.AUDITOR_FULL, full.dataScope)
        // 审计员视角：详情/链路不按 actor 收敛（participant 分支的另一侧）
        assertEquals(own.opLogId, queryService.detail(own.opLogId, "auditor").log.id)
        assertEquals(setOf(own.opLogId, other.opLogId), queryService.trace("trace-a3", "auditor").map { it.id }.toSet())
    }

    @Test
    fun `A3 查询面 - 过滤族与分页钳制`() {
        val tag = "A3-FILTER"
        harness.record(richEntry(opType = "IT_$tag", traceId = "trace-f1", businessKey = "BK-F1"), tag)
        harness.record(richEntry(opType = "IT_${tag}_2", traceId = "trace-f2", businessKey = "BK-F2"), "$tag-2")
        rolePort.auditor = true

        val byBusiness = queryService.page(1, 20, null, "BK-F1", null, null, null, null, null, null, "auditor")
        assertEquals(1, byBusiness.items.size)
        val byActor = queryService.page(1, 20, null, null, "zhangsan", null, null, null, null, null, "auditor")
        // 命中锚（防空集恒真）：richEntry 缺省 actor = zhangsan（本用例 :470-471 两条均它记录）
        assertTrue(byActor.items.isNotEmpty(), "阳性对照：本用例审计行均由 zhangsan 记录")
        assertTrue(byActor.items.all { it.actorKey == "zhangsan" })
        val byLogType =
            queryService.page(
                1,
                20,
                null,
                null,
                null,
                WireAuditLogType.FORM_DATA.value,
                null,
                null,
                null,
                null,
                "auditor",
            )
        // 筛选面的真判别 = 返回集逐行满足谓词（只钉 isNotEmpty ⇒ 谓词写坏成任意值也过）；
        // 命中锚：richEntry 缺省 logType = FORM_DATA（本用例两条种子行），故非空可钉。
        assertTrue(byLogType.items.isNotEmpty(), "阳性对照：种子行 logType = FORM_DATA")
        assertTrue(
            byLogType.items.all { it.logType == WireAuditLogType.FORM_DATA },
            "logType 谓词须逐行成立，实际：${byLogType.items.map { it.logType }}",
        )
        val byOpType = queryService.page(1, 20, null, null, null, null, "IT_$tag", null, null, null, "auditor")
        assertEquals(1, byOpType.items.size)
        val byKeyword = queryService.page(1, 20, "BK-F2", null, null, null, null, null, null, null, "auditor")
        assertEquals(1, byKeyword.items.size)
        // 空结果：totalPages 收敛 0（不产生 1 页空表）
        val empty = queryService.page(1, 20, "NO-SUCH-KEY-9f3a", null, null, null, null, null, null, null, "auditor")
        assertEquals(0L, empty.total)
        assertEquals(0, empty.totalPages)
        // 时间窗过滤（全量覆盖 now-60s..now+60s）
        val now = Instant.fromEpochMilliseconds(System.currentTimeMillis())
        val byTime =
            queryService.page(
                1,
                20,
                null,
                null,
                null,
                null,
                null,
                null,
                Instant.fromEpochMilliseconds(now.toEpochMilliseconds() - 60_000),
                Instant.fromEpochMilliseconds(now.toEpochMilliseconds() + 60_000),
                "auditor",
            )
        // 命中锚 + 谓词面：窗口覆盖本用例刚落库的行，且返回集须逐行落在窗口内（端点与上面查询实参同式）
        val windowFrom = Instant.fromEpochMilliseconds(now.toEpochMilliseconds() - 60_000)
        val windowTo = Instant.fromEpochMilliseconds(now.toEpochMilliseconds() + 60_000)
        assertTrue(byTime.items.isNotEmpty(), "阳性对照：时间窗覆盖本用例刚写入的审计行")
        assertTrue(
            byTime.items.all { it.createdAt in windowFrom..windowTo },
            "时间窗谓词须逐行成立，实际：${byTime.items.map { it.createdAt }}",
        )
        // 分页钳制：size 0 → 1；page 0 → 1
        val clamped = queryService.page(0, 0, null, null, null, null, null, "trace-f1", null, null, "auditor")
        assertEquals(1, clamped.page)
        assertEquals(1, clamped.propertySize)
        assertEquals(1, clamped.totalPages)
    }

    // ---------- 装配与工具 ----------

    @SpringBootConfiguration(proxyBeanMethods = false)
    @EnableAutoConfiguration
    @EnableTransactionManagement
    @Import(
        AuditRecorderImpl::class,
        AuditMaskingPipeline::class,
        AuditQueryService::class,
        AuditController::class,
        OpLogRepository::class,
        OpDetailRepository::class,
        FormDataChangeRepository::class,
    )
    class Cfg {
        @Bean
        fun dataSource(): DataSource =
            PGSimpleDataSource().apply {
                setURL(pg.jdbcUrl)
                user = pg.username
                password = pg.password
            }

        @Bean
        fun txHarness(impl: AuditRecorderImpl): TxHarness = TxHarness(impl)

        @Bean
        fun auditRole(): TestAuditRole = TestAuditRole()

        @Bean
        fun schemaBoot(ds: DataSource): SchemaBoot = SchemaBoot(ds).apply { boot() }
    }

    /** 可切换审计员视角（数据视角双档断言锚） */
    class TestAuditRole : AuditRolePort {
        var auditor: Boolean = false

        override fun isAuditor(): Boolean = auditor
    }

    /** 建表 = V3（平台三表，kx_form_data_change 在内）+ V8（审计双表 + REVOKE/GRANT）迁移真身——零双源 */
    class SchemaBoot(
        private val ds: DataSource,
    ) {
        fun boot() {
            listOf("V3__platform_core.sql", "V8__audit.sql").forEach { name ->
                val sql =
                    SchemaBoot::class.java.classLoader
                        .getResource(name)!!
                        .readText()
                ds.connection.use { conn -> conn.createStatement().use { it.execute(sql) } }
            }
        }
    }

    /** 业务写事务壳（MANDATORY 供给方；业务写代理 = kx_outbox_event 行）。方法须 open——
     * 类无 @Component 注解不经 kotlin-spring all-open 展开，final 方法 CGLIB 不可拦截（事务失效实证） */
    open class TxHarness(
        private val impl: AuditRecorderImpl,
    ) {
        @Transactional(rollbackFor = [Exception::class])
        open fun record(
            entry: AuditRecordEntry,
            tag: String,
        ): AuditRecordResult {
            writeBusinessRow(tag)
            return impl.record(entry)
        }

        @Transactional(rollbackFor = [Exception::class])
        open fun recordThenThrow(
            entry: AuditRecordEntry,
            tag: String,
        ) {
            writeBusinessRow(tag)
            impl.record(entry)
            error("biz-fail-$tag")
        }

        @Transactional(rollbackFor = [Exception::class])
        open fun recordMinimal(
            entry: AuditEntry,
            tag: String,
        ) {
            writeBusinessRow(tag)
            impl.record(entry)
        }

        private fun writeBusinessRow(tag: String) {
            OutboxEventTable.insert {
                it[eventId] = "evt-$tag"
                it[eventType] = "IT_BIZ_WRITE"
                it[occurredAt] = OffsetDateTime.now(ZoneOffset.UTC)
                it[payload] = JsonPrimitive(tag)
                it[createTime] = OffsetDateTime.now(ZoneOffset.UTC)
            }
        }
    }

    /** 测试体直用 Exposed 读的事务包装（服务面自带 @Transactional——测试面直读需自开；runtime IT 同款） */
    private fun <T> inTx(block: () -> T): T = transaction { block() }

    private fun opLogs(opType: String): List<OpLogRow> =
        inTx { OpLogTable.selectAll().where { OpLogTable.opType eq opType }.map(OpLogRow::of) }

    private fun opDetails(logId: Long): List<OpDetailRow> =
        inTx {
            OpDetailTable.selectAll().where { OpDetailTable.opLogId eq logId }.map(OpDetailRow::of)
        }

    private fun dataChanges(logId: Long): List<FormDataChangeRow> =
        inTx {
            FormDataChangeTable
                .selectAll()
                .where {
                    FormDataChangeTable.opLogId eq
                        logId
                }.map(FormDataChangeRow::of)
        }

    private fun outboxCount(tag: String): Long =
        inTx { OutboxEventTable.selectAll().where { OutboxEventTable.eventId eq "evt-$tag" }.count() }

    private fun richEntry(
        opType: String,
        actor: ActorSnapshot = ActorSnapshot(username = "zhangsan", personId = "p-1", name = "张三"),
        result: OpResult = OpResult.SUCCESS,
        errorMessage: String? = null,
        traceId: String? = null,
        businessKey: String? = "BK-$opType",
        details: List<OpDetail> = emptyList(),
        dataChanges: List<FormDataChange> = emptyList(),
    ): AuditRecordEntry =
        AuditRecordEntry(
            logType = AuditLogType.FORM_DATA,
            opType = opType,
            actor = actor,
            scope = AuditScope(businessKey = businessKey, formKey = "form-x", formVersion = 3),
            result = result,
            errorMessage = errorMessage,
            traceId = traceId,
            details = details,
            dataChanges = dataChanges,
        )

    private fun changeOf(
        columnName: String,
        beforeValue: String? = null,
        afterValue: String? = null,
    ): FormDataChange =
        FormDataChange(
            tableName = "wo_it_record",
            rowKey = "BK",
            columnName = columnName,
            beforeValue = beforeValue,
            afterValue = afterValue,
        )
}
