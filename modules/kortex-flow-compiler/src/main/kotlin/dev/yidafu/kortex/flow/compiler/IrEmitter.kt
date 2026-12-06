package dev.yidafu.kortex.flow.compiler

import dev.yidafu.kortex.flow.core.definition.CompileIssue
import dev.yidafu.kortex.flow.core.definition.CompileIssueLevel
import dev.yidafu.kortex.flow.core.definition.ir.ApprovalIr
import dev.yidafu.kortex.flow.core.definition.ir.ApprovalPolicyIr
import dev.yidafu.kortex.flow.core.definition.ir.AssigneeIr
import dev.yidafu.kortex.flow.core.definition.ir.BlockRefIr
import dev.yidafu.kortex.flow.core.definition.ir.ConditionIr
import dev.yidafu.kortex.flow.core.definition.ir.FlowConfigIr
import dev.yidafu.kortex.flow.core.definition.ir.FormBindingIr
import dev.yidafu.kortex.flow.core.definition.ir.IrEdge
import dev.yidafu.kortex.flow.core.definition.ir.IrNode
import dev.yidafu.kortex.flow.core.definition.ir.NodeType
import dev.yidafu.kortex.flow.core.definition.ir.OperationsIr
import dev.yidafu.kortex.flow.core.definition.ir.ProcessIr
import dev.yidafu.kortex.flow.core.definition.ir.RejectModeIr
import dev.yidafu.kortex.flow.core.definition.ir.ServiceTaskCarrierIr
import dev.yidafu.kortex.flow.core.definition.ir.ServiceTaskFailureModeIr
import dev.yidafu.kortex.flow.core.definition.ir.ServiceTaskIr
import dev.yidafu.kortex.flow.core.definition.ir.TimeoutIr
import dev.yidafu.kortex.flow.core.definition.ir.TimerIr
import dev.yidafu.kortex.flow.core.definition.ir.TransferredHandlerVisibilityIr
import dev.yidafu.kortex.flow.core.definition.ir.VersionPolicyIr

/**
 * IR 发射器（§2.4 两段式第二段：ParsedProcess → [ProcessIr]，仅发布期）。
 *
 * - 值域随映射单源判定（[AttrParsers]）：非法值记 issue + 落缺省（发布档被 ERROR 拦截不落库；
 *   保存档 WARNING 降级后缺省值落 IR——草稿语义）；
 * - 扩展字段逐项 typed（不存 XML 片段）；布局（DI / 坐标）不进 IR（FL9）；
 * - 节点 / 边保持文档序（确定性 ir_hash 的序基础）；key 保持 BPMN element id。
 */
internal object IrEmitter {
    /** 发射产物：IR 恒产出（值域容错），携 V2 绑定值域 / SUBSET 属性值域 issue */
    fun emit(
        parsed: ParsedProcess,
        issues: MutableList<CompileIssue>,
    ): ProcessIr {
        val defaults =
            parsed.nodes
                .mapNotNull { node -> node.defaultFlowId?.let { node.id to it } }
                .toMap()
        val nodes = parsed.nodes.map { toIrNode(it, issues) }
        val edges = parsed.flows.map { toIrEdge(it, defaults[it.sourceRef]) }
        return ProcessIr(
            irVersion = ProcessIr.CURRENT_VERSION,
            processKey = parsed.processKey.orEmpty(),
            nodes = nodes,
            edges = edges,
            flowConfig = toFlowConfig(parsed.flowConfig, issues),
        )
    }

    private fun toIrNode(
        node: ParsedNode,
        issues: MutableList<CompileIssue>,
    ): IrNode {
        val ext = node.ext
        val formBinding = ext?.formBinding?.let { toFormBinding(it, node.id, issues) }
        return when (node.kind) {
            NodeKind.START_EVENT -> {
                baseNode(node, NodeType.START).copy(formBinding = formBinding)
            }

            NodeKind.END_EVENT -> {
                baseNode(node, NodeType.END).copy(terminate = node.terminate)
            }

            NodeKind.EXCLUSIVE_GATEWAY -> {
                baseNode(node, NodeType.EXCLUSIVE_GATEWAY)
            }

            NodeKind.PARALLEL_GATEWAY -> {
                baseNode(node, NodeType.PARALLEL_GATEWAY)
            }

            NodeKind.SUBPROCESS -> {
                baseNode(node, NodeType.SUBPROCESS)
            }

            NodeKind.USER_TASK -> {
                toUserTaskNode(node, formBinding, issues)
            }

            NodeKind.SERVICE_TASK -> {
                toServiceTaskNode(node, issues)
            }

            NodeKind.BOUNDARY_EVENT -> {
                baseNode(node, NodeType.BOUNDARY_TIMER)
                    .copy(
                        attachedTo = node.attachedTo,
                        cancelActivity = AttrParsers.parseBoolStrict(node.cancelActivityRaw ?: DEFAULT_CANCEL_ACTIVITY),
                        timer = node.timerDuration?.let { TimerIr(it) },
                    )
            }

            NodeKind.INTERMEDIATE_CATCH_EVENT -> {
                baseNode(node, NodeType.INTERMEDIATE_TIMER)
                    .copy(timer = node.timerDuration?.let { TimerIr(it) })
            }
        }
    }

