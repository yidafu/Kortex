package dev.yidafu.kortex.flow.compiler

import dev.yidafu.kortex.flow.core.definition.CompileIssue
import dev.yidafu.kortex.flow.core.definition.CompileIssueLevel
import dev.yidafu.kortex.flow.core.definition.ir.ApprovalPolicyIr
import dev.yidafu.kortex.flow.core.definition.ir.TimeoutActionIr
import dev.yidafu.kortex.flow.core.kernel.eval.IllegalConditionException
import dev.yidafu.kortex.flow.core.kernel.eval.UelTranslator
import java.time.Duration
import java.time.format.DateTimeParseException

/**
 * 发布校验管线之编译器本地检查面（§2.4 V1–V5 中不依赖跨域目录的部分）：
 *
 * - V1 图合法：键（唯一 / NCName）/ 引用（流端点 / default / 挂接）/ 作用域一致 / 每作用域 start 唯一 +
 *   end 存在 / 自 start 可达（孤立）/ end 可达（死端死环）/ 排他网关出线条件 / fork-join 配平 /
 *   停靠活动出边恒一（userTask 含 MI / serviceTask / 中间捕获——引擎按单出边推进，2026-12-06 补）/
 *   边界宿主类型（仅 userTask 含 MI——他类宿主不登记边界作业即静默死配置，2026-12-06 补）/
 *   事件定义白名单（T0 = TIMER，仅 timeDuration）/ DI 齐备；
 * - V4 条件表达式：UEL 子集语法（经内核 UelTranslator 单点翻译器——与运行期同源；QuickJS dry-run
 *   随 F1 后续批接 P3 条件面）；
 * - V5 会签配置：approval 策略值域 / m 值域 / 驳回目标存在 / rejectMode 值域 / 顺序 MI × 超时自动动作拦截；
 * - V2 绑定值域（versionPolicy 族）在 [IrEmitter] 随映射单源判定；V2/V3 的跨域目录三态校验
 *   （表单 / 分派 / SLA 目录存在性）不属编译器，由发布管线装配目录端口承载。
 *
 * 级别档：本类产出恒 ERROR 定级，保存档降级由 [BpmnCompiler] 统一施加（C-03 双档口径）。
 */
internal object BpmnValidator {
    private val ncName = Regex("^[A-Za-z_][A-Za-z0-9._-]*$")

    fun validate(
        parsed: ParsedProcess,
        expectedProcessKey: String?,
    ): List<CompileIssue> {
        val issues = mutableListOf<CompileIssue>()
        val nodeIds = parsed.nodes.map { it.id }.toSet()
        val fatal = checkKeysAndRefs(parsed, expectedProcessKey, nodeIds, issues)
        checkSubsetAndValues(parsed, nodeIds, issues)
        checkConditions(parsed, issues)
        if (!fatal) {
            checkGraph(parsed, issues)
        }
        return issues
    }

    // ---- 键 / 引用 / 作用域（图遍历前置——违例即跳过图阶段防级联噪声）；分五个检查段，段间 fatal 累积 ----

    private fun checkKeysAndRefs(
        parsed: ParsedProcess,
        expectedProcessKey: String?,
        nodeIds: Set<String>,
        issues: MutableList<CompileIssue>,
    ): Boolean {
        // 各段恒全跑（issue 全量上报），fatal 仅聚合作图阶段跳过判定——短路 || 会吞后续段的诊断
        var fatal = false
        if (checkProcessKey(parsed, expectedProcessKey, issues)) fatal = true
        if (checkKeyUniqueness(parsed, nodeIds, issues)) fatal = true
        if (checkFlowRefs(parsed, nodeIds, issues)) fatal = true
        if (checkNodeRefs(parsed, nodeIds, issues)) fatal = true
        if (checkStartsPerScope(parsed, issues)) fatal = true
        return fatal
    }

    private fun checkProcessKey(
        parsed: ParsedProcess,
        expectedProcessKey: String?,
        issues: MutableList<CompileIssue>,
    ): Boolean {
        val processKey = parsed.processKey
        if (processKey == null) {
            issues += issue("V1_PROCESS_KEY", null, "process 缺少 id（流程键）")
            return true
        }
        if (expectedProcessKey != null && processKey != expectedProcessKey) {
            issues += issue("V1_PROCESS_KEY", processKey, "流程键不一致：process id = $processKey，期望 $expectedProcessKey（部署后按 key 查回为空防线）")
            return true
        }
        return false
    }

