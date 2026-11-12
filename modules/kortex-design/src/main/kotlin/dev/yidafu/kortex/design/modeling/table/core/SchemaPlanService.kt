package dev.yidafu.kortex.design.modeling.table.core

import dev.yidafu.kortex.common.actor.ActorContext
import dev.yidafu.kortex.common.api.ErrorCodes
import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.common.json.KJson
import dev.yidafu.kortex.design.api.SchemaPlanChange
import dev.yidafu.kortex.design.api.model.SchemaPlanStatus
import dev.yidafu.kortex.design.api.model.TableStatus
import dev.yidafu.kortex.design.modeling.form.core.binding.FieldBindingService
import dev.yidafu.kortex.design.modeling.table.domain.repository.DdlChangeLogRepository
import dev.yidafu.kortex.design.modeling.table.domain.repository.SchemaChangeRepository
import dev.yidafu.kortex.design.modeling.table.domain.repository.SchemaPlanRepository
import dev.yidafu.kortex.design.modeling.table.domain.repository.TableRegistryRepository
import dev.yidafu.kortex.design.modeling.table.domain.table.DdlChangeLogRow
import dev.yidafu.kortex.design.modeling.table.domain.table.ImpactRef
import dev.yidafu.kortex.design.modeling.table.domain.table.ImpactReport
import dev.yidafu.kortex.design.modeling.table.domain.table.SchemaChangeRow
import dev.yidafu.kortex.design.modeling.table.domain.table.SchemaPlanRow
import dev.yidafu.kortex.design.modeling.table.infra.ddl.DdlRenderer
import dev.yidafu.kortex.design.modeling.table.infra.introspect.CurrentSchemaReader
import java.time.OffsetDateTime
import java.time.ZoneOffset
import kotlinx.serialization.json.JsonObject
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

/*
 * S2 方案生成服务（四步工作流第二步；表单域 §4.10.1 ②/§4.10.4 定案①③）：
 * 对 live 库 diff → 白名单变更集 + checksum，生成即 PENDING_REVIEW；空变更集 NO_CHANGE 短路。
 * 影响面报告经 FieldBindingService 反查（table → form 唯一反查点，§4.10.2 方向收口）。
 */

