package dev.yidafu.kortex.flow.core.definition

import dev.yidafu.kortex.common.api.ErrorCodes
import dev.yidafu.kortex.common.api.FieldIssue
import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.flow.api.ProcessDefRef
import dev.yidafu.kortex.flow.api.ProcessNodeRef
import dev.yidafu.kortex.flow.core.kernel.FlowErrorCodes
import dev.yidafu.kortex.flow.core.kernel.command.TransactionExecutor
import dev.yidafu.kortex.flow.domain.repository.ProcessDefRow
import dev.yidafu.kortex.flow.domain.repository.ProcessDefinitionRepository
import java.time.OffsetDateTime
import java.time.ZoneOffset

/*
 * 流程图草稿轴服务（R15-3——§5「流程图草稿走 PUT /process-definitions/{defKey}/draft，乐观锁 40980」
 * + §6.3/§7.2 节点扩展唯一草稿源 + §12.1#5 createIfAbsent 通道；纯 Kotlin 无 Spring 注解，实例化归
 * app 装配（FlowWiring @Bean——FlowDefinitionService 同款），事务边界 = [TransactionExecutor] 注入形）。
 *
 * 读通道口径（§5 草稿优先）：draft_xml 非空取草稿，否则回落最新已发布版本 bpmn_xml（既有行为基线）。
 * 保存档编译（BpmnCompiler saveMode=true 契约）：PARSE_* 恒 ERROR（不可解析的草稿无从保存——42304
 * 拒存）；规则级 V1–V6 降 WARNING 放行（§11.4「V1–V6 保存档 = 告警不阻断」）。
 */

/** 设计态绑定扩展载荷（design 侧 NodeBindingView wire 投影同构——flow 侧独立载体，零 wire 模型依赖） */
data class DraftBindingPayload(
    val nodeKey: String,
    val blocks: List<Pair<String, String>>,
)

/** 定义键 kebab-case（引擎键 = XML process id——moddle-xml 解析期按 ASCII NCName 强校验 ID，
 * CJK/大写键会在画布空白模板导入时 illegal ID → 引用悬空 →「no process to display」；
 * 与 FormDefService 表单键同形 2–64 位。blankProcessXml 注释「defKey 已按平台规则 kebab-case
 * 校验」假设的即此门——2026-11-25 补实，此前键格式从未校验） */
internal val PROCESS_DEF_KEY_PATTERN = Regex("^[a-z][a-z0-9]*(-[a-z0-9]+)*$")

/** 定义键合法性（kebab-case + 2–64 位；非法 = 42201 + FieldIssue，表单键同码同口径） */
internal fun requireValidDefKey(defKey: String) {
    if (!PROCESS_DEF_KEY_PATTERN.matches(defKey) || defKey.length !in 2..64) {
        throw KortexException(
            ErrorCodes.VALIDATION_FAILED,
            "流程定义键不合法（kebab-case：小写字母开头，段内小写字母/数字，2-64 位）：$defKey",
            listOf(FieldIssue("processDefKey", "流程定义键不合法（kebab-case，2-64 位）")),
        )
    }
}

