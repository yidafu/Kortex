package dev.yidafu.kortex.flow.it

import dev.yidafu.kortex.flow.api.SubmitView
import dev.yidafu.kortex.flow.api.TaskViewRef
import dev.yidafu.kortex.flow.core.FIXED_CLOCK
import dev.yidafu.kortex.flow.core.FakeAssignment
import dev.yidafu.kortex.flow.core.FakeDefinitions
import dev.yidafu.kortex.flow.core.FakeIdempotency
import dev.yidafu.kortex.flow.core.RecordingPublisher
import dev.yidafu.kortex.flow.core.TEST_SNAPSHOT_PORT
import dev.yidafu.kortex.flow.core.VOTE_EVALUATOR
import dev.yidafu.kortex.flow.core.definition.FlowDefinitionSnapshotPort
import dev.yidafu.kortex.flow.core.definition.ir.ProcessIr
import dev.yidafu.kortex.flow.core.kernel.command.CommandDispatcher
import dev.yidafu.kortex.flow.core.kernel.command.FlowCommand
import dev.yidafu.kortex.flow.core.kernel.command.KernelDeps
import dev.yidafu.kortex.flow.core.kernel.ports.DefinitionSnapshotPort
import dev.yidafu.kortex.flow.core.kernel.ports.PublishedDefinition
import dev.yidafu.kortex.flow.core.task.FlowViewResolutionService
import dev.yidafu.kortex.flow.domain.repository.FlowFormReleaseRepository
import dev.yidafu.kortex.flow.domain.repository.FlowFormReleaseRow
import dev.yidafu.kortex.flow.domain.repository.ProcessDefinitionRepository
import java.time.OffsetDateTime
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/*
 * R15-6 §9.2/§10.2 验收门禁 IT：release_id 发起钉版（命令 → 绑定 → 根执行行 → 重载快照四层穿透）+
 * 节点视图解析三级降级链（release manifest → kx_node_binding 行 → IR 内嵌 formBinding）+ viewMode
 * 词表（START/HISTORY 不查绑定）。真 PG（V17+V18+V19 迁移真身）；rel 与表单目录桩供给结构面。
 */

private const val PIN_FORM = "ff_pin_it"
private const val PIN_PROC = "proc-pin-it"
private val PIN_NOW: OffsetDateTime = OffsetDateTime.parse("2026-11-15T00:00:00Z")

class FlowViewPinIT {
    private val store = PgHarness.boot()
    private val rels = FlowFormReleaseRepository()

    @BeforeTest
    fun setUp() {
        truncateFlowTables()
        truncateFormTables()
    }

    @AfterTest
    fun tearDown() {
        truncateFlowTables()
        truncateFormTables()
    }

    private fun truncateFormTables() {
        rawUpdate("DELETE FROM kx_flow_form_release WHERE form_key = '$PIN_FORM'")
        rawUpdate("DELETE FROM kx_node_binding WHERE form_key = '$PIN_FORM'")
    }

    private fun dispatcherOf(
        ir: ProcessIr,
        definitions: DefinitionSnapshotPort =
            object : DefinitionSnapshotPort by FakeDefinitions(PIN_PROC, ir) {
                override fun publishedForRelease(
                    defKey: String,
                    releaseId: String,
                ): PublishedDefinition? = latestPublished(defKey)
            },
    ): CommandDispatcher =
        CommandDispatcher(
            KernelDeps(
                store = store,
                definitions = definitions,
                clock = FIXED_CLOCK,
                evaluator = VOTE_EVALUATOR,
                assignment = FakeAssignment(),
                snapshotPort = TEST_SNAPSHOT_PORT,
                publisher = RecordingPublisher(),
                ids = SeqRowIds,
                idempotency = FakeIdempotency(),
                tx = ExposedTx,
            ),
        )

