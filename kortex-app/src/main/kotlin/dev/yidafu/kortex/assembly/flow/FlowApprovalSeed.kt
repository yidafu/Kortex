package dev.yidafu.kortex.assembly.flow

import dev.yidafu.kortex.flow.compiler.BpmnCompiler
import dev.yidafu.kortex.flow.core.definition.FlowDefinitionService
import java.time.OffsetDateTime
import java.time.ZoneOffset
import javax.sql.DataSource
import org.slf4j.LoggerFactory
import org.springframework.boot.ApplicationArguments
import org.springframework.boot.ApplicationRunner
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Component

/*
 * 审批种子（切片 D——dev 门控演示资产，缺省关：`kortex.flow.approval-seed.enabled=true` 开）：
 * ① 演示表单 seed-approval-sheet（两内容块 apply-info / approval-opinion + 两字段，已发布态直插——
 *    表单域发布链 API 面不承载种子直插；快照 JSON = FormSnapshot 真身形态，流程侧 V2 块校验消费面）；
 * ② 标准审批流程 std-approval（classpath seed/flow/std-approval.bpmn.xml）经 FlowDefinitionService
 *    **真实发布管线**落库（编译 + V1/V2 校验 + 三元快照——种子即管线回归语料，ir_hash 编译真值）。
 * 幂等：定义已存在（含发布版）即整段跳过；演示表单先于流程发布（V2 引用存在性前置依赖）。
 * 人/角色依赖 V13 workforce 种子（demo-alice onDuty）。
 */
