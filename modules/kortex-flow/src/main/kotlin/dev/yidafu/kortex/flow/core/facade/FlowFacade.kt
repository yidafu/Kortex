package dev.yidafu.kortex.flow.core.facade

import dev.yidafu.kortex.flow.core.definition.CompileIssue
import dev.yidafu.kortex.flow.core.definition.DefinitionDetailView
import dev.yidafu.kortex.flow.core.definition.DefinitionListItem
import dev.yidafu.kortex.flow.core.definition.DefinitionListPage
import dev.yidafu.kortex.flow.core.definition.DefinitionListQuery
import dev.yidafu.kortex.flow.core.definition.DefinitionVersionDetail
import dev.yidafu.kortex.flow.core.definition.DefinitionVersionPage
import dev.yidafu.kortex.flow.core.definition.PublishResult
import dev.yidafu.kortex.flow.core.scheduler.DeadJobView
import dev.yidafu.kortex.flow.core.task.CompletionOutcome
import dev.yidafu.kortex.flow.core.task.InstanceOperationCommand
import dev.yidafu.kortex.flow.core.task.InstanceView
import dev.yidafu.kortex.flow.core.task.TaskActionCommand
import dev.yidafu.kortex.flow.core.task.TaskListQuery
import dev.yidafu.kortex.flow.core.task.TaskListView
import dev.yidafu.kortex.flow.core.task.TaskView
import dev.yidafu.kortex.flow.core.task.TimelineView

/*
 * 流程域对外单一编程接口（Facade 模式）。
 *
 * 域内按聚合拆出的编排服务（定义写 / 定义读 / 草稿 / 任务写 / 任务读 / 实例读 / 死信运维）是**实现**，
 * 不是契约：调用方只认本接口。合在一个入口的理由不是「类少好看」，而是三件会被多消费面重复写错的
 * 用例语义——动作后回读、管理闸前置、载荷缺项分码——都必须只有一处出处：
 *   1. 动作后回读：发起 / 运维 / 死信处置的响应报的是命令落定后的当前态，不是请求值冒充的态；
 *   2. 管理闸前置：实例运维与强终的授权判定在命令派发之前（越权者不该知道缺哪个字段）；
 *   3. 载荷缺项分码：加签目标取 assignees 首元素（一期单签位）这类形态校验归门面，不散到端点。
 *
 * 与 kortex-api 的关系（两套面，不互相替代）：
 *   - `flow.api`（kortex-api 手写包）是**跨域契约**——设计 / 运行 / 分派域经端口消费，模块间零编译依赖；
 *   - 本接口是流程域**本模块的编程 API**——装配根与协议层（web）消费，域内实现可按聚合演进而不惊动它。
 * 本接口不新开跨域端口：`flow.api` 的端口边界等真实跨域消费场景出现再定，避免照 REST 形状预造大端口。
 *
 * 分层方向由 ArchUnit 钉住：`flow.web` 只允许依赖本接口与数据载体，不得直取任何 core 编排服务
 * （`*Service`），更不得碰 kernel / domain（后两条另有独立规则）。
 */

/**
 * 办理结论 + 办理后的实例视图。
 *
 * 契约的 `CompleteResult` 要两件事实：这次办理落到哪条臂（投票 / 打回 / 强终），以及实例现在什么态。
 * 把「命令落定 → 读回实例」组合成一次门面调用，而不是让每个调用方各写两行——漏掉回读的一方
 * 会拿到一份半截响应，且这种漏写只有在联调时才暴露。非 data 类：结果载体按对象传递，
 * 没有等值语义消费方（等值比较属测试习惯，不该长进契约）。
 */
class TaskCompletion(
    val outcome: CompletionOutcome,
    val instance: InstanceView,
)

/**
 * 流程域单一对外接口（每个方法 = 一个用例，不是服务的逐方法镜像）。
 *
 * 签名口径：
 *   - `actor` 一律由调用方以字符串传入——身份提取是协议面职责，本接口不读 `ActorContext`；
 *   - 页大小与页码由调用方显式给出（无缺省参）——钳制在实现内发生，但「没传」不是契约的一部分；
 *   - 返回值是领域视图（`*View` / `*Page` / 领域结论），不是 wire DTO——wire 形状只活在 `web/mapper`。
 */