class ProcessDraftService(
    private val repo: ProcessDefinitionRepository,
    private val compiler: ProcessCompilerPort,
    private val tx: TransactionExecutor,
) {
    /** 草稿保存（编译保存档 PARSE 恒 ERROR 拒存 + CAS 40980；返回新 draft_version_no） */
    fun saveDraft(
        defKey: String,
        bpmnXml: String,
        expectedDraftVersion: Long,
        actor: String,
    ): Long =
        tx.inTransaction {
            requireDef(defKey)
            val outcome = compiler.compile(bpmnXml, CompilerOptions(saveMode = true, expectedProcessKey = defKey))
            val parseIssues = outcome.issues.filter { it.rule.startsWith("PARSE") }
            if (parseIssues.isNotEmpty()) {
                throw KortexException(
                    FlowErrorCodes.BPMN_INVALID,
                    "草稿不可解析（PARSE 恒 ERROR——不可解析的草稿无从保存；保存档规则级告警放行）",
                    parseIssues.map { FieldIssue(it.rule, it.message) },
                )
            }
            if (!repo.casSaveDraft(defKey, expectedDraftVersion, bpmnXml, actor, nowOffset())) {
                throw draftConflict(expectedDraftVersion)
            }
            requireDef(defKey).draftVersionNo
        }

    /** 草稿乐观锁版本号（定义不存在 = null——聚合读面空防） */
    fun draftVersionNo(defKey: String): Long? = tx.inTransaction { repo.findDef(defKey)?.draftVersionNo }

    /** 草稿列原文（不回落——脏稿判定专用；定义不存在 / 草稿缺位 = null） */
    fun draftXmlRaw(defKey: String): String? = tx.inTransaction { repo.findDef(defKey)?.draftXml }

    /** 流程图 XML（草稿优先，回落最新已发布版本；两者皆无 / 定义不存在 = null） */
    fun draftXmlOf(defKey: String): String? =
        tx.inTransaction {
            val def = repo.findDef(defKey) ?: return@inTransaction null
            def.draftXml?.takeIf { it.isNotBlank() } ?: repo.latestPublishedVersion(defKey)?.bpmnXml
        }

    /** 草稿 userTask 节点序（XML 缺 / 解析失败 = 空集——读面宽容，与 draftXmlOf 同草稿优先源） */
    fun listUserTasks(defKey: String): List<ProcessNodeRef> {
        val xml = draftXmlOf(defKey) ?: return emptyList()
        return runCatching { ProcessDraftXml.parseUserTasks(xml) }.getOrElse { emptyList() }
    }

    /**
     * 节点扩展族合并写草稿（40980 CAS / 40412 定义查无 / 42201 草稿基座缺失或 nodeKey 不在草稿
     * userTask 集 / 42304 XML 不可解析；成功返回新 draft_version_no）。[now] = 审计盖戳时刻
     * （端口透传——调用方统一取 UTC 现刻）。
     */
    @Suppress("LongParameterList") // 合并语义八参平铺 = 端口契约镜像（bindings/dispatch 双族 + CAS + 审计三尾参）
    fun mergeNodeExtensions(
        defKey: String,
        expectedDraftVersion: Long,
        formKey: String,
        formVersion: Int,
        bindings: List<DraftBindingPayload>,
        dispatchSpecs: List<Pair<String, String>>,
        actor: String,
        now: OffsetDateTime,
    ): Long =
        tx.inTransaction {
            val def = requireDef(defKey)
            val baseXml =
                def.draftXml?.takeIf { it.isNotBlank() }
                    ?: repo.latestPublishedVersion(defKey)?.bpmnXml
                    ?: throw KortexException(
                        ErrorCodes.VALIDATION_FAILED,
                        "流程草稿基座缺失（先经 PUT draft 保存流程图再配绑定/分派）：$defKey",
                    )
            val userTaskKeys = userTaskKeysOrThrow(baseXml)
            val unknownNode =
                (bindings.map { it.nodeKey } + dispatchSpecs.map { it.first }).firstOrNull { it !in userTaskKeys }
            if (unknownNode != null) {
                throw KortexException(ErrorCodes.VALIDATION_FAILED, "节点不在流程草稿 userTask 集：$unknownNode")
            }
            // 不可解析基座已被 userTaskKeysOrThrow 同 parser 前置拦（42304）——此处直调，
            // 不再包 runCatching（同源解析二抛臂 = 结构不可达死防御，引擎批同款摘除口径）
            val merged =
                ProcessDraftXml.mergeExtensions(
                    baseXml,
                    formKey,
                    formVersion,
                    bindings.map { DraftBinding(it.nodeKey, it.blocks.map { b -> DraftBlockRef(b.first, b.second) }) },
                    dispatchSpecs.map { DraftDispatch(it.first, it.second) },
                )
            if (!repo.casSaveDraft(defKey, expectedDraftVersion, merged, actor, now)) {
                throw draftConflict(expectedDraftVersion)
            }
            requireDef(defKey).draftVersionNo
        }

    /**
     * 流程定义就位（§12.1#5 createIfAbsent——定义在 = 原样返回；查无且创建 = EDITING 行；
     * 查无不创建 = null 消费侧 40412 收口）。键格式恒校验（存量非法键同样拒绝绑定——
     * 引擎键契约无例外，坏键定义无可挽救的画布面）。
     */
    fun ensureDefinition(
        defKey: String,
        name: String?,
        createIfAbsent: Boolean,
        actor: String,
        now: OffsetDateTime,
    ): ProcessDefRef? =
        tx.inTransaction {
            requireValidDefKey(defKey)
            val existing = repo.findDef(defKey)
            if (existing != null) return@inTransaction existing.toRef()
            if (!createIfAbsent) return@inTransaction null
            repo.insertDef(defKey, name?.takeIf { it.isNotBlank() } ?: defKey, null, "CUSTOM", actor, now)
            requireDef(defKey).toRef()
        }

    /** 定义信息引用（ProcessLinkView 投影源；定义不存在 = null） */
    fun defRef(defKey: String): ProcessDefRef? = tx.inTransaction { repo.findDef(defKey)?.toRef() }

    // ------------------------------------------------------------ 内部装配

    private fun userTaskKeysOrThrow(xml: String): Set<String> =
        runCatching { ProcessDraftXml.parseUserTasks(xml).map { it.nodeKey }.toSet() }
            .getOrElse { throw KortexException(FlowErrorCodes.BPMN_INVALID, "草稿 XML 不可解析：${it.message}") }

    private fun requireDef(defKey: String): ProcessDefRow =
        repo.findDef(defKey) ?: throw KortexException(FlowErrorCodes.DEF_NOT_FOUND, "定义不存在：$defKey")

    private fun ProcessDefRow.toRef(): ProcessDefRef =
        ProcessDefRef(
            processDefKey = processDefKey,
            name = name,
            status = status,
            latestVersion = repo.latestPublishedVersion(processDefKey)?.version,
        )

    private fun draftConflict(expected: Long): KortexException =
        KortexException(FlowErrorCodes.PROC_DRAFT_CONFLICT, "草稿已被并发修改，请刷新后重试（draftVersion=$expected）")

    private fun nowOffset(): OffsetDateTime = OffsetDateTime.now(ZoneOffset.UTC)
}
