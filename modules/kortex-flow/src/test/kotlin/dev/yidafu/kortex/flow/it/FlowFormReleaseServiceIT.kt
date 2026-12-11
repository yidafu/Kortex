package dev.yidafu.kortex.flow.it

import dev.yidafu.kortex.common.api.ErrorCode
import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.common.api.audit.AuditEntry
import dev.yidafu.kortex.common.api.audit.AuditRecorder
import dev.yidafu.kortex.common.crypto.CryptoBox
import dev.yidafu.kortex.design.api.FormReleaseArtifact
import dev.yidafu.kortex.design.api.FormReleasePort
import dev.yidafu.kortex.design.api.WORK_ORDER_DISPATCH_NODE_KEY
import dev.yidafu.kortex.dispatch.api.CompiledRuleRef
import dev.yidafu.kortex.dispatch.api.DispatchDslSpec
import dev.yidafu.kortex.dispatch.api.DispatchDslStep
import dev.yidafu.kortex.dispatch.api.DispatchRuleCompilePort
import dev.yidafu.kortex.dispatch.api.NodeDispatchSpec
import dev.yidafu.kortex.flow.api.FlowFormDirectoryPort
import dev.yidafu.kortex.flow.api.FormDirectoryRef
import dev.yidafu.kortex.flow.api.NodeRuleRef
import dev.yidafu.kortex.flow.api.ReleaseResultValue
import dev.yidafu.kortex.flow.compiler.BpmnCompiler
import dev.yidafu.kortex.flow.core.definition.FlowDefinitionService
import dev.yidafu.kortex.flow.core.definition.FlowFormReleaseService
import dev.yidafu.kortex.flow.core.definition.ProcessDraftService
import dev.yidafu.kortex.flow.core.definition.PublishBindingValidator
import dev.yidafu.kortex.flow.domain.repository.FlowFormReleaseRepository
import dev.yidafu.kortex.flow.domain.repository.FlowFormReleaseRow
import dev.yidafu.kortex.flow.domain.repository.ProcessDefinitionRepository
import dev.yidafu.kortex.flow.domain.table.FlowFormReleaseTable
import dev.yidafu.kortex.flow.domain.table.NodeBindingTable
import dev.yidafu.kortex.flow.domain.table.ProcessDefTable
import dev.yidafu.kortex.flow.domain.table.ProcessVersionTable
import dev.yidafu.kortex.message.api.KEvent
import dev.yidafu.kortex.message.api.OutboxPublisher
import java.time.OffsetDateTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.datetime.Instant
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource

/*
 * 联合发布编排 IT（R15-4 验收门禁——单事务原子性〔失败零行〕/ 幂等回放 / 草稿置发布基线 /
 * 无脏稿复用 process_version / 台账只增 / validateForRelease 编译臂；真 PG + V9 迁移真身，
 * FormReleasePort/DispatchRuleCompilePort 契约 fake（design/dispatch 真身归各自模块自测 + app 装配
 * IT/E2E 承载——模块边界同 FlowFormNodeIT 口径））。
 */

private const val IT_FORM = "ff_release_it"
private const val IT_PROC = "proc-release-it"
private const val WORK_ORDER_HASH_PART =
    """"woDispatchRef":{"ruleKey":"ff-wo:form-test","ruleVersion":1,"multiPersonStrategy":"RR","fallbackChain":["SUPERIOR","REGION"]},"""
private val IT_NOW: OffsetDateTime = OffsetDateTime.parse("2026-11-15T00:00:00Z")

/** 表单发布端口契约 fake（产物可注入 + 失败开关——MANDATORY 契约面） */
private class FakeFormReleasePort : FormReleasePort {
    var artifact: FormReleaseArtifact? = null
    var failure: KortexException? = null

    /** 绑定声明注入（null = 未绑流程 / 端口无声明——validate 臂回落台账锚） */
    var boundDefKey: String? = null
    val calls = mutableListOf<String>()

    override fun boundProcessDefKey(formKey: String): String? = boundDefKey

    override fun publishForRelease(
        formKey: String,
        actor: String,
        now: OffsetDateTime,
    ): FormReleaseArtifact {
        calls += formKey
        failure?.let { throw it }
        return checkNotNull(artifact, { "测试产物未注入" })
    }
}

/** 分派编译端口契约 fake（refs/失败开关——MANDATORY 同事务语义面） */
private class FakeDispatchCompile : DispatchRuleCompilePort {
    var refs: List<CompiledRuleRef> = emptyList()
    var failure: KortexException? = null
    val specCalls = mutableListOf<List<NodeDispatchSpec>>()
    val workOrderCalls = mutableListOf<DispatchDslSpec>()
    var workOrderRef: CompiledRuleRef? = null
    var workOrderFailure: KortexException? = null

