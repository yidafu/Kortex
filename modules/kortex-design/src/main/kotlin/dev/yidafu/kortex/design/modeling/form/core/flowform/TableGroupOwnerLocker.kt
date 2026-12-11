package dev.yidafu.kortex.design.modeling.form.core.flowform

import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.design.modeling.table.core.TableErrorCodes
import dev.yidafu.kortex.design.modeling.table.core.TableRegistryService
import java.time.OffsetDateTime
import org.springframework.stereotype.Component

/*
 * 一表一次发布期锁定器（R15-2 D 交付——第三层约束 + 2026-11-14 用户裁定②「四类全独占」，
 * 裁定②覆盖的 MANAGED/ASSOC 共享豁免表述：MAIN/SUB/MANAGED/ASSOC 任何角色首次发布
 * 都把 kx_table_registry.owner_form_key CAS 写入本 form_key）。
 *
 * lockOwners = CAS UPDATE owner_form_key WHERE 空（claimOwnerForForm 仓层既有 CAS）；
 * 已持锁同 form = 幂等重锁成功；CAS 0 行 / 读侧已见他族占用 = 他族抢先 → 42249（聚合报告全部竞得失败表）。
 * 调用方 = 联合发布事务内的表单发布端口适配（FormReleasePortAdapter.publishForRelease 两臂各一次，
 * 均在校验闸之后——已提交的他族占用先由 #16 报成 42271 明细，本器的 42249 只余并发抢先一种形态）。
 * 与字段绑定写面（FieldBindingService 首绑先占）的分工：绑定期 = 早告警、随解绑释放；本器 = 发布期定案。
 */

/** 注册中心 owner 锁窄端口（单测替换缝——TableRegistryService 为 final 类） */
interface TableGroupOwnerRegistryPort {
    /** 表名 → owner 现状（查无此表 = 键缺席——悬空引用） */
    fun ownersOf(tableNames: Collection<String>): Map<String, String?>

    /** CAS 锁定（owner 空才写；0 行 = 并发抢先） */
    fun claimIfAbsent(
        tableName: String,
        formKey: String,
        actor: String,
        now: OffsetDateTime,
    ): Boolean
}

@Component
class TableGroupOwnerRegistryAdapter(
    private val registry: TableRegistryService,
) : TableGroupOwnerRegistryPort {
    override fun ownersOf(tableNames: Collection<String>): Map<String, String?> =
        registry.findByNames(tableNames).associate { it.tableName to it.ownerFormKey }

    override fun claimIfAbsent(
        tableName: String,
        formKey: String,
        actor: String,
        now: OffsetDateTime,
    ): Boolean = registry.claimOwnerForForm(tableName, formKey, actor, now)
}

@Component
class TableGroupOwnerLocker(
    private val draftStore: TableGroupDraftStore,
    private val registryPort: TableGroupOwnerRegistryPort,
) {
    /**
     * 表组全表 owner 锁定（发布事务内调用——传播 MANDATORY 由 R15-4 编排面承接；
     * 悬空引用 40423 / 他族抢先 42249）。
     */
    fun lockOwners(
        formKey: String,
        actor: String,
        now: OffsetDateTime,
    ) {
        val tables = draftStore.listByFormKey(formKey).map { it.tableName }
        if (tables.isEmpty()) return
        val owners = registryPort.ownersOf(tables)
        val raced = mutableListOf<String>()
        for (tableName in tables) {
            when {
                tableName !in owners -> {
                    throw KortexException(TableErrorCodes.TABLE_NOT_FOUND, "表不存在（注册中心查无此行）：$tableName")
                }

                owners[tableName] == formKey -> {
                    Unit // 幂等重锁：同 form 已持锁 = 成功跳过
                }

                // 读侧已见他族占用（已提交占用通常先由 #16 校验拦成 42271——此臂是校验与锁定之间的窗口）
                owners[tableName] != null -> {
                    raced += tableName
                }

                // CAS 0 行 = 并发抢先
                !registryPort.claimIfAbsent(tableName, formKey, actor, now) -> {
                    raced += tableName
                }
            }
        }
        if (raced.isNotEmpty()) {
            throw KortexException(
                TableErrorCodes.TABLE_OWNER_LOCKED,
                "表已被其他表单族抢先锁定（发布期一表一次四类全独占，2026-11-14 用户裁定②）：${raced.joinToString()}",
            )
        }
    }
}
