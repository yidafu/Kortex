package dev.yidafu.kortex.flow.core.definition

import dev.yidafu.kortex.common.api.ErrorCode
import dev.yidafu.kortex.common.api.ErrorCodes
import dev.yidafu.kortex.common.api.FieldIssue
import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.common.json.KJson
import dev.yidafu.kortex.common.spi.SpiRegistry
import dev.yidafu.kortex.common.spi.SpiTypeKeys
import dev.yidafu.kortex.flow.api.CompileIssueValue
import dev.yidafu.kortex.flow.api.FlowFormDirectoryPort
import dev.yidafu.kortex.flow.api.ReplaySafeServiceTaskInvoker
import dev.yidafu.kortex.flow.api.ServiceTaskInvokeResult
import dev.yidafu.kortex.flow.core.definition.ir.FormBindingIr
import dev.yidafu.kortex.flow.core.definition.ir.IrNode
import dev.yidafu.kortex.flow.core.definition.ir.NodeType
import dev.yidafu.kortex.flow.core.definition.ir.ProcessIr
import dev.yidafu.kortex.flow.core.definition.ir.ServiceTaskCarrierIr
import dev.yidafu.kortex.flow.core.definition.ir.VersionPolicyIr
import dev.yidafu.kortex.flow.core.kernel.FlowErrorCodes
import dev.yidafu.kortex.flow.core.kernel.command.TransactionExecutor
import dev.yidafu.kortex.flow.core.kernel.ports.DefinitionSnapshotPort
import dev.yidafu.kortex.flow.core.kernel.ports.FlowClock
import dev.yidafu.kortex.flow.core.kernel.ports.PublishedDefinition
import dev.yidafu.kortex.flow.domain.repository.FlowFormReleaseRepository
import dev.yidafu.kortex.flow.domain.repository.FlowInstanceUsageRepository
import dev.yidafu.kortex.flow.domain.repository.ProcessDefRow
import dev.yidafu.kortex.flow.domain.repository.ProcessDefinitionRepository
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/*
 * F1 定义资产 + 发布管线（一期最小面：无画布无草稿轴，定义 = BPMN XML
 * 直发）：
 *   编译（ProcessCompilerPort，V1/V4/V5 本地族）→ 发布管线 V2 跨域族（[PublishBindingValidator]：
 *   引用表单存在/停用/版本锚定/发起节点必绑/块引用存在性）→ formVersion 发布回填（FOLLOW_LATEST 钉
 *   最新已发布版）→ 三元快照落库（kx_process_publish_snapshot INSERT-only）→ 版本行 + 定义态推进。
 * 校验零 ERROR 才落任何行（编译失败 = 42271/42304 + issues）。
 */

