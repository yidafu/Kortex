package dev.yidafu.kortex.flow.core.facade

import dev.yidafu.kortex.common.api.ErrorCodes
import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.flow.core.definition.CompileIssue
import dev.yidafu.kortex.flow.core.definition.DefinitionDetailView
import dev.yidafu.kortex.flow.core.definition.DefinitionListItem
import dev.yidafu.kortex.flow.core.definition.DefinitionListPage
import dev.yidafu.kortex.flow.core.definition.DefinitionListQuery
import dev.yidafu.kortex.flow.core.definition.DefinitionVersionDetail
import dev.yidafu.kortex.flow.core.definition.DefinitionVersionPage
import dev.yidafu.kortex.flow.core.definition.FlowDefinitionQueryService
import dev.yidafu.kortex.flow.core.definition.FlowDefinitionService
import dev.yidafu.kortex.flow.core.definition.ProcessDraftService
import dev.yidafu.kortex.flow.core.definition.PublishResult
import dev.yidafu.kortex.flow.core.scheduler.DeadJobView
import dev.yidafu.kortex.flow.core.scheduler.FlowDeadJobService
import dev.yidafu.kortex.flow.core.task.FlowInstanceQueryService
import dev.yidafu.kortex.flow.core.task.FlowTaskQueryService
import dev.yidafu.kortex.flow.core.task.FlowTaskService
import dev.yidafu.kortex.flow.core.task.InstanceOperationCommand
import dev.yidafu.kortex.flow.core.task.InstanceView
import dev.yidafu.kortex.flow.core.task.TaskActionCommand
import dev.yidafu.kortex.flow.core.task.TaskListQuery
import dev.yidafu.kortex.flow.core.task.TaskListView
import dev.yidafu.kortex.flow.core.task.TaskView
import dev.yidafu.kortex.flow.core.task.TimelineView

/*
 * FlowFacade 的唯一实现：只做「用例 → 编排服务」的翻译，自身零状态、零事务、零仓库访问。
 *
 * 为什么组合逻辑留在这里而不是各服务里：动作后回读（发起 / 运维 / 死信处置）需要同时用写面与读面，
 * 这属于用例装配，不属于任一聚合服务；把它放进写面服务会让写面持有读面依赖，放进读面服务同理。
 * 门面是两者唯一的合法交汇点，也是分层规则允许协议层看见的唯一点。
 *
 * 事务边界不在这一层：写面服务各自开单事务（命令管线 / 发布管线），读面服务各自开只读事务；
 * 门面若再包一层事务，会把「写命令 + 回读」合成一个长事务，改变现有并发可见性语义。
 */