    private fun checkKeyUniqueness(
        parsed: ParsedProcess,
        nodeIds: Set<String>,
        issues: MutableList<CompileIssue>,
    ): Boolean {
        var fatal = false
        val nodeDuplicates =
            parsed.nodes
                .groupBy { it.id }
                .filterValues { it.size > 1 }
                .keys
        for (id in nodeDuplicates) {
            issues += issue("V1_KEY_DUPLICATE", id, "节点键重复：$id")
            fatal = true
        }
        val flowDuplicates =
            parsed.flows
                .groupBy { it.id }
                .filterValues { it.size > 1 }
                .keys
        for (id in flowDuplicates) {
            issues += issue("V1_KEY_DUPLICATE", id, "顺序流键重复：$id")
            fatal = true
        }
        val flowIdSet = parsed.flows.map { it.id }.toSet()
        for (overlap in nodeIds intersect flowIdSet) {
            issues += issue("V1_KEY_DUPLICATE", overlap, "节点与顺序流键冲突：$overlap（BPMN 同一 id 空间）")
            fatal = true
        }

        for (node in parsed.nodes) {
            if (!ncName.matches(node.id)) {
                issues += issue("V1_KEY_NCNAME", node.id, "节点键非法 NCName（字母或下划线起，仅字母数字与 . _ -）：${node.id}")
            }
        }
        for (flow in parsed.flows) {
            if (!ncName.matches(flow.id)) {
                issues += issue("V1_KEY_NCNAME", flow.id, "顺序流键非法 NCName：${flow.id}")
            }
        }
        return fatal
    }

    private fun checkFlowRefs(
        parsed: ParsedProcess,
        nodeIds: Set<String>,
        issues: MutableList<CompileIssue>,
    ): Boolean {
        var fatal = false
        val nodesById = parsed.nodes.associateBy { it.id }
        for (flow in parsed.flows) {
            if (flow.sourceRef == null || flow.sourceRef !in nodeIds) {
                issues += issue("V1_REF_DANGLING", flow.id, "顺序流 sourceRef 悬空：${flow.id}")
                fatal = true
            }
            if (flow.targetRef == null || flow.targetRef !in nodeIds) {
                issues += issue("V1_REF_DANGLING", flow.id, "顺序流 targetRef 悬空：${flow.id}")
                fatal = true
            }
            val source = flow.sourceRef?.let { nodesById[it] }
            val target = flow.targetRef?.let { nodesById[it] }
            if (source != null && target != null && isScopeMismatch(flow, source, target)) {
                issues += issue("V1_SCOPE_MISMATCH", flow.id, "顺序流跨作用域（T0 子流程边界不可穿越）：${flow.id}")
                fatal = true
            }
        }
        return fatal
    }

    private fun isScopeMismatch(
        flow: ParsedFlow,
        source: ParsedNode,
        target: ParsedNode,
    ): Boolean = flow.parentKey != source.parentKey || flow.parentKey != target.parentKey

    private fun checkNodeRefs(
        parsed: ParsedProcess,
        nodeIds: Set<String>,
        issues: MutableList<CompileIssue>,
    ): Boolean {
        var fatal = false
        for (node in parsed.nodes) {
            val defaultFlowId = node.defaultFlowId
            if (defaultFlowId != null) {
                val defaultFlow = parsed.flows.firstOrNull { it.id == defaultFlowId }
                if (defaultFlow == null) {
                    issues += issue("V1_REF_DANGLING", node.id, "网关 default 指向不存在的顺序流：$defaultFlowId")
                    fatal = true
                } else if (defaultFlow.sourceRef != node.id) {
                    issues += issue("V1_REF_DANGLING", node.id, "网关 default 边非本网关出边：$defaultFlowId")
                    fatal = true
                }
            }
            if (node.kind == NodeKind.BOUNDARY_EVENT && (node.attachedTo == null || node.attachedTo !in nodeIds)) {
                issues += issue("V1_BOUNDARY_TARGET_MISSING", node.id, "边界事件挂接目标缺失：${node.id} → ${node.attachedTo}")
                fatal = true
            }
            // 宿主在图内时补类型闸（2026-12-06 评审 F7）：边界作业仅 userTask 行为登记（含 MI——
            // MI 即 userTask 多实例形态）——他类宿主的边界事件永不触发，发布期拦而非运行期静默
            if (node.kind == NodeKind.BOUNDARY_EVENT && node.attachedTo != null && node.attachedTo in nodeIds) {
                // attachedTo ∈ nodeIds 已保证宿主节点存在——first 直取无空防
                val hostKind = parsed.nodes.first { it.id == node.attachedTo }.kind
                if (hostKind != NodeKind.USER_TASK) {
                    issues +=
                        issue(
                            "V1_BOUNDARY_HOST_KIND",
                            node.id,
                            "边界事件宿主须为用户任务（含多实例；他类宿主不登记边界作业=静默死配置）：${node.id} → ${node.attachedTo}（$hostKind）",
                        )
                }
            }
        }
        return fatal
    }