    private fun directoryOf(
        version: Int = 1,
        blocks: List<String> = listOf("apply-info", "approval-opinion"),
    ): FormDirectoryStub =
        FormDirectoryStub().apply {
            register(
                PIN_FORM,
                version = version,
                blocks = blocks,
                fieldsByBlock =
                    mapOf(
                        "apply-info" to listOf("apply-title"),
                        "approval-opinion" to listOf("approval-opinion"),
                    ),
            )
        }

    private fun releaseRow(
        releaseId: String = "rel-pin-1",
        formVersion: Int = 1,
        nodeBindings: JsonArray = manifestOf("t1", listOf("apply-info" to "VIEW", "approval-opinion" to "EDIT")),
    ) = FlowFormReleaseRow(
        releaseId = releaseId,
        formKey = PIN_FORM,
        processDefKey = PIN_PROC,
        releaseVersion = 1,
        formVersion = formVersion,
        processVersion = 1,
        tableVersions = emptyMap(),
        tableGroup = JsonArray(emptyList()),
        blocks = JsonArray(emptyList()),
        nodeBindings = nodeBindings,
        dispatchRefs = JsonArray(emptyList()),
        irHash = "ir-hash",
        manifestHash = "manifest-hash",
        idempotencyKey = "idem-$releaseId",
        publishedBy = "it-actor",
        publishedAt = PIN_NOW,
    )

    private fun manifestOf(
        nodeKey: String,
        blocks: List<Pair<String, String>>,
    ): JsonArray =
        buildJsonArray {
            add(
                buildJsonObject {
                    put("nodeKey", nodeKey)
                    put("formVersion", 1)
                    put(
                        "blocks",
                        buildJsonArray {
                            blocks.forEach { (key, mode) ->
                                add(
                                    buildJsonObject {
                                        put("blockKey", key)
                                        put("mode", mode)
                                    },
                                )
                            }
                        },
                    )
                },
            )
        }

    // ------------------------------------------------------------ §9.2 发起钉版

    @Test
    fun `发起钉版——releaseId 随根执行行落库并被重载快照回填`() {
        val dispatcher = dispatcherOf(approvalChainIr())
        dispatcher.dispatch(FlowCommand.Start("BK-PIN-A", PIN_PROC, "alice", releaseId = "rel-pin-a"))
        assertEquals("rel-pin-a", inTx { store.loadInstance("BK-PIN-A") }!!.releaseId)
        // 无联合发布基线通道（纯审批 / 存量）零扰动——releaseId null 不写列
        dispatcher.dispatch(FlowCommand.Start("BK-PIN-B", PIN_PROC, "alice"))
        assertNull(inTx { store.loadInstance("BK-PIN-B") }!!.releaseId)
    }

    @Test
    fun `纯流程单发新版后联合发起仍执行 release 引用的版本`() {
        val repo = ProcessDefinitionRepository()
        val v1 = approvalChainIr()
        val v2 = v1.copy(nodes = v1.nodes.map { if (it.key == "t1") it.copy(name = "第二版任务") else it })
        inTx {
            repo.insertDef(PIN_PROC, PIN_PROC, null, "CUSTOM", "it-actor", PIN_NOW)
            repo.insertVersion(PIN_PROC, 1, "xml-v1", v1, "ir-hash", "it", PIN_NOW, "it-actor")
            rels.insertRelease(releaseRow())
            repo.insertVersion(PIN_PROC, 2, "xml-v2", v2, "ir-hash-2", "it", PIN_NOW, "it-actor")
        }
        val dispatcher = dispatcherOf(v1, FlowDefinitionSnapshotPort(repo, rels))
        dispatcher.dispatch(FlowCommand.Start("BK-PIN-JOINT", PIN_PROC, "alice", releaseId = "rel-pin-1"))
        dispatcher.dispatch(FlowCommand.Start("BK-PIN-PLAIN", PIN_PROC, "alice"))
        val joint = requireNotNull(inTx { store.loadInstance("BK-PIN-JOINT") })
        val plain = requireNotNull(inTx { store.loadInstance("BK-PIN-PLAIN") })
        assertEquals(1, joint.version)
        assertEquals(v1.node("t1")?.name, joint.ir.node("t1")?.name)
        assertEquals(2, plain.version)
        assertEquals("第二版任务", plain.ir.node("t1")?.name)
    }

