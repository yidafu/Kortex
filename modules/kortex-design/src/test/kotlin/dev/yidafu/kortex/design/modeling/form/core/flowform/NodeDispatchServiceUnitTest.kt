package dev.yidafu.kortex.design.modeling.form.core.flowform

import dev.yidafu.kortex.common.actor.ActorContext
import dev.yidafu.kortex.common.actor.ActorSnapshot
import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.design.api.model.NodeBindingSave
import dev.yidafu.kortex.design.api.model.NodeDispatchSave
import dev.yidafu.kortex.dispatch.api.DispatchDslSpec
import dev.yidafu.kortex.dispatch.api.DispatchDslStep
import dev.yidafu.kortex.flow.api.ProcessNodeRef
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject

/*
 * 节点分派服务单测（R15-3——§12.1#8/#9 逐臂正负例；保存档口径 = validateSpec compile/allowedVars 双 null）：
 * 40439 / 40412 / 50101 / 42201 聚合（nodeKey 不在集·steps 空·op/runIf 非法·INTERSECT 首步·多人策略
 * ·兜底链·config 非 object；config 缺省 / JSON null / 空对象 = 免配置类合法形态）/ 40980 CAS / 读投影坏条目跳过 / 跨族（绑定族）零扰动 / 禁用 spec 落草稿可读。
 */
class NodeDispatchServiceUnitTest {
    private val port = FakeFlowFormPort()
    private val audit = RecordingAudit()
    private val source = FakeFlowAssetSource(defBnd(), blocksLayout("basic"))
    private val bindings = NodeBindingService(source, audit, port)
    private val service = NodeDispatchService(bindings, source, audit, port)

    @BeforeTest
    fun setUp() {
        ActorContext.set(ActorSnapshot(username = "unit"))
        port.draft("std-approval", listOf(ProcessNodeRef("n1", "组长审批")))
    }

    @AfterTest
    fun tearDown() {
        ActorContext.clear()
    }

    @Test
    fun `list 降级族——40439 与未绑流程与端口缺位与快照缺`() {
        val ex = assertFailsWith<KortexException> { NodeDispatchService(bindings, FakeFlowAssetSource(null), audit, port).list("ghost") }
        assertEquals(40439, ex.errorCode.code)
        val unlinked = FakeFlowAssetSource(defBnd(approvalKey = null), JsonObjectEmpty)
        assertTrue(NodeDispatchService(bindings, unlinked, audit, port).list("ff_bnd").isEmpty())
        assertTrue(NodeDispatchService(bindings, source, audit, null).list("ff_bnd").isEmpty())
        assertTrue(NodeDispatchService(bindings, source, audit, FakeFlowFormPort()).list("ff_bnd").isEmpty())
    }

    @Test
    fun `save 形态聚合 42201——nodeKey 不在集与 steps 空`() {
        val ex =
            assertFailsWith<KortexException> {
                service.save(
                    "ff_bnd",
                    NodeDispatchSave(
                        nodes = listOf(dispatchViewOf("n_ghost"), dispatchViewOf("n1").copy(steps = emptyList())),
                        versionNo = 0,
                    ),
                )
            }
        assertEquals(42201, ex.errorCode.code)
        assertTrue(ex.issues.orEmpty().any { it.message.contains("userTask 集") })
        assertTrue(ex.issues.orEmpty().any { it.message.contains("无分派配置") })
        assertEquals(0, audit.actions.size, "校验失败零写零审计")
    }

    @Test
    fun `save 形态聚合 42201——op 与 runIf 非法与 INTERSECT 首步与多人策略与兜底链`() {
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
            assertFailsWith<KortexException> {
                service.save("ff_bnd", NodeDispatchSave(nodes = listOf(toWire(bad)), versionNo = 0))
            }
        assertEquals(42201, ex.errorCode.code)
        val messages = ex.issues.orEmpty().map { it.message }
        assertTrue(messages.any { it.contains("op 非法") }, "实际：$messages")
        assertTrue(messages.any { it.contains("runIf 非法") })
        assertTrue(messages.any { it.contains("INTERSECT") })
        assertTrue(messages.any { it.contains("多人策略非法") })
        assertTrue(messages.any { it.contains("兜底链非法") })
    }

    @Test
    fun `save 形态聚合 42201——config 非 object（数组形态）拒`() {
        val arrayConfig =
            DispatchDslSpec(
                nodeKey = "n1",
                steps = listOf(DispatchDslStep(dispatcher = "PERSON", config = buildJsonArray { add("a") })),
            )
        val ex =
            assertFailsWith<KortexException> {
                service.save("ff_bnd", NodeDispatchSave(nodes = listOf(toWire(arrayConfig)), versionNo = 0))
            }
        assertEquals(42201, ex.errorCode.code)
        assertTrue(ex.issues.orEmpty().any { it.message.contains("config 须为 object") })
        assertEquals(0, audit.actions.size, "校验失败零写零审计")
    }

