package dev.yidafu.kortex.design.modeling.table.core

import dev.yidafu.kortex.common.actor.ActorContext
import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.design.api.model.DriftStatus
import dev.yidafu.kortex.design.api.model.TableStatus
import dev.yidafu.kortex.design.modeling.table.domain.repository.TableRegistryRepository
import dev.yidafu.kortex.design.modeling.table.domain.table.DriftReport
import dev.yidafu.kortex.design.modeling.table.domain.table.TableRegistryRow
import dev.yidafu.kortex.design.modeling.table.domain.table.render
import dev.yidafu.kortex.design.modeling.table.infra.introspect.CurrentSchemaReader
import dev.yidafu.kortex.design.modeling.table.infra.seed.TableSeedCatalog
import java.time.OffsetDateTime
import java.time.ZoneOffset
import org.slf4j.LoggerFactory
import org.springframework.boot.context.event.ApplicationReadyEvent
import org.springframework.context.event.EventListener
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

/*
 * 注册中心读面服务（§4.10.2 五服务之一；供给 §2.7.1 TableRegistryReadPort 同方法面——
 * port 接口随 form 子域校验链批次提取，本期 core 方法面就位）：
 * drift 手动检测（手动触发优先，定时后置）+ TableSeedCatalog 幂等预置（启动监听）。
 */

@Service
class TableRegistryService(
    private val registryRepo: TableRegistryRepository,
    private val reader: CurrentSchemaReader,
) {
    private val log = LoggerFactory.getLogger(TableRegistryService::class.java)

    private companion object {
        const val PLATFORM_ID_COLUMN = "id"
    }

    /** 手动 drift 检测：live ↔ 注册 structure_def 比对并回写（DRAFT/归档 = 无已执行结构，恒 NOT_CHECKED） */
    @Transactional
    fun driftCheck(tableName: String): DriftReport {
        val actor = ActorContext.require().username
        val now = OffsetDateTime.now(ZoneOffset.UTC)
        val row =
            registryRepo.findByName(tableName)
                ?: throw KortexException(TableErrorCodes.TABLE_NOT_FOUND, "表不存在：$tableName")
        if (row.platform) {
            throw KortexException(TableErrorCodes.TABLE_STATE_CONFLICT, "平台资产表随平台迁移通道治理，不走业务 drift 检测")
        }
        if (row.status != TableStatus.ACTIVE) {
            return DriftReport(checkedAt = now.toString(), differences = emptyList())
        }
        val live = reader.read(tableName)
        val differences = mutableListOf<String>()
        if (!live.exists) {
            differences.add("live 库不存在表 $tableName（注册快照 v${row.currentStructureVersion}）")
        } else {
            val liveByName = live.columns.associateBy { it.columnName }
            row.structureDef.columns.forEach { col ->
                val lc = liveByName[col.columnName]
                when {
                    lc == null -> {
                        differences.add("缺列：${col.columnName}（定义 ${col.spec().render()}）")
                    }

                    lc.spec() != col.spec() -> {
                        differences.add(
                            "类型漂移：${col.columnName} live=${lc.spec().render()} 注册=${col.spec().render()}",
                        )
                    }
                }
            }
            live.columns.forEach { lc ->
                // id = 平台注入主键（DdlRenderer CREATE_TABLE 注入），非 drift 域
                if (lc.columnName != PLATFORM_ID_COLUMN && row.structureDef.columnOf(lc.columnName) == null) {
                    differences.add("多余列：${lc.columnName}（live=${lc.spec().render()}，注册外）")
                }
            }
        }
        val report = DriftReport(checkedAt = now.toString(), differences = differences)
        val driftStatus =
            if (differences.isEmpty()) DriftStatus.CONSISTENT else DriftStatus.DRIFT_DETECTED
        registryRepo.updateDrift(row.id, driftStatus, report, actor, now)
        return report
    }

    @Transactional(readOnly = true)
    fun entriesOf(tableNames: Collection<String>): List<TableRegistryRow> = tableNames.mapNotNull { registryRepo.findByName(it) }

    /** owner 首绑锁定（form 绑定写面消费；0 行 = 已被他表单族锁定，42249 语义交调用方） */
    @Transactional
    fun claimOwnerForForm(
        tableName: String,
        formKey: String,
        actor: String,
        now: OffsetDateTime,
    ): Boolean =
        registryRepo.findByName(tableName)?.let { registryRepo.lockOwnerIfAbsent(it.id, formKey, actor, now) }
            ?: throw KortexException(TableErrorCodes.TABLE_NOT_FOUND, "表不存在：$tableName")

    /** owner 释放（绑定全量替换后不再引用的表；仅持有者本人可释放） */
    @Transactional
    fun releaseOwnerForForm(
        tableName: String,
        formKey: String,
        actor: String,
        now: OffsetDateTime,
    ) {
        registryRepo.findByName(tableName)?.let { registryRepo.releaseOwnerIfHeld(it.id, formKey, actor, now) }
    }

    @Transactional(readOnly = true)
    fun listActiveTables(): List<TableRegistryRow> = registryRepo.list(1, 200, TableStatus.ACTIVE, null, null).first

    @Transactional(readOnly = true)
    fun findByNames(names: Collection<String>): List<TableRegistryRow> = names.mapNotNull { registryRepo.findByName(it) }

    /** TableSeedCatalog 幂等预置（§4.10.4 定案⑥：kx_work_order 平台登记 + wo_alarm_record 示例） */
    @EventListener(ApplicationReadyEvent::class)
    @Transactional
    fun ensureSeeded() {
        val actor = "system"
        val now = OffsetDateTime.now(ZoneOffset.UTC)
        TableSeedCatalog.seeds.forEach { seed ->
            val existing = registryRepo.findByName(seed.tableName)
            if (existing == null) {
                registryRepo.insertSeed(seed, actor, now)
                log.info("table registry seeded: {} ({})", seed.tableName, if (seed.platform) "platform" else "sample")
            }
        }
    }
}
