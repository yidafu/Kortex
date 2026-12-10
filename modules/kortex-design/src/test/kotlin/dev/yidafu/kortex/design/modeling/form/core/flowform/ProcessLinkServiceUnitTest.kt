package dev.yidafu.kortex.design.modeling.form.core.flowform

import dev.yidafu.kortex.common.actor.ActorContext
import dev.yidafu.kortex.common.actor.ActorSnapshot
import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.design.api.model.ProcessLinkRequest
import dev.yidafu.kortex.design.modeling.form.domain.table.FormDefRow
import dev.yidafu.kortex.design.modeling.form.domain.table.FormStatus
import dev.yidafu.kortex.design.modeling.form.domain.table.FormTableGroupRow
import dev.yidafu.kortex.flow.api.ProcessDefRef
import dev.yidafu.kortex.runtime.api.PublishConfigView
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.withClue
import io.kotest.core.spec.IsolationMode
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import java.time.OffsetDateTime
import kotlinx.serialization.json.JsonElement

/*
 * 流程创建/绑定服务单测（R15-3——逐臂正负例）：
 * 40439 / 42201 已绑他键（1:1）/ 40412 查无且未请求创建 / 50101 flow 缺位 / createIfAbsent 建定义 /
 * 同键幂等（绑定写跳过零审计）/ approvalKey 写面与既有声明保留 / 投影字段对齐。
 */

