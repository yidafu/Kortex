package dev.yidafu.kortex.workforce.workload.core

import dev.yidafu.kortex.workforce.api.PersonDelta
import dev.yidafu.kortex.workforce.api.WorkloadCounterApi
import dev.yidafu.kortex.workforce.org.core.WorkforceProperties
import dev.yidafu.kortex.workforce.org.domain.repository.PersonRepository
import dev.yidafu.kortex.workforce.org.domain.table.PersonRow
import dev.yidafu.kortex.workforce.workload.domain.repository.WorkloadDeltas
import dev.yidafu.kortex.workforce.workload.domain.repository.WorkloadRepository
import dev.yidafu.kortex.workforce.workload.domain.repository.WorkloadWeight
import java.time.OffsetDateTime
import java.time.ZoneOffset
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.TransactionDefinition
import org.springframework.transaction.support.TransactionTemplate

/*
 * 负载计数回写服务（WorkloadCounterApi 实现；原仓 WorkloadCounterService.kt:33-60 口径）：
 * 尽力而为档——空增量跳过 → username 批反查（失败 warn 不抛，调用方业务零阻塞）→ 逐人
 * REQUIRES_NEW 短事务 adjust（计数失败不回滚调用方业务）。净误差由每日校准绝对值覆盖自愈
 * （校准 Job 后置）；weight = kortex.workforce.workload-candidate-weight 缺省 0.5。
 * 事务形态例外于域定式：@Transactional 不挂本服务——短事务由构造期 TransactionTemplate 显式
 * REQUIRES_NEW 传播承载（core 唯一事务层仍成立，形态为模板显式档）。
 */

/** 人员反查端口（构造器注入点——单测传 fake，生产走 readTx + personRepo 默认实现） */
fun interface PersonLookupPort {
    fun find(usernames: Collection<String>): List<PersonRow>
}

/** 负载写入端口（构造器注入点——生产走 REQUIRES_NEW 短事务 + workloadRepo 默认实现） */
fun interface WorkloadAdjustPort {
    fun adjust(
        personId: Long,
        delta: PersonDelta,
    )
}

@Service
class WorkloadCounterService(
    private val workloadRepo: WorkloadRepository,
    private val personRepo: PersonRepository,
    private val properties: WorkforceProperties,
    txManager: PlatformTransactionManager,
    // 端口走构造器注入（nullable + Kotlin 默认值：Spring 装配时无对应 bean 即用默认实现，
    // 单测显式传 fake）。旧实现用 `internal var` 可写后门，生产对象在测试里可被任意改写。
    personLookupPort: PersonLookupPort? = null,
    adjustPort: WorkloadAdjustPort? = null,
) : WorkloadCounterApi {
    private val log = LoggerFactory.getLogger(WorkloadCounterService::class.java)

    /** 逐人短事务模板（REQUIRES_NEW——挂起调用方事务独立提交/回滚，尽力而为档语义面） */
    private val shortTx: TransactionTemplate =
        TransactionTemplate(txManager).apply { propagationBehavior = TransactionDefinition.PROPAGATION_REQUIRES_NEW }

    /** 逐人读事务模板（REQUIRED——反查并入调用方事务有则搭车、无则自起，端口独立可用语义） */
    private val readTx: TransactionTemplate = TransactionTemplate(txManager)

    private val lookup: PersonLookupPort =
        personLookupPort ?: PersonLookupPort { usernames -> lookupRows(usernames) }

    private val adjust: WorkloadAdjustPort =
        adjustPort ?: WorkloadAdjustPort { personId, delta -> shortTxExecute(personId, delta) }

    private fun lookupRows(usernames: Collection<String>): List<PersonRow> {
        val rows = mutableListOf<PersonRow>()
        readTx.executeWithoutResult { rows += personRepo.findByUsernames(usernames) }
        return rows
    }

    override fun applyDeltas(deltas: List<PersonDelta>) {
        val meaningful = deltas.filterNot { it.isEmpty }
        if (meaningful.isEmpty()) return
        val idByName =
            runCatching { lookup.find(meaningful.map { it.username }) }
                .onFailure { log.warn("负载计数人员反查失败（尽力而为档跳过）：{}", it.message) }
                .getOrNull()
                ?: return
        val idByUsername = idByName.associateBy { it.username }
        for (delta in meaningful) {
            val person = idByUsername[delta.username] ?: continue // 查不到静默跳过（username 键纪律 D23）
            runCatching {
                adjust.adjust(person.id, delta)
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
                now = OffsetDateTime.now(ZoneOffset.UTC),
            )
        }
    }

    private companion object {
        /** 机器回写主体（计数维护非人工操作——sys:* 机器主体口径 R5） */
        const val ACTOR_KEY = "sys:workload-counter"
    }
}
