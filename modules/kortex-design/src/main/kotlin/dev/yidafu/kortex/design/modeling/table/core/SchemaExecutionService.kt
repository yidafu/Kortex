package dev.yidafu.kortex.design.modeling.table.core

import dev.yidafu.kortex.common.actor.ActorContext
import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.design.api.model.SchemaPlanStatus
import dev.yidafu.kortex.design.modeling.table.domain.repository.DdlChangeLogRepository
import dev.yidafu.kortex.design.modeling.table.domain.repository.SchemaChangeRepository
import dev.yidafu.kortex.design.modeling.table.domain.repository.SchemaPlanRepository
import dev.yidafu.kortex.design.modeling.table.domain.repository.SchemaVersionRepository
import dev.yidafu.kortex.design.modeling.table.domain.repository.TableRegistryRepository
import dev.yidafu.kortex.design.modeling.table.domain.table.ChangeExecuteStatus
import dev.yidafu.kortex.design.modeling.table.domain.table.SchemaChangeRow
import dev.yidafu.kortex.design.modeling.table.domain.table.SchemaPlanRow
import dev.yidafu.kortex.design.modeling.table.domain.table.TableRegistryRow
import dev.yidafu.kortex.design.modeling.table.infra.ddl.DdlExecutor
import dev.yidafu.kortex.design.modeling.table.infra.introspect.CurrentSchemaReader
import java.time.OffsetDateTime
import java.time.ZoneOffset
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import org.springframework.transaction.support.TransactionTemplate

/*
 * S4 执行服务（四步工作流第四步；表单域 §4.10.1 ④/§4.10.4 定案③）：
 * CAS 执行锁（全局同时仅一个 EXECUTING）→ DDL 逐条独立提交（不依赖 PG 事务性 DDL，每条独立连接事务）
 * → CurrentSchemaReader 再比对 → 成功单事务登记三件套（注册行 + 结构版本 + 台账只增写）；
 * 失败逆序回滚已执行部分 → FAILED + 台账记失败行（回滚 SQL 仅此通道消费，人工执行面不设）。
 *
 * 事务边界：DDL 执行段不可入 Spring 事务（逐条独立提交语义）——本类方法不标 @Transactional，
 * 登记段经 [TransactionTemplate] 编程式短事务（M04 §4.5 执行防护同构）。
 */