    override fun compileForRelease(
        formKey: String,
        nodeSpecs: List<NodeDispatchSpec>,
    ): List<CompiledRuleRef> {
        specCalls += nodeSpecs
        failure?.let { throw it }
        return refs
    }

    override fun compileWorkOrderForRelease(
        formKey: String,
        spec: DispatchDslSpec,
    ): CompiledRuleRef? {
        assertEquals(IT_FORM, formKey)
        workOrderCalls += spec
        workOrderFailure?.let { throw it }
        return workOrderRef
    }
}

/** outbox/audit 收集 fake（同事务入箱断言供源） */
private class ItOutbox : OutboxPublisher {
    val events = mutableListOf<KEvent>()

    override fun publish(event: KEvent) {
        events += event
    }
}

private class ItAudit : AuditRecorder {
    val entries = mutableListOf<AuditEntry>()

    override fun record(entry: AuditEntry) {
        entries += entry
    }
}

/**
 * 目录端口桩（V2 跨域族真值供给——START formBinding 引用 IT 表单：在场/已发布/basic 块在目录；
 * 真身归 design 侧 FlowFormDirectoryBridge，app 装配 IT/E2E 承载）
 */
private val STUB_DIRECTORY =
    object : FlowFormDirectoryPort {
        override fun resolve(formKey: String): FormDirectoryRef? =
            FormDirectoryRef(
                formKey = formKey,
                publishedVersion = 1,
                disabled = false,
                blocks = listOf("basic"),
                tableVersions = mapOf("wo_release_it" to 3),
            )

        override fun blocksOf(
            formKey: String,
            version: Int,
        ): List<String>? = listOf("basic")
    }

class FlowFormReleaseServiceIT {
    private val releaseRepo = FlowFormReleaseRepository()

    @AfterEach
    fun cleanup() {
        transaction {
            FlowFormReleaseTable.deleteWhere { formKey eq IT_FORM }
            NodeBindingTable.deleteWhere { formKey eq IT_FORM }
            ProcessVersionTable.deleteWhere { processDefKey eq IT_PROC }
        }
    }

    private val defRepo = ProcessDefinitionRepository()
    private val formPort = FakeFormReleasePort()
    private val dispatchPort = FakeDispatchCompile()
    private val outbox = ItOutbox()
    private val audit = ItAudit()

    private val draftService =
        ProcessDraftService(defRepo, BpmnCompiler, ExposedTx)

    private val definitionService =
        FlowDefinitionService(
            defRepo,
            BpmnCompiler,
            STUB_DIRECTORY,
            PublishBindingValidator(STUB_DIRECTORY),
            { Instant.fromEpochMilliseconds(IT_NOW.toInstant().toEpochMilli()) },
            ExposedTx,
        )

    private val service =
        FlowFormReleaseService(releaseRepo, defRepo, draftService, definitionService, formPort, dispatchPort, outbox, audit, ExposedTx)

    /** 发布基座：流程定义行 + 草稿（task_a/task_b） + 表单产物注入 */
    private fun base(formVersion: Int = 1): FormReleaseArtifact {
        FlowPgInfra.db()
        truncateFlowTables()
        transaction { insertDefRow(IT_PROC) }
        draftService.saveDraft(IT_PROC, bpmnOf(IT_PROC), 0, "it")
        return FormReleaseArtifact(
            processDefKey = IT_PROC,
            formVersion = formVersion,
            reused = false,
            tableVersions = mapOf("wo_release_it" to 3),
            tableGroup =
                buildJsonArrayOf(
                    buildJsonObject {
                        put("tableName", "wo_release_it")
                        put("role", "MAIN")
                        put("sortNo", 0)
                        put("structureVersion", 3)
                    },
                ),
            blocks =
                buildJsonArrayOf(
                    buildJsonObject {
                        put("blockKey", "basic")
                        put("title", "基本信息")
                        put("sortNo", 0)
                    },
                ),
            warnings = listOf("块未被任何节点绑定（仅发起/历史视图可见）：detail"),
        )
    }

    private fun buildJsonArrayOf(vararg elements: JsonElement): JsonArray = JsonArray(elements.toList())

