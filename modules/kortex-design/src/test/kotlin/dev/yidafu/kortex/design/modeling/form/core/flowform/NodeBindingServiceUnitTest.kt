package dev.yidafu.kortex.design.modeling.form.core.flowform

import dev.yidafu.kortex.common.actor.ActorContext
import dev.yidafu.kortex.common.actor.ActorSnapshot
import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.common.api.audit.AuditEntry
import dev.yidafu.kortex.common.api.audit.AuditRecorder
import dev.yidafu.kortex.design.api.model.NodeBindingSave
import dev.yidafu.kortex.design.api.model.NodeDispatchSave
import dev.yidafu.kortex.flow.api.NodeExtensionSnapshot
import dev.yidafu.kortex.flow.api.ProcessNodeDispatchRef
import dev.yidafu.kortex.flow.api.ProcessNodeRef
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.withClue
import io.kotest.core.spec.IsolationMode
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

/*
 * 节点绑定服务单测（R15-3——逐臂正负例；端口契约 fake 直构，事务面归 FlowFormNodeIT）：
 * 40439 / 40412 未绑流程 / 50101 flow 缺位 / 42201 形态聚合（mode 词表·块目录·userTask 集·重复）/
 * 40980 CAS 透传 / 全量替换读回投影 / 跨族（分派族）零扰动 / userTaskRefs 空防降级。
 */

