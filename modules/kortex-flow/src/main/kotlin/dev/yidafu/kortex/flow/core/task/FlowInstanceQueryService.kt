package dev.yidafu.kortex.flow.core.task

import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.flow.core.kernel.FlowErrorCodes
import dev.yidafu.kortex.flow.core.kernel.command.TransactionExecutor
import dev.yidafu.kortex.flow.core.kernel.engine.ExecutionStore
import dev.yidafu.kortex.flow.core.kernel.engine.InstanceSnapshot
import dev.yidafu.kortex.flow.domain.repository.ProcessDefinitionRepository
import kotlinx.datetime.Instant

/*
 * 实例读面（实例视图含 di + 轨迹合流分页——与任务清单读面同族、按聚合拆开）：
 * 实例面的谓词形状是「一个单据的整棵执行树 + 其钉版定义」，与清单面的「按人扫任务」不是一回事，
 * 合在一个门面里只会让分页与过滤语义互相牵制。
 *
 * 为什么 di 与执行树分两次事务读：di 来自**发起时钉版的定义版本行**，与执行树是两个聚合的读；
 * 合成一个长事务等于把定义表读路径挂进实例读事务，而两个都是只读投影——换不到一致性收益。
 *
 * 刻意留给协议层的：词表窄化（`enumOf`）与 `diXml` 的 JSON 对象承载形状——那是 wire 的形状，
 * 不是领域语义。
 */

/** 节点活动视图（mi 三列窄化在此发生：`miTotal = 0` = 该节点无多实例语义 ⇒ 三列整体不出数） */
data class ActivityView(
    val activityId: String,
    val state: String,
    val activityName: String?,
    val assignee: String?,
    val enteredAt: Instant,
    val miTotal: Int?,
    val miActive: Int?,
    val miCompleted: Int?,
)

/** 实例视图（`diXml` = 发起时钉版的 BPMN XML 原文，无版本行 = 无图形投影；承载形状留协议层） */
data class InstanceView(
    val businessKey: String,
    val defKey: String,
    val state: String,
    val startedAt: Instant,
    val instanceId: String,
    val defVersion: Int,
    val initiator: String?,
    val endedAt: Instant?,
    val activities: List<ActivityView>,
    val diXml: String?,
)

/** 轨迹条目族（一期 ACTIVITY + TASK 两族；APPROVAL 悬置、OPERATION 随流转日志读面批） */
enum class TimelineEntryKind {
    ACTIVITY,
    TASK,
}

/**
 * 轨迹一行。
 *
 * `seq` = 合流排序**之后**重排的展示序（不是库里的行号）——合流前的行统一占 0，
 * 使排序在同时刻条目上保持「活动历史 → 任务历史 → 在办任务」的输入序。
 * APPROVAL / OPERATION 的 reason / detail 是 wire 占位，不进领域载体。
 */
data class TimelineRow(
    val entryType: TimelineEntryKind,
    val seq: Long,
    val occurredAt: Instant,
    val nodeKey: String,
    val nodeName: String?,
    val actor: String?,
    val state: String?,
    val vote: String?,
    val comment: String?,
)

/** 轨迹视图（`page` / `size` = 钳制后的生效值） */
data class TimelineView(
    val rows: List<TimelineRow>,
    val page: Int,
    val size: Int,
    val total: Long,
)