    @Test
    fun `联合发布主链——三步落库 + 台账 manifest + 节点绑定行 + outbox 审计同事务`() {
        formPort.artifact = base()
        dispatchPort.refs =
            listOf(CompiledRuleRef("task_a", "ff:" + "a".repeat(32), 1, "RR", listOf("REGION")))

        val result = service.release(IT_FORM, "idem-main", "it-actor")

        assertEquals(1, result.releaseVersion)
        assertTrue(result.firstPublish)
        assertEquals(1, result.formVersion)
        assertEquals(1, result.processVersion, "草稿首发 = 流程版本 +1")
        assertEquals(64, result.manifestHash.length)
        assertTrue(result.warnings.contains("块未被任何节点绑定（仅发起/历史视图可见）：detail"))

        // 台账行（INSERT-only manifest 五段 + 指针三件）
        transaction {
            val row = releaseRepo.findByVersion(IT_FORM, 1)!!
            assertEquals(IT_PROC, row.processDefKey)
            assertEquals("idem-main", row.idempotencyKey)
            assertEquals(mapOf("wo_release_it" to 3), row.tableVersions)
            assertTrue(row.tableGroup.toString().contains("wo_release_it"), "tableGroup=${row.tableGroup}")
            assertTrue(row.blocks.toString().contains("basic"), "blocks=${row.blocks}")
            assertTrue(row.nodeBindings.toString().contains("task_a"), "nodeBindings=${row.nodeBindings}")
            assertTrue(row.dispatchRefs.toString().contains("ff:"))
            // 节点绑定行（UK upsert 落位——task_a 绑 basic×EDIT；task_b 无绑定零行）
            val bindingRows = NodeBindingTable.selectAll().where { NodeBindingTable.formKey eq IT_FORM }
            assertEquals(1L, bindingRows.count(), "task_a 绑定行")
        }
        assertEquals(listOf("flowform.released"), outbox.events.map { it.eventType })
        assertEquals(listOf("FLOW_FORM_RELEASED"), audit.entries.map { it.action })
    }

    @Test
    fun `工单规则单独入版并纳入 manifest 清除后保持旧发布不变`() {
        val artifact = base()
        val spec = DispatchDslSpec(WORK_ORDER_DISPATCH_NODE_KEY, listOf(DispatchDslStep("PERSON")))
        val ref = NodeRuleRef("ff-wo:form-test", 1, "RR", listOf("SUPERIOR", "REGION"))
        formPort.artifact = artifact.copy(woDispatchSpec = spec)
        dispatchPort.workOrderRef = CompiledRuleRef(spec.nodeKey, ref.ruleKey, ref.ruleVersion, ref.multiPersonStrategy, ref.fallbackChain)

        val result = service.release(IT_FORM, "idem-wo-first", "it-actor")
        val detail = assertNotNull(service.releaseDetail(IT_FORM, result.releaseVersion))
        assertEquals(ref, detail.woDispatchRef)
        assertEquals("[]", detail.dispatchRefs.toString())
        assertEquals(expectedHash(result, artifact, includeWorkOrderRef = true), result.manifestHash)
        assertEquals(listOf(spec), dispatchPort.workOrderCalls)

        formPort.artifact = artifact.copy(reused = true)
        val cleared = service.release(IT_FORM, "idem-wo-cleared", "it-actor")
        assertNull(assertNotNull(service.releaseDetail(IT_FORM, cleared.releaseVersion)).woDispatchRef)
        assertEquals(expectedHash(cleared, artifact, includeWorkOrderRef = false), cleared.manifestHash)
        assertEquals(ref, service.releaseDetail(IT_FORM, result.releaseVersion)?.woDispatchRef)
        assertEquals(listOf(spec), dispatchPort.workOrderCalls)
    }

    private fun expectedHash(
        result: ReleaseResultValue,
        artifact: FormReleaseArtifact,
        includeWorkOrderRef: Boolean,
    ): String {
        val json =
            """{"formKey":"$IT_FORM","processDefKey":"$IT_PROC","releaseVersion":${result.releaseVersion},""" +
                """"formVersion":${result.formVersion},"processVersion":${result.processVersion},""" +
                """"tableVersions":{"wo_release_it":3},"tableGroup":${artifact.tableGroup},"blocks":${artifact.blocks},""" +
                """"nodeBindings":[{"nodeKey":"task_a","formVersion":1,"blocks":[{"blockKey":"basic","mode":"EDIT"}]}],""" +
                """"dispatchRefs":[],""" +
                (if (includeWorkOrderRef) WORK_ORDER_HASH_PART else "") +
                """"irHash":"${result.irHash}"}"""
        return CryptoBox.sha256Hex(json.toByteArray())
    }

