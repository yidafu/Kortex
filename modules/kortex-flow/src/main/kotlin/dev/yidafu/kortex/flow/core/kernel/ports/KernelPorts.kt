package dev.yidafu.kortex.flow.core.kernel.ports

import dev.yidafu.kortex.flow.core.definition.ir.IrNode
import dev.yidafu.kortex.flow.core.definition.ir.ProcessIr
import kotlinx.datetime.Instant
import kotlinx.serialization.json.JsonObject

/*
 * 内核端口（流程引擎核心设计 §2.5.5 端口表）：域内聚合直连 ExecutionStore；跨域 / 技术面走本包端口。
 * 供给方随批次落码（infra/QuickJS / 表单运行态 / 消息域 / 分派域 / app 装配）——内核零实现依赖，
 * 单测以 fake 供给（行为实现无状态，差分与单测替身面就绪，§2.5.7）。
 */

/** 条件求值端口（FL2：QuickJS 沙箱，表单域 §4.3 同底座）。异常 / 超时按假 + 告警（§2.4 沙箱边界）。 */
fun interface ConditionEvaluatorPort {
    /**
     * @param source JS 表达式源（UEL 条件经内核 UelTranslator 单点翻译后进入）
     * @param projection FL8 求值投影（form / task / env 三段）
     */
    fun evaluate(
        source: String,
        projection: JsonObject,
    ): Boolean
}

/** FL8 表单快照投影端口（供给方 = 表单运行态读面，app 装配） */
fun interface SnapshotProjectionPort {
    /** businessKey → 只读字段视图（无快照 / 单据不存在 = null） */
    fun project(businessKey: String): JsonObject?
}

/** 时钟端口：due_at / entered_at / env.now 单源（差分测试钉固定钟——确定性执行迹，§2.5.5） */
fun interface FlowClock {
    fun now(): Instant
}

/**
 * 候选集解析查询（S1 候选直取接线——节点 + FL8 表单投影 + 实例锚）：
 * [instanceId] = 引擎键（businessKey 三同值）；[releaseId] = 实例钉版联合发布快照（根执行行
 * 承载，存量实例 null）；[defKey]/[defVersion] = 定义键与钉定版本（分派触发与决策行保真）；
 * [initiator] = 发起人快照（SUPERIOR/INITIATOR 面分派器与兜底链消费）。
 */
data class AssignmentQuery(
    val node: IrNode,
    val projection: JsonObject,
    val instanceId: String,
    val releaseId: String?,
    val defKey: String,
    val defVersion: Int,
    val initiator: String,
)

/** 候选集与 MI 基数唯一解析入口（供给方 = app 装配 DispatchAssignmentAdapter——fixedUsers 直带 ∥ 分派管道候选直取） */
fun interface AssignmentPort {
    /** @return 候选集（MI 基数 = 候选集 size——不开放 loopCardinality 字面量，§2.3） */
    fun resolve(query: AssignmentQuery): List<String>
}

/** 事件发布端口（供给方 = 消息域平台 kx_outbox_event；事务内收集、事务尾写入，§2.5.5） */
fun interface EventPublisherPort {
    fun publish(event: dev.yidafu.kortex.message.api.KEvent)
}

/** 发布定义装载端口（START 钉定 IR + 定义态守卫；供给方 = core/definition 发布面，F1 批） */
interface DefinitionSnapshotPort {
    /** defKey → 最新发布版定义（不存在 / 无发布版 = null → 40412） */
    fun latestPublished(defKey: String): PublishedDefinition?

    /** Exact definition referenced by a joint release. A missing binding must never select latest. */
    fun publishedForRelease(
        defKey: String,
        releaseId: String,
    ): PublishedDefinition? = null
}

/** 发布定义（快照三元成员之一：流程版本 + IR；表单 / 表结构版本集随发布快照走，内核只读 IR） */
data class PublishedDefinition(
    val version: Int,
    val ir: ProcessIr,
    val suspended: Boolean,
)

/** 任务上下文（E18 钩子输入——任务行锚 + 实例/节点键；行为只读，seed 产物经返回值） */
data class TaskHookContext(
    val businessKey: String,
    val defKey: String,
    val nodeKey: String,
    val taskId: Long,
    val assignee: String?,
    val candidateUsers: List<String>,
)

/**
 * R12-c 任务生命周期同步钩子（表单域 E18——流程域核心设计 §2.14）：
 * - [onTaskCreated] = 任务行创建后、聚合 flush 前（返回值落 kx_flow_task.seed_json——任务行展示面
 *   载荷，非引擎变量回写，I5 同款）；
 * - [onTaskSubmit] = 任务完成 / 驳回命令前置 veto 位（抛 KortexException 409xx 即整体回滚、任务停留
 *   原状态）。钩子异常 = 不可重试失败（不进乐观锁重试通道，直接透出——§2.14）。
 * 缺省无钩子（null = 零挂点开销；注册通道 = Spring bean / ServiceLoader，typeKey task-form-hook）。
 */
interface TaskFormHook {
    fun onTaskCreated(ctx: TaskHookContext): kotlinx.serialization.json.JsonElement? = null

    fun onTaskSubmit(ctx: TaskHookContext) = Unit
}

/** 行主键分配端口（bigint 行 id 单源；DB 实现取序列，单测用内存计数器） */
fun interface RowIdSequence {
    fun next(): Long
}

/**
 * 服务任务同步直执端口（§2.3 serviceTask 卡——T1，2026-11-21 裁定同步档）：
 * 重试 / 超时钳制 / 载体路由（SPI·HTTP）全在实现侧（app 装配），内核只消费成败结论；
 * 失败按 failureMode 处置（首批 CONTINUE——告警走默认出线不阻塞）。
 * 实现纪律：不得回调流程命令（命令事务内同步执行——同事务重入）；
 * 外部副作用（HTTP 已出站）无法随事务回滚 = 至少一次，幂等安全由调用方声明。
 */
fun interface ServiceTaskExecutorPort {
    fun execute(request: ServiceTaskRequest): ServiceTaskResult
}

/** 服务任务执行请求（上下文四元组 + 节点扩展配置——执行器按 carrier 路由） */
data class ServiceTaskRequest(
    val defKey: String,
    val processVersion: Int,
    val nodeKey: String,
    val instanceId: String,
    val businessKey: String,
    val startedBy: String?,
    val config: dev.yidafu.kortex.flow.core.definition.ir.ServiceTaskIr,
)

/** 服务任务执行结论（success=false = 重试穷尽 / 载体失败；outputs = 顶层字符串 ≤20 项透传投影） */
data class ServiceTaskResult(
    val success: Boolean,
    val outputs: JsonObject = JsonObject(emptyMap()),
    val error: String? = null,
) {
    companion object {
        /** 内置 noop 缺省结论（KernelDeps 缺省执行器用——空成功） */
        val NOOP_SUCCESS: ServiceTaskResult = ServiceTaskResult(success = true)
    }
}