/** 实例读面（快照装载 + 视图投影 + 轨迹合流 + 入参钳制） */
class FlowInstanceQueryService(
    private val store: ExecutionStore,
    private val definitions: ProcessDefinitionRepository,
    private val tx: TransactionExecutor,
) {
    /** 实例视图（含 di） */
    fun view(businessKey: String): InstanceView {
        val snapshot = snapshotOf(businessKey)
        return project(businessKey, snapshot, diXmlOf(snapshot))
    }

    /** 轨迹（entryType 越表值 = 空集而非 400——读面宽容口径） */
    fun timeline(
        businessKey: String,
        entryType: String? = null,
        page: Int = 1,
        size: Int = 20,
    ): TimelineView = projectTimeline(snapshotOf(businessKey), entryType, page, size)

    /** 实例投影（纯函数，脱离数据库可测） */
    internal fun project(
        businessKey: String,
        snapshot: InstanceSnapshot,
        diXml: String?,
    ): InstanceView {
        val root = snapshot.root()
        val assigneeByInst = snapshot.tasks.associate { it.activityInstId to it.assignee }
        return InstanceView(
            businessKey = businessKey,
            defKey = snapshot.defKey,
            state = root.state.name,
            startedAt = root.startedAt,
            instanceId = root.instanceId,
            defVersion = snapshot.version,
            initiator = root.startedBy,
            endedAt = root.endedAt,
            activities =
                snapshot.activityInsts.map { inst ->
                    ActivityView(
                        activityId = inst.activityId,
                        state = inst.state.name,
                        activityName = snapshot.ir.node(inst.activityId)?.name,
                        assignee = assigneeByInst[inst.id],
                        enteredAt = inst.enteredAt,
                        miTotal = inst.miTotal.takeIf { v -> v > 0 },
                        miActive = inst.miActive.takeIf { v -> inst.miTotal > 0 },
                        miCompleted = inst.miCompleted.takeIf { v -> inst.miTotal > 0 },
                    )
                },
            diXml = diXml,
        )
    }

    /** 轨迹合流投影（过滤 → 排序 → 重排序号 → 切页；顺序即语义，换序改 `total` 与页边界） */
    internal fun projectTimeline(
        snapshot: InstanceSnapshot,
        entryType: String?,
        page: Int,
        size: Int,
    ): TimelineView {
        val effectivePage = page.coerceAtLeast(1)
        val effectiveSize = size.coerceIn(1, MAX_PAGE_SIZE)
        val ordered =
            rowsOf(snapshot)
                .filter { entryType == null || it.entryType.name == entryType }
                .sortedWith(compareBy({ it.occurredAt }, { it.seq }))
                .mapIndexed { index, row -> row.copy(seq = (index + 1).toLong()) }
        return TimelineView(
            rows = ordered.drop((effectivePage - 1) * effectiveSize).take(effectiveSize),
            page = effectivePage,
            size = effectiveSize,
            total = ordered.size.toLong(),
        )
    }

    /** 三族合流（活动历史 + 任务历史 + 在办任务；在办行的时刻取所在活动实例进入时刻，取不到回落实例发起时刻） */
    private fun rowsOf(snapshot: InstanceSnapshot): List<TimelineRow> {
        val nodeNameOf = { key: String -> snapshot.ir.node(key)?.name }
        val activities =
            snapshot.hiActivities.map { hi ->
                TimelineRow(
                    entryType = TimelineEntryKind.ACTIVITY,
                    seq = 0,
                    occurredAt = hi.completedAt,
                    nodeKey = hi.activityId,
                    nodeName = nodeNameOf(hi.activityId),
                    actor = null,
                    state = hi.finalState?.name,
                    vote = null,
                    comment = null,
                )
            }
        val hiTasks =
            snapshot.hiTasks.map { hi ->
                TimelineRow(
                    entryType = TimelineEntryKind.TASK,
                    seq = 0,
                    occurredAt = hi.completedAt,
                    nodeKey = hi.nodeKey,
                    nodeName = nodeNameOf(hi.nodeKey),
                    actor = hi.assignee,
                    state = "COMPLETED",
                    vote = hi.vote?.name,
                    comment = hi.comment,
                )
            }
        val liveTasks =
            snapshot.tasks
                .filter { it.state.name == "CREATED" || it.state.name == "CLAIMED" }
                .map { task ->
                    TimelineRow(
                        entryType = TimelineEntryKind.TASK,
                        seq = 0,
                        occurredAt =
                            snapshot.activityInsts
                                .firstOrNull { it.id == task.activityInstId }
                                ?.enteredAt
                                ?: snapshot.root().startedAt,
                        nodeKey = task.nodeKey,
                        nodeName = task.nodeName,
                        actor = task.assignee,
                        state = task.state.name,
                        vote = null,
                        comment = null,
                    )
                }
        return activities + hiTasks + liveTasks
    }

    /** di 图形投影源文（实例视图含 di 供流程进度卡） */
    private fun diXmlOf(snapshot: InstanceSnapshot): String? =
        tx
            .inTransaction { definitions.findVersion(snapshot.defKey, snapshot.version) }
            ?.bpmnXml

    private fun snapshotOf(businessKey: String): InstanceSnapshot =
        tx.inTransaction { store.loadInstance(businessKey) }
            ?: throw KortexException(FlowErrorCodes.INSTANCE_NOT_FOUND, "实例不存在：$businessKey")
}