    // ------------------------------------------------------------ §10.2 降级链首臂：release manifest

    @Test
    fun `精确选版端口——未知台账、异定义、缺版本、哈希不符与未发布均为空`() {
        val repo = ProcessDefinitionRepository()
        val ir = approvalChainIr()
        inTx {
            repo.insertDef(PIN_PROC, PIN_PROC, null, "CUSTOM", "it-actor", PIN_NOW)
            repo.insertVersion(PIN_PROC, 1, "xml-v1", ir, "ir-hash", "it", PIN_NOW, "it-actor")
            rels.insertRelease(releaseRow())
            rels.insertRelease(releaseRow(releaseId = "rel-missing-version").copy(releaseVersion = 2, processVersion = 9))
            rels.insertRelease(releaseRow(releaseId = "rel-hash-mismatch").copy(releaseVersion = 3, irHash = "another-hash"))
            rels.insertRelease(releaseRow(releaseId = "rel-missing-def").copy(releaseVersion = 4, processDefKey = "missing-proc"))
        }
        val port = FlowDefinitionSnapshotPort(repo, rels)
        assertNull(inTx { port.publishedForRelease(PIN_PROC, "no-such-release") })
        assertNull(inTx { port.publishedForRelease("other-proc", "rel-pin-1") })
        assertNull(inTx { port.publishedForRelease(PIN_PROC, "rel-missing-version") })
        assertNull(inTx { port.publishedForRelease(PIN_PROC, "rel-hash-mismatch") })
        assertNull(inTx { port.publishedForRelease("missing-proc", "rel-missing-def") })
        rawUpdate("UPDATE kx_process_version SET published_at = NULL WHERE process_def_key = '$PIN_PROC' AND version = 1")
        assertNull(inTx { port.publishedForRelease(PIN_PROC, "rel-pin-1") })
        assertNotNull(inTx { port.latestPublished(PIN_PROC) }, "最新版口径与此无关")
    }

    @Test
    fun `release manifest 脏元素与缺块段安全跳过并回落下一臂`() {
        inTx {
            rels.insertRelease(
                releaseRow(
                    releaseId = "rel-dirty",
                    nodeBindings =
                        buildJsonArray {
                            add(kotlinx.serialization.json.JsonPrimitive("junk"))
                            add(buildJsonObject { put("nodeKey", "t1") }) // 缺 blocks 段
                            add(buildJsonObject {}) // 缺 nodeKey 段
                        },
                ),
            )
        }
        dispatcherOf(approvalChainIr()).dispatch(FlowCommand.Start("BK-VP-DIRTY", PIN_PROC, "alice", releaseId = "rel-dirty"))
        val directory = directoryOf(version = 1)
        val service = FlowViewResolutionService(store, relStub("BK-VP-DIRTY"), directory, rels)
        val view = inTx { service.resolve(TaskViewRef(businessKey = "BK-VP-DIRTY", nodeKey = "t1", assignee = "alice")) }!!
        // release 臂无块 → 回落第二/三臂（节点绑定行 / IR 内嵌）或整表单退化，不抛
        assertTrue(view.displayBlocks.isNotEmpty())
    }