@Service
@Suppress("LongParameterList") // S4 执行聚合面：仓族四件 + 执行/读回端口 + 方案服务 + 编程式事务模板（DDL 逐条独立提交语义要求）
class SchemaExecutionService(
    private val registryRepo: TableRegistryRepository,
    private val planRepo: SchemaPlanRepository,
    private val changeRepo: SchemaChangeRepository,
    private val versionRepo: SchemaVersionRepository,
    private val ddlLogRepo: DdlChangeLogRepository,
    private val executor: DdlExecutor,
    private val reader: CurrentSchemaReader,
    private val planService: SchemaPlanService,
    private val txTemplate: TransactionTemplate,
) {
    private val log = LoggerFactory.getLogger(SchemaExecutionService::class.java)

    @Suppress("UNCHECKED_CAST") // TransactionTemplate.execute 返回 T?（Java 签名）；block 恒返回非空——CHECKCAST 直转零分支
    private fun <T> tx(block: () -> T): T =
        txTemplate.execute(
            org.springframework.transaction.support
                .TransactionCallback { block() },
        ) as T

    fun execute(
        planId: Long,
        expectedVersion: Long? = null,
    ): SchemaPlanRow {
        val actor = ActorContext.require().username
        val plan = planService.requirePlan(planId)
        if (plan.status != SchemaPlanStatus.APPROVED) {
            throw KortexException(
                TableErrorCodes.SCHEMA_PLAN_STATE_CONFLICT,
                "方案 ${plan.planNo} 状态为 ${plan.status}，仅 APPROVED 可执行",
            )
        }
        val changes = tx { changeRepo.findByPlanId(planId) }

        // 执行前 checksum 重算（批准后变更行被改即拒——40963）
        val actual = Checksums.sha256Hex(changes.joinToString("\n") { it.ddlText })
        if (actual != plan.checksum) {
            throw KortexException(TableErrorCodes.CHECKSUM_MISMATCH, "checksum 不符：${plan.checksum} ≠ $actual（变更集可能被篡改）")
        }

        // 平台级执行锁：全局同时仅一个 EXECUTING
        if (tx { planRepo.existsExecutingGlobally() }) {
            throw KortexException(TableErrorCodes.SCHEMA_PLAN_EXECUTE_LOCKED, "已有方案在执行中（平台级执行锁），请稍后重试")
        }
        val locked =
            txTemplate.execute {
                planRepo.startExecuting(planId, expectedVersion ?: plan.versionNo, actor, OffsetDateTime.now(ZoneOffset.UTC))
            } == true
        if (!locked) throw SchemaPlanService.versionConflict()

        val executed = mutableListOf<SchemaChangeRow>()
        try {
            changes.forEach { change ->
                val durationMs = executor.execute(change.ddlText)
                executed.add(change)
                txTemplate.execute {
                    changeRepo.markExecuteStatus(
                        planId,
                        change.executeOrder,
                        ChangeExecuteStatus.EXECUTED,
                        actor,
                        OffsetDateTime.now(ZoneOffset.UTC),
                    )
                }
                txTemplate.execute {
                    ddlLogRepo.insert(
                        planNo = plan.planNo,
                        tableName = plan.tableName,
                        operation = change.changeType,
                        ddlText = change.ddlText,
                        checksum = change.checksum,
                        operator = actor,
                        approvedBy = plan.approvedBy,
                        result = SchemaPlanService.RESULT_SUCCESS,
                        durationMs = durationMs,
                        now = OffsetDateTime.now(ZoneOffset.UTC),
                    )
                }
            }
            verifyAgainstLive(plan, changes)
        } catch (t: Throwable) {
            log.error("DDL 执行失败，逆序回滚 {} 条：plan={}", executed.size, plan.planNo, t)
            rollback(executed, plan, actor)
            finishAndLog(planId, plan, actor, SchemaPlanService.RESULT_FAILED, java.util.Objects.toString(t.message, "DDL 执行失败"))
            return tx<SchemaPlanRow> { java.util.Objects.requireNonNull<SchemaPlanRow>(planRepo.findById(planId)) }
        }

        // 成功：单事务登记三件套（注册行 ACTIVE + 版本推高｜结构版本快照｜台账已逐条落）
        val registry = tx<TableRegistryRow> { java.util.Objects.requireNonNull<TableRegistryRow>(registryRepo.findByName(plan.tableName)) }
        val targetStructure = registry.structureDef
        val targetVersion = registry.currentStructureVersion + 1
        txTemplate.execute {
            // CAS 0 行（执行期间建模定义被并发修改）由仓直接抛 40902
            registryRepo.markExecuted(
                registry.id,
                registry.versionNo,
                targetVersion,
                targetStructure,
                actor,
                OffsetDateTime.now(ZoneOffset.UTC),
            )
            versionRepo.insert(plan.tableName, targetVersion, plan.planNo, targetStructure, OffsetDateTime.now(ZoneOffset.UTC))
        }
        txTemplate.execute {
            val current = java.util.Objects.requireNonNull<SchemaPlanRow>(planRepo.findById(planId))
            planRepo.finish(planId, current.versionNo, SchemaPlanStatus.SUCCESS, actor, OffsetDateTime.now(ZoneOffset.UTC))
        }
        return tx<SchemaPlanRow> { java.util.Objects.requireNonNull<SchemaPlanRow>(planRepo.findById(planId)) }
    }

    /** 执行后再比对（M04 §4.5 防护第 4 步）——差异判定见 [LiveVerifier]（纯函数全分支单测） */
    private fun verifyAgainstLive(
        plan: SchemaPlanRow,
        changes: List<SchemaChangeRow>,
    ) {
        val registry = tx<TableRegistryRow> { java.util.Objects.requireNonNull<TableRegistryRow>(registryRepo.findByName(plan.tableName)) }
        val failures = LiveVerifier.failures(registry.structureDef, reader.read(plan.tableName))
        if (failures.isNotEmpty()) {
            error("执行后 live 比对失败（表 ${plan.tableName}，变更 ${changes.size} 条）：${failures.joinToString("; ")}")
        }
    }

    /** 失败逆序回滚（renderRollback 产物仅此通道消费；回滚失败尽力而为记日志不掩盖主因） */
    private fun rollback(
        executed: List<SchemaChangeRow>,
        plan: SchemaPlanRow,
        actor: String,
    ) {
        executed.reversed().forEach { change ->
            // 回滚结果如实记录（历史实现恒记 FAILED——回滚成功也报失败，运维会误判存在脏表残留）
            val rolledBack =
                try {
                    executor.execute(change.rollbackSql)
                    true
                } catch (t: Throwable) {
                    log.error("回滚 SQL 执行失败（人工介入）：{}", change.rollbackSql, t)
                    false
                }
            txTemplate.execute {
                changeRepo.markExecuteStatus(
                    plan.id,
                    change.executeOrder,
                    ChangeExecuteStatus.ROLLED_BACK,
                    actor,
                    OffsetDateTime.now(ZoneOffset.UTC),
                )
            }
            txTemplate.execute {
                ddlLogRepo.insert(
                    planNo = plan.planNo,
                    tableName = plan.tableName,
                    operation = "ROLLBACK_${change.changeType}",
                    ddlText = change.rollbackSql,
                    checksum = null,
                    operator = actor,
                    approvedBy = plan.approvedBy,
                    result = if (rolledBack) SchemaPlanService.RESULT_SUCCESS else SchemaPlanService.RESULT_FAILED,
                    durationMs = null,
                    now = OffsetDateTime.now(ZoneOffset.UTC),
                )
            }
        }
    }

    private fun finishAndLog(
        planId: Long,
        plan: SchemaPlanRow,
        actor: String,
        result: String,
        message: String,
    ) {
        txTemplate.execute {
            val current = java.util.Objects.requireNonNull<SchemaPlanRow>(planRepo.findById(planId))
            planRepo.finish(planId, current.versionNo, SchemaPlanStatus.FAILED, actor, OffsetDateTime.now(ZoneOffset.UTC))
        }
        txTemplate.execute {
            ddlLogRepo.insert(
                planNo = plan.planNo,
                tableName = plan.tableName,
                operation = "EXECUTE_FAILED",
                ddlText = message,
                checksum = null,
                operator = actor,
                approvedBy = plan.approvedBy,
                result = result,
                durationMs = null,
                now = OffsetDateTime.now(ZoneOffset.UTC),
            )
        }
    }
}