    private fun toUserTaskNode(
        node: ParsedNode,
        formBinding: FormBindingIr?,
        issues: MutableList<CompileIssue>,
    ): IrNode {
        val ext = node.ext
        val type = if (node.mi) NodeType.MI_TASK else NodeType.USER_TASK
        val assignee = ext?.assignee?.let { toAssignee(it) }
        val timeout = ext?.timeoutAction?.let { TimeoutIr(AttrParsers.parseTimeoutActions(it["actions"]).orEmpty()) }
        val messageRuleKeys = ext?.messageRuleKeys?.let { AttrParsers.splitCsv(it["keys"]) }.orEmpty()
        val operations = ext?.operations?.let { toOperations(it, node.id, issues) }
        val approval = if (node.mi) toApproval(node) else null
        return baseNode(node, type).copy(
            formBinding = formBinding,
            assignee = assignee,
            approval = approval,
            timeout = timeout,
            messageRuleKeys = messageRuleKeys,
            operations = operations,
        )
    }

    private fun baseNode(
        node: ParsedNode,
        type: NodeType,
    ): IrNode =
        IrNode(
            key = node.id,
            type = type,
            parentKey = node.parentKey,
            name = node.name,
        )

    /**
     * T1 服务任务（§2.3 serviceTask 卡——原仓 kortex:serviceTask 属性族收编，M11 §4.11 口径）：
     * 静态值域六规则（V3_SERVICE_TASK_*）；SPI 键存在性 = 跨域目录三态，归发布管线
     * PublishBindingValidator（V3_SERVICE_TASK_SPI_NOT_REGISTERED），此处只判静态携行面。
     */
    private fun toServiceTaskNode(
        node: ParsedNode,
        issues: MutableList<CompileIssue>,
    ): IrNode {
        val attrs = node.ext?.serviceTask
        var carrier = ServiceTaskCarrierIr.SPI
        val rawCarrier = attrs?.get("carrier")
        if (rawCarrier != null) {
            val parsed = AttrParsers.parseServiceTaskCarrier(rawCarrier)
            if (parsed == null) {
                issues += issue("V3_SERVICE_TASK_CARRIER", node.id, "carrier 值域外（SPI / HTTP）：$rawCarrier")
            } else {
                carrier = parsed
            }
        }
        val spiTypeKey = attrs?.get("spiTypeKey")?.takeIf { it.isNotBlank() }
        if (carrier == ServiceTaskCarrierIr.SPI && spiTypeKey == null) {
            issues += issue("V3_SERVICE_TASK_SPI_KEY", node.id, "SPI 载体需 spiTypeKey（noop 内置或注册键）")
        }
        val url = attrs?.get("url")?.takeIf { it.isNotBlank() }
        if (carrier == ServiceTaskCarrierIr.HTTP && url == null) {
            issues += issue("V3_SERVICE_TASK_HTTP_URL", node.id, "HTTP 载体需 url")
        }
        var timeoutMs = 3000
        val rawTimeout = attrs?.get("timeoutMs")
        if (rawTimeout != null) {
            val parsed = AttrParsers.parseInt(rawTimeout)
            if (parsed == null || parsed <= 0) {
                issues += issue("V3_SERVICE_TASK_TIMEOUT", node.id, "timeoutMs 非正整数：$rawTimeout")
            } else {
                timeoutMs = parsed
            }
        }
        var retryCount = 0
        val rawRetry = attrs?.get("retryCount")
        if (rawRetry != null) {
            val parsed = AttrParsers.parseInt(rawRetry)
            // 上界闸（2026-12-06 评审 F6）：同步直执在命令事务内——retryCount 无上界时单命令可串行
            // 万级 HTTP（timeoutMs 有钳而 retryCount 无钳的不对称），并放大 CAS 冲突重试的重放面
            if (parsed == null || parsed < 0 || parsed > SERVICE_TASK_RETRY_MAX) {
                issues +=
                    issue(
                        "V3_SERVICE_TASK_RETRY",
                        node.id,
                        "retryCount 须为 0–$SERVICE_TASK_RETRY_MAX 整数（命令事务内同步重试，上界防事务长挂）：$rawRetry",
                    )
            } else {
                retryCount = parsed
            }
        }
        var failureMode = ServiceTaskFailureModeIr.CONTINUE
        val rawFailureMode = attrs?.get("failureMode")
        if (rawFailureMode != null) {
            val parsed = AttrParsers.parseServiceTaskFailureMode(rawFailureMode)
            if (parsed == null || parsed == ServiceTaskFailureModeIr.ROUTE) {
                issues +=
                    issue(
                        "V3_SERVICE_TASK_FAILURE_MODE",
                        node.id,
                        "failureMode 值域外（首批仅 CONTINUE；ROUTE 随错误边界批启用）：$rawFailureMode",
                    )
            } else {
                failureMode = parsed
            }
        }
        return baseNode(node, NodeType.SERVICE_TASK)
            .copy(
                serviceTask =
                    ServiceTaskIr(
                        carrier = carrier,
                        spiTypeKey = spiTypeKey,
                        url = url,
                        method = attrs?.get("method")?.takeIf { it.isNotBlank() } ?: "POST",
                        timeoutMs = timeoutMs,
                        retryCount = retryCount,
                        requestMapping = attrs?.get("requestMapping"),
                        responseMapping = attrs?.get("responseMapping"),
                        failureMode = failureMode,
                    ),
            )
    }