    @Test
    fun `视图解析 release 臂——manifest 块集裁剪 + 结构版本随 release formVersion`() {
        inTx { rels.insertRelease(releaseRow(formVersion = 2)) }
        val directory = directoryOf(version = 2)
        val service = FlowViewResolutionService(store, relStub("BK-VP-1"), directory, rels)
        dispatcherOf(approvalChainIr()).dispatch(FlowCommand.Start("BK-VP-1", PIN_PROC, "alice", releaseId = "rel-pin-1"))

        val view = inTx { service.resolve(TaskViewRef(businessKey = "BK-VP-1", nodeKey = "t1", assignee = "alice")) }!!
        assertEquals(listOf("apply-info", "approval-opinion"), view.displayBlocks)
        assertEquals(listOf("approval-opinion"), view.editableBlocks, "VIEW 块不入可编辑集")
        assertEquals(listOf("apply-title", "approval-opinion"), view.displayFieldKeys)
        assertEquals(listOf("approval-opinion"), view.editableFieldKeys)
        assertEquals(2, view.formVersion, "结构版本随 release 快照（在途隔离）")

        // 只读视角（assignee 缺席）——块集不变、可编辑空
        val readOnly = inTx { service.resolve(TaskViewRef(businessKey = "BK-VP-1", nodeKey = "t1")) }!!
        assertEquals(listOf("apply-info", "approval-opinion"), readOnly.displayBlocks)
        assertTrue(readOnly.editableBlocks.isEmpty())
    }

    @Test
    fun `视图解析 START 与 HISTORY 词表——不查绑定（全块）且 HISTORY 零可编辑`() {
        inTx { rels.insertRelease(releaseRow()) }
        val service = FlowViewResolutionService(store, relStub("BK-VP-2"), directoryOf(), rels)
        dispatcherOf(approvalChainIr()).dispatch(FlowCommand.Start("BK-VP-2", PIN_PROC, "alice", releaseId = "rel-pin-1"))

        val start = inTx { service.resolve(TaskViewRef(businessKey = "BK-VP-2", assignee = "alice", viewMode = "START")) }!!
        assertEquals(listOf("apply-info", "approval-opinion"), start.displayBlocks)
        assertEquals(listOf("apply-info", "approval-opinion"), start.editableBlocks, "发起面全块全编辑")

        val history = inTx { service.resolve(TaskViewRef(businessKey = "BK-VP-2", assignee = "alice", viewMode = "HISTORY")) }!!
        assertEquals(listOf("apply-info", "approval-opinion"), history.displayBlocks)
        assertTrue(history.editableBlocks.isEmpty(), "历史面恒只读")
    }

    @Test
    fun `视图解析 release 臂节点缺位——续第二臂节点绑定行`() {
        // manifest 只登记 task_other：解析 t1 落空 → 续 kx_node_binding 行臂
        inTx {
            rels.insertRelease(releaseRow(nodeBindings = manifestOf("task_other", listOf("apply-info" to "EDIT"))))
            rels.upsertNodeBinding(
                processDefKey = PIN_PROC,
                processVersion = 1,
                nodeKey = "t1",
                formKey = PIN_FORM,
                formVersion = 1,
                blocks =
                    buildJsonArray {
                        add(
                            buildJsonObject {
                                put("blockKey", "approval-opinion")
                                put("mode", "EDIT")
                            },
                        )
                    },
                at = PIN_NOW,
            )
        }
        val service = FlowViewResolutionService(store, relStub("BK-VP-3"), directoryOf(), rels)
        dispatcherOf(approvalChainIr()).dispatch(FlowCommand.Start("BK-VP-3", PIN_PROC, "alice", releaseId = "rel-pin-1"))
        val view = inTx { service.resolve(TaskViewRef(businessKey = "BK-VP-3", nodeKey = "t1", assignee = "alice")) }!!
        assertEquals(listOf("approval-opinion"), view.displayBlocks, "第二臂命中（绑定行块集）")
        assertEquals(listOf("approval-opinion"), view.editableBlocks)
    }