    private fun checkStartsPerScope(
        parsed: ParsedProcess,
        issues: MutableList<CompileIssue>,
    ): Boolean {
        var fatal = false
        val scopes = parsed.nodes.groupBy { it.parentKey }
        for ((scopeKey, scopeNodes) in scopes) {
            val starts = scopeNodes.filter { it.kind == NodeKind.START_EVENT }
            if (starts.isEmpty()) {
                issues += issue("V1_START_MISSING", scopeKey, "作用域缺少 startEvent（${scopeKey ?: "根作用域"}）")
                fatal = true
            }
            if (starts.size > 1) {
                issues += issue("V1_START_NOT_UNIQUE", scopeKey, "作用域 startEvent 不唯一（${scopeKey ?: "根作用域"}，${starts.size} 个）")
                fatal = true
            }
        }
        return fatal
    }

    // ---- 子集与扩展值域（无图依赖） ----

    private fun checkSubsetAndValues(
        parsed: ParsedProcess,
        nodeIds: Set<String>,
        issues: MutableList<CompileIssue>,
    ) {
        for (unknown in parsed.unknownElements) {
            issues += issue("SUBSET_ELEMENT", unknown.parentId, "越层 / 不识别元素（T0 子集外）：${unknown.localName}")
        }
        for (node in parsed.nodes) {
            val rawCancel = node.cancelActivityRaw
            if (rawCancel != null && AttrParsers.parseBoolStrict(rawCancel) == null) {
                issues += issue("SUBSET_ATTR_VALUE", node.id, "cancelActivity 非布尔值：$rawCancel")
            }
            val ext = node.ext ?: continue
            val messageKeys = ext.messageRuleKeys
            if (messageKeys != null && AttrParsers.hasBlankSegment(messageKeys["keys"])) {
                issues += issue("SUBSET_ATTR_VALUE", node.id, "messageRuleKeys keys 含空段")
            }
            val timeout = ext.timeoutAction
            if (timeout != null && AttrParsers.parseTimeoutActions(timeout["actions"]) == null) {
                issues += issue("V3_TIMEOUT_ACTION_VALUE", node.id, "timeoutAction actions 值域外（引擎内三值 ∪ 跨域三键）或缺失：${timeout["actions"]}")
            }
            checkApprovalAndOperations(node, ext, nodeIds, issues)
        }
        // flowConfig 值域随 IrEmitter 映射单源判定（validator 不重复记 issue）
    }

    private fun checkApprovalAndOperations(
        node: ParsedNode,
        ext: KortexNodeExt,
        nodeIds: Set<String>,
        issues: MutableList<CompileIssue>,
    ) {
        val approval = ext.approval
        if (approval != null) {
            val rawPolicy = approval["policy"]
            val policy = rawPolicy?.let { AttrParsers.parseApprovalPolicy(it) }
            if (rawPolicy != null && policy == null) {
                issues += issue("V5_APPROVAL_POLICY", node.id, "kortex:approval policy 值域外（ALL / ANY / M_OF_N）：$rawPolicy")
            }
            if (policy == ApprovalPolicyIr.M_OF_N) {
                val rawM = approval["m"]
                val m = rawM?.let { AttrParsers.parseInt(it) }
                if (m == null || m < 1) {
                    issues += issue("V5_M_RANGE", node.id, "M_OF_N 须携 m 且 m ≥ 1（上界随分派解析基数运行期判定）：$rawM")
                }
            }
        }
        val operations = ext.operations
        if (operations != null) {
            val rawRejectMode = operations["rejectMode"]
            if (rawRejectMode != null && AttrParsers.parseRejectMode(rawRejectMode) == null) {
                issues += issue("V5_REJECT_MODE", node.id, "operations rejectMode 值域外（JUMP / TERMINATE）：$rawRejectMode")
            }
            for (target in AttrParsers.splitCsv(operations["rejectToNodes"])) {
                if (target !in nodeIds) {
                    issues += issue("V5_REJECT_TARGET", node.id, "驳回目标不存在于图内节点键集：$target")
                }
            }
        }
        if (node.mi && node.miSequential) {
            val actions = ext.timeoutAction?.let { AttrParsers.parseTimeoutActions(it["actions"]) }.orEmpty()
            if (actions.any { it != TimeoutActionIr.REMIND }) {
                issues +=
                    issue(
                        "V5_SEQUENTIAL_MI_TIMEOUT",
                        node.id,
                        "顺序 MI × 超时自动动作组合拦截（多实例节点默认仅提醒，聚合风险由配置方承担——显式开启走配置豁免面）",
                    )
            }
        }
    }