/** 发布管线 V2/V3 跨域校验（编译器本地族之外——表单目录三态 + R13 块引用存在性 + 发起节点绑定 + 服务任务 SPI 键备案） */
class PublishBindingValidator(
    private val directory: FlowFormDirectoryPort,
    /** SPI 键备案查源（T1 serviceTask——noop 内置短路免查，V3 三态口径：不存在 ERROR） */
    private val spiRegistry: SpiRegistry? = null,
) {
    /** @return issue 列表（ERROR 拦发布；WARNING 不阻断——保存档口径同型） */
    fun validate(ir: ProcessIr): List<CompileIssue> {
        val issues = mutableListOf<CompileIssue>()
        // 发起节点必绑发起表单（PUBLISH 档 ERROR）
        ir.nodes
            .filter { it.type == NodeType.START && it.parentKey == null }
            .forEach { start ->
                if (start.formBinding == null) {
                    issues += CompileIssue("V2_START_BINDING", CompileIssueLevel.ERROR, start.key, "发起节点未绑发起表单（kortex:formBinding 缺失）")
                }
            }
        ir.nodes.forEach { node -> node.formBinding?.let { validateBinding(node, it, issues) } }
        ir.nodes.forEach { node -> validateServiceTask(node, issues) }
        return issues
    }

    /**
     * T1 服务任务 SPI 键备案（171 V3 行）：carrier=SPI ∧ spiTypeKey≠noop ∧
     * 注册表缺席 → ERROR。目录端口缺位（spiRegistry null）= 降级跳过（内核单测 / 差分驱动器面；
     * 生产装配恒供——FlowWiring 注入）。
     */
    private fun validateServiceTask(
        node: IrNode,
        issues: MutableList<CompileIssue>,
    ) {
        val st = node.serviceTask ?: return
        if (st.carrier == ServiceTaskCarrierIr.HTTP) {
            issues += CompileIssue("V3_SERVICE_TASK_HTTP_SYNC", CompileIssueLevel.ERROR, node.key, "HTTP 服务任务不得在流程事务内同步执行")
            return
        }
        val registry = spiRegistry ?: return
        val key = st.spiTypeKey ?: return
        if (key != ServiceTaskInvokeResult.BUILTIN_KEY &&
            registry.lookup<Any>(SpiTypeKeys.SERVICE_TASK, key)?.implementation !is ReplaySafeServiceTaskInvoker
        ) {
            issues +=
                CompileIssue(
                    "V3_SERVICE_TASK_SPI_NOT_REGISTERED",
                    CompileIssueLevel.ERROR,
                    node.key,
                    "服务任务 SPI 键未备案（typeKey = ${SpiTypeKeys.SERVICE_TASK}）：$key",
                )
        }
    }

    private fun validateBinding(
        node: IrNode,
        binding: FormBindingIr,
        issues: MutableList<CompileIssue>,
    ) {
        val ref = directory.resolve(binding.formKey)
        val missing =
            when {
                ref == null -> {
                    CompileIssue("V2_FORM_MISSING", CompileIssueLevel.ERROR, node.key, "引用表单不存在：${binding.formKey}")
                }

                ref.disabled -> {
                    CompileIssue("V2_FORM_DISABLED", CompileIssueLevel.ERROR, node.key, "引用表单已停用：${binding.formKey}")
                }

                ref.publishedVersion == null -> {
                    CompileIssue("V2_FORM_NOT_PUBLISHED", CompileIssueLevel.WARNING, node.key, "引用表单未发布：${binding.formKey}")
                }

                else -> {
                    null
                }
            }
        val publishedVersion = ref?.publishedVersion
        if (missing != null) {
            issues += missing
            return
        }
        // 版本锚定：FIXED = 钉 fixedVersion 的块目录；FOLLOW_LATEST = 最新已发布版（发布回填源）
        val fixed = binding.fixedVersion
        val targetVersion =
            when (binding.versionPolicy) {
                VersionPolicyIr.FIXED -> fixed
                VersionPolicyIr.FOLLOW_LATEST -> publishedVersion
            }
        val blocks = targetVersion?.let { directory.blocksOf(binding.formKey, it) }
        when {
            // FIXED 缺 fixedVersion = 编译器 V2_VERSION_POLICY 已拦（ERROR），此处防御跳过
            targetVersion == null -> {
                Unit
            }

            blocks == null -> {
                issues +=
                    CompileIssue(
                        "V2_FORM_VERSION_MISSING",
                        CompileIssueLevel.ERROR,
                        node.key,
                        "锚定版本不存在：${binding.formKey}#$targetVersion（versionPolicy = ${binding.versionPolicy}）",
                    )
            }

            // R13 块引用存在性：引用块 key ∈ 目标 form_version 块目录，缺一即发布 ERROR（含可编辑集 ⊆ 结构）
            else -> {
                binding.blocks
                    .filter { it.blockKey !in blocks }
                    .forEach { blockRef ->
                        issues +=
                            CompileIssue(
                                "V2_BLOCK_MISSING",
                                CompileIssueLevel.ERROR,
                                node.key,
                                "引用块不存在于 ${binding.formKey}#$targetVersion 块目录：${blockRef.blockKey}",
                            )
                    }
            }
        }
    }
}