    @Test
    fun `视图解析 taskId 反查节点——任务锚替代 nodeKey 入参`() {
        inTx { rels.insertRelease(releaseRow()) }
        val service = FlowViewResolutionService(store, relStub("BK-VP-4"), directoryOf(), rels)
        dispatcherOf(approvalChainIr()).dispatch(FlowCommand.Start("BK-VP-4", PIN_PROC, "alice", releaseId = "rel-pin-1"))
        val taskId = inTx { store.loadInstance("BK-VP-4") }!!.tasks.single().id
        val view = inTx { service.resolve(TaskViewRef(businessKey = "BK-VP-4", taskId = taskId, assignee = "alice")) }!!
        assertEquals(listOf("apply-info", "approval-opinion"), view.displayBlocks)
        assertEquals(listOf("approval-opinion"), view.editableBlocks)
    }

    @Test
    fun `视图解析第三臂 IR 回落——无 release 无绑定行按发布版 IR 扩展`() {
        val service = FlowViewResolutionService(store, relStub("BK-VP-5"), directoryOf(), rels)
        dispatcherOf(approvalChainIr()).dispatch(FlowCommand.Start("BK-VP-5", PIN_PROC, "alice"))
        val view: SubmitView = inTx { service.resolve("BK-VP-5", "t1", "alice") }!!
        assertEquals(listOf("apply-info", "approval-opinion"), view.displayBlocks, "IR formBinding 块集")
        assertEquals(listOf("approval-opinion"), view.editableBlocks)
    }

    @Test
    fun `manifest 非数组形态——脏载体回落 IR 臂`() {
        inTx { rels.insertRelease(releaseRow(nodeBindings = JsonArray(emptyList())).copy(nodeBindings = JsonObject(emptyMap()))) }
        val service = FlowViewResolutionService(store, relStub("BK-VP-7"), directoryOf(), rels)
        dispatcherOf(approvalChainIr()).dispatch(FlowCommand.Start("BK-VP-7", PIN_PROC, "alice", releaseId = "rel-pin-1"))
        val view = inTx { service.resolve(TaskViewRef(businessKey = "BK-VP-7", nodeKey = "t1", assignee = "alice")) }!!
        assertEquals(listOf("apply-info", "approval-opinion"), view.displayBlocks, "非数组 manifest → IR 臂")
    }

    @Test
    fun `manifest 脏形态细目——块数组内非对象・空键・缺 mode・非数组块字段`() {
        val dirty =
            buildJsonArray {
                add(
                    buildJsonObject {
                        put("nodeKey", "t1")
                        put(
                            "blocks",
                            buildJsonArray {
                                add(kotlinx.serialization.json.JsonPrimitive("garbage")) // 非对象元素跳过
                                add(
                                    buildJsonObject {
                                        put("blockKey", "  ")
                                        put("mode", "EDIT")
                                    },
                                ) // 空键跳过
                                add(buildJsonObject { put("blockKey", "apply-info") }) // 缺 mode = VIEW（只读）
                            },
                        )
                    },
                )
                add(
                    buildJsonObject {
                        put("nodeKey", "t1")
                        put("blocks", "not-an-array")
                    },
                ) // 块字段非数组 → 空
            }
        inTx { rels.insertRelease(releaseRow(nodeBindings = dirty)) }
        val service = FlowViewResolutionService(store, relStub("BK-VP-9"), directoryOf(), rels)
        dispatcherOf(approvalChainIr()).dispatch(FlowCommand.Start("BK-VP-9", PIN_PROC, "alice", releaseId = "rel-pin-1"))
        val view = inTx { service.resolve(TaskViewRef(businessKey = "BK-VP-9", nodeKey = "t1", assignee = "alice")) }!!
        assertEquals(listOf("apply-info"), view.displayBlocks, "脏元素跳过，仅合法块留下")
        assertTrue(view.editableBlocks.isEmpty(), "缺 mode 的元素按只读（非 EDIT）")
    }

