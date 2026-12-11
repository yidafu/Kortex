package dev.yidafu.kortex.design.modeling.form.core.flowform

import dev.yidafu.kortex.common.api.ErrorCodes
import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.design.api.model.NodeBindingView
import dev.yidafu.kortex.design.modeling.form.core.FormPublishService
import dev.yidafu.kortex.design.modeling.form.core.LayoutBlocks
import dev.yidafu.kortex.design.modeling.form.core.port.TableRegistryReadPort
import dev.yidafu.kortex.design.modeling.form.core.snapshot.SnapshotBlock
import dev.yidafu.kortex.design.modeling.form.domain.repository.FormDefRepository
import dev.yidafu.kortex.design.modeling.form.domain.repository.FormLayoutRepository
import dev.yidafu.kortex.design.modeling.form.domain.repository.FormTableGroupRepository
import dev.yidafu.kortex.design.modeling.form.domain.table.FormDefRow
import dev.yidafu.kortex.design.modeling.form.domain.table.FormTableGroupRow
import dev.yidafu.kortex.design.modeling.table.domain.table.TableRegistryRow
import dev.yidafu.kortex.dispatch.api.DispatchDslSpec
import dev.yidafu.kortex.flow.api.FlowFormAssetReadPort
import kotlinx.serialization.json.JsonElement
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.stereotype.Component
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

/*
 * 流程表单聚合读服务（R15-1 起底、R15-3 换真——聚合读归
 * kortex-design；GET /flow-forms/{formKey} 与 GET /flow-forms/{formKey}/table-group 两端点的 core 面）。
 *
 * 聚合口径（R15 + 本批诚实推导）：
 * - summary.processDefKey = kx_form_def.publish_config.approvalKey（R11-f 单值绑定声明投影）；
 * - latestReleaseVersion = kx_flow_form_release max(release_version) 经 FlowFormAssetReadPort 取
 *   （flow 模块缺位 = null 降级——@Autowired(required=false)，RuntimeApiBridge relApi 同款空防）；
 * - status：PUBLISHED 当且仅当有 release（READY 判据随 ⑦ 就绪链全真，投影仍取 DRAFT/PUBLISHED 两态）；
 * - processDraft：草稿优先（draft_xml 非空取草稿，否则回落最新已发布版本 bpmn_xml——R15-3 真草稿源）；
 * - processDraftVersionNo：节点绑定/分派保存 PUT 的 CAS 期望值源（定义无草稿 = null）；
 * - nodeBindings / nodeDispatchers：两服务读通道接入（R15-3 真投影——未绑流程 / flow 端口缺位 =
 *   空数组诚实降级）；
 * - readiness：① ACTIVE 表 ≥1 / ② 表组主表恰 1 / ③ 块目录非空 / ④ 流程已绑 ∧ 草稿图在场 /
 *   ⑤ 每用户任务 ≥1 块 / ⑥ 每用户任务 ≥1 分派配置 / ⑦ 已联合发布（台账 latest 非空，R15-4 落地后换真）。
 *   ⑦ 就绪 ≠ 终态：表单草稿相对最新发布版本又有改动时经 note 提醒「需重新联合发布」——
 *   判据取发布服务的同一脏判据（防「⑦ 绿着但重新发布被幂等防呆拒」的自相矛盾呈现）。
 */

/** 表组成员投影（草稿行 + 注册中心现状富化——registry 查无 = 悬空引用，发布 #16 拦） */
data class GroupEntryProjection(
    val row: FormTableGroupRow,
    val registry: TableRegistryRow?,
)

/** 七步就绪态单步（core 载体；web 侧 step 序号转 "1".."7" 字符串投影） */
data class ReadinessStep(
    val step: Int,
    val ready: Boolean,
    val reason: String,
    /** 就绪态补充提醒（就绪 ≠ 终态时用，如 ⑦ 已发布但草稿又有未发布改动；与 reason 互斥语义） */
    val note: String = "",
)

