package dev.yidafu.kortex.flow.domain.repository

import dev.yidafu.kortex.flow.core.task.TaskView
import dev.yidafu.kortex.flow.domain.table.FlowHiTaskTable
import dev.yidafu.kortex.flow.domain.table.FlowTaskTable
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.or
import org.jetbrains.exposed.v1.jdbc.selectAll

/*
 * 任务面查询仓（§2.7 待办/已办——读面直读不过命令；GIN 谓词一期以 assignee 等值 + 在库候选过滤
 * 承载，候选 GIN 下推随任务面契约批调优；activeTasksOfActor 谓词 = assignee = me ∪ 候选含 me ×
 * 任务非终态）。
 */
class FlowTaskQueryRepository {
    fun activeTasksOfActor(actor: String): List<TaskView> =
        FlowTaskTable
            .selectAll()
            .where { (FlowTaskTable.assignee eq actor) or (FlowTaskTable.state eq "CREATED") }
            .filter { row -> isActorVisible(row, actor) && !isFinalState(row[FlowTaskTable.state]) }
            .map(::toView)

    fun doneTasksOfActor(actor: String): List<TaskView> =
        FlowHiTaskTable
            .selectAll()
            .where { FlowHiTaskTable.assignee eq actor }
            .map { r ->
                TaskView(
                    taskId = r[FlowHiTaskTable.taskId],
                    businessKey = r[FlowHiTaskTable.businessKey],
                    instanceId = r[FlowHiTaskTable.instanceId],
                    nodeKey = r[FlowHiTaskTable.nodeKey],
                    nodeName = null,
                    assignee = r[FlowHiTaskTable.assignee],
                    candidateUsers = emptyList(),
                    state = "COMPLETED",
                    vote = r[FlowHiTaskTable.vote],
                    claimAt = r[FlowHiTaskTable.claimAt],
                    completeAt = r[FlowHiTaskTable.completeAt],
                    createdAt = r[FlowHiTaskTable.completeAt],
                )
            }

    fun tasksOfBusiness(businessKey: String): List<TaskView> =
        FlowTaskTable
            .selectAll()
            .where { FlowTaskTable.businessKey eq businessKey }
            .map(::toView)

    /** 单任务行（命令后状态回读——TaskState wire 投影源） */
    fun taskOf(taskId: Long): TaskView? =
        FlowTaskTable
            .selectAll()
            .where { FlowTaskTable.id eq taskId }
            .firstOrNull()
            ?.let(::toView)

    fun businessKeyOfTask(taskId: Long): String? =
        FlowTaskTable
            .selectAll()
            .where { FlowTaskTable.id eq taskId }
            .firstOrNull()
            ?.get(FlowTaskTable.businessKey)

    fun nodeKeyOfTask(taskId: Long): String? =
        FlowTaskTable
            .selectAll()
            .where { FlowTaskTable.id eq taskId }
            .firstOrNull()
            ?.get(FlowTaskTable.nodeKey)

    private fun isActorVisible(
        row: ResultRow,
        actor: String,
    ): Boolean = row[FlowTaskTable.assignee] == actor || actor in row[FlowTaskTable.candidateUsers]

    private fun isFinalState(state: String): Boolean = state == "COMPLETED" || state.startsWith("CANCELLED")

    private fun toView(r: ResultRow): TaskView =
        TaskView(
            taskId = r[FlowTaskTable.id],
            businessKey = r[FlowTaskTable.businessKey],
            instanceId = r[FlowTaskTable.instanceId],
            nodeKey = r[FlowTaskTable.nodeKey],
            nodeName = r[FlowTaskTable.nodeName],
            assignee = r[FlowTaskTable.assignee],
            candidateUsers = r[FlowTaskTable.candidateUsers],
            state = r[FlowTaskTable.state],
            vote = r[FlowTaskTable.vote],
            claimAt = r[FlowTaskTable.claimAt],
            completeAt = r[FlowTaskTable.completeAt],
            createdAt = r[FlowTaskTable.createdAt],
        )
}
