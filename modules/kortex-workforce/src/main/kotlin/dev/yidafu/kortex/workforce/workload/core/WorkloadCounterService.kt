package dev.yidafu.kortex.workforce.workload.core

import dev.yidafu.kortex.workforce.api.PersonDelta
import dev.yidafu.kortex.workforce.api.WorkloadCounterApi
import dev.yidafu.kortex.workforce.org.core.WorkforceProperties
import dev.yidafu.kortex.workforce.org.domain.repository.PersonRepository
import dev.yidafu.kortex.workforce.workload.domain.repository.WorkloadDeltas
import dev.yidafu.kortex.workforce.workload.domain.repository.WorkloadRepository
import dev.yidafu.kortex.workforce.workload.domain.repository.WorkloadWeight
import java.time.OffsetDateTime
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.TransactionDefinition
import org.springframework.transaction.support.TransactionTemplate

/*
 * 负载计数回写服务（WorkloadCounterApi 实现；原仓 WorkloadCounterService.kt:33-60 口径）：
 * 尽力而为档——空增量跳过 → username 批反查（失败 warn 不抛，调用方业务零阻塞）→ 逐人
 * REQUIRES_NEW 短事务 adjust（计数失败不回滚调用方业务）。净误差由每日校准绝对值覆盖自愈
 * （校准 Job 后置 §6-6）；weight = kortex.workforce.workload-candidate-weight 缺省 0.5（§2.7）。
 * 事务形态例外于域定式：@Transactional 不挂本服务——短事务由构造期 TransactionTemplate 显式
 * REQUIRES_NEW 传播承载（core 唯一事务层仍成立，形态为模板显式档）。
 */
@Service
class WorkloadCounterService(
    private val workloadRepo: WorkloadRepository,
    private val personRepo: PersonRepository,
    private val properties: WorkforceProperties,
    txManager: PlatformTransactionManager,
) : WorkloadCounterApi {
    private val log = LoggerFactory.getLogger(WorkloadCounterService::class.java)

    /** 逐人短事务模板（REQUIRES_NEW——挂起调用方事务独立提交/回滚，尽力而为档语义面） */
    private val shortTx: TransactionTemplate =
        TransactionTemplate(txManager).apply { propagationBehavior = TransactionDefinition.PROPAGATION_REQUIRES_NEW }

    /** 逐人读事务模板（REQUIRED——反查并入调用方事务有则搭车、无则自起，端口独立可用语义） */
    private val readTx: TransactionTemplate = TransactionTemplate(txManager)

    /** 反查算子缝（internal 直测位——尽力而为档两 warn 臂的纯 JVM 直测锚，requireInserted 先例同款） */
    internal var personLookup: (Collection<String>) -> List<dev.yidafu.kortex.workforce.org.domain.table.PersonRow> =
        { usernames -> lookupRows(usernames) }

    private fun lookupRows(usernames: Collection<String>): List<dev.yidafu.kortex.workforce.org.domain.table.PersonRow> {
        val rows = mutableListOf<dev.yidafu.kortex.workforce.org.domain.table.PersonRow>()
        readTx.executeWithoutResult { rows += personRepo.findByUsernames(usernames) }
        return rows
    }

    /** 写入算子缝（同上——REQUIRES_NEW adjust 直测锚） */
    internal var adjustOp: (Long, PersonDelta) -> Unit = { personId, delta -> shortTxExecute(personId, delta) }

    override fun applyDeltas(deltas: List<PersonDelta>) {
        val meaningful = deltas.filterNot { it.isEmpty }
        if (meaningful.isEmpty()) return
        val idByName =
            runCatching { personLookup(meaningful.map { it.username }) }
                .onFailure { log.warn("负载计数人员反查失败（尽力而为档跳过）：{}", it.message) }
                .getOrNull()
                ?: return
        val idByUsername = idByName.associateBy { it.username }
        for (delta in meaningful) {
            val person = idByUsername[delta.username] ?: continue // 查不到静默跳过（username 键纪律 D23）
            runCatching {
                adjustOp(person.id, delta)
            }.onFailure { log.warn("负载计数写入失败（每日校准自愈）person={}：{}", person.username, it.message) }
        }
    }

    /** REQUIRES_NEW 逐人短事务（计数失败不回滚调用方业务——原仓同构） */
    private fun shortTxExecute(
        personId: Long,
        delta: PersonDelta,
    ) {
        shortTx.executeWithoutResult {
            workloadRepo.adjust(
                personId = personId,
                deltas = WorkloadDeltas(delta.signed, delta.candidate, delta.delegated, delta.subtask),
                weight = WorkloadWeight(properties.workloadCandidateWeight()),
                actor = ACTOR_KEY,
                now = OffsetDateTime.now(java.time.ZoneOffset.UTC),
            )
        }
    }

    private companion object {
        /** 机器回写主体（计数维护非人工操作——sys:* 机器主体口径 R5） */
        const val ACTOR_KEY = "sys:workload-counter"
    }
}