    @Test
    fun `幂等回放——同键同结果零新版本 + 无键重发 40981 + release 只增`() {
        formPort.artifact = base()
        val first = service.release(IT_FORM, "idem-replay", "it-actor")
        // 同键回放（业务动作不重入——formPort.calls 不增长）
        val replay = service.release(IT_FORM, "idem-replay", "it-actor")
        assertEquals(first.releaseVersion, replay.releaseVersion)
        assertEquals(first.manifestHash, replay.manifestHash)
        assertEquals(1, formPort.calls.size, "回放零重入")
        // 无键重发 = 40981（已有发布基线）
        val dup = assertFailsWith<KortexException> { service.release(IT_FORM, null, "it-actor") }
        assertEquals(40981, dup.errorCode.code)
        // 携新键 = release 只增（组合快照新指针）
        val second = service.release(IT_FORM, "idem-replay-2", "it-actor")
        assertEquals(2, second.releaseVersion)
        assertTrue(!second.firstPublish)
        // 二版回放（replay 投影 firstPublish false 臂——台账行 release_version ≥ 2 还原）
        val replaySecond = service.release(IT_FORM, "idem-replay-2", "it-actor")
        assertEquals(2, replaySecond.releaseVersion)
        assertFalse(replaySecond.firstPublish)
    }

    @ParameterizedTest
    @ValueSource(booleans = [false, true])
    fun `原子性——节点或工单分派编译失败零落行`(workOrder: Boolean) {
        val artifact = base()
        val failure =
            KortexException(
                ErrorCode(42253, "DISPATCH_RULE_CONDITION_INVALID"),
                "无分派配置",
            )
        if (workOrder) {
            formPort.artifact = artifact.copy(woDispatchSpec = DispatchDslSpec(WORK_ORDER_DISPATCH_NODE_KEY))
            dispatchPort.workOrderFailure = failure
        } else {
            formPort.artifact = artifact
            dispatchPort.failure = failure
        }
        val ex = assertFailsWith<KortexException> { service.release(IT_FORM, "idem-atomic", "it-actor") }
        assertEquals(42253, ex.errorCode.code)
        transaction {
            assertEquals(null, releaseRepo.latestReleaseVersion(IT_FORM), "台账零落行")
            // Exposed `Query.count()` 返回 Long，钉值一律 Long 字面量（Int 字面量与 Long 的装箱比较不可靠）
            assertEquals(0L, NodeBindingTable.selectAll().where { NodeBindingTable.formKey eq IT_FORM }.count(), "绑定行零落库")
            assertEquals(0L, ProcessVersionTable.selectAll().where { ProcessVersionTable.processDefKey eq IT_PROC }.count(), "流程版本零落行")
        }
        assertTrue(outbox.events.isEmpty())
    }

    @Test
    fun `草稿置发布基线——首轮消费草稿、次轮无脏稿复用 process_version`() {
        formPort.artifact = base()
        val first = service.release(IT_FORM, "idem-baseline-1", "it-actor")
        assertTrue(first.irHash.isNotBlank())
        // 草稿已置基线：draft_xml 清空（draft_version_no 计数器保留）
        transaction {
            val def = defRepo.findDef(IT_PROC)!!
            assertEquals(null, def.draftXml)
            assertEquals(1L, def.draftVersionNo)
        }
        // 次轮：无草稿（draftXmlOf 回落已发布）→ 复用 process_version、form 侧复用
        formPort.artifact =
            formPort.artifact!!.copy(formVersion = 1, reused = true)
        val second = service.release(IT_FORM, "idem-baseline-2", "it-actor")
        assertEquals(2, second.releaseVersion)
        assertEquals(1, second.processVersion, "无脏稿复用流程版本")
        assertEquals(1, second.formVersion)
        // 空串草稿列 = isNullOrBlank 判非脏（与 null 同侧诚实复用）
        rawUpdate("UPDATE kx_process_def SET draft_xml = '' WHERE process_def_key = 'proc-release-it'")
        val third = service.release(IT_FORM, "idem-baseline-3", "it-actor")
        assertEquals(3, third.releaseVersion)
        assertEquals(1, third.processVersion, "空串草稿同侧复用流程版本")
        assertEquals(first.irHash, second.irHash)
        assertEquals(first.irHash, third.irHash)
    }

