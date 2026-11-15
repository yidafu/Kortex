package dev.yidafu.kortex.design.modeling.form.core.flowform

import dev.yidafu.kortex.common.actor.ActorContext
import dev.yidafu.kortex.common.actor.ActorSnapshot
import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.design.api.model.ProcessLinkRequest
import dev.yidafu.kortex.flow.api.ProcessDefRef
import dev.yidafu.kortex.runtime.api.PublishConfigView
import java.time.OffsetDateTime
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/*
 * 流程创建/绑定服务单测（R15-3——§12.1#5 逐臂正负例）：
 * 40439 / 42201 已绑他键（1:1）/ 40412 查无且未请求创建 / 50101 flow 缺位 / createIfAbsent 建定义 /
 * 同键幂等（绑定写跳过零审计）/ approvalKey 写面与既有声明保留 / 投影字段对齐。
 */
class ProcessLinkServiceUnitTest {
    private val port = FakeFlowFormPort()
    private val audit = RecordingAudit()
    private val source = MutableDefSource(defWithSla())
    private val store = FakePublishConfigStore(source)
    private val service = ProcessLinkService(source, store, audit, port)

    @BeforeTest
    fun setUp() {
        ActorContext.set(ActorSnapshot(username = "unit"))
    }

    @AfterTest
    fun tearDown() {
        ActorContext.clear()
    }

    @Test
    fun `40439 与 50101 前置双臂`() {
        val noForm = ProcessLinkService(FakeFlowAssetSource(null, JsonObjectEmpty), store, audit, port)
        assertEquals(40439, assertFailsWith<KortexException> { noForm.link("ghost", request("p1")) }.errorCode.code)
        val noPort = ProcessLinkService(source, store, audit, null)
        assertEquals(50101, assertFailsWith<KortexException> { noPort.link("ff_bnd", request("p1")) }.errorCode.code)
    }

    @Test
    fun `已绑他键 42201 1对1 冲突`() {
        service.link("ff_bnd", request("p_existing"))
        val ex = assertFailsWith<KortexException> { service.link("ff_bnd", request("p_other")) }
        assertEquals(42201, ex.errorCode.code)
        assertTrue(ex.message!!.contains("1:1") || ex.message!!.contains("单值绑定"), ex.message)
    }

    @Test
    fun `查无且未请求创建——40412 经 FlowApiErrorCodes 收口`() {
        val ex = assertFailsWith<KortexException> { service.link("ff_bnd", request("p_missing", createIfAbsent = false)) }
        assertEquals(40412, ex.errorCode.code)
        assertEquals("PROC_DEF_OR_VERSION_NOT_FOUND", ex.errorCode.messageKey)
    }

    @Test
    fun `createIfAbsent 建定义——approvalKey 写面保留既有声明 + 投影对齐`() {
        val linked = service.link("ff_bnd", ProcessLinkRequest(processDefKey = "p_new", name = "新审批流", createIfAbsent = true))
        assertEquals("p_new", linked.ref.processDefKey)
        assertEquals("新审批流", linked.ref.name)
        assertEquals("EDITING", linked.ref.status)
        assertEquals(null, linked.ref.latestVersion)
        // 写面：approvalKey 写入 + 既有声明（slaKey 等）保留
        val saved = store.saved.single()
        assertEquals("p_new", saved.second.approvalKey)
        assertEquals("sla-key-x", saved.second.slaKey)
        assertEquals(listOf("FORM_PROCESS_LINK"), audit.actions)
    }

    @Test
    fun `同键幂等——绑定写跳过零审计零仓写 + 投影照返`() {
        port.defs["p_existing"] = ProcessDefRef("p_existing", "既有审批流", "PUBLISHED", 3)
        val first = service.link("ff_bnd", request("p_existing"))
        assertEquals(3, first.ref.latestVersion)
        val second = service.link("ff_bnd", request("p_existing"))
        assertEquals(first.ref, second.ref)
        assertEquals(1, store.saved.size, "同键重入绑定写跳过")
        assertEquals(1, audit.entries.size, "同键重入审计跳过")
    }
}

// ------------------------------------------------------------ 本文件局部 fixture

private fun request(
    processDefKey: String,
    createIfAbsent: Boolean = true,
) = ProcessLinkRequest(processDefKey = processDefKey, createIfAbsent = createIfAbsent)

/** def 行可变源（仓写回读——1:1 冲突/幂等跳过断言供源；同事务行更新语义 fake 复刻） */
private class MutableDefSource(
    initial: dev.yidafu.kortex.design.modeling.form.domain.table.FormDefRow,
) : FlowFormAssetSource {
    var row: dev.yidafu.kortex.design.modeling.form.domain.table.FormDefRow = initial

    override fun findDef(formKey: String): dev.yidafu.kortex.design.modeling.form.domain.table.FormDefRow? = row

    override fun layoutOf(formKey: String): kotlinx.serialization.json.JsonElement = JsonObjectEmpty

    override fun tableGroupRows(formKey: String): List<dev.yidafu.kortex.design.modeling.form.domain.table.FormTableGroupRow> = emptyList()
}

/** publishConfig 写缝 fake（记录调用面 + 同步回源——写跳过/保留声明断言供源） */
private class FakePublishConfigStore(
    private val source: MutableDefSource,
) : PublishConfigStore {
    val saved = mutableListOf<Pair<Long, PublishConfigView>>()

    override fun updatePublishConfig(
        id: Long,
        config: PublishConfigView,
        actor: String,
        now: OffsetDateTime,
    ) {
        saved += id to config
        source.row = source.row.copy(publishConfig = config)
    }
}

/** 带既有声明的 def 变体（approvalKey 空位 + slaKey 已声明——保留断言供源） */
private fun defWithSla(): dev.yidafu.kortex.design.modeling.form.domain.table.FormDefRow =
    defBnd(formKey = "ff_bnd", approvalKey = null).copy(publishConfig = PublishConfigView(slaKey = "sla-key-x"))