    // ---- V4 条件表达式 ----

    private fun checkConditions(
        parsed: ParsedProcess,
        issues: MutableList<CompileIssue>,
    ) {
        for (flow in parsed.flows) {
            val source = flow.conditionSource ?: continue
            val language = flow.conditionLanguage ?: CONDITION_LANGUAGE_UEL
            if (language != CONDITION_LANGUAGE_UEL) {
                issues += issue("V4_LANGUAGE", flow.id, "条件语言超出 T0（UEL 比较子集；kortex-quickjs 随 T1 层启用）：$language")
                continue
            }
            try {
                UelTranslator.translate(source)
            } catch (e: IllegalConditionException) {
                issues += issue("V4_CONDITION_SYNTAX", flow.id, "条件表达式语法非法（UEL 比较子集）：${e.message}")
            }
        }
    }

    // ---- V1 图合法性（键 / 引用 / 作用域全净后运行） ----

    private fun checkGraph(
        parsed: ParsedProcess,
        issues: MutableList<CompileIssue>,
    ) {
        val graph = ScopeGraph(parsed.flows)
        val scopes = parsed.nodes.groupBy { it.parentKey }
        for ((scopeKey, scopeNodes) in scopes) {
            checkScopeGraph(scopeKey ?: ROOT_SCOPE, scopeNodes, graph, issues)
        }
        checkDi(parsed, issues)
    }

    private fun checkScopeGraph(
        scopeKey: String,
        scopeNodes: List<ParsedNode>,
        graph: ScopeGraph,
        issues: MutableList<CompileIssue>,
    ) {
        val starts = scopeNodes.filter { it.kind == NodeKind.START_EVENT }
        val boundaries = scopeNodes.filter { it.kind == NodeKind.BOUNDARY_EVENT }
        val ends = scopeNodes.filter { it.kind == NodeKind.END_EVENT }
        if (ends.isEmpty()) {
            issues += issue("V1_END_MISSING", scopeKey, "作用域缺少 endEvent（$scopeKey）")
        }

        // 可达性种子 = start + 边界事件（边界经 attachedToRef 触发，是作用域的替代入口——
        // 其下游非顺序流入边可达，不判孤立；边界自身不判孤立，V1 口径）
        val reachable = graph.reachableForward((starts.map { it.id } + boundaries.map { it.id }).toSet())
        for (node in scopeNodes) {
            if (node.kind != NodeKind.BOUNDARY_EVENT && node.id !in reachable) {
                issues += issue("V1_ORPHAN", node.id, "孤立节点（自 start 不可达；边界事件经 attachedToRef 挂接不判孤立）：${node.id}")
            }
        }
        if (ends.isNotEmpty()) {
            val endReachable = graph.reachableBackward(ends.map { it.id }.toSet())
            for (node in scopeNodes) {
                if (isDeadPath(node, reachable, endReachable)) {
                    issues += issue("V1_DEAD_PATH", node.id, "死端 / 死环（自 start 可达且无到 end 可达路径）：${node.id}（合法循环回退不禁）")
                }
            }
        }

        val forks = scopeNodes.count { it.kind == NodeKind.PARALLEL_GATEWAY && graph.outgoingCount(it.id) > 1 }
        val joins = scopeNodes.count { it.kind == NodeKind.PARALLEL_GATEWAY && graph.incomingCount(it.id) > 1 }
        if (forks != joins) {
            issues += issue("V1_FORK_JOIN_UNBALANCED", scopeKey, "fork / join 配平失败（出度 > 1 计 $forks，入度 > 1 计 $joins，作用域 $scopeKey）")
        }

        for (node in scopeNodes) {
            if (node.kind == NodeKind.EXCLUSIVE_GATEWAY) {
                for (flow in graph.outgoingOf(node.id)) {
                    if (flow.id != node.defaultFlowId && flow.conditionSource == null) {
                        issues += issue("V1_GATEWAY_CONDITION_MISSING", node.id, "排他网关非默认出线缺条件表达式：${flow.id}")
                    }
                }
            }
            // 停靠活动出边恒一（2026-12-06 评审 F1 补 V1 拦截——此前本形态可过全部发布闸）：
            // 引擎按单出边推进（userTask/定时捕获/MI 走 movePast firstOrNull——多出边静默丢分支；
            // serviceTask 走 completeSingleAndAdvance 硬防御 KERNEL_DEFENSIVE——运行期楔死实例）
            if (node.kind in DOCKED_ACTIVITIES) {
                val out = graph.outgoingCount(node.id)
                if (out != 1) {
                    issues +=
                        issue(
                            "V1_ACTIVITY_OUT_DEGREE",
                            node.id,
                            "停靠活动出边须恰一（引擎按单出边推进，多出边分支无从选择）：${node.id}（出度 = $out）",
                        )
                }
            }
            checkEventDefinitions(node, issues)
        }
    }

