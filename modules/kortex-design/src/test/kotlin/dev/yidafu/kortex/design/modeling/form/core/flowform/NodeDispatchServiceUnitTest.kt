package dev.yidafu.kortex.design.modeling.form.core.flowform

import dev.yidafu.kortex.common.actor.ActorContext
import dev.yidafu.kortex.common.actor.ActorSnapshot
import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.design.api.model.NodeBindingSave
import dev.yidafu.kortex.design.api.model.NodeDispatchSave
import dev.yidafu.kortex.design.api.model.NodeDispatchStep
import dev.yidafu.kortex.design.api.model.NodeDispatchView
import dev.yidafu.kortex.dispatch.api.DispatchDslSpec
import dev.yidafu.kortex.dispatch.api.DispatchDslStep
import dev.yidafu.kortex.flow.api.NodeExtensionSnapshot
import dev.yidafu.kortex.flow.api.ProcessNodeDispatchRef
import dev.yidafu.kortex.flow.api.ProcessNodeRef
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.withClue
import io.kotest.core.spec.IsolationMode
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject

/*
 * 节点分派服务单测（R15-3——逐臂正负例；保存档口径 = validateSpec compile/allowedVars 双 null）：
 * 40439 / 40412 / 50101 / 42201 聚合（nodeKey 不在集·steps 空·op/runIf 非法·INTERSECT 首步·多人策略
 * ·兜底链·config 非 object；config 缺省 / JSON null / 空对象 = 免配置类合法形态）/ 40980 CAS / 读投影坏条目跳过 / 跨族（绑定族）零扰动 / 禁用 spec 落草稿可读。
 */