    @Test
    fun `发布基座缺失与未绑流程——40412 双臂 + 端口缺位 50101 + 表单校验 42271 透传`() {
        // 未绑流程（artifact.processDefKey = null）→ 40412
        FlowPgInfra.db()
        truncateFlowTables()
        transaction { insertDefRow(IT_PROC) }
        formPort.artifact =
            FormReleaseArtifact(null, 1, false, emptyMap(), JsonObject(emptyMap()), JsonObject(emptyMap()), emptyList())
        val unbound = assertFailsWith<KortexException> { service.release(IT_FORM, "idem-unbound", "it-actor") }
        assertEquals(40412, unbound.errorCode.code)

        // 发布基座缺失（绑定但无草稿无已发布版本）→ 40412
        formPort.artifact =
            FormReleaseArtifact(IT_PROC, 1, false, emptyMap(), JsonObject(emptyMap()), JsonObject(emptyMap()), emptyList())
        val noBase = assertFailsWith<KortexException> { service.release(IT_FORM, "idem-nobase", "it-actor") }
        assertEquals(40412, noBase.errorCode.code)

        // 端口缺位 50101（独立 flow 运行面诚实可辨）
        val bare =
            FlowFormReleaseService(releaseRepo, defRepo, draftService, definitionService, null, dispatchPort, outbox, audit, ExposedTx)
        val bareForm = assertFailsWith<KortexException> { bare.release(IT_FORM, null, "it") }
        assertEquals(50101, bareForm.errorCode.code)
        // 端口缺位下的校验臂：声明锚缺位 → 回落台账锚 → 皆空 = 空集（缺位不等于炸）
        assertTrue(bare.validateForRelease(IT_FORM).isEmpty())
        val bareDispatch =
            FlowFormReleaseService(releaseRepo, defRepo, draftService, definitionService, formPort, null, outbox, audit, ExposedTx)
        assertEquals(50101, assertFailsWith<KortexException> { bareDispatch.release(IT_FORM, null, "it") }.errorCode.code)

        // 表单校验失败 42271 透传（fake port 抛 = 设计侧 FormReleasePortAdapter 真身同码）
        formPort.failure =
            KortexException(
                ErrorCode(42271, "PROC_PUBLISH_VALIDATION_FAILED"),
                "校验未通过",
            )
        formPort.artifact = base()
        val formFail = assertFailsWith<KortexException> { service.release(IT_FORM, "idem-formfail", "it-actor") }
        assertEquals(42271, formFail.errorCode.code)
        formPort.failure = null
    }

    @Test
    fun `validateForRelease——草稿编译臂投影与无台账空集降级`() {
        FlowPgInfra.db()
        truncateFlowTables()
        // 无台账 + 无绑定声明 = 空集（两锚皆缺位——flow 臂诚实降级）
        assertTrue(service.validateForRelease(IT_FORM).isEmpty())
        transaction { insertDefRow(IT_PROC) }
        draftService.saveDraft(IT_PROC, bpmnOf(IT_PROC), 0, "it")
        // 台账落一行（latest 行供 processDefKey）→ 编译通过 = 零 issue
        formPort.artifact = base()
        service.release(IT_FORM, "idem-validate", "it-actor")
        // 草稿已置基线 → 读回落已发布版本编译 → 零 issue
        assertTrue(service.validateForRelease(IT_FORM).isEmpty())
    }

    @Test
    fun `validateForRelease——首发无台账按绑定声明锚做编译校验`() {
        FlowPgInfra.db()
        truncateFlowTables()
        transaction { insertDefRow(IT_PROC) }
        // 草稿流程键与声明键不一致：V1_PROCESS_KEY 保存档放行、发布档 ERROR
        draftService.saveDraft(IT_PROC, bpmnOf("proc-some-other-key"), 0, "it")
        assertTrue(transaction { releaseRepo.latestProcessDefKey(IT_FORM) } == null, "首发前台账零行")

        // 声明缺位 → 回落台账锚 → 仍空集（存量形态零回归）
        assertTrue(service.validateForRelease(IT_FORM).isEmpty())

        // 绑定声明在场（publishConfig.approvalKey 投影）→ 无台账也走编译臂：首发即见编译错误
        formPort.boundDefKey = IT_PROC
        val issues = service.validateForRelease(IT_FORM)
        assertEquals(listOf("V1_PROCESS_KEY"), issues.map { it.checkId }, "首发校验锚 = 表单绑定声明：$issues")
        assertEquals("ERROR", issues.single().severity)
        formPort.boundDefKey = null
    }