    private fun checkEventDefinitions(
        node: ParsedNode,
        issues: MutableList<CompileIssue>,
    ) {
        when (node.kind) {
            NodeKind.END_EVENT -> {
                for (def in node.eventDefs) {
                    if (def != "terminateEventDefinition" && def != "errorEventDefinition") {
                        issues += issue("V1_EVENT_DEFINITION", node.id, "endEvent 事件定义白名单外（T0 = 无 / terminate / error）：$def")
                    }
                }
            }

            NodeKind.BOUNDARY_EVENT, NodeKind.INTERMEDIATE_CATCH_EVENT -> {
                if (node.eventDefs != listOf("timerEventDefinition")) {
                    issues += issue("V1_EVENT_DEFINITION", node.id, "边界 / 中间捕获事件定义白名单外（T0 = TIMER）：${node.eventDefs}")
                }
                if (node.timerOtherPeriod) {
                    issues += issue("V1_EVENT_DEFINITION", node.id, "T0 仅 timeDuration（周期 / 时刻重臂随 T1）")
                }
                val duration = node.timerDuration
                if (duration.isNullOrBlank() || !isValidIsoDuration(duration)) {
                    issues += issue("V1_TIMER_DURATION_INVALID", node.id, "timeDuration 须为 ISO-8601 duration：$duration")
                }
            }

            else -> {
                Unit
            }
        }
    }

    /** 死端 / 死环判定：自 start 可达、无到 end 路径、非终点、非边界（边界 = 替代入口不经主链） */
    private fun isDeadPath(
        node: ParsedNode,
        reachable: Set<String>,
        endReachable: Set<String>,
    ): Boolean {
        if (node.kind == NodeKind.END_EVENT || node.kind == NodeKind.BOUNDARY_EVENT) return false
        return node.id in reachable && node.id !in endReachable
    }

    private fun checkDi(
        parsed: ParsedProcess,
        issues: MutableList<CompileIssue>,
    ) {
        if (!parsed.diPlanePresent) {
            issues += issue("V1_DI_MISSING", null, "DI 缺失（BPMNDiagram / BPMNPlane——bpmn-js importXML 无 DI 抛错）")
        }
        for (node in parsed.nodes) {
            if (node.id !in parsed.diShapeIds) {
                issues += issue("V1_DI_MISSING", node.id, "节点缺 DI Shape：${node.id}")
            }
        }
        for (flow in parsed.flows) {
            if (flow.id !in parsed.diEdgeIds) {
                issues += issue("V1_DI_MISSING", flow.id, "顺序流缺 DI Edge：${flow.id}")
            }
        }
    }

    private fun isValidIsoDuration(value: String): Boolean =
        try {
            Duration.parse(value)
            true
        } catch (e: DateTimeParseException) {
            false
        }

    private fun issue(
        rule: String,
        elementId: String?,
        message: String,
    ): CompileIssue = CompileIssue(rule, CompileIssueLevel.ERROR, elementId, message)

    private const val ROOT_SCOPE = "(root)"

    private const val CONDITION_LANGUAGE_UEL = "uel"

    /** 停靠活动集（出度恒一闸的判定域——MI 即 userTask 多实例形态，随 USER_TASK 覆盖） */
    private val DOCKED_ACTIVITIES =
        setOf(NodeKind.USER_TASK, NodeKind.SERVICE_TASK, NodeKind.INTERMEDIATE_CATCH_EVENT)
}