@Service
@Suppress("LongParameterList") // 六协作者以上 = S2 方案聚合面（仓族 + 渲染/读回端口 + 影响面反查），构造注入收口非数据平铺
class SchemaPlanService(
    private val registryRepo: TableRegistryRepository,
    private val planRepo: SchemaPlanRepository,
    private val changeRepo: SchemaChangeRepository,
    private val ddlLogRepo: DdlChangeLogRepository,
    private val reader: CurrentSchemaReader,
    private val renderer: DdlRenderer,
    private val bindingService: FieldBindingService,
) {
    data class PlanDetail(
        val plan: SchemaPlanRow,
        val changes: List<SchemaChangeRow>,
        val impact: ImpactReport,
    )

    @Transactional
    fun generate(tableName: String): SchemaPlanRow {
        val actor = ActorContext.require().username
        val now = OffsetDateTime.now(ZoneOffset.UTC)
        val row =
            registryRepo.findByName(tableName)
                ?: throw KortexException(TableErrorCodes.TABLE_NOT_FOUND, "表不存在：$tableName")
        if (row.platform || row.status == TableStatus.ARCHIVED) {
            throw KortexException(TableErrorCodes.TABLE_STATE_CONFLICT, "平台资产/已归档表不生成方案（$tableName）")
        }
        planRepo.findActiveOf(tableName)?.let {
            throw KortexException(
                TableErrorCodes.SCHEMA_PLAN_STATE_CONFLICT,
                "表 $tableName 已有活跃方案（${it.planNo} · ${it.status}）——驳回或执行完毕后方可重新生成",
            )
        }

        val live = reader.read(tableName)
        val changes = StructureDiffer.diff(tableName, row.displayName, row.role, row.structureDef, live)
        val impact = impactOf(tableName)

        // 空变更集短路：NO_CHANGE 终态单，不产生审核空转
        if (changes.isEmpty()) {
            val planId = planRepo.insert(tempPlanNo(), tableName, SchemaPlanStatus.NO_CHANGE, "", 0, null, impact, actor, now)
            planRepo.assignPlanNo(planId, formalPlanNo(planId))
            return java.util.Objects.requireNonNull<SchemaPlanRow>(planRepo.findById(planId))
        }

        val rendered = changes.map { renderer.render(it) to renderer.renderRollback(it) }
        val checksum = Checksums.sha256Hex(rendered.joinToString("\n") { it.first })
        val targetVersion = row.currentStructureVersion + 1
        val planId =
            planRepo.insert(
                planNo = tempPlanNo(),
                tableName = tableName,
                status = SchemaPlanStatus.PENDING_REVIEW,
                checksum = checksum,
                changeCount = changes.size,
                targetVersion = targetVersion,
                impact = impact,
                actor = actor,
                now = now,
            )
        changeRepo.insertAll(
            planId,
            changes.mapIndexed { idx, change ->
                SchemaChangeRepository.Insert(
                    executeOrder = idx + 1,
                    changeType = change.changeType,
                    changeSpec = encodeSpec(change),
                    ddlText = rendered[idx].first,
                    rollbackSql = rendered[idx].second,
                    checksum = Checksums.sha256Hex(rendered[idx].first),
                )
            },
            actor,
            now,
        )
        ddlLogRepo.insert(
            planNo = formalPlanNo(planId),
            tableName = tableName,
            operation = OP_GENERATE,
            ddlText = "方案 ${formalPlanNo(planId)} 生成：变更集 ${changes.size} 条（待审核）",
            checksum = checksum,
            operator = actor,
            approvedBy = null,
            result = RESULT_SUCCESS,
            durationMs = null,
            now = now,
        )
        planRepo.assignPlanNo(planId, formalPlanNo(planId))
        return java.util.Objects.requireNonNull<SchemaPlanRow>(planRepo.findById(planId))
    }

    @Transactional(readOnly = true)
    fun detail(planId: Long): PlanDetail {
        val plan = requirePlan(planId)
        val changes = changeRepo.findByPlanId(planId)
        return PlanDetail(plan, changes, plan.impactReport ?: impactOf(plan.tableName))
    }

    @Transactional(readOnly = true)
    fun listPlans(
        page: Int,
        size: Int,
        status: SchemaPlanStatus?,
        tableName: String?,
    ): Pair<List<SchemaPlanRow>, Long> {
        val safePage = if (page < 1) 1 else page
        val safeSize = size.coerceIn(1, 200)
        return planRepo.list(safePage, safeSize, status, tableName)
    }

    /** 台账只读流水（只追加面；分页钳制） */
    @Transactional(readOnly = true)
    fun listLogs(
        page: Int,
        size: Int,
        tableName: String?,
        result: String?,
    ): Pair<List<DdlChangeLogRow>, Long> {
        val safePage = if (page < 1) 1 else page
        val safeSize = size.coerceIn(1, 200)
        return ddlLogRepo.list(safePage, safeSize, tableName, result)
    }

    @Transactional(readOnly = true)
    fun requirePlan(planId: Long): SchemaPlanRow =
        planRepo.findById(planId)
            ?: throw KortexException(TableErrorCodes.SCHEMA_PLAN_NOT_FOUND, "方案不存在：$planId")

    /** 影响面：反查引用绑定 + 天然安全注记（只增 + 无损放大下演进对既有绑定天然安全，§4.10.3） */
    private fun impactOf(tableName: String): ImpactReport {
        val refs = bindingService.impactOf(tableName)
        return ImpactReport(
            referencedBy =
                refs
                    .groupBy { it.formKey }
                    .map { (formKey, rows) -> ImpactRef(formKey = formKey, fieldCount = rows.size) },
            note =
                if (refs.isEmpty()) {
                    "该表暂无表单引用绑定（绑定面随表单子域批次启用）"
                } else {
                    "只增 + 无损放大白名单下，本次演进对既有绑定天然安全（旧快照读宽列无损）"
                },
        )
    }

    /** 变更集 → change_spec jsonb（wire 密封族线格式同源——KJson 编码） */
    private fun encodeSpec(change: SchemaPlanChange): JsonObject =
        KJson.default.encodeToJsonElement(SchemaPlanChange.serializer(), change) as JsonObject

    /** 唯一占位号（防并发撞 uk_plan_no）——insert 后同事务换正式号 */
    private fun tempPlanNo(): String = "SP-${OffsetDateTime.now(ZoneOffset.UTC).year}-${System.nanoTime()}"

    /** 正式展示号：SP-yyyy-nnnn（nnnn = planId，无竞态） */
    private fun formalPlanNo(planId: Long): String =
        java.lang.String.format(java.util.Locale.ROOT, "SP-%d-%04d", OffsetDateTime.now(ZoneOffset.UTC).year, planId)

    companion object {
        const val OP_GENERATE = "GENERATE"
        const val RESULT_SUCCESS = "SUCCESS"
        const val RESULT_FAILED = "FAILED"

        /** 版本冲突统一出口（CAS 0 行） */
        fun versionConflict(): KortexException = KortexException(ErrorCodes.VERSION_CONFLICT, "方案已被并发修改，请刷新后重试")
    }
}