    @Test
    fun `台账读面——listReleases 分页投影 + releaseDetail 明细与查无 + dispatchRefs 双形态`() {
        formPort.artifact = base()
        dispatchPort.refs =
            listOf(
                CompiledRuleRef("task_a", "ff:" + "a".repeat(32), 1, "RR", listOf("REGION")),
                CompiledRuleRef("task_b", "ff:" + "b".repeat(32), 2, null, emptyList()),
            )
        service.release(IT_FORM, "idem-read", "it-actor")

        // 读端口 = 调用方事务语义（MANDATORY 同形——design 清单服务在其读事务内调用）
        val (rows, total) = transaction { service.listReleases(IT_FORM, 1, 10) }
        assertEquals(1L, total)
        val summary = rows.single()
        assertEquals(1, summary.releaseVersion)
        assertEquals(1, summary.formVersion)
        assertEquals(1, summary.processVersion)
        assertEquals("it-actor", summary.publishedBy)
        assertNotNull(summary.publishedAt)
        // 越页 = 空 items
        assertEquals(0, transaction { service.listReleases(IT_FORM, 2, 10).first.size })

        // detail 全字段投影（toDetail——manifest 五段 + 指针三件 + 审计尾参）
        val detail = transaction { service.releaseDetail(IT_FORM, 1) }!!
        assertEquals(IT_PROC, detail.processDefKey)
        assertEquals(1, detail.releaseVersion)
        assertEquals(1, detail.formVersion)
        assertEquals(1, detail.processVersion)
        assertTrue(detail.tableVersions.contains("wo_release_it"))
        assertTrue(detail.tableGroup.toString().contains("wo_release_it"))
        assertTrue(detail.blocks.toString().contains("basic"))
        assertTrue(detail.nodeBindings.toString().contains("task_a"))
        assertEquals("it-actor", detail.publishedBy)
        assertNotNull(detail.publishedAt)
        // dispatchRefs manifest 双形态：multiPersonStrategy/fallbackChain 在场 + 双缺省
        assertTrue(detail.dispatchRefs.toString().contains("multiPersonStrategy"), detail.dispatchRefs.toString())
        assertTrue(detail.dispatchRefs.toString().contains("fallbackChain"), detail.dispatchRefs.toString())
        // 查无版本 = null
        assertEquals(null, transaction { service.releaseDetail(IT_FORM, 99) })
    }

    @Test
    fun `分派扩展草稿——release 读 kortex dispatch 扩展编译入版`() {
        FlowPgInfra.db()
        truncateFlowTables()
        formPort.artifact = base()
        // base 已存普通草稿——覆写为分派扩展变体（CAS 期望值 = 当前 draft_version_no）
        draftService.saveDraft(IT_PROC, bpmnOfWithDispatch(IT_PROC), draftService.draftVersionNo(IT_PROC)!!, "it")
        dispatchPort.refs = listOf(CompiledRuleRef("task_a", "ff:" + "a".repeat(32), 1, "RR", listOf("REGION")))

        val result = service.release(IT_FORM, "idem-dispatch-ext", "it-actor")

        assertEquals(1, result.releaseVersion)
        // 草稿 kortex:dispatch 扩展随读面进编译端口（specJson 原文透传）
        val specs = dispatchPort.specCalls.single()
        assertEquals(1, specs.size)
        assertEquals("task_a", specs.single().nodeKey)
        assertTrue(specs.single().specJson.contains("PERSON"), specs.single().specJson)
    }

    @Test
    fun `validateForRelease——台账在而流程基座缺位空集臂 + 缺省事务执行器读面`() {
        FlowPgInfra.db()
        truncateFlowTables()
        transaction { insertDefRow(IT_PROC) }
        // 台账行直插（latest 行供 processDefKey）——def 无草稿无已发布版本 → draftXmlOf null → 空集臂
        transaction {
            releaseRepo.insertRelease(
                FlowFormReleaseRow(
                    releaseId = "rid-validate-arm",
                    formKey = IT_FORM,
                    processDefKey = IT_PROC,
                    releaseVersion = 1,
                    formVersion = 1,
                    processVersion = 1,
                    tableVersions = emptyMap(),
                    tableGroup = JsonObject(emptyMap()),
                    blocks = JsonObject(emptyMap()),
                    nodeBindings = JsonObject(emptyMap()),
                    dispatchRefs = JsonObject(emptyMap()),
                    irHash = "",
                    manifestHash = "",
                    idempotencyKey = null,
                    publishedBy = "it",
                    publishedAt = IT_NOW,
                ),
            )
        }
        assertTrue(service.validateForRelease(IT_FORM).isEmpty())
        // 缺省事务执行器（tx 形参缺省对象 = 调用方事务内直跑语义——调用方事务内读面直通）
        val bare = FlowFormReleaseService(releaseRepo, defRepo, draftService, definitionService, formPort, dispatchPort, outbox, audit)
        transaction {
            assertEquals(1L, bare.listReleases(IT_FORM, 1, 10).second)
            // 缺省 tx 对象 inTransaction 直跑语义（调用方事务内验证读面直通）
            assertTrue(bare.validateForRelease(IT_FORM).isEmpty())
        }
    }
}

