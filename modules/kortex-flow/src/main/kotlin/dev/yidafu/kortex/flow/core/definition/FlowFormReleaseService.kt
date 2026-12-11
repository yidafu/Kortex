package dev.yidafu.kortex.flow.core.definition

import dev.yidafu.kortex.common.actor.ActorSnapshot
import dev.yidafu.kortex.common.api.ErrorCodes
import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.common.api.audit.AuditEntry
import dev.yidafu.kortex.common.api.audit.AuditRecorder
import dev.yidafu.kortex.common.crypto.CryptoBox
import dev.yidafu.kortex.common.json.KJson
import dev.yidafu.kortex.design.api.FormReleaseArtifact
import dev.yidafu.kortex.design.api.FormReleasePort
import dev.yidafu.kortex.dispatch.api.CompiledRuleRef
import dev.yidafu.kortex.dispatch.api.DispatchRuleCompilePort
import dev.yidafu.kortex.dispatch.api.NodeDispatchSpec
import dev.yidafu.kortex.flow.api.CompileIssueValue
import dev.yidafu.kortex.flow.api.FlowApiErrorCodes
import dev.yidafu.kortex.flow.api.FlowFormReleasePort
import dev.yidafu.kortex.flow.api.NodeRuleRef
import dev.yidafu.kortex.flow.api.ReleaseDetailValue
import dev.yidafu.kortex.flow.api.ReleaseResultValue
import dev.yidafu.kortex.flow.api.ReleaseSummaryValue
import dev.yidafu.kortex.flow.core.kernel.FlowErrorCodes
import dev.yidafu.kortex.flow.core.kernel.command.TransactionExecutor
import dev.yidafu.kortex.flow.domain.repository.FlowFormReleaseRepository
import dev.yidafu.kortex.flow.domain.repository.FlowFormReleaseRow
import dev.yidafu.kortex.flow.domain.repository.ProcessDefinitionRepository
import dev.yidafu.kortex.message.api.KEvent
import dev.yidafu.kortex.message.api.KEventScope
import dev.yidafu.kortex.message.api.OutboxPublisher
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.Objects
import java.util.UUID
import kotlinx.datetime.Instant
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

/*
 * 联合发布编排服务（R15-4，kortex-flow 职责）：
 * 单事务 = 表单版本（FormReleasePort design 供给）+ 流程版本（publishInTx IR 编译）+ 分派规则版本
 * （DispatchRuleCompilePort dispatch 供给）+ kx_node_binding 行 + kx_flow_form_release 台账行 +
 * outbox/audit 同事务——任一子步失败全回滚（无半套版本、无孤儿 rule 版本、编译失败不落任何行）。
 * 事务边界 = [TransactionExecutor] 注入形（ProcessDraftService 同款——app 装配 ExposedTx 桥）；
 * 三端口实现均 MANDATORY 语义（零自开事务零自提交）。
 *
 * 幂等：idempotency_key UK 同键回放首结果；无键 + 已有发布基线 = 40981；并发发布 UK 23505 → 40981。
 * 草稿置发布基线：流程草稿消费后 clearDraft（CAS 防并发 PUT draft 丢稿），draft_version_no 计数器
 * 保留——下一轮无草稿复用 process_version（复用口径）。
 */