/** 聚合详情载体（web mapper 收口 Wire 映射；readiness 已推导——mapper 纯投影） */
data class FlowFormAggregate(
    val def: FormDefRow,
    val processDefKey: String?,
    val latestReleaseVersion: Int?,
    val tableGroup: List<GroupEntryProjection>,
    val blocks: List<SnapshotBlock>,
    val processDraft: String?,
    val processDraftVersionNo: Long?,
    val nodeBindings: List<NodeBindingView>,
    val nodeDispatchers: List<DispatchDslSpec>,
    val readiness: List<ReadinessStep>,
)

/** 聚合读窄面（仓为 final 类不可仿冒——接口即替换缝，单测 fake 位；适配器随 IT 真库覆盖） */
interface FlowFormAssetSource {
    fun findDef(formKey: String): FormDefRow?

    fun layoutOf(formKey: String): JsonElement?

    fun tableGroupRows(formKey: String): List<FormTableGroupRow>
}

/** formKey 权威校验（40439 = 查无此行 / 已删行——读面与表组写面共用，R15-2 抽公共） */
fun requireFlowForm(
    assets: FlowFormAssetSource,
    formKey: String,
): FormDefRow =
    assets.findDef(formKey)
        ?: throw KortexException(ErrorCodes.FLOW_FORM_NOT_FOUND, "流程表单不存在：$formKey")

/**
 * 表单草稿脏位窄面（⑦ 提醒判据的替换缝——发布服务是 final 类不可仿冒，读面经此窄口取脏位）。
 * 口径 = 草稿现态相对**最新发布表单版本**快照有改动（与发布幂等防呆同一判据源，不另造指纹算法）。
 */
fun interface FormDraftDirtySource {
    fun isDirty(formKey: String): Boolean
}

/** 脏位适配器（委派发布服务的既有脏判据——同判据源保证「⑦ 提醒」与「重复发布被防呆拒」说的是同一件事） */
@Component
class FormDraftDirtySourceAdapter(
    private val publishService: FormPublishService,
) : FormDraftDirtySource {
    override fun isDirty(formKey: String): Boolean = publishService.hasDraftChanges(formKey)
}

/** 表组投影装配（registry 富化 + 悬空 null 投影——读面与表组写保存返回共用，R15-2 抽公共） */
fun projectGroupEntries(
    rows: List<FormTableGroupRow>,
    registry: TableRegistryReadPort,
): List<GroupEntryProjection> {
    if (rows.isEmpty()) return emptyList()
    val byName = registry.entriesOf(rows.map { it.tableName }.distinct()).associateBy { it.tableName }
    return rows.map { GroupEntryProjection(it, byName[it.tableName]) }
}

@Component
class FlowFormAssetSourceAdapter(
    private val defRepo: FormDefRepository,
    private val layoutRepo: FormLayoutRepository,
    private val groupRepo: FormTableGroupRepository,
) : FlowFormAssetSource {
    override fun findDef(formKey: String): FormDefRow? = defRepo.findByKey(formKey)

    override fun layoutOf(formKey: String): JsonElement? = layoutRepo.findByKey(formKey)?.layoutTree

    override fun tableGroupRows(formKey: String): List<FormTableGroupRow> = groupRepo.listByFormKey(formKey)
}

