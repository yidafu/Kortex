package dev.yidafu.kortex.design.modeling.form.core.flowform

import dev.yidafu.kortex.common.api.ErrorCodes
import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.design.modeling.form.core.LayoutBlocks
import dev.yidafu.kortex.design.modeling.form.core.port.TableRegistryReadPort
import dev.yidafu.kortex.design.modeling.form.core.snapshot.SnapshotBlock
import dev.yidafu.kortex.design.modeling.form.domain.repository.FormDefRepository
import dev.yidafu.kortex.design.modeling.form.domain.repository.FormLayoutRepository
import dev.yidafu.kortex.design.modeling.form.domain.repository.FormTableGroupRepository
import dev.yidafu.kortex.design.modeling.form.domain.table.FormDefRow
import dev.yidafu.kortex.design.modeling.form.domain.table.FormTableGroupRow
import dev.yidafu.kortex.design.modeling.table.domain.table.TableRegistryRow
import dev.yidafu.kortex.flow.api.FlowFormAssetReadPort
import kotlinx.serialization.json.JsonElement
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.stereotype.Component
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

/*
 * 流程表单聚合读服务（R15-1——流程表单设计核心设计 §14.1「readiness 聚合读归 kortex-design」；
 * GET /flow-forms/{formKey} 与 GET /flow-forms/{formKey}/table-group 两端点的 core 面）。
 *
 * 聚合口径（R15 §12.2 + 本批诚实推导）：
 * - summary.processDefKey = kx_form_def.publish_config.approvalKey（R11-f 单值绑定声明投影）；
 * - latestReleaseVersion = kx_flow_form_release max(release_version) 经 FlowFormAssetReadPort 取
 *   （flow 模块缺位 = null 降级——@Autowired(required=false)，RuntimeApiBridge relApi 同款空防）；
 * - status：PUBLISHED 当且仅当有 release；READY 判据需 ④–⑦ 校验链（R15-3/4 批）——本批不可达，
 *   恒 DRAFT/PUBLISHED 两态诚实投影；
 * - processDraft：一期流程域无草稿轴——经端口投影最新已发布版本 bpmn_xml（R15-3/4 切真草稿源）；
 * - nodeBindings / nodeDispatchers：R15-3 才有写面，本批聚合恒空数组（控制器面同）；
 * - readiness：① ACTIVE 表 ≥1（注册中心读）/ ② 表组主表恰 1（草稿行）/ ③ 块目录非空（草稿
 *   layout blocks 段）为真判据；④⑤⑥⑦ 恒 false + 「随 R15-3/4 批解锁」原因（诚实降级——
 *   流程草稿 / 绑定 / 分派 / 联合发布资产面尚未接入）。
 *
 * 写面（表组保存 / 绑定 / 分派 / 校验 / 发布）随 R15-2/3/4 批落位——控制器占位 50101。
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
)

/** 聚合详情载体（web mapper 收口 Wire 映射；readiness 已推导——mapper 纯投影） */
data class FlowFormAggregate(
    val def: FormDefRow,
    val processDefKey: String?,
    val latestReleaseVersion: Int?,
    val tableGroup: List<GroupEntryProjection>,
    val blocks: List<SnapshotBlock>,
    val processDraft: String?,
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
    /** 流程域模块缺位（独立 design 运行面）= null：latestRelease/processDraft 空防降级 */
    @Autowired(required = false) private val flowAssets: FlowFormAssetReadPort?,
) {
    /** 聚合详情（40439 = formKey 权威查无此行——FLOW_FORM_NOT_FOUND） */
    @Transactional(readOnly = true)
    fun getDetail(formKey: String): FlowFormAggregate {
        val def = requireFlowForm(formKey)
        val processDefKey = def.publishConfig.approvalKey
        val group = loadGroup(formKey)
        val blocks = LayoutBlocks.parse(assets.layoutOf(formKey))
        val readiness =
            readinessOf(
                activeTables = tableRegistry.countActiveTables(),
                mainCount = mainCountOf(group),
                groupSize = group.size,
                blocksCount = blocks.size,
            )
        return FlowFormAggregate(
            def = def,
            processDefKey = processDefKey,
            latestReleaseVersion = flowAssets?.latestReleaseVersion(formKey),
            tableGroup = group,
            blocks = blocks,
            processDraft = processDefKey?.let { flowAssets?.processDraftXml(it) },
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
        /** 就绪原因词（R15-1 诚实推导——④–⑦ 资产面随 R15-3/4 批解锁） */
        const val REASON_STEP4 = "流程图草稿编辑随 R15-3 批解锁"
        const val REASON_STEP5 = "节点×块绑定随 R15-3 批解锁"
        const val REASON_STEP6 = "节点分派随 R15-3 批解锁"
        const val REASON_STEP7 = "联合发布随 R15-4 批解锁"

        /** summary.status（READY 需 ④–⑦ 校验链——本批不可达，DRAFT/PUBLISHED 两态诚实投影） */
        fun statusOf(latestReleaseVersion: Int?): String = if (latestReleaseVersion != null) "PUBLISHED" else "DRAFT"

        /** 表组主表计数（readiness 步②判据源） */
        fun mainCountOf(group: List<GroupEntryProjection>): Int = group.count { it.row.role.name == "MAIN" }

        /**
         * 七步就绪态推导（纯函数；① ACTIVE 表 ≥1 / ② 主表恰 1 / ③ 块目录非空为真判据，
         * ④–⑦ 恒 false——诚实降级口径见类头注）。
         */
        fun readinessOf(
            activeTables: Int,
            mainCount: Int,
            groupSize: Int,
            blocksCount: Int,
        ): List<ReadinessStep> {
            val step1Ready = activeTables >= 1
            val step2Ready = mainCount == 1
            val step3Ready = blocksCount > 0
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
                ReadinessStep(4, false, REASON_STEP4),
                ReadinessStep(5, false, REASON_STEP5),
                ReadinessStep(6, false, REASON_STEP6),
                ReadinessStep(7, false, REASON_STEP7),
            )
        }
    }
}