@Suppress("LongParameterList") // 依赖直注（参数打包躲 detekt 已废止；扇入过大即拆服务——联合发布编排 = 全协作者汇聚点，FormPublishService 同款口径）
class FlowFormReleaseService(
    private val releaseRepo: FlowFormReleaseRepository,
    private val defRepo: ProcessDefinitionRepository,
    private val draftService: ProcessDraftService,
    private val definitionService: FlowDefinitionService,
    /** design 供给端口（app 装配桥——缺位 = 50101 诚实可辨，非静默失败） */
    private val formRelease: FormReleasePort?,
    /** dispatch 供给端口（app 装配桥——缺位 = 50101） */
    private val dispatchCompile: DispatchRuleCompilePort?,
    private val outbox: OutboxPublisher,
    private val audit: AuditRecorder,
    private val tx: TransactionExecutor =
        object : TransactionExecutor {
            override fun <R> inTransaction(block: () -> R): R = block()
        },
) : FlowFormReleasePort {
    override fun release(
        formKey: String,
        idempotencyKey: String?,
        actor: String,
    ): ReleaseResultValue {
        // ① 幂等回放读（独立短事务——命中即回放，业务动作不重入；IdempotencyPort begin/complete 同款形态）
        val replayed =
            idempotencyKey?.let { key ->
                tx.inTransaction { releaseRepo.findByIdempotencyKey(key) }
            }
        if (replayed != null) return replayOf(replayed)
        // ② 无键 + 已有发布基线 = 40981（重复发布——兼容通道仅限首发）
        val baseline = tx.inTransaction { releaseRepo.latestReleaseVersion(formKey) }
        if (idempotencyKey == null && baseline != null) {
            throw KortexException(FlowErrorCodes.RELEASE_DUPLICATE, "表单已有发布基线且未携幂等键：$formKey")
        }
        // ③ 发布单事务（端口缺位 50101 在事务外判定——装配态不会随发布翻转）
        val formPort =
            formRelease ?: throw KortexException(ErrorCodes.NOT_IMPLEMENTED, "表单发布端口未装配——联合发布不可用")
        val dispatchPort =
            dispatchCompile ?: throw KortexException(ErrorCodes.NOT_IMPLEMENTED, "分派编译端口未装配——联合发布不可用")
        return tx.inTransaction {
            // 并发同键窗口 = ①预检 + idempotency_key UK 兜底（23505 全回滚——客户端重试后①命中回放）
            // 3b 表单侧（脏稿 +1 / 无脏稿复用——校验链同事务重跑）
            val formArtifact = formPort.publishForRelease(formKey, actor, nowOffset())
            // 3c 流程侧（approvalKey = design 侧单值绑定权威——缺绑 40412）
            val processDefKey =
                formArtifact.processDefKey
                    ?: throw KortexException(FlowApiErrorCodes.PROCESS_DEF_NOT_FOUND, "表单未绑定流程定义（先经④创建/绑定流程）：$formKey")
            val segment = processVersionSegment(processDefKey, actor)
            // 3d 分派规则版本（MANDATORY 同事务——任一 spec 失败抛异常全回滚；draft 扩展读面供源）
            // 两臂 draftXml 均非空（草稿原文或已发布回落——publish 基座缺失已在上段拦）
            val (draftBindings, draftDispatches) = ProcessDraftXml.readExtensions(segment.draftXml)
            val dispatchRefs =
                dispatchPort.compileForRelease(
                    formKey,
                    // nodeName 位在联合发布链上无供给（草稿扩展只带 nodeKey）——编译端口的人读名
                    // 因而恒回落 nodeKey（"流程表单 {formKey} / {nodeKey}"），键唯一性不受影响
                    draftDispatches.map { NodeDispatchSpec(it.nodeKey, null, it.specJson) },
                )
            val woDispatchRef =
                formArtifact.woDispatchSpec
                    ?.let { dispatchPort.compileWorkOrderForRelease(formKey, it) }
                    ?.let { NodeRuleRef(it.ruleKey, it.ruleVersion, it.multiPersonStrategy, it.fallbackChain) }
            // 3e release_version = max+1（INSERT-only 台账 latest；UK (form_key, release_version) 兜底并发）
            val releaseVersion = (releaseRepo.latestReleaseVersion(formKey) ?: 0) + 1
            val releaseId = UUID.randomUUID().toString()
            val nodeBindings = nodeBindingsJson(draftBindings, formArtifact.formVersion)
            val dispatchRefsJson = dispatchRefsJson(dispatchRefs)
            val tableVersionsJson = tableVersionsJson(formArtifact.tableVersions)
            val manifestHash =
                manifestHashOf(
                    formKey,
                    processDefKey,
                    releaseVersion,
                    formArtifact,
                    segment.processVersion,
                    segment.irHash,
                    nodeBindings,
                    dispatchRefsJson,
                    tableVersionsJson,
                    woDispatchRef,
                )
            val now = nowOffset()
            releaseRepo.insertRelease(
                FlowFormReleaseRow(
                    releaseId = releaseId,
                    formKey = formKey,
                    processDefKey = processDefKey,
                    releaseVersion = releaseVersion,
                    formVersion = formArtifact.formVersion,
                    processVersion = segment.processVersion,
                    tableVersions = formArtifact.tableVersions,
                    tableGroup = formArtifact.tableGroup,
                    blocks = formArtifact.blocks,
                    nodeBindings = nodeBindings,
                    dispatchRefs = dispatchRefsJson,
                    woDispatchRef = woDispatchRef,
                    irHash = segment.irHash,
                    manifestHash = manifestHash,
                    idempotencyKey = idempotencyKey,
                    publishedBy = actor,
                    publishedAt = now,
                ),
            )
            // 3f 节点绑定行落位（幂等 upsert——同版本重发幂等）
            for (binding in draftBindings) {
                releaseRepo.upsertNodeBinding(
                    processDefKey,
                    segment.processVersion,
                    binding.nodeKey,
                    formKey,
                    formArtifact.formVersion,
                    blocksJson(binding),
                    now,
                )
            }
            // 3g outbox 同事务入箱（零漏发语义）+ 审计
            emitReleased(formKey, processDefKey, releaseVersion, formArtifact.formVersion, segment.processVersion, manifestHash, actor)
            ReleaseResultValue(
                releaseVersion = releaseVersion,
                formVersion = formArtifact.formVersion,
                processVersion = segment.processVersion,
                irHash = segment.irHash,
                manifestHash = manifestHash,
                firstPublish = releaseVersion == 1,
                warnings = formArtifact.warnings + segment.warnings,
            )
        }
    }

    override fun validateForRelease(formKey: String): List<CompileIssueValue> =
        tx.inTransaction {
            // 流程键锚 = 表单绑定声明优先（publishConfig.approvalKey 经端口读）：首发前台账无行，
            // 而首发恰是编译错误最该被看见的时点——只读台账会让首发校验恒空集。
            // 声明缺位才回落台账最新行（存量表单 publishConfig 未回填的兼容臂）。
            val processDefKey =
                formRelease?.boundProcessDefKey(formKey)
                    ?: releaseRepo.latestProcessDefKey(formKey)
                    // 两锚皆空 = 表单未绑流程（design 侧 readiness ④ / #20 报，flow 臂空集诚实降级）
                    ?: return@inTransaction emptyList()
            val xml = draftService.draftXmlOf(processDefKey) ?: return@inTransaction emptyList()
            definitionService.validateCompile(processDefKey, xml)
        }

    override fun listReleases(
        formKey: String,
        page: Int,
        size: Int,
    ): Pair<List<ReleaseSummaryValue>, Long> =
        // 读自足事务（tx 注入形——REQUIRED 语义：编排事务内加入、直调自开；Exposed 裸查无事务
        // 上下文 = 50001 实证坑，web 薄层读路径同款教训）
        tx.inTransaction {
            val safePage = page.coerceAtLeast(1)
            val safeSize = size.coerceIn(1, 200)
            val (rows, total) = releaseRepo.listPage(formKey, safePage, safeSize)
            rows.map { it.toSummary() } to total
        }

    override fun releaseDetail(
        formKey: String,
        releaseVersion: Int,
    ): ReleaseDetailValue? = tx.inTransaction { releaseRepo.findByVersion(formKey, releaseVersion)?.toDetail() }

    // ------------------------------------------------------------ 内部装配

    /** 流程侧段产物（版本三件 + 草稿 XML 原文——3d 扩展读供源） */
    private data class ProcessSegment(
        val processVersion: Int,
        val irHash: String,
        val warnings: List<String>,
        val draftXml: String,
    )

    /** 流程版本段（3c——脏稿 = publishInTx + clearDraft CAS；无脏稿复用已发布 latest） */
    private fun processVersionSegment(
        processDefKey: String,
        actor: String,
    ): ProcessSegment {
        val def = defRepo.findDef(processDefKey)
        val rawDraft = def?.draftXml
        return if (!rawDraft.isNullOrBlank()) {
            val result = definitionService.publishInTx(processDefKey, rawDraft, "", actor)
            // XML 与 CAS 版本来自同一次读取；并发新稿不应被这次发布清除。
            defRepo.clearDraft(processDefKey, Objects.requireNonNull(def).draftVersionNo, actor, nowOffset())
            ProcessSegment(
                result.version,
                Objects.requireNonNull<String>(result.irHash),
                result.warnings,
                rawDraft,
            )
        } else {
            val latest =
                defRepo.latestPublishedVersion(processDefKey)
                    ?: throw KortexException(
                        FlowApiErrorCodes.PROCESS_DEF_NOT_FOUND,
                        "流程无已发布版本且无草稿——发布基座缺失：$processDefKey",
                    )
            ProcessSegment(latest.version, latest.irHash, emptyList(), latest.bpmnXml)
        }
    }

    /** 回放投影（warnings 为发布时诊断——回放非本次诊断，空集诚实注记）*/
    private fun replayOf(row: FlowFormReleaseRow): ReleaseResultValue =
        ReleaseResultValue(
            releaseVersion = row.releaseVersion,
            formVersion = row.formVersion,
            processVersion = row.processVersion,
            irHash = row.irHash,
            manifestHash = row.manifestHash,
            firstPublish = row.releaseVersion == 1,
            warnings = emptyList(),
        )

    private fun FlowFormReleaseRow.toSummary(): ReleaseSummaryValue =
        ReleaseSummaryValue(
            releaseVersion = releaseVersion,
            formVersion = formVersion,
            processVersion = processVersion,
            irHash = irHash,
            manifestHash = manifestHash,
            publishedBy = publishedBy,
            publishedAt = publishedAt,
        )

    private fun FlowFormReleaseRow.toDetail(): ReleaseDetailValue =
        ReleaseDetailValue(
            releaseId = releaseId,
            releaseVersion = releaseVersion,
            formKey = formKey,
            processDefKey = processDefKey,
            formVersion = formVersion,
            processVersion = processVersion,
            tableVersions = tableVersions,
            tableGroup = tableGroup,
            blocks = blocks,
            nodeBindings = nodeBindings,
            dispatchRefs = dispatchRefs,
            woDispatchRef = woDispatchRef,
            irHash = irHash,
            manifestHash = manifestHash,
            publishedBy = publishedBy,
            publishedAt = publishedAt,
        )

    /** nodeBindings manifest 段（`[{nodeKey, formVersion, blocks:[{blockKey, mode}]}]`——拷贝语义） */
    private fun nodeBindingsJson(
        bindings: List<DraftBinding>,
        formVersion: Int,
    ): JsonElement =
        buildJsonArray {
            bindings.forEach { binding ->
                add(
                    buildJsonObject {
                        put("nodeKey", binding.nodeKey)
                        put("formVersion", formVersion)
                        putJsonArray("blocks") {
                            binding.blocks.forEach { block ->
                                add(
                                    buildJsonObject {
                                        put("blockKey", block.blockKey)
                                        put("mode", block.mode)
                                    },
                                )
                            }
                        }
                    },
                )
            }
        }

    /** dispatchRefs manifest 段（CompiledRuleRef 投影）*/
    private fun dispatchRefsJson(refs: List<CompiledRuleRef>): JsonElement =
        buildJsonArray {
            refs.forEach { ref ->
                add(
                    buildJsonObject {
                        put("nodeKey", ref.nodeKey)
                        put("ruleKey", ref.ruleKey)
                        put("ruleVersion", ref.ruleVersion)
                        ref.multiPersonStrategy?.let { put("multiPersonStrategy", it) }
                        if (ref.fallbackChain.isNotEmpty()) {
                            putJsonArray("fallbackChain") { ref.fallbackChain.forEach { add(JsonPrimitive(it)) } }
                        }
                    },
                )
            }
        }

    /** tableVersions manifest 段（{tableName: structureVersion}） */
    private fun tableVersionsJson(tableVersions: Map<String, Int>): JsonElement =
        buildJsonObject {
            tableVersions.forEach { (name, version) -> put(name, version) }
        }

    /** manifest_hash = 五段拷贝 + 指针三件规范化 JSON SHA-256（不可变性锚——确定性序列化）*/
    @Suppress("LongParameterList") // hash 输入 = 规范化 JSON 字段平铺（锚字段即签名——收参数对象只加解包噪音）
    private fun manifestHashOf(
        formKey: String,
        processDefKey: String,
        releaseVersion: Int,
        formArtifact: FormReleaseArtifact,
        processVersion: Int,
        irHash: String,
        nodeBindings: JsonElement,
        dispatchRefs: JsonElement,
        tableVersions: JsonElement,
        woDispatchRef: NodeRuleRef?,
    ): String {
        val canonical =
            buildJsonObject {
                put("formKey", formKey)
                put("processDefKey", processDefKey)
                put("releaseVersion", releaseVersion)
                put("formVersion", formArtifact.formVersion)
                put("processVersion", processVersion)
                put("tableVersions", tableVersions)
                put("tableGroup", formArtifact.tableGroup)
                put("blocks", formArtifact.blocks)
                put("nodeBindings", nodeBindings)
                put("dispatchRefs", dispatchRefs)
                woDispatchRef?.let { put("woDispatchRef", KJson.default.encodeToJsonElement(NodeRuleRef.serializer(), it)) }
                put("irHash", irHash)
            }
        return CryptoBox.sha256Hex(canonical.toString().toByteArray(Charsets.UTF_8))
    }

    /** 出箱 + 审计同事务尾段（3g——零漏发语义 + FLOW_FORM_RELEASED 审计留痕） */
    @Suppress("LongParameterList") // 事件锚 + 审计 payload 锚平铺（确定性字段面——收参数对象只加解包噪音）
    private fun emitReleased(
        formKey: String,
        processDefKey: String,
        releaseVersion: Int,
        formVersion: Int,
        processVersion: Int,
        manifestHash: String,
        actor: String,
    ) {
        outbox.publish(releasedEvent(formKey, processDefKey, releaseVersion, formVersion, processVersion, actor))
        audit.record(
            AuditEntry(
                "FLOW_FORM_RELEASED",
                formKey,
                actor,
                buildJsonObject {
                    put("releaseVersion", releaseVersion)
                    put("processDefKey", processDefKey)
                    put("formVersion", formVersion)
                    put("processVersion", processVersion)
                    put("manifestHash", manifestHash)
                },
            ),
        )
    }

    /** flowform.released 出箱事件（事件词表随 MessageEvents 既有族扩展位——确定性 payload 三键） */
    @Suppress("LongParameterList") // payload 三键 + 事件锚平铺（确定性事件字段面——收参数对象只加解包噪音）
    private fun releasedEvent(
        formKey: String,
        processDefKey: String,
        releaseVersion: Int,
        formVersion: Int,
        processVersion: Int,
        actor: String,
    ): KEvent =
        KEvent(
            eventId = UUID.randomUUID().toString(),
            eventType = "flowform.released",
            occurredAt = Instant.fromEpochMilliseconds(System.currentTimeMillis()),
            actor = ActorSnapshot(username = actor),
            scope = KEventScope(businessKey = formKey, formKey = formKey),
            payload =
                buildJsonObject {
                    put("formKey", formKey)
                    put("processDefKey", processDefKey)
                    put("releaseVersion", releaseVersion)
                    put("formVersion", formVersion)
                    put("processVersion", processVersion)
                },
        )

    private fun blocksJson(binding: DraftBinding): JsonElement =
        buildJsonArray {
            binding.blocks.forEach { block ->
                add(
                    buildJsonObject {
                        put("blockKey", block.blockKey)
                        put("mode", block.mode)
                    },
                )
            }
        }

    private fun nowOffset(): OffsetDateTime = OffsetDateTime.now(ZoneOffset.UTC)
}