@Component
class FlowApprovalSeed(
    private val properties: FlowProperties,
    dataSource: DataSource,
    private val definitionService: FlowDefinitionService,
) : ApplicationRunner {
    private val log = LoggerFactory.getLogger(FlowApprovalSeed::class.java)
    private val jdbc = JdbcTemplate(dataSource)

    override fun run(args: ApplicationArguments) {
        if (!properties.approvalSeed.enabled) return
        seedDemoForm()
        val defKey = properties.approvalSeed.defKey
        if (processDefPublished(defKey)) {
            log.info("flow approval seed skipped (already published): {}", defKey)
        } else {
            seedProcessDef(defKey, "seed/flow/std-approval.bpmn.xml", "标准审批（种子模板）")
        }
        // 会签种子模板（§4.11.13-九补全二——并行 MI + kortex:approval ALL，闸位会签支路 E2E/演示语料）
        val countersignKey = properties.approvalSeed.countersignKey
        if (processDefPublished(countersignKey)) {
            log.info("flow countersign seed skipped (already published): {}", countersignKey)
        } else {
            seedProcessDef(countersignKey, "seed/flow/countersign-approval.bpmn.xml", "会签审批（种子模板）")
        }
        log.info("flow approval seed done: defKey={} countersignKey={}", defKey, countersignKey)
    }

    // ------------------------------------------------------------ 演示表单（SQL 直插——设计域表结构见 FormDefTable 族）

    private fun seedDemoForm() {
        val now = OffsetDateTime.now(ZoneOffset.UTC)
        if (formExists()) return
        jdbc.update(
            "INSERT INTO kx_form_def (form_key, name, category, description, status, current_version, " +
                "fields_finalized, deleted, source, version_no, publish_config, create_by, create_time, update_by, update_time) " +
                "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?::jsonb, ?, ?, ?, ?)",
            "seed-approval-sheet",
            "审批演示表单",
            "seed",
            "流程域审批种子演示表单（V2 块校验 + R12-a 视图解析消费面）",
            "PUBLISHED",
            1,
            true,
            false,
            "CUSTOM",
            0L,
            """{"approvalKey":"${properties.approvalSeed.defKey}"}""",
            "sys:flow-seed",
            now,
            "sys:flow-seed",
            now,
        )
        jdbc.update(
            "INSERT INTO kx_form_version (form_key, version, snapshot, dict_keys, deprecated_keys, " +
                "version_no, create_by, create_time, update_by, update_time) VALUES (?, ?, ?::jsonb, ?::jsonb, ?::jsonb, ?, ?, ?, ?, ?)",
            "seed-approval-sheet",
            1,
            demoSnapshotJson(),
            "[]",
            "[]",
            0L,
            "sys:flow-seed",
            now,
            "sys:flow-seed",
            now,
        )
        // 字段（group_name = 块键——R13 字段归属三点已通：块目录 × group_name × 发布快照 blocks 段）
        seedField("apply-title", "申请标题", "apply-info", 0, true, now)
        seedField("apply-reason", "申请事由", "apply-info", 1, false, now)
        seedField("approval-opinion", "审批意见", "approval-opinion", 2, true, now)
        // 布局（blocks 目录平铺 ≤32——C7 P6.3 形态）
        jdbc.update(
            "INSERT INTO kx_form_layout (form_key, layout_tree, version_no, create_by, create_time, update_by, update_time) " +
                "VALUES (?, ?::jsonb, ?, ?, ?, ?, ?)",
            "seed-approval-sheet",
            """{"blocks":[
                {"blockKey":"apply-info","title":"申请信息","sortNo":0},
                {"blockKey":"approval-opinion","title":"审批意见","sortNo":1}
            ]}""",
            0L,
            "sys:flow-seed",
            now,
            "sys:flow-seed",
            now,
        )
    }

    @Suppress("LongParameterList") // INSERT 列位直映面——runtime 仓同款口径
    private fun seedField(
        fieldKey: String,
        label: String,
        blockKey: String,
        sortNo: Int,
        required: Boolean,
        now: OffsetDateTime,
    ) {
        jdbc.update(
            "INSERT INTO kx_form_field (form_key, field_key, parent_field_key, label, data_type, widget, required_flag, " +
                "readonly_flag, hidden_flag, dict_key, dict_leaf_only, semantic_role, sensitivity_level, sort_no, group_name, " +
                "deprecated, version_no, create_by, create_time, update_by, update_time) " +
                "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
            "seed-approval-sheet",
            fieldKey,
            null,
            label,
            "STRING",
            "input",
            required,
            false,
            false,
            null,
            true,
            null,
            "NONE",
            sortNo,
            blockKey,
            false,
            0L,
            "sys:flow-seed",
            now,
            "sys:flow-seed",
            now,
        )
    }

    /** FormSnapshot 真身形态（blocks 段 = R13 快照冻结目录；fields = SnapshotField 树） */
    private fun demoSnapshotJson(): String = DEMO_SNAPSHOT_JSON

    private companion object {
        const val DEMO_SNAPSHOT_JSON = """{"json":{
            "formKey":"seed-approval-sheet",
            "version":1,
            "schemaVersion":1,
            "woTypeCode":null,
            "bizPrefix":null,
            "fields":[
                {"fieldKey":"apply-title","label":"申请标题","dataType":"STRING","widget":"input","required":true,"sortNo":0,"groupName":"apply-info","children":[]},
                {"fieldKey":"apply-reason","label":"申请事由","dataType":"STRING","widget":"textarea","required":false,"sortNo":1,"groupName":"apply-info","children":[]},
                {"fieldKey":"approval-opinion","label":"审批意见","dataType":"STRING","widget":"textarea","required":true,"sortNo":2,"groupName":"approval-opinion","children":[]}
            ],
            "layout":null,
            "blocks":[
                {"blockKey":"apply-info","title":"申请信息","sortNo":0},
                {"blockKey":"approval-opinion","title":"审批意见","sortNo":1}
            ],
            "bindings":[],
            "tableVersions":{}
        },"dictKeys":[],"deprecatedKeys":[]}"""
    }

    private fun formExists(): Boolean =
        requireNotNull(
            jdbc.queryForObject(
                "SELECT count(*) FROM kx_form_def WHERE form_key = ?",
                Int::class.java,
                "seed-approval-sheet",
            ),
        ) > 0

    // ------------------------------------------------------------ 标准审批流程（真实发布管线）

    private fun seedProcessDef(
        defKey: String,
        resource: String,
        name: String,
    ) {
        definitionService.createDefinition(
            defKey = defKey,
            name = name,
            categoryKey = "seed",
            source = "CUSTOM",
            actor = "sys:flow-seed",
        )
        val bpmnXml =
            javaClass.classLoader
                .getResourceAsStream(resource)
                ?.readBytes()
                ?.decodeToString()
                ?: error("审批种子 BPMN 资产缺失：$resource")
        val result = definitionService.publish(defKey, bpmnXml, BpmnCompiler.COMPILER_VERSION, "sys:flow-seed")
        log.info(
            "flow approval template published: defKey={} version={} irHash={}",
            defKey,
            result.version,
            result.irHash,
        )
    }

    private fun processDefPublished(defKey: String): Boolean =
        requireNotNull(
            jdbc.queryForObject(
                "SELECT count(*) FROM kx_process_version WHERE process_def_key = ? AND ir_json IS NOT NULL",
                Int::class.java,
                defKey,
            ),
        ) > 0
}