@Suppress("LongParameterList") // 用例门面的依赖束 = 七个按聚合拆分的编排服务，打包成参数对象只是把 DI 清单换个地方写
class FlowFacadeService(
    private val definitions: FlowDefinitionService,
    private val definitionQuery: FlowDefinitionQueryService,
    private val drafts: ProcessDraftService,
    private val tasks: FlowTaskService,
    private val taskQuery: FlowTaskQueryService,
    private val instances: FlowInstanceQueryService,
    private val deadJobs: FlowDeadJobService,
) : FlowFacade {
    // ------------------------------------------------------------ 定义资产（写）

    override fun createDefinition(
        defKey: String,
        name: String,
        categoryKey: String?,
        source: String,
        actor: String,
    ): DefinitionListItem {
        definitions.createDefinition(defKey, name, categoryKey, source, actor)
        // 回读同一行：清单形状是调用方要的东西，定义行载体是持久化形状
        return definitionQuery.item(defKey)
    }

    override fun publishDefinition(
        defKey: String,
        bpmnXml: String,
        actor: String,
    ): PublishResult = definitions.publish(defKey, bpmnXml, actor = actor)

    override fun validateDefinition(
        defKey: String,
        bpmnXml: String,
    ): List<CompileIssue> = definitions.validate(defKey, bpmnXml)

    override fun suspendDefinition(
        defKey: String,
        actor: String,
    ): DefinitionListItem {
        definitions.suspendDefinition(defKey, actor)
        return definitionQuery.item(defKey)
    }

    override fun activateDefinition(
        defKey: String,
        actor: String,
    ): DefinitionListItem {
        definitions.activateDefinition(defKey, actor)
        return definitionQuery.item(defKey)
    }

    override fun saveDraft(
        defKey: String,
        bpmnXml: String,
        expectedDraftVersion: Long,
        actor: String,
    ): Long = drafts.saveDraft(defKey, bpmnXml, expectedDraftVersion, actor)

    // ------------------------------------------------------------ 定义资产（读）

    override fun definitionPage(query: DefinitionListQuery): DefinitionListPage = definitionQuery.page(query)

    override fun definition(defKey: String): DefinitionDetailView = definitionQuery.detail(defKey)

    override fun definitionVersions(
        defKey: String,
        page: Int,
        size: Int,
    ): DefinitionVersionPage = definitionQuery.versions(defKey, page, size)

    override fun definitionVersion(
        defKey: String,
        version: Int,
    ): DefinitionVersionDetail = definitionQuery.versionDetail(defKey, version)

    // ------------------------------------------------------------ 运行面（写）

    override fun startInstance(
        businessKey: String,
        defKey: String,
        actor: String,
        idemKey: String?,
    ): InstanceView {
        tasks.start(businessKey = businessKey, defKey = defKey, actor = actor, idemKey = idemKey)
        return instances.view(businessKey)
    }

    override fun claimTask(
        taskId: Long,
        actor: String,
        idemKey: String?,
    ): TaskView = tasks.claim(TaskActionCommand(taskId = taskId, actor = actor, idemKey = idemKey))

    override fun transferTask(
        taskId: Long,
        actor: String,
        target: String,
        idemKey: String?,
    ): TaskView = tasks.transfer(TaskActionCommand(taskId = taskId, actor = actor, idemKey = idemKey, newAssignee = target))

    override fun addSignTask(
        taskId: Long,
        actor: String,
        assignees: List<String>,
        idemKey: String?,
    ): TaskView {
        // 一期单签位：目标 = 首元素。形态校验在派发前拦停——空集合构造不出命令入参
        val target =
            assignees.firstOrNull()
                ?: throw KortexException(ErrorCodes.BAD_REQUEST, "加签目标处理人必填（assignees 空）")
        return tasks.addSign(TaskActionCommand(taskId = taskId, actor = actor, idemKey = idemKey, addedAssignee = target))
    }

    override fun completeTask(cmd: TaskActionCommand): TaskCompletion {
        val outcome = tasks.complete(cmd)
        // 强终臂也回读：任务随实例取消，但实例视图仍是响应主体（结论载体带 businessKey）
        return TaskCompletion(outcome, instances.view(outcome.businessKey))
    }

    override fun operateInstance(cmd: InstanceOperationCommand): InstanceView {
        tasks.instanceOperation(cmd)
        return instances.view(cmd.businessKey)
    }

    // ------------------------------------------------------------ 运行面（读）

    override fun todoTasks(
        actor: String,
        tab: String,
        query: TaskListQuery,
    ): TaskListView = taskQuery.todo(actor, tab, query)

    override fun doneTasks(
        actor: String,
        query: TaskListQuery,
    ): TaskListView = taskQuery.done(actor, query)

    override fun instance(businessKey: String): InstanceView = instances.view(businessKey)

    override fun timeline(
        businessKey: String,
        entryType: String?,
        page: Int,
        size: Int,
    ): TimelineView = instances.timeline(businessKey, entryType, page, size)

    // ------------------------------------------------------------ 死信运维

    override fun replayDeadJob(
        jobId: Long,
        actor: String,
        idemKey: String?,
    ): DeadJobView = deadJobs.replay(jobId, actor, idemKey)

    override fun discardDeadJob(
        jobId: Long,
        actor: String,
        idemKey: String?,
    ): DeadJobView = deadJobs.discard(jobId, actor, idemKey)
}