class NodeBindingServiceUnitTest :
    FunSpec({
        isolationMode = IsolationMode.InstancePerTest

        val port = FakeFlowFormPort()
        val audit = RecordingAudit()
        val source = FakeFlowAssetSource(defBnd(), blocksLayout("basic", "detail"))
        val service = NodeBindingService(source, audit, port)

        beforeTest {
            ActorContext.set(ActorSnapshot(username = "unit"))
            port.draft("std-approval", listOf(ProcessNodeRef("n1", "组长审批"), ProcessNodeRef("n2", "主管审批")))
        }

        afterTest {
            ActorContext.clear()
        }
        test("list 降级族——40439 与未绑流程与端口缺位与草稿缺位") {
            val noForm = NodeBindingService(FakeFlowAssetSource(null, JsonObjectEmpty), audit, port)
            val ex = shouldThrow<KortexException> { noForm.list("ghost") }
            (ex.errorCode.code) shouldBe (40439)
            // approvalKey 缺位 = 空数组
            val unlinkedSource = FakeFlowAssetSource(defBnd(approvalKey = null), JsonObjectEmpty)
            (NodeBindingService(unlinkedSource, audit, port).list("ff_bnd").isEmpty()) shouldBe true
            // 端口缺位 = 空数组
            (NodeBindingService(source, audit, null).list("ff_bnd").isEmpty()) shouldBe true
            // 草稿缺位（定义无 userTask 序）= 空数组
            val emptyPort = FakeFlowFormPort()
            (NodeBindingService(source, audit, emptyPort).list("ff_bnd").isEmpty()) shouldBe true
        }
        test("list 投影——绑定块模式对齐 nodeName 与残留 nodeKey 跳过") {
            port.draft("std-approval", listOf(ProcessNodeRef("n1", "组长审批")))
            port.mergeForTest(
                "std-approval",
                bindings =
                    listOf(
                        processNodeBindingRefOf("n1", "basic" to "EDIT", "detail" to "VIEW"),
                        processNodeBindingRefOf("stale", "basic" to "VIEW"), // 草稿演进残留——读面跳过
                    ),
            )
            val views = service.list("ff_bnd")
            (views.size) shouldBe (1)
            (views[0].nodeKey) shouldBe ("n1")
            (views[0].nodeName) shouldBe ("组长审批")
            (views[0].nodeType) shouldBe ("userTask")
            (views[0].blocks.map { it.blockKey to it.mode }) shouldBe (listOf("basic" to "EDIT", "detail" to "VIEW"))
        }
        test("list 全集并集——未绑任务空 blocks 出列（步⑤矩阵起手）与扩展快照缺位降级") {
            // 两任务只有 n1 已绑：n2 以空 blocks 投影出列（绑定语义 = blocks 非空，空行不洗真）
            port.mergeForTest("std-approval", bindings = listOf(processNodeBindingRefOf("n1", "basic" to "EDIT")))
            val views = service.list("ff_bnd")
            withClue("投影 = 草稿 userTask 全集") { (views.map { it.nodeKey }) shouldBe (listOf("n1", "n2")) }
            (views[0].blocks.map { it.blockKey to it.mode }) shouldBe (listOf("basic" to "EDIT"))
            (views[1].blocks.isEmpty()) shouldBe true
            (views[1].nodeName) shouldBe ("主管审批")
            // 扩展快照 null（草稿 XML 不可解析等）= 全集空 blocks 投影（不再整列消失）
            val barePort = NullExtensionPort()
            barePort.draft("std-approval", listOf(ProcessNodeRef("n1", null)))
            val bareViews = NodeBindingService(source, audit, barePort).list("ff_bnd")
            (bareViews.map { it.nodeKey }) shouldBe (listOf("n1"))
            (bareViews[0].blocks.isEmpty()) shouldBe true
        }
        test("save 形态聚合 42201——mode 非法与块不在目录与节点不在集与重复") {
            val save =
                NodeBindingSave(
                    bindings =
                        listOf(
                            bindingViewOf("n1", "ghost_block" to "EDIT", "basic" to "WEIRD"),
                            bindingViewOf("n1", "basic" to "VIEW"), // nodeKey 重复
                            bindingViewOf("n_ghost", "basic" to "VIEW"), // 不在 userTask 集
                        ),
                    versionNo = 0,
                )
            val ex = shouldThrow<KortexException> { service.save("ff_bnd", save) }
            (ex.errorCode.code) shouldBe (42201)
            val fields = ex.issues.orEmpty().map { it.field }
            withClue("实际：${ex.issues}") { ("n_ghost" in fields) shouldBe true }
            (ex.issues.orEmpty().any { it.message.contains("块不在块目录") }) shouldBe true
            (ex.issues.orEmpty().any { it.message.contains("模式非法") }) shouldBe true
            (ex.issues.orEmpty().any { it.message.contains("节点绑定重复") }) shouldBe true
            withClue("校验失败零写零审计") { (audit.actions.size) shouldBe (0) }
        }
        test("save 未绑流程 40412 与 flow 缺位 50101 双臂") {
            val unlinked = NodeBindingService(FakeFlowAssetSource(defBnd(approvalKey = null), JsonObjectEmpty), audit, port)
            val exLink = shouldThrow<KortexException> { unlinked.save("ff_bnd", NodeBindingSave(emptyList(), 0)) }
            (exLink.errorCode.code) shouldBe (40412)
            val noPort = NodeBindingService(source, audit, null)
            val exPort = shouldThrow<KortexException> { noPort.save("ff_bnd", NodeBindingSave(emptyList(), 0)) }
            (exPort.errorCode.code) shouldBe (50101)
        }
        test("save 全量替换——落草稿读回投影 + 审计 + CAS 失配 40980 透传") {
            val saved = service.save("ff_bnd", NodeBindingSave(listOf(bindingViewOf("n1", "basic" to "EDIT")), versionNo = 0))
            withClue("全集并集：n1 已绑 + n2 空 blocks 出列") { (saved.size) shouldBe (2) }
            (saved[0].blocks.map { it.blockKey to it.mode }) shouldBe (listOf("basic" to "EDIT"))
            (saved[1].blocks.isEmpty()) shouldBe true
            (port.processDraftVersionNo("std-approval")) shouldBe (1L)
            (audit.actions) shouldBe (listOf("FORM_NODE_BINDING_SAVE"))
            // 全量替换：n1 清绑后重存另一节点 = 旧绑定删除语义；n1 转为未绑空 blocks 投影
            val second = service.save("ff_bnd", NodeBindingSave(listOf(bindingViewOf("n2", "detail" to "VIEW")), versionNo = 1))
            (second.map { it.nodeKey }) shouldBe (listOf("n1", "n2"))
            (second[0].blocks.isEmpty()) shouldBe true
            // CAS 失配（期望值落后）→ 端口 40980 原样透传
            val ex = shouldThrow<KortexException> { service.save("ff_bnd", NodeBindingSave(emptyList(), 0)) }
            (ex.errorCode.code) shouldBe (40980)
        }
        test("save 跨族零扰动——分派族现态原文随写通道携带") {
            val dispatchService = NodeDispatchService(service, source, audit, port)
            dispatchService.save("ff_bnd", NodeDispatchSave(listOf(dispatchViewOf("n1")), versionNo = 0))
            service.save("ff_bnd", NodeBindingSave(listOf(bindingViewOf("n1", "basic" to "VIEW")), versionNo = 1))
            val specs = dispatchService.list("ff_bnd")
            withClue("绑定保存不得扰动分派族") { (specs.size) shouldBe (1) }
            (specs[0].nodeKey) shouldBe ("n1")
        }
        test("save 扩展快照缺位——分派族空集随写通道携带（orEmpty 臂）") {
            val bare = NullExtensionPort()
            bare.draft("std-approval", listOf(ProcessNodeRef("n1", null)))
            val svc = NodeBindingService(source, audit, bare)
            val saved = svc.save("ff_bnd", NodeBindingSave(listOf(bindingViewOf("n1", "basic" to "EDIT")), versionNo = 0))
            withClue("快照缺位读投影降级空 blocks 全集——落库以版本号为准") { (saved.size == 1 && saved[0].blocks.isEmpty()) shouldBe true }
            (bare.processDraftVersionNo("std-approval")) shouldBe (1L)
            (audit.actions) shouldBe (listOf("FORM_NODE_BINDING_SAVE"))
        }
        test("save 跨族坏条目跳过——分派族现态坏 JSON 防御臂（codec runCatching）") {
            port.mergeForTest(
                "std-approval",
                dispatches =
                    listOf(
                        ProcessNodeDispatchRef("junk", "{not-json"), // 草稿演进残留坏条目——重编码跳过
                        ProcessNodeDispatchRef(
                            "n1",
                            """{"nodeKey":"n1","steps":[{"dispatcher":"PERSON","config":{"user":"a"}}]}""",
                        ),
                    ),
            )
            service.save("ff_bnd", NodeBindingSave(listOf(bindingViewOf("n1", "basic" to "VIEW")), versionNo = 0))
            val specs = NodeDispatchService(service, source, audit, port).list("ff_bnd")
            withClue("坏条目跨族保存时不复活") { (specs.size) shouldBe (1) }
            (specs[0].nodeKey) shouldBe ("n1")
        }
        test("userTaskRefs——在场投影与未绑流程与端口缺位空防") {
            (service.userTaskRefs("ff_bnd").map { it.nodeKey }) shouldBe (listOf("n1", "n2"))
            val unlinked = NodeBindingService(FakeFlowAssetSource(defBnd(approvalKey = null), JsonObjectEmpty), audit, port)
            (unlinked.userTaskRefs("ff_bnd").isEmpty()) shouldBe true
            (NodeBindingService(source, audit, null).userTaskRefs("ff_bnd").isEmpty()) shouldBe true
        }
    })

// ------------------------------------------------------------ 本文件局部 fixture（fake 载体见 FlowFormPortFakes）

/** 审计收集 fake（RecordingAudit——断言动作面与零写语义） */
class RecordingAudit : AuditRecorder {
    val entries = mutableListOf<AuditEntry>()

    val actions: List<String>
        get() = entries.map { it.action }

    override fun record(entry: AuditEntry) {
        entries += entry
    }
}

/** listNodeExtensions 恒 null 变体（快照缺臂供源） */
class NullExtensionPort : FakeFlowFormPort() {
    override fun listNodeExtensions(processDefKey: String): NodeExtensionSnapshot? = null
}