    /** V2 绑定值域：formKey 必携；versionPolicy 非法 / FIXED 缺 fixedVersion / fixedVersion 非整数 */
    private fun toFormBinding(
        attrs: Map<String, String>,
        nodeId: String,
        issues: MutableList<CompileIssue>,
    ): FormBindingIr? {
        val formKey = attrs["formKey"]
        if (formKey.isNullOrBlank()) {
            issues += issue("V2_FORM_KEY", nodeId, "kortex:formBinding 缺 formKey")
            return null
        }
        var policy = VersionPolicyIr.FOLLOW_LATEST
        val rawPolicy = attrs["versionPolicy"]
        if (rawPolicy != null) {
            val parsed = AttrParsers.parseVersionPolicy(rawPolicy)
            if (parsed == null) {
                issues += issue("V2_VERSION_POLICY", nodeId, "versionPolicy 值域外（FIXED / FOLLOW_LATEST）：$rawPolicy")
            } else {
                policy = parsed
            }
        }
        var fixedVersion: Int? = null
        val rawFixed = attrs["fixedVersion"]
        if (rawFixed != null) {
            val parsed = AttrParsers.parseInt(rawFixed)
            if (parsed == null) {
                issues += issue("V2_VERSION_POLICY", nodeId, "fixedVersion 非整数：$rawFixed")
            } else {
                fixedVersion = parsed
            }
        }
        if (policy == VersionPolicyIr.FIXED && fixedVersion == null) {
            issues += issue("V2_VERSION_POLICY", nodeId, "versionPolicy = FIXED 必携 fixedVersion（禁止静默降级 FOLLOW_LATEST）")
        }
        return FormBindingIr(
            formKey = formKey,
            formVersion = null,
            versionPolicy = policy,
            fixedVersion = fixedVersion,
            blocks = toBlockRefs(attrs, nodeId, issues),
        )
    }

    /**
     * R13 块绑定词表发射（表单域 §4.14 / 流程域 §2.14——moddle 属性形态两类 CSV：
     * `blocks` = 展示态块集；`editableBlocks` = 编辑态块集。编辑蕴含展示：editable-only 键并入展示态
     * 发射 editable=true；引用存在性（块 key ∈ 目标 form_version 块目录）为发布管线 V2 跨域检查面，
     * 编译器本地不可判不查（§2.4 校验管线分工）。
     */
    private fun toBlockRefs(
        attrs: Map<String, String>,
        @Suppress("UnusedParameter") nodeId: String,
        @Suppress("UnusedParameter") issues: MutableList<CompileIssue>,
    ): List<BlockRefIr> {
        val display = AttrParsers.splitCsv(attrs["blocks"])
        val editable = AttrParsers.splitCsv(attrs["editableBlocks"])
        val editableSet = editable.toSet()
        val merged =
            LinkedHashSet<String>().apply {
                addAll(display)
                addAll(editable)
            }
        return merged.map { blockKey -> BlockRefIr(blockKey, editable = blockKey in editableSet) }
    }

