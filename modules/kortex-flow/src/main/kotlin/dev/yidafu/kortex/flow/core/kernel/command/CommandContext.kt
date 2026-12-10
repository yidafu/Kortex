package dev.yidafu.kortex.flow.core.kernel.command

import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.flow.core.definition.ir.IrEdge
import dev.yidafu.kortex.flow.core.definition.ir.ProcessIr
import dev.yidafu.kortex.flow.core.kernel.FlowErrorCodes
import dev.yidafu.kortex.flow.core.kernel.engine.ExecutionAggregate
import dev.yidafu.kortex.flow.core.kernel.eval.IllegalConditionException
import dev.yidafu.kortex.flow.core.kernel.eval.ProjectionBuilder
import dev.yidafu.kortex.flow.core.kernel.eval.UelTranslator
import dev.yidafu.kortex.flow.core.kernel.event.KernelEventCollector
import dev.yidafu.kortex.flow.core.kernel.ports.AssignmentPort
import dev.yidafu.kortex.flow.core.kernel.ports.ConditionEvaluatorPort
import dev.yidafu.kortex.flow.core.kernel.ports.DefinitionSnapshotPort
import dev.yidafu.kortex.flow.core.kernel.ports.FlowOperationsAccess
import dev.yidafu.kortex.flow.core.kernel.ports.ServiceTaskExecutorPort
import dev.yidafu.kortex.flow.core.kernel.ports.TaskFormHook
import kotlinx.datetime.Instant

/**
 * 内核配置（配置键的内核子集——@ConfigurationProperties 装配随 app 批落，
 * 缺省值内置常量口径同平台定式）。
 */
data class KernelConfig(
    /** kortex.flow.command.retry-max：命令乐观锁重试上限（FL3） */
    val commandRetryMax: Int = 3,
    /** kortex.flow.kernel.max-advance-steps：单命令推进链步数上界（动态死环纵深） */
    val maxAdvanceSteps: Int = 1000,
)

/**
 * 命令上下文（CommandContext）：钉定 IR + 实例聚合 + 投影构造器 + FlowClock +
 * 事件收集器 + 发布定义装载（端口经 [KernelDeps] 束传）。每命令新建（组件无状态的并发前提）；
 * 「重载 - 校验 - 变更」纯编排——重试安全前提。
 */
class CommandContext(
    val command: FlowCommand,
    val ir: ProcessIr,
    /** 实例钉定版本号（START = 新发布版版本；其余命令 = 快照装载值——回执 summary 用） */
    val defVersion: Int,
    val aggregate: ExecutionAggregate,
    private val deps: KernelDeps,
    val startDefinitionSuspended: Boolean? = null,
) {
    val evaluator: ConditionEvaluatorPort get() = deps.evaluator

    val assignment: AssignmentPort get() = deps.assignment

    val definitions: DefinitionSnapshotPort get() = deps.definitions

    val config: KernelConfig get() = deps.config

    /** 流程运维资格（管理型命令的身份守卫问它——装配缺位时 fail-closed，缺省人人非管理员） */
    val operationsAccess: FlowOperationsAccess get() = deps.operationsAccess

    private var advanceSteps = 0

    fun countAdvanceStep(executionId: Long) {
        if (++advanceSteps > config.maxAdvanceSteps) {
            throw KortexException(FlowErrorCodes.CONCURRENT_MODIFICATION, "advance 步数上界（动态死环纵深）：$executionId")
        }
    }

    /** R12-c 任务表单钩子（E18——缺省 null） */
    val taskHook: TaskFormHook? get() = deps.taskHook

    /** 服务任务同步直执执行器（T1 serviceTask 卡——缺省 noop 空成功，生产 app 装配覆盖） */
    val serviceTaskExecutor: ServiceTaskExecutorPort
        get() = deps.serviceTaskExecutor

    /** FL8 求值投影（惰性构造、命令内缓存——根执行就位后首次访问）*/
    val projection: ProjectionBuilder by lazy {
        ProjectionBuilder(aggregate.businessKey(), ir.processKey, command.actor, deps.clock, deps.snapshotPort, aggregate)
    }

    /** 实例钉版联合发布快照 id（聚合承继装载快照 ∥ START 绑定；存量实例 null 兼容）*/
    val releaseId: String? get() = aggregate.releaseId

    /** 历史 / 转移日志 / 事件收集器（惰性——首次访问在根执行就位后） */
    val events: KernelEventCollector by lazy {
        KernelEventCollector(aggregate.businessKey(), ir.processKey, deps.clock, deps.publisher)
    }

    fun now(): Instant = deps.clock.now()

    /**
     * 条件边求值：UEL 子集翻译（单点 [UelTranslator]）→ QuickJS 求值（FL2 单栈）。
     * 翻译失败 = 运行期防御出口（发布期 V4 应已拦，残余 50001）；无条件边恒真。
     * 原因串入防御消息（信封 traceId 另承），异常体不透传内核边界。
     */
    @Suppress("SwallowedException")
    fun evaluateCondition(edge: IrEdge): Boolean {
        val condition = edge.condition ?: return true
        val js =
            try {
                UelTranslator.translate(condition.source)
            } catch (e: IllegalConditionException) {
                throw KortexException(FlowErrorCodes.KERNEL_DEFENSIVE, "条件语法运行期残余（V4 拦截面外）：${e.message}")
            }
        return evaluator.evaluate(js, projection.projectionFor(edge.source))
    }
}