/** 测试侧插行（kx_process_def 最小列集——草稿两列随 V9 缺省填充；ProcessDraftIT 同形） */
private fun insertDefRow(defKey: String) {
    ProcessDefTable.insert {
        it[processDefKey] = defKey
        it[ProcessDefTable.name] = defKey
        it[createBy] = "it"
        it[createTime] = IT_NOW
        it[updateBy] = "it"
        it[updateTime] = IT_NOW
    }
}

/** IT 侧 BPMN 草稿（V1/DI 齐备形态——FlowPublishIT bpmnOf 同构；userTask 双节点 + assignee） */
private fun bpmnOf(defKey: String): String =
    """<?xml version="1.0" encoding="UTF-8"?>
<bpmn:definitions xmlns:bpmn="http://www.omg.org/spec/BPMN/20100524/MODEL"
                  xmlns:bpmndi="http://www.omg.org/spec/BPMN/20100524/DI"
                  xmlns:dc="http://www.omg.org/spec/DD/20100524/DC"
                  xmlns:di="http://www.omg.org/spec/DD/20100524/DI"
                  xmlns:kortex="http://kortex.dev/bpmn"
                  xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
                  id="Defs_rel_it" targetNamespace="http://kortex.dev/bpmn">
  <bpmn:process id="$defKey" isExecutable="true">
    <bpmn:startEvent id="start">
      <bpmn:extensionElements><kortex:formBinding formKey="ff_release_it" versionPolicy="FOLLOW_LATEST" blocks="basic"/></bpmn:extensionElements>
      <bpmn:outgoing>f1</bpmn:outgoing>
    </bpmn:startEvent>
    <bpmn:userTask id="task_a" name="审批A">
      <bpmn:extensionElements>
        <kortex:formBinding formKey="ff_release_it" versionPolicy="FOLLOW_LATEST" blocks="basic" editableBlocks="basic"/>
        <kortex:assignee fixedUsers="alice"/>
      </bpmn:extensionElements>
      <bpmn:incoming>f1</bpmn:incoming><bpmn:outgoing>f2</bpmn:outgoing>
    </bpmn:userTask>
    <bpmn:userTask id="task_b" name="审批B">
      <bpmn:extensionElements><kortex:assignee fixedUsers="bob"/></bpmn:extensionElements>
      <bpmn:incoming>f2</bpmn:incoming><bpmn:outgoing>f3</bpmn:outgoing>
    </bpmn:userTask>
    <bpmn:endEvent id="end"><bpmn:incoming>f3</bpmn:incoming></bpmn:endEvent>
    <bpmn:sequenceFlow id="f1" sourceRef="start" targetRef="task_a"/>
    <bpmn:sequenceFlow id="f2" sourceRef="task_a" targetRef="task_b"/>
    <bpmn:sequenceFlow id="f3" sourceRef="task_b" targetRef="end"/>
  </bpmn:process>
  <bpmndi:BPMNDiagram id="D1"><bpmndi:BPMNPlane id="P1" bpmnElement="$defKey">
    <bpmndi:BPMNShape id="S_start" bpmnElement="start"><dc:Bounds x="0" y="0" width="36" height="36"/></bpmndi:BPMNShape>
    <bpmndi:BPMNShape id="S_a" bpmnElement="task_a"><dc:Bounds x="100" y="0" width="100" height="80"/></bpmndi:BPMNShape>
    <bpmndi:BPMNShape id="S_b" bpmnElement="task_b"><dc:Bounds x="240" y="0" width="100" height="80"/></bpmndi:BPMNShape>
    <bpmndi:BPMNShape id="S_end" bpmnElement="end"><dc:Bounds x="380" y="0" width="36" height="36"/></bpmndi:BPMNShape>
    <bpmndi:BPMNEdge id="E1" bpmnElement="f1"><di:waypoint x="36" y="18"/><di:waypoint x="100" y="18"/></bpmndi:BPMNEdge>
    <bpmndi:BPMNEdge id="E2" bpmnElement="f2"><di:waypoint x="200" y="40"/><di:waypoint x="240" y="40"/></bpmndi:BPMNEdge>
    <bpmndi:BPMNEdge id="E3" bpmnElement="f3"><di:waypoint x="340" y="40"/><di:waypoint x="380" y="18"/></bpmndi:BPMNEdge>
  </bpmndi:BPMNPlane></bpmndi:BPMNDiagram>
</bpmn:definitions>"""