class ProcessLinkServiceUnitTest :
    FunSpec({
        isolationMode = IsolationMode.InstancePerTest

        val port = FakeFlowFormPort()
        val audit = RecordingAudit()
        val source = MutableDefSource(defWithSla())
        val store = FakePublishConfigStore(source)
        val service = ProcessLinkService(source, store, audit, port)

        beforeTest {
            ActorContext.set(ActorSnapshot(username = "unit"))
        }

        afterTest {
            ActorContext.clear()
        }
        test("40439 与 50101 前置双臂") {
            val noForm = ProcessLinkService(FakeFlowAssetSource(null, JsonObjectEmpty), store, audit, port)
            (shouldThrow<KortexException> { noForm.link("ghost", request("p1")) }.errorCode.code) shouldBe (40439)
            val noPort = ProcessLinkService(source, store, audit, null)
            (shouldThrow<KortexException> { noPort.link("ff_bnd", request("p1")) }.errorCode.code) shouldBe (50101)
        }
        test("已绑他键 42201 1对1 冲突") {
            service.link("ff_bnd", request("p_existing"))
            val ex = shouldThrow<KortexException> { service.link("ff_bnd", request("p_other")) }
            (ex.errorCode.code) shouldBe (42201)
            withClue(ex.message) { (ex.message!!.contains("1:1") || ex.message!!.contains("单值绑定")) shouldBe true }
        }
        test("查无且未请求创建——40412 经 FlowApiErrorCodes 收口") {
            val ex = shouldThrow<KortexException> { service.link("ff_bnd", request("p_missing", createIfAbsent = false)) }
            (ex.errorCode.code) shouldBe (40412)
            (ex.errorCode.messageKey) shouldBe ("PROC_DEF_OR_VERSION_NOT_FOUND")
        }
        test("createIfAbsent 建定义——approvalKey 写面保留既有声明 + 投影对齐") {
            val linked = service.link("ff_bnd", ProcessLinkRequest(processDefKey = "p_new", name = "新审批流", createIfAbsent = true))
            (linked.ref.processDefKey) shouldBe ("p_new")
            (linked.ref.name) shouldBe ("新审批流")
            (linked.ref.status) shouldBe ("EDITING")
            (linked.ref.latestVersion) shouldBe (null)
            // 写面：approvalKey 写入 + 既有声明（slaKey 等）保留
            val saved = store.saved.single()
            (saved.second.approvalKey) shouldBe ("p_new")
            (saved.second.slaKey) shouldBe ("sla-key-x")
            (audit.actions) shouldBe (listOf("FORM_PROCESS_LINK"))
        }
        test("同键幂等——绑定写跳过零审计零仓写 + 投影照返") {
            port.defs["p_existing"] = ProcessDefRef("p_existing", "既有审批流", "PUBLISHED", 3)
            val first = service.link("ff_bnd", request("p_existing"))
            (first.ref.latestVersion) shouldBe (3)
            val second = service.link("ff_bnd", request("p_existing"))
            (second.ref) shouldBe (first.ref)
            withClue("同键重入绑定写跳过") { (store.saved.size) shouldBe (1) }
            withClue("同键重入审计跳过") { (audit.entries.size) shouldBe (1) }
        }

        // ------------------------------------------------------------ unlink（2026-11-26 解绑路径）
        test("解绑成功——清 approvalKey 保留既有声明 + 审计 previous + flow 缺位不拦") {
            // 预绑 def（approvalKey = std-approval + slaKey 既有声明）+ flow 端口缺位——解绑是纯表单侧写，坏键自救通道
            val src =
                MutableDefSource(
                    defBnd().copy(publishConfig = PublishConfigView(approvalKey = "std-approval", slaKey = "sla-key-x")),
                )
            val store2 = FakePublishConfigStore(src)
            val audit2 = RecordingAudit()
            val svc = ProcessLinkService(src, store2, audit2, null)
            svc.unlink("ff_bnd")
            val saved = store2.saved.single()
            (saved.second.approvalKey) shouldBe (null)
            withClue("既有声明保留") { (saved.second.slaKey) shouldBe ("sla-key-x") }
            val entry = audit2.entries.single()
            val previous = entry.detail?.get("previous")
            (previous?.toString()) shouldBe ("\"std-approval\"")
            (audit2.actions) shouldBe (listOf("FORM_PROCESS_UNLINK"))
        }
        test("解绑未绑幂等——零写零审计") {
            service.unlink("ff_bnd")
            withClue("未绑 no-op") { (store.saved.size) shouldBe (0) }
            (audit.entries.size) shouldBe (0)
        }
        test("解绑已发布拒 40927") {
            val releasedPort =
                object : FakeFlowFormPort() {
                    override fun latestReleaseVersion(formKey: String): Int? = 2
                }
            val svc = ProcessLinkService(source, store, audit, releasedPort)
            svc.link("ff_bnd", request("p_existing"))
            val ex = shouldThrow<KortexException> { svc.unlink("ff_bnd") }
            (ex.errorCode.code) shouldBe (40927)
            withClue(ex.message) { (ex.message!!.contains("已发布")) shouldBe true }
            withClue("拒后无解绑写（仅 link 一次写）") { (store.saved.size) shouldBe (1) }
        }
        test("解绑 PUBLISHED 独立发布轴拒 40927（评审 F2——台账缺位状态闸补位）") {
            // 独立发布（无联合发布台账行）+ flow 端口缺位（台账闸跳过）——状态闸独立收口
            val publishedSrc =
                MutableDefSource(
                    defBnd().copy(
                        status = FormStatus.PUBLISHED,
                        publishConfig = PublishConfigView(approvalKey = "std-approval", slaKey = "sla-key-x"),
                    ),
                )
            val store2 = FakePublishConfigStore(publishedSrc)
            val audit2 = RecordingAudit()
            val svc = ProcessLinkService(publishedSrc, store2, audit2, null)
            val ex = shouldThrow<KortexException> { svc.unlink("ff_bnd") }
            (ex.errorCode.code) shouldBe (40927)
            withClue(ex.message) { (ex.message!!.contains("已发布")) shouldBe true }
            withClue("拒后零写") { (store2.saved.size) shouldBe (0) }
            (audit2.entries.size) shouldBe (0)
        }
        test("解绑 DISABLED 废弃态放行（状态闸仅 PUBLISHED——废弃表单后重试落点）") {
            val disabledSrc =
                MutableDefSource(
                    defBnd().copy(
                        status = FormStatus.DISABLED,
                        publishConfig = PublishConfigView(approvalKey = "std-approval"),
                    ),
                )
            val store2 = FakePublishConfigStore(disabledSrc)
            val audit2 = RecordingAudit()
            val svc = ProcessLinkService(disabledSrc, store2, audit2, null)
            svc.unlink("ff_bnd")
            (
                store2.saved
                    .single()
                    .second.approvalKey
            ) shouldBe (null)
        }
        test("解绑 40439 formKey 查无") {
            val noForm = ProcessLinkService(FakeFlowAssetSource(null, JsonObjectEmpty), store, audit, port)
            (shouldThrow<KortexException> { noForm.unlink("ghost") }.errorCode.code) shouldBe (40439)
        }
    })

// ------------------------------------------------------------ 本文件局部 fixture

private fun request(
    processDefKey: String,
    createIfAbsent: Boolean = true,
) = ProcessLinkRequest(processDefKey = processDefKey, createIfAbsent = createIfAbsent)

/** def 行可变源（仓写回读——1:1 冲突/幂等跳过断言供源；同事务行更新语义 fake 复刻） */
private class MutableDefSource(
    initial: FormDefRow,
) : FlowFormAssetSource {
    var row: FormDefRow = initial

    override fun findDef(formKey: String): FormDefRow? = row

    override fun layoutOf(formKey: String): JsonElement = JsonObjectEmpty

    override fun tableGroupRows(formKey: String): List<FormTableGroupRow> = emptyList()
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
private fun defWithSla(): FormDefRow =
    defBnd(formKey = "ff_bnd", approvalKey = null).copy(publishConfig = PublishConfigView(slaKey = "sla-key-x"))