class NodeDispatchServiceUnitTest :
    FunSpec({
        isolationMode = IsolationMode.InstancePerTest

        val port = FakeFlowFormPort()
        val audit = RecordingAudit()
        val source = FakeFlowAssetSource(defBnd(), blocksLayout("basic"))
        val bindings = NodeBindingService(source, audit, port)
        val service = NodeDispatchService(bindings, source, audit, port)

        beforeTest {
            ActorContext.set(ActorSnapshot(username = "unit"))
            port.draft("std-approval", listOf(ProcessNodeRef("n1", "组长审批")))
        }

        afterTest {
            ActorContext.clear()
        }
        test("list 降级族——40439 与未绑流程与端口缺位与快照缺") {
            val ex = shouldThrow<KortexException> { NodeDispatchService(bindings, FakeFlowAssetSource(null), audit, port).list("ghost") }
            (ex.errorCode.code) shouldBe (40439)
            val unlinked = FakeFlowAssetSource(defBnd(approvalKey = null), JsonObjectEmpty)
            (NodeDispatchService(bindings, unlinked, audit, port).list("ff_bnd").isEmpty()) shouldBe true
            (NodeDispatchService(bindings, source, audit, null).list("ff_bnd").isEmpty()) shouldBe true
            (NodeDispatchService(bindings, source, audit, FakeFlowFormPort()).list("ff_bnd").isEmpty()) shouldBe true
        }
        test("save 形态聚合 42201——nodeKey 不在集与 steps 空") {
            val ex =
                shouldThrow<KortexException> {
                    service.save(
                        "ff_bnd",
                        NodeDispatchSave(
                            nodes = listOf(dispatchViewOf("n_ghost"), dispatchViewOf("n1").copy(steps = emptyList())),
                            versionNo = 0,
                        ),
                    )
                }
            (ex.errorCode.code) shouldBe (42201)
            (ex.issues.orEmpty().any { it.message.contains("userTask 集") }) shouldBe true
            (ex.issues.orEmpty().any { it.message.contains("无分派配置") }) shouldBe true
            withClue("校验失败零写零审计") { (audit.actions.size) shouldBe (0) }
        }
        test("save 形态聚合 42201——op 与 runIf 非法与 INTERSECT 首步与多人策略与兜底链") {
            val bad =
                DispatchDslSpec(
                    nodeKey = "n1",
                    steps =
                        listOf(
                            DispatchDslStep(dispatcher = "PERSON", op = "INTERSECT", runIf = "ALWAYS"), // 首步禁 INTERSECT
                            DispatchDslStep(dispatcher = "PERSON", op = "XOR", runIf = "SOMETIMES"),
                        ),
                    multiPersonStrategy = "ROUND_ROBIN_ALL",
                    fallbackChain = listOf("REGION", "MOON"),
                )
            val ex =
                shouldThrow<KortexException> {
                    service.save("ff_bnd", NodeDispatchSave(nodes = listOf(toWire(bad)), versionNo = 0))
                }
            (ex.errorCode.code) shouldBe (42201)
            val messages = ex.issues.orEmpty().map { it.message }
            withClue("实际：$messages") { (messages.any { it.contains("op 非法") }) shouldBe true }
            (messages.any { it.contains("runIf 非法") }) shouldBe true
            (messages.any { it.contains("INTERSECT") }) shouldBe true
            (messages.any { it.contains("多人策略非法") }) shouldBe true
            (messages.any { it.contains("兜底链非法") }) shouldBe true
        }
        test("save 形态聚合 42201——config 非 object（数组形态）拒") {
            val arrayConfig =
                DispatchDslSpec(
                    nodeKey = "n1",
                    steps = listOf(DispatchDslStep(dispatcher = "PERSON", config = buildJsonArray { add("a") })),
                )
            val ex =
                shouldThrow<KortexException> {
                    service.save("ff_bnd", NodeDispatchSave(nodes = listOf(toWire(arrayConfig)), versionNo = 0))
                }
            (ex.errorCode.code) shouldBe (42201)
            (ex.issues.orEmpty().any { it.message.contains("config 须为 object") }) shouldBe true
            withClue("校验失败零写零审计") { (audit.actions.size) shouldBe (0) }
        }
        test("save 免配置类放行——config 缺省（wire JSON null）与空对象均合法（非空 object 一期降级解除）") {
            // toWire 把缺省 config 投影为 JSON null——configSchema 表单化后免配置类（null schema）的唯一合法形态
            val noConfig =
                DispatchDslSpec(
                    nodeKey = "n1",
                    steps = listOf(DispatchDslStep(dispatcher = "INITIATOR_SUPERIOR")),
                )
            val saved = service.save("ff_bnd", NodeDispatchSave(nodes = listOf(toWire(noConfig)), versionNo = 0))
            (saved[0].steps[0].dispatcher) shouldBe ("INITIATOR_SUPERIOR")
            val readBack = saved[0].steps[0].config
            withClue("免配置类读回无配置载体：$readBack") { (readBack == null || readBack is JsonNull) shouldBe true }
            val emptyObject =
                DispatchDslSpec(
                    nodeKey = "n1",
                    steps = listOf(DispatchDslStep(dispatcher = "INITIATOR_SUPERIOR", config = buildJsonObject {})),
                )
            val again = service.save("ff_bnd", NodeDispatchSave(nodes = listOf(toWire(emptyObject)), versionNo = 1))
            ((again[0].steps[0].config as JsonObject).size) shouldBe (0)
            (audit.actions.size) shouldBe (2)
        }
        test("save 未绑流程 40412 与 flow 缺位 50101 双臂") {
            val unlinked = NodeDispatchService(bindings, FakeFlowAssetSource(defBnd(approvalKey = null), JsonObjectEmpty), audit, port)
            (shouldThrow<KortexException> { unlinked.save("ff_bnd", NodeDispatchSave(emptyList(), 0)) }.errorCode.code) shouldBe (40412)
            val noPort = NodeDispatchService(bindings, source, audit, null)
            (shouldThrow<KortexException> { noPort.save("ff_bnd", NodeDispatchSave(emptyList(), 0)) }.errorCode.code) shouldBe (50101)
        }
        test("save 全量替换——落草稿读回投影 + 审计 + CAS 失配透传 + 禁用 spec 可读") {
            val saved =
                service.save(
                    "ff_bnd",
                    NodeDispatchSave(nodes = listOf(dispatchViewOf("n1")), versionNo = 0),
                )
            (saved.size) shouldBe (1)
            (saved[0].steps[0].dispatcher) shouldBe ("PERSON")
            (port.processDraftVersionNo("std-approval")) shouldBe (1L)
            (audit.actions) shouldBe (listOf("FORM_NODE_DISPATCH_SAVE"))
            // 禁用 spec：保存放行（草稿态）——读回 enabled=false（发布期 Check19 才拦）
            val disabled = dispatchViewOf("n1").copy(enabled = false)
            val second = service.save("ff_bnd", NodeDispatchSave(nodes = listOf(disabled), versionNo = 1))
            (second[0].enabled) shouldBe (false)
            // CAS 失配透传
            (shouldThrow<KortexException> { service.save("ff_bnd", NodeDispatchSave(emptyList(), 0)) }.errorCode.code) shouldBe (40980)
        }
        test("读投影坏条目跳过——specJson 非法防御臂") {
            val rawPort = RawSpecPort()
            rawPort.draft("std-approval", listOf(ProcessNodeRef("n1", null)))
            val svc = NodeDispatchService(bindings, source, audit, rawPort)
            withClue("坏 JSON 条目跳过不抛") { (svc.list("ff_bnd").isEmpty()) shouldBe true }
        }
        test("save 跨族零扰动——绑定族现态随写通道携带") {
            bindings.save("ff_bnd", NodeBindingSave(listOf(bindingViewOf("n1", "basic" to "VIEW")), versionNo = 0))
            service.save("ff_bnd", NodeDispatchSave(listOf(dispatchViewOf("n1")), versionNo = 1))
            val views = bindings.list("ff_bnd")
            withClue("分派保存不得扰动绑定族") { (views.size) shouldBe (1) }
            (views[0].blocks[0].let { it.blockKey to it.mode }) shouldBe ("basic" to "VIEW")
        }
        test("save 扩展快照缺位——绑定族空集随写通道携带（orEmpty 臂）") {
            val bare = NullExtensionPort()
            bare.draft("std-approval", listOf(ProcessNodeRef("n1", null)))
            val svc = NodeDispatchService(bindings, source, audit, bare)
            val saved = svc.save("ff_bnd", NodeDispatchSave(listOf(dispatchViewOf("n1")), versionNo = 0))
            withClue("快照缺位读投影降级空集——落库以版本号为准") { (saved.isEmpty()) shouldBe true }
            (bare.processDraftVersionNo("std-approval")) shouldBe (1L)
            (audit.actions) shouldBe (listOf("FORM_NODE_DISPATCH_SAVE"))
        }
    })

// ------------------------------------------------------------ 本文件局部 fixture

/** DSL 载体 → wire（服务 toSpec 的逆向——载荷构造面） */
private fun toWire(spec: DispatchDslSpec) =
    NodeDispatchView(
        nodeKey = spec.nodeKey,
        steps =
            spec.steps.map {
                NodeDispatchStep(
                    dispatcher = it.dispatcher,
                    op = it.op,
                    runIf = it.runIf,
                    config = it.config ?: JsonNull,
                )
            },
        multiPersonStrategy = spec.multiPersonStrategy,
        fallbackChain = spec.fallbackChain,
        condition = spec.condition,
        enabled = spec.enabled,
    )

/** listNodeExtensions 恒坏条目变体（解码防御臂供源——raw JSON 原文透传） */
private class RawSpecPort : FakeFlowFormPort() {
    override fun listNodeExtensions(processDefKey: String): NodeExtensionSnapshot =
        NodeExtensionSnapshot(
            dispatchSpecs =
                listOf(
                    ProcessNodeDispatchRef("n1", "{not-json"),
                ),
        )
}