interface FlowFacade {
    // ------------------------------------------------------------ 定义资产（写）

    /** 创建定义（键不可复用；返回创建后的清单项，最新已发布版本号此时为 null） */
    fun createDefinition(
        defKey: String,
        name: String,
        categoryKey: String?,
        source: String,
        actor: String,
    ): DefinitionListItem

    /** 发布（编译 + V1–V5 校验 + 三元快照，单事务；ERROR 即 42271/42304 且不落任何行） */
    fun publishDefinition(
        defKey: String,
        bpmnXml: String,
        actor: String,
    ): PublishResult

    /** 显式校验（与发布管线同一校验源，零副作用） */
    fun validateDefinition(
        defKey: String,
        bpmnXml: String,
    ): List<CompileIssue>

    /** 挂起定义（仅阻新发起；返回动作后回读的清单项） */
    fun suspendDefinition(
        defKey: String,
        actor: String,
    ): DefinitionListItem

    /** 启用定义（返回动作后回读的清单项） */
    fun activateDefinition(
        defKey: String,
        actor: String,
    ): DefinitionListItem

    /** 草稿保存（解析失败拒存 + draft_version_no CAS；返回新版本号） */
    fun saveDraft(
        defKey: String,
        bpmnXml: String,
        expectedDraftVersion: Long,
        actor: String,
    ): Long

    // ------------------------------------------------------------ 定义资产（读）

    fun definitionPage(query: DefinitionListQuery): DefinitionListPage

    fun definition(defKey: String): DefinitionDetailView

    fun definitionVersions(
        defKey: String,
        page: Int,
        size: Int,
    ): DefinitionVersionPage

    fun definitionVersion(
        defKey: String,
        version: Int,
    ): DefinitionVersionDetail

    // ------------------------------------------------------------ 运行面（写）

    /** 发起实例（一单据一实例；返回发起后的实例视图，含钉版图形） */
    fun startInstance(
        businessKey: String,
        defKey: String,
        actor: String,
        idemKey: String?,
    ): InstanceView

    fun claimTask(
        taskId: Long,
        actor: String,
        idemKey: String?,
    ): TaskView

    fun transferTask(
        taskId: Long,
        actor: String,
        target: String,
        idemKey: String?,
    ): TaskView

    /**
     * 加签（目标 = `assignees` 首元素——一期单签位；空集合 = 400，在派发前拦停）。
     * 会签语义（仅 MI 任务可加签）由内核守卫判定，门面不复制。
     */
    fun addSignTask(
        taskId: Long,
        actor: String,
        assignees: List<String>,
        idemKey: String?,
    ): TaskView

    /** 办理提交（含驳回打回与强终变体；返回结论 + 办理后实例视图） */
    fun completeTask(cmd: TaskActionCommand): TaskCompletion

    /** 实例运维（跳步 / 强终 / 挂起 / 恢复 / 撤回；返回动作后实例视图） */
    fun operateInstance(cmd: InstanceOperationCommand): InstanceView

    // ------------------------------------------------------------ 运行面（读）

    fun todoTasks(
        actor: String,
        tab: String,
        query: TaskListQuery,
    ): TaskListView

    fun doneTasks(
        actor: String,
        query: TaskListQuery,
    ): TaskListView

    fun instance(businessKey: String): InstanceView

    fun timeline(
        businessKey: String,
        entryType: String?,
        page: Int,
        size: Int,
    ): TimelineView

    // ------------------------------------------------------------ 死信运维

    /** 重放死信（DEAD → READY 并重排到期时刻；返回回读视图） */
    fun replayDeadJob(
        jobId: Long,
        actor: String,
        idemKey: String?,
    ): DeadJobView

    /** 丢弃死信（DEAD → DONE；返回回读视图） */
    fun discardDeadJob(
        jobId: Long,
        actor: String,
        idemKey: String?,
    ): DeadJobView
}