@Service
class FlowFormReadService(
    private val assets: FlowFormAssetSource,
    private val tableRegistry: TableRegistryReadPort,
    private val nodeBindings: NodeBindingService,
    private val nodeDispatchers: NodeDispatchService,
    /** 流程域模块缺位（独立 design 运行面）= null：latestRelease/processDraft/versionNo 空防降级 */
    @Autowired(required = false) private val flowAssets: FlowFormAssetReadPort?,
    private val draftDirty: FormDraftDirtySource,
) {
    /** 聚合详情（40439 = formKey 权威查无此行——FLOW_FORM_NOT_FOUND） */
    @Transactional(readOnly = true)
    fun getDetail(formKey: String): FlowFormAggregate {
        val def = requireFlowForm(formKey)
        val processDefKey = def.publishConfig.approvalKey
        val group = loadGroup(formKey)
        val blocks = LayoutBlocks.parse(assets.layoutOf(formKey))
        val bindings = nodeBindings.list(formKey)
        val dispatches = nodeDispatchers.list(formKey)
        val taskKeys = nodeBindings.userTaskRefs(formKey).map { it.nodeKey }
        val boundKeys = bindings.filter { it.blocks.isNotEmpty() }.map { it.nodeKey }.toSet()
        val dispatchedKeys =
            dispatches
                .filter { it.enabled && it.steps.isNotEmpty() }
                .map { it.nodeKey }
                .toSet()
        val latestReleaseVersion = flowAssets?.latestReleaseVersion(formKey)
        val readiness =
            readinessOf(
                activeTables = tableRegistry.countActiveTables(),
                mainCount = mainCountOf(group),
                groupSize = group.size,
                blocksCount = blocks.size,
                processLinked = processDefKey != null,
                processDraftReady = processDefKey != null && flowAssets?.processDraftXml(processDefKey) != null,
                unboundNodes = taskKeys.filter { it !in boundKeys },
                undispatchedNodes = taskKeys.filter { it !in dispatchedKeys },
                latestReleaseVersion = latestReleaseVersion,
                formDraftDirty = draftDirty.isDirty(formKey),
            )
        return FlowFormAggregate(
            def = def,
            processDefKey = processDefKey,
            latestReleaseVersion = latestReleaseVersion,
            tableGroup = group,
            blocks = blocks,
            processDraft = processDefKey?.let { flowAssets?.processDraftXml(it) },
            processDraftVersionNo = processDefKey?.let { flowAssets?.processDraftVersionNo(it) },
            nodeBindings = bindings,
            nodeDispatchers = dispatches,
            readiness = readiness,
        )
    }

    /** 表组投影（40439 同面；空表单 = 空数组） */
    @Transactional(readOnly = true)
    fun getTableGroup(formKey: String): List<GroupEntryProjection> {
        requireFlowForm(formKey)
        return loadGroup(formKey)
    }

    // ------------------------------------------------------------ 内部装配

    /** 同名委派：双参形态解析到本包顶层函数（成员胜出规则不适用于签名不匹配） */
    private fun requireFlowForm(formKey: String): FormDefRow = requireFlowForm(assets, formKey)

    private fun loadGroup(formKey: String): List<GroupEntryProjection> = projectGroupEntries(assets.tableGroupRows(formKey), tableRegistry)

    companion object {
        /** 就绪原因词（④ 本步文案 = 行动指引不指步号——banner 就渲染在第④步上，自指「先在④」
         * 是死循环提示；⑤⑥ 前置未就绪通用面仍带 ④ 定位。定位面 = 真判据动态文案，见 [readinessOf]） */
        const val REASON_STEP4 = "未绑定流程定义——在本步创建或绑定流程定义"
        const val REASON_STEP5 = "流程未就绪（先在④完成流程绑定，再配节点×块绑定）"
        const val REASON_STEP6 = "流程未就绪（先在④完成流程绑定，再配节点分派）"
        const val REASON_STEP7 = "尚未联合发布（在⑦完成发布）"

        /** ⑦ 就绪态提醒：已发版但表单草稿此后又有改动（草稿轴 = 最新发布表单版本快照，非流程草稿轴） */
        const val NOTE_STEP7_DRAFT_AHEAD = "表单草稿在上次联合发布后又有改动——重新联合发布后，新单才用得到这批改动"

        /** summary.status（READY 需 ⑦ 联合发布链——本批不可达，DRAFT/PUBLISHED 两态诚实投影） */
        fun statusOf(latestReleaseVersion: Int?): String = if (latestReleaseVersion != null) "PUBLISHED" else "DRAFT"

        /** 表组主表计数（readiness 步②判据源） */
        fun mainCountOf(group: List<GroupEntryProjection>): Int = group.count { it.row.role.name == "MAIN" }

        /**
         * 七步就绪态推导（纯函数；① ACTIVE 表 ≥1 / ② 主表恰 1 / ③ 块目录非空 / ④ 流程已绑 ∧ 草稿图
         * 在场 / ⑤ 每用户任务 ≥1 块 / ⑥ 每用户任务 ≥1 分派配置 / ⑦ 已联合发布（台账 latest 非空））。
         * ⑦ 就绪后仍可能带 note（草稿比已发布版本更新）——「已发布」不等于「发布的就是当前草稿」。
         */
        @Suppress("LongParameterList") // 七步判据输入平铺 = 纯函数参数面（步骤④⑤⑥ 真判据扩展后 8 参；打包参数对象只加解包噪音，表组保存仓缝同款口径）
        fun readinessOf(
            activeTables: Int,
            mainCount: Int,
            groupSize: Int,
            blocksCount: Int,
            processLinked: Boolean,
            processDraftReady: Boolean,
            unboundNodes: List<String>,
            undispatchedNodes: List<String>,
            latestReleaseVersion: Int? = null,
            formDraftDirty: Boolean = false,
        ): List<ReadinessStep> {
            val step1Ready = activeTables >= 1
            val step2Ready = mainCount == 1
            val step3Ready = blocksCount > 0
            val step4Ready = processLinked && processDraftReady
            // ⑤⑥ 以 ④ 为前置（草稿图缺位 = userTask 集不可知，不得空真）——processDraftReady 蕴含 processLinked
            val step5Ready = processDraftReady && unboundNodes.isEmpty()
            val step6Ready = processDraftReady && undispatchedNodes.isEmpty()
            // ⑦ 联合发布（R15-4 落地后换真——台账 latest 非空即已发版；此前为「随 R15-4 批解锁」恒 false 占位）
            val step7Ready = latestReleaseVersion != null
            return listOf(
                ReadinessStep(
                    1,
                    step1Ready,
                    if (step1Ready) "" else "无 ACTIVE 表，先在数据表建模器建表并过审",
                ),
                ReadinessStep(
                    2,
                    step2Ready,
                    when {
                        step2Ready -> ""
                        groupSize == 0 -> "表组为空，先在②表组与关系选表"
                        mainCount == 0 -> "表组未指定主表"
                        else -> "主表多于一张（恰 1 张为限）"
                    },
                ),
                ReadinessStep(
                    3,
                    step3Ready,
                    if (step3Ready) "" else "块目录为空，从表列生成或手工建块",
                ),
                ReadinessStep(
                    4,
                    step4Ready,
                    when {
                        step4Ready -> ""
                        !processLinked -> REASON_STEP4
                        else -> "流程图草稿为空——在画布绘制流程图并保存草稿"
                    },
                ),
                ReadinessStep(
                    5,
                    step5Ready,
                    when {
                        step5Ready -> ""
                        !processDraftReady -> REASON_STEP5
                        else -> "用户任务未绑块：${unboundNodes.take(3).joinToString("、")}"
                    },
                ),
                ReadinessStep(
                    6,
                    step6Ready,
                    when {
                        step6Ready -> ""
                        !processDraftReady -> REASON_STEP6
                        else -> "用户任务未配分派：${undispatchedNodes.take(3).joinToString("、")}"
                    },
                ),
                ReadinessStep(
                    7,
                    step7Ready,
                    if (step7Ready) "" else REASON_STEP7,
                    // 已发版 ∧ 草稿更新 = 提醒；未发布不给 note（没有「已发布」可落后，语义由 reason 承载）
                    if (step7Ready && formDraftDirty) {
                        NOTE_STEP7_DRAFT_AHEAD
                    } else {
                        ""
                    },
                ),
            )
        }
    }
}
