package dev.yidafu.kortex.workforce.workload.core

import dev.yidafu.kortex.workforce.api.WorkloadApi
import dev.yidafu.kortex.workforce.api.WorkloadSnapshotView
import dev.yidafu.kortex.workforce.workload.domain.repository.WorkloadRepository
import kotlinx.datetime.Instant
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

/*
 * 负载快照读服务（WorkloadApi 实现——分派域 CAPACITY 起步停用行 + 统计域 WorkloadPort 消费面）：
 * 无快照者不出现于结果（不落假 0——「无快照 = 不参与容量比较」降级语义，D31/统计域同源口径）。
 * in_flight 派生列读直出（写侧重算权威）。
 */
@Service
class WorkloadReadService(
    private val workloadRepo: WorkloadRepository,
) : WorkloadApi {
    @Transactional(readOnly = true, rollbackFor = [Exception::class])
    override fun snapshots(personIds: Collection<Long>): Map<Long, WorkloadSnapshotView> =
        workloadRepo
            .findByPersonIds(personIds)
            .associate {
                it.personId to
                    WorkloadSnapshotView(
                        personId = it.personId,
                        inFlightCount = it.inFlightCount,
                        signedCount = it.signedCount,
                        candidateCount = it.candidateCount,
                        delegatedCount = it.delegatedCount,
                        subtaskCount = it.subtaskCount,
                        lastUpdated = Instant.fromEpochMilliseconds(it.lastUpdated.toInstant().toEpochMilli()),
                    )
            }
}