    private fun toAssignee(attrs: Map<String, String>): AssigneeIr =
        AssigneeIr(
            ruleKey = attrs["ruleKey"]?.takeIf { it.isNotBlank() },
            role = attrs["role"]?.takeIf { it.isNotBlank() },
            fixedUsers = AttrParsers.splitCsv(attrs["fixedUsers"]),
            expression = attrs["expression"]?.takeIf { it.isNotBlank() },
        )

    /** MI approval 缺省 ALL（§2.5.1）；m 非整数 / 缺失记缺省 null（V5_M_RANGE 拦截发布） */
    private fun toApproval(node: ParsedNode): ApprovalIr {
        val attrs = node.ext?.approval ?: return ApprovalIr(ApprovalPolicyIr.ALL, null, node.miSequential)
        val policy = attrs["policy"]?.let { AttrParsers.parseApprovalPolicy(it) } ?: ApprovalPolicyIr.ALL
        val m = attrs["m"]?.let { AttrParsers.parseInt(it) }
        return ApprovalIr(policy, m, node.miSequential)
    }

    private fun toOperations(
        attrs: Map<String, String>,
        nodeId: String,
        issues: MutableList<CompileIssue>,
    ): OperationsIr {
        var rejectEnabled = true
        var transferEnabled = true
        val rawReject = attrs["rejectEnabled"]
        if (rawReject != null) {
            val parsed = AttrParsers.parseBoolStrict(rawReject)
            if (parsed == null) {
                issues += issue("SUBSET_ATTR_VALUE", nodeId, "operations rejectEnabled 非布尔值：$rawReject")
            } else {
                rejectEnabled = parsed
            }
        }
        val rawTransfer = attrs["transferEnabled"]
        if (rawTransfer != null) {
            val parsed = AttrParsers.parseBoolStrict(rawTransfer)
            if (parsed == null) {
                issues += issue("SUBSET_ATTR_VALUE", nodeId, "operations transferEnabled 非布尔值：$rawTransfer")
            } else {
                transferEnabled = parsed
            }
        }
        val rejectMode = attrs["rejectMode"]?.let { AttrParsers.parseRejectMode(it) } ?: RejectModeIr.JUMP
        return OperationsIr(
            rejectEnabled = rejectEnabled,
            transferEnabled = transferEnabled,
            rejectMode = rejectMode,
            rejectToNodes = AttrParsers.splitCsv(attrs["rejectToNodes"]),
        )
    }

    private fun toIrEdge(
        flow: ParsedFlow,
        defaultFlowId: String?,
    ): IrEdge =
        IrEdge(
            key = flow.id,
            source = flow.sourceRef.orEmpty(),
            target = flow.targetRef.orEmpty(),
            condition =
                flow.conditionSource?.let {
                    ConditionIr(language = flow.conditionLanguage ?: ConditionIr.LANGUAGE_UEL, source = it)
                },
            isDefault = flow.id == defaultFlowId,
        )

    private fun toFlowConfig(
        config: ParsedFlowConfig?,
        issues: MutableList<CompileIssue>,
    ): FlowConfigIr {
        if (config == null) return FlowConfigIr()
        var recallEnabled = true
        val rawRecall = config.attrs["recallEnabled"]
        if (rawRecall != null) {
            val parsed = AttrParsers.parseBoolStrict(rawRecall)
            if (parsed == null) {
                issues += issue("SUBSET_ATTR_VALUE", null, "flowConfig recallEnabled 非布尔值：$rawRecall")
            } else {
                recallEnabled = parsed
            }
        }
        var visibility = TransferredHandlerVisibilityIr.ALL
        val rawVisibility = config.attrs["transferredHandlerVisibility"]
        if (rawVisibility != null) {
            val parsed = AttrParsers.parseVisibility(rawVisibility)
            if (parsed == null) {
                issues += issue("SUBSET_ATTR_VALUE", null, "flowConfig transferredHandlerVisibility 值域外（ALL / CURRENT）：$rawVisibility")
            } else {
                visibility = parsed
            }
        }
        return FlowConfigIr(recallEnabled = recallEnabled, transferredHandlerVisibility = visibility)
    }

    private fun issue(
        rule: String,
        elementId: String?,
        message: String,
    ): CompileIssue = CompileIssue(rule, CompileIssueLevel.ERROR, elementId, message)

    /** BPMN 缺省：boundaryEvent@cancelActivity 缺省 true（中断式） */
    private const val DEFAULT_CANCEL_ACTIVITY = "true"

    /** serviceTask retryCount 上界（评审 F6——timeoutMs 钳 100ms–5min 而重试次数曾无钳的不对称收口） */
    private const val SERVICE_TASK_RETRY_MAX = 10
}