/**
 * 定义资产 + 发布管线服务（app 装配实例化——纯 Kotlin 无 Spring 注解，事务边界随调用方）。
 */
@Suppress("LongParameterList") // 发布管线依赖束（仓 + 编译器 + 目录 + 绑定校验 + 时钟 + 事务 + 在途读面）——参数打包口径同装配根
class FlowDefinitionService(
    private val repo: ProcessDefinitionRepository,
    private val compiler: ProcessCompilerPort,
    private val directory: FlowFormDirectoryPort,
    private val bindingValidator: PublishBindingValidator,
    private val clock: FlowClock,
    /** 发布/创建/状态变更事务边界（发布 = 编译 + 校验 + 版本/快照/定义态多表写——单事务 I1 语义） */
    private val tx: TransactionExecutor =
        object : TransactionExecutor {
            override fun <R> inTransaction(block: () -> R): R = block()
        },
    /** 在途实例存在性读仓（无状态读面，缺省即真身；装配根注入同一 bean）——发布响应据此报真话 */
    private val usage: FlowInstanceUsageRepository = FlowInstanceUsageRepository(),
) {
    /** 创建定义（键不可复用——uk_process_def_key 含已删除行；键冲突 = 40901 平台通用段） */
    fun createDefinition(
        defKey: String,
        name: String,
        categoryKey: String? = null,
        source: String = "CUSTOM",
        actor: String,
    ): ProcessDefRow =
        tx.inTransaction {
            repo.findDef(defKey)?.let { throw KortexException(ErrorCodes.STATE_CONFLICT, "定义键已存在：$defKey") }
            repo.insertDef(defKey, name, categoryKey, source, actor, nowOffset())
            requireNotNull(repo.findDef(defKey))
        }

    /** 定义级挂起 / 激活（M4①——仅阻新发起；在途不受影响） */
    fun changeStatus(
        defKey: String,
        toStatus: String,
        actor: String,
    ) {
        tx.inTransaction {
            val def = requireDef(defKey)
            if (!repo.casStatus(defKey, def.versionNo, toStatus, actor, nowOffset())) {
                throw KortexException(ErrorCodes.STATE_CONFLICT, "定义状态并发变更冲突：$defKey")
            }
        }
    }

    /**
     * 作者面「挂起」动作（协议层的 SUSPEND 意图 → 定义态词表在此落地一次；
     * 词表常量属 domain，协议层不得直引——否则动作与态值的对应关系散成两处）。
     */
    fun suspendDefinition(
        defKey: String,
        actor: String,
    ) = changeStatus(defKey, ProcessDefRow.STATUS_SUSPENDED, actor)

    /** 作者面「启用」动作（同 [suspendDefinition] 的映射单源理由） */
    fun activateDefinition(
        defKey: String,
        actor: String,
    ) = changeStatus(defKey, ProcessDefRow.STATUS_PUBLISHED, actor)

    /**
     * 发布（V1–V5 ERROR 阻断 + V2 跨域族 → 三元快照；编译失败 = 42271 / 42304 + issues，不落任何行）。
     * formVersion 发布回填：FOLLOW_LATEST 钉最新已发布 form_version（运行时零 FOLLOW_LATEST 解析）。
     * `compilerVersion` 只是兼容兜底位——真值取编译器自报的 `CompilationOutcome.compilerVersion`，
     * 调用方不必（也不该）自报版本号，故留缺省。
     */
    @Suppress("LongMethod") // 发布管线步序原文（编译→校验→回填→落库单事务叙事，拆段割裂）
    fun publish(
        defKey: String,
        bpmnXml: String,
        compilerVersion: String = "",
        actor: String,
    ): PublishResult = tx.inTransaction { publishInTx(defKey, bpmnXml, compilerVersion, actor) }

    /**
     * 校验唯一源（R15-4 流程可编译段——编译器本地族 V1–V6 + V2 跨域族 + IR 生成，零落行）：
     * 显式校验端点与发布管线同吃这条，禁第二处「自己 compile + 自己 validate」的双源。
     * 定义不存在 = 40412（谈不上校验）。issue 原样出，含 `elementId`——作者面按它把 V4 连线问题
     * 内联到具体连线，投影时不得丢。
     */
    fun validate(
        defKey: String,
        bpmnXml: String,
    ): List<CompileIssue> {
        // 定义存在性是一条读库判定：本方法既被同事务的联合发布链调用，也被 HTTP 校验端点直接调用，
        // 后者没有既成事务——在方法内开只读事务（嵌套调用随外层传播，不改变发布链的单事务语义）。
        tx.inTransaction { requireDef(defKey) }
        val outcome = compiler.compile(bpmnXml, CompilerOptions(expectedProcessKey = defKey))
        return outcome.issues + bindingValidator.validate(outcome.ir ?: irStub(defKey))
    }

    /** 发布档编译只读校验（[validate] 的三元直投——联合发布链消费源，不需要 elementId） */
    internal fun validateCompile(
        defKey: String,
        bpmnXml: String,
    ): List<CompileIssueValue> = validate(defKey, bpmnXml).map { CompileIssueValue(it.rule, it.level.name, it.message) }

    /** IR 缺位臂的占位 IR（V2 跨域校验仍需 IR 载体——PARSE 失败时 issues 已含 PARSE ERROR，校验结果以此为准） */
    private fun irStub(defKey: String): ProcessIr =
        ProcessIr(
            ProcessIr.CURRENT_VERSION,
            defKey,
            emptyList(),
            emptyList(),
        )

    internal fun publishInTx(
        defKey: String,
        bpmnXml: String,
        compilerVersion: String,
        actor: String,
    ): PublishResult {
        requireDef(defKey)
        val outcome = compiler.compile(bpmnXml, CompilerOptions(expectedProcessKey = defKey))
        val parseFailed = outcome.issues.any { it.rule.startsWith("PARSE") }
        if (parseFailed) throw publishFailed(FlowErrorCodes.BPMN_INVALID, outcome.issues)
        val ir =
            outcome.ir ?: throw publishFailed(FlowErrorCodes.PUBLISH_VALIDATION, outcome.issues)
        val bindingIssues = bindingValidator.validate(ir)
        if (bindingIssues.any { it.level == CompileIssueLevel.ERROR }) {
            throw publishFailed(FlowErrorCodes.PUBLISH_VALIDATION, outcome.issues + bindingIssues)
        }
        val warnings = (outcome.issues + bindingIssues).filter { it.level == CompileIssueLevel.WARNING }.map { it.message }

        // formVersion 发布回填（FOLLOW_LATEST → 最新已发布版；FIXED → fixedVersion——未发布 WARN 下
        // publishedVersion = null，回填保形 null，运行态 START 侧按快照缺位拒绝）
        val resolved =
            ir.copy(
                nodes =
                    ir.nodes.map { node ->
                        node.formBinding?.let { node.copy(formBinding = backfillVersion(node, it)) } ?: node
                    },
            )
        val now = nowOffset()
        // 首次发布在落版本行之前观测：本事务自己写下的行不得改写「发布前有没有版本」这个事实
        val priorVersionRows = repo.countVersions(defKey)
        val version = repo.nextVersion(defKey)
        // 编译器版本 = 实现自报真值（CompilationOutcome.compilerVersion），形参缺省位作兼容兜底
        repo.insertVersion(
            defKey,
            version,
            bpmnXml,
            resolved,
            outcome.irHash.orEmpty(),
            outcome.compilerVersion.ifBlank {
                compilerVersion
            },
            now,
            actor,
        )
        repo.insertSnapshot(defKey, version, snapshotJson(resolved), referencesJson(resolved), outcome.irHash.orEmpty(), now)
        if (!repo.casStatus(defKey, requireDef(defKey).versionNo, ProcessDefRow.STATUS_PUBLISHED, actor, now)) {
            throw KortexException(ErrorCodes.STATE_CONFLICT, "定义状态并发变更冲突：$defKey")
        }
        return PublishResult(
            defKey,
            version,
            outcome.irHash,
            warnings,
            firstPublish = priorVersionRows == 0L,
            hasInFlightInstances = usage.existsActiveInstanceOfDef(defKey),
        )
    }

    // ------------------------------------------------------------ 内部装配

    private fun backfillVersion(
        @Suppress("UnusedParameter") node: IrNode,
        binding: FormBindingIr,
    ): FormBindingIr =
        when (binding.versionPolicy) {
            VersionPolicyIr.FIXED -> binding.copy(formVersion = binding.fixedVersion)
            VersionPolicyIr.FOLLOW_LATEST -> binding.copy(formVersion = directory.resolve(binding.formKey)?.publishedVersion)
        }

    private fun snapshotJson(ir: ProcessIr): JsonElement =
        KJson.default.encodeToJsonElement(
            PublishSnapshot.serializer(),
            PublishSnapshot(
                nodes =
                    ir.nodes
                        .filter { it.formBinding?.formVersion != null }
                        .associate { node ->
                            val binding = checkNotNull(node.formBinding)
                            node.key to
                                NodeSnapshot(
                                    formKey = binding.formKey,
                                    formVersion = checkNotNull(binding.formVersion),
                                    schemaVersions = tableVersionsOf(binding.formKey),
                                )
                        },
                flowConfig =
                    FlowConfigSnapshot(
                        revokeEnabled = ir.flowConfig.recallEnabled,
                        transferredHandlerVisibility = ir.flowConfig.transferredHandlerVisibility.name,
                    ),
            ),
        )

    private fun referencesJson(ir: ProcessIr): JsonElement =
        buildJsonObject {
            val formRefs =
                ir.nodes
                    .mapNotNull { it.formBinding?.formKey }
                    .distinct()
            putJsonObject("forms") {
                formRefs.forEach { formKey -> put(formKey, buildJsonObject { put("formKey", formKey) }) }
            }
        }

    private fun tableVersionsOf(formKey: String): Map<String, Int> = directory.resolve(formKey)?.tableVersions.orEmpty()

    private fun requireDef(defKey: String): ProcessDefRow =
        repo.findDef(defKey) ?: throw KortexException(FlowErrorCodes.DEF_NOT_FOUND, "定义不存在：$defKey")

    private fun publishFailed(
        code: ErrorCode,
        issues: List<CompileIssue>,
    ): KortexException =
        KortexException(
            code,
            "发布校验未通过（${code.code}）：${issues.count { it.level == CompileIssueLevel.ERROR }} 项 ERROR",
            issues.map { FieldIssue(field = "${it.rule}#${it.elementId ?: "-"}", message = it.message) },
        )

    private fun nowOffset(): OffsetDateTime =
        OffsetDateTime.ofInstant(Instant.ofEpochMilli(clock.now().toEpochMilliseconds()), ZoneOffset.UTC)
}

/**
 * 发布定义装载端口实现（内核 DefinitionSnapshotPort 供给方——START 钉 IR + 定义态守卫 40951）。
 */
class FlowDefinitionSnapshotPort(
    private val repo: ProcessDefinitionRepository,
    private val releases: FlowFormReleaseRepository,
) : DefinitionSnapshotPort {
    override fun publishedForRelease(
        defKey: String,
        releaseId: String,
    ): PublishedDefinition? {
        val release = releases.findByReleaseId(releaseId)?.takeIf { it.processDefKey == defKey } ?: return null
        val def = repo.findDef(defKey) ?: return null
        val version = repo.findVersion(defKey, release.processVersion) ?: return null
        return PublishedDefinition(version.version, version.ir, def.suspended)
            .takeIf { version.publishedAt != null && version.irHash == release.irHash }
    }

    override fun latestPublished(defKey: String): PublishedDefinition? {
        val def = repo.findDef(defKey) ?: return null
        val versionRow = repo.latestPublishedVersion(defKey) ?: return null
        return PublishedDefinition(version = versionRow.version, ir = versionRow.ir, suspended = def.suspended)
    }
}
