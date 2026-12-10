package dev.yidafu.kortex.flow.core.kernel.eval

import dev.yidafu.kortex.flow.core.kernel.engine.ExecutionAggregate
import dev.yidafu.kortex.flow.core.kernel.engine.MiRole
import dev.yidafu.kortex.flow.core.kernel.ports.FlowClock
import dev.yidafu.kortex.flow.core.kernel.ports.SnapshotProjectionPort
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * FL8 求值投影构造：`form`（快照只读字段 bean）/ `task`（受评节点 MI 计数·票签聚合）/
 * `env`（actor / now / businessKey / nodeKey / defKey）三段。按命令惰性构造、命令内缓存一次
 * 投影不可变，命令重试重复求值幂等（重试安全前提）。
 */
class ProjectionBuilder(
    private val businessKey: String,
    private val defKey: String,
    private val actor: String?,
    private val clock: FlowClock,
    private val snapshotPort: SnapshotProjectionPort,
    private val aggregate: ExecutionAggregate,
) {
    private val cache = mutableMapOf<String, JsonObject>()
    private val envNow: String by lazy { clock.now().toString() }

    /** 受评节点投影（task 段随节点键区分——MI 计数 / 票签是该节点的聚合） */
    fun projectionFor(nodeKey: String): JsonObject =
        cache.getOrPut(nodeKey) {
            buildJsonObject {
                put("form", formSection())
                put("task", taskSection(nodeKey))
                put("env", envSection(nodeKey))
            }
        }

    private fun formSection(): JsonObject = snapshotPort.project(businessKey) ?: JsonObject(emptyMap())

    private fun taskSection(nodeKey: String): JsonObject =
        buildJsonObject {
            val miParent =
                aggregate
                    .instsOfNode(
                        nodeKey,
                    ).firstOrNull { it.miRole == MiRole.PARENT }
            if (miParent != null) {
                put("total", miParent.miTotal)
                put("active", miParent.miActive)
                put("completed", miParent.miCompleted)
                put("rejected", miParent.miReject)
            }
            val votes =
                aggregate
                    .instsOfNode(nodeKey)
                    .flatMap { inst -> aggregate.tasksOfInst(inst.id) }
                    .mapNotNull { t -> t.vote?.name }
                    .ifEmpty {
                        // 瞬态节点（排他网关等零活动实例）求值回退：实例级票面聚合
                        // （网关后继票签驱动分流时 per-node 聚合无数据源，
                        //   回退整实例已完成任务票面；FL8 投影只读不可变语义不变）
                        aggregate.tasks.values.mapNotNull { t -> t.vote?.name }
                    }
            put("votes", JsonArray(votes.map { JsonPrimitive(it) }))
        }

    private fun envSection(nodeKey: String): JsonObject =
        buildJsonObject {
            actor?.let { put("actor", it) }
            put("now", envNow)
            put("businessKey", businessKey)
            put("nodeKey", nodeKey)
            put("defKey", defKey)
        }
}