    @Test
    fun `绑定行块列非数组——空集回落 IR 臂`() {
        inTx {
            rels.upsertNodeBinding(
                processDefKey = PIN_PROC,
                processVersion = 1,
                nodeKey = "t1",
                formKey = PIN_FORM,
                formVersion = 1,
                blocks = JsonObject(emptyMap()),
                at = PIN_NOW,
            )
        }
        val service = FlowViewResolutionService(store, relStub("BK-VP-10"), directoryOf(), rels)
        dispatcherOf(approvalChainIr()).dispatch(FlowCommand.Start("BK-VP-10", PIN_PROC, "alice"))
        // 绑定行命中但块列非数组 → 空块集（display 回落结构块目录，editable 空）
        val view = inTx { service.resolve(TaskViewRef(businessKey = "BK-VP-10", nodeKey = "t1", assignee = "alice")) }!!
        assertEquals(listOf("apply-info", "approval-opinion"), view.displayBlocks, "空块集 → 结构块目录兜底")
        assertTrue(view.editableBlocks.isEmpty())
    }

    @Test
    fun `taskId 查无任务——节点缺席退化只读整表`() {
        val service = FlowViewResolutionService(store, relStub("BK-VP-11"), directoryOf(), rels)
        dispatcherOf(approvalChainIr()).dispatch(FlowCommand.Start("BK-VP-11", PIN_PROC, "alice"))
        val view = inTx { service.resolve(TaskViewRef(businessKey = "BK-VP-11", taskId = 999_999L, assignee = "alice")) }!!
        assertEquals(listOf("apply-info", "approval-opinion"), view.displayBlocks)
        assertTrue(view.editableBlocks.isEmpty(), "节点缺席 = 只读（不放开编辑）")
    }

    @Test
    fun `manifest 脏元素——非对象与缺 blockKey 元素跳过回落 IR 臂`() {
        val dirty =
            buildJsonArray {
                add(kotlinx.serialization.json.JsonPrimitive("garbage"))
                add(
                    buildJsonObject {
                        put("nodeKey", "t1")
                        put("blocks", buildJsonArray { add(buildJsonObject { put("mode", "EDIT") }) })
                    },
                )
            }
        inTx { rels.insertRelease(releaseRow(nodeBindings = dirty)) }
        val service = FlowViewResolutionService(store, relStub("BK-VP-8"), directoryOf(), rels)
        dispatcherOf(approvalChainIr()).dispatch(FlowCommand.Start("BK-VP-8", PIN_PROC, "alice", releaseId = "rel-pin-1"))
        val view = inTx { service.resolve(TaskViewRef(businessKey = "BK-VP-8", nodeKey = "t1", assignee = "alice")) }!!
        assertEquals(listOf("apply-info", "approval-opinion"), view.displayBlocks, "脏元素全跳 → IR 臂")
    }

    @Test
    fun `视图解析未知视角词与 rel 缺位——退化 TASK 语义与 null`() {
        inTx { rels.insertRelease(releaseRow()) }
        val service = FlowViewResolutionService(store, relStub("BK-VP-6"), directoryOf(), rels)
        dispatcherOf(approvalChainIr()).dispatch(FlowCommand.Start("BK-VP-6", PIN_PROC, "alice", releaseId = "rel-pin-1"))
        // 未知词归一 TASK（nodeKey 缺席 → 绑定缺席 → 整表单展示退化只读）
        val unknown = inTx { service.resolve(TaskViewRef(businessKey = "BK-VP-6", assignee = "alice", viewMode = "WHATEVER")) }!!
        assertEquals(listOf("apply-info", "approval-opinion"), unknown.displayBlocks)
        assertTrue(unknown.editableBlocks.isEmpty())
        // rel 缺位 → null（单据不存在语义）
        assertNull(inTx { service.resolve(TaskViewRef(businessKey = "BK-NO-SUCH", nodeKey = "t1", assignee = "alice")) })
    }

    /** rel 桩（单据 → (formKey, formVersion)；单测面只服务结构版本解析路径） */
    private fun relStub(businessKey: String): DocumentRelApiStub = DocumentRelApiStub().apply { register(businessKey, PIN_FORM, 1) }
}