    @Test
    fun `save 免配置类放行——config 缺省（wire JSON null）与空对象均合法（非空 object 一期降级解除）`() {
        // toWire 把缺省 config 投影为 JSON null——configSchema 表单化后免配置类（null schema）的唯一合法形态
        val noConfig =
            DispatchDslSpec(
                nodeKey = "n1",
                steps = listOf(DispatchDslStep(dispatcher = "INITIATOR_SUPERIOR")),
            )
        val saved = service.save("ff_bnd", NodeDispatchSave(nodes = listOf(toWire(noConfig)), versionNo = 0))
        assertEquals("INITIATOR_SUPERIOR", saved[0].steps[0].dispatcher)
        val readBack = saved[0].steps[0].config
        assertTrue(readBack == null || readBack is JsonNull, "免配置类读回无配置载体：$readBack")
        val emptyObject =
            DispatchDslSpec(
                nodeKey = "n1",
                steps = listOf(DispatchDslStep(dispatcher = "INITIATOR_SUPERIOR", config = buildJsonObject {})),
            )
        val again = service.save("ff_bnd", NodeDispatchSave(nodes = listOf(toWire(emptyObject)), versionNo = 1))
        assertEquals(0, (again[0].steps[0].config as JsonObject).size)
        assertEquals(2, audit.actions.size)
    }

    @Test
    fun `save 未绑流程 40412 与 flow 缺位 50101 双臂`() {
        val unlinked = NodeDispatchService(bindings, FakeFlowAssetSource(defBnd(approvalKey = null), JsonObjectEmpty), audit, port)
        assertEquals(40412, assertFailsWith<KortexException> { unlinked.save("ff_bnd", NodeDispatchSave(emptyList(), 0)) }.errorCode.code)
        val noPort = NodeDispatchService(bindings, source, audit, null)
        assertEquals(50101, assertFailsWith<KortexException> { noPort.save("ff_bnd", NodeDispatchSave(emptyList(), 0)) }.errorCode.code)
    }

    @Test
    fun `save 全量替换——落草稿读回投影 + 审计 + CAS 失配透传 + 禁用 spec 可读`() {
        val saved =
            service.save(
                "ff_bnd",
                NodeDispatchSave(nodes = listOf(dispatchViewOf("n1")), versionNo = 0),
            )
        assertEquals(1, saved.size)
        assertEquals("PERSON", saved[0].steps[0].dispatcher)
        assertEquals(1L, port.processDraftVersionNo("std-approval"))
        assertEquals(listOf("FORM_NODE_DISPATCH_SAVE"), audit.actions)
        // 禁用 spec：保存放行（草稿态）——读回 enabled=false（发布期 Check19 才拦）
        val disabled = dispatchViewOf("n1").copy(enabled = false)
        val second = service.save("ff_bnd", NodeDispatchSave(nodes = listOf(disabled), versionNo = 1))
        assertEquals(false, second[0].enabled)
        // CAS 失配透传
        assertEquals(40980, assertFailsWith<KortexException> { service.save("ff_bnd", NodeDispatchSave(emptyList(), 0)) }.errorCode.code)
    }

    @Test
    fun `读投影坏条目跳过——specJson 非法防御臂`() {
        val rawPort = RawSpecPort()
        rawPort.draft("std-approval", listOf(ProcessNodeRef("n1", null)))
        val svc = NodeDispatchService(bindings, source, audit, rawPort)
        assertTrue(svc.list("ff_bnd").isEmpty(), "坏 JSON 条目跳过不抛")
    }

    @Test
    fun `save 跨族零扰动——绑定族现态随写通道携带`() {
        bindings.save("ff_bnd", NodeBindingSave(listOf(bindingViewOf("n1", "basic" to "VIEW")), versionNo = 0))
        service.save("ff_bnd", NodeDispatchSave(listOf(dispatchViewOf("n1")), versionNo = 1))
        val views = bindings.list("ff_bnd")
        assertEquals(1, views.size, "分派保存不得扰动绑定族")
        assertEquals("basic" to "VIEW", views[0].blocks[0].let { it.blockKey to it.mode })
    }

    @Test
    fun `save 扩展快照缺位——绑定族空集随写通道携带（orEmpty 臂）`() {
        val bare = NullExtensionPort()
        bare.draft("std-approval", listOf(ProcessNodeRef("n1", null)))
        val svc = NodeDispatchService(bindings, source, audit, bare)
        val saved = svc.save("ff_bnd", NodeDispatchSave(listOf(dispatchViewOf("n1")), versionNo = 0))
        assertTrue(saved.isEmpty(), "快照缺位读投影降级空集——落库以版本号为准")
        assertEquals(1L, bare.processDraftVersionNo("std-approval"))
        assertEquals(listOf("FORM_NODE_DISPATCH_SAVE"), audit.actions)
    }
}

// ------------------------------------------------------------ 本文件局部 fixture

/** DSL 载体 → wire（服务 toSpec 的逆向——载荷构造面） */
private fun toWire(spec: DispatchDslSpec) =
    dev.yidafu.kortex.design.api.model.NodeDispatchView(
        nodeKey = spec.nodeKey,
        steps =
            spec.steps.map {
                dev.yidafu.kortex.design.api.model.NodeDispatchStep(
                    dispatcher = it.dispatcher,
                    op = it.op,
                    runIf = it.runIf,
                    config = it.config ?: kotlinx.serialization.json.JsonNull,
                )
            },
        multiPersonStrategy = spec.multiPersonStrategy,
        fallbackChain = spec.fallbackChain,
        condition = spec.condition,
        enabled = spec.enabled,
    )

/** listNodeExtensions 恒坏条目变体（解码防御臂供源——raw JSON 原文透传） */
private class RawSpecPort : FakeFlowFormPort() {
    override fun listNodeExtensions(processDefKey: String): dev.yidafu.kortex.flow.api.NodeExtensionSnapshot =
        dev.yidafu.kortex.flow.api.NodeExtensionSnapshot(
            dispatchSpecs =
                listOf(
                    dev.yidafu.kortex.flow.api
                        .ProcessNodeDispatchRef("n1", "{not-json"),
                ),
        )
}