/** IT 侧 BPMN 草稿变体（task_a 携 kortex:dispatch 扩展——release 编排读分派扩展供源；其余同 bpmnOf） */
private fun bpmnOfWithDispatch(defKey: String): String =
    """<?xml version="1.0" encoding="UTF-8"?>
<bpmn:definitions xmlns:bpmn="http://www.omg.org/spec/BPMN/20100524/MODEL"
                  xmlns:bpmndi="http://www.omg.org/spec/BPMN/20100524/DI"
                  xmlns:dc="http://www.omg.org/spec/DD/20100524/DC"
                  xmlns:di="http://www.omg.org/spec/DD/20100524/DI"
                  xmlns:kortex="http://kortex.dev/bpmn"
                  xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
                  id="Defs_rel_it_d" targetNamespace="http://kortex.dev/bpmn">
  <bpmn:process id="$defKey" isExecutable="true">
    <bpmn:startEvent id="start">
      <bpmn:extensionElements><kortex:formBinding formKey="ff_release_it" versionPolicy="FOLLOW_LATEST" blocks="basic"/></bpmn:extensionElements>
      <bpmn:outgoing>f1</bpmn:outgoing>
    </bpmn:startEvent>
    <bpmn:userTask id="task_a" name="审批A">
      <bpmn:extensionElements>
        <kortex:formBinding formKey="ff_release_it" versionPolicy="FOLLOW_LATEST" blocks="basic" editableBlocks="basic"/>
        <kortex:assignee fixedUsers="alice"/>
        <kortex:dispatch>{"nodeKey":"task_a","steps":[{"dispatcher":"PERSON","config":{"user":"alice"}}]}</kortex:dispatch>
      </bpmn:extensionElements>
      <bpmn:incoming>f1</bpmn:incoming><bpmn:outgoing>f2</bpmn:outgoing>
    </bpmn:userTask>
    <bpmn:userTask id="task_b" name="审批B">
      <bpmn:extensionElements><kortex:assignee fixedUsers="bob"/></bpmn:extensionElements>
      <bpmn:incoming>f2</bpmn:incoming><bpmn:outgoing>f3</bpmn:outgoing>
    </bpmn:userTask>
    <bpmn:endEvent id="end"><bpmn:incoming>f3</bpmn:incoming></bpmn:endEvent>
    <bpmn:sequenceFlow id="f1" sourceRef="start" targetRef="task_a"/>
    <bpmn:sequenceFlow id="f2" sourceRef="task_a" targetRef="task_b"/>
    <bpmn:sequenceFlow id="f3" sourceRef="task_b" targetRef="end"/>
  </bpmn:process>
  <bpmndi:BPMNDiagram id="D1"><bpmndi:BPMNPlane id="P1" bpmnElement="$defKey">
    <bpmndi:BPMNShape id="S_start" bpmnElement="start"><dc:Bounds x="0" y="0" width="36" height="36"/></bpmndi:BPMNShape>
    <bpmndi:BPMNShape id="S_a" bpmnElement="task_a"><dc:Bounds x="100" y="0" width="100" height="80"/></bpmndi:BPMNShape>
    <bpmndi:BPMNShape id="S_b" bpmnElement="task_b"><dc:Bounds x="240" y="0" width="100" height="80"/></bpmndi:BPMNShape>
    <bpmndi:BPMNShape id="S_end" bpmnElement="end"><dc:Bounds x="380" y="0" width="36" height="36"/></bpmndi:BPMNShape>
    <bpmndi:BPMNEdge id="E1" bpmnElement="f1"><di:waypoint x="36" y="18"/><di:waypoint x="100" y="18"/></bpmndi:BPMNEdge>
    <bpmndi:BPMNEdge id="E2" bpmnElement="f2"><di:waypoint x="200" y="40"/><di:waypoint x="240" y="40"/></bpmndi:BPMNEdge>
    <bpmndi:BPMNEdge id="E3" bpmnElement="f3"><di:waypoint x="340" y="40"/><di:waypoint x="380" y="18"/></bpmndi:BPMNEdge>
  </bpmndi:BPMNPlane></bpmndi:BPMNDiagram>
</bpmn:definitions>"""
