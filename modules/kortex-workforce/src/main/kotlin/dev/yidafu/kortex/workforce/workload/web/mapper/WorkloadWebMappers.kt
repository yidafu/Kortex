package dev.yidafu.kortex.workforce.workload.web.mapper

import dev.yidafu.kortex.workforce.api.WorkloadSnapshotView
import dev.yidafu.kortex.workforce.api.model.WorkloadSnapshot

/*
 * workload 子域 web 投影收口（设计 §2.4.5 workload/web 行——协议映射零业务语义，规则 6）：
 * 端口视图（api.WorkloadSnapshotView，kotlinx Instant 载体）→ 契约模型投影。
 */

/** 负载快照端口视图 → 契约模型投影 */
internal fun WorkloadSnapshotView.toWire(): WorkloadSnapshot =
    WorkloadSnapshot(
        personId = personId,
        inFlightCount = inFlightCount,
        signedCount = signedCount,
        candidateCount = candidateCount,
        delegatedCount = delegatedCount,
        subtaskCount = subtaskCount,
        lastUpdated = lastUpdated,
    )
