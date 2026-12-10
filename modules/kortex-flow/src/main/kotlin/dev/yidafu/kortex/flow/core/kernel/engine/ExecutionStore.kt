package dev.yidafu.kortex.flow.core.kernel.engine

import dev.yidafu.kortex.flow.core.definition.ir.ProcessIr

/**
 * 聚合重载 / 落库端口（域内聚合直连 domain/repository 的内核契约面——Exposed 实现
 * 随 F2 落 domain/repository；重载 = 平面 SELECT 无 FOR UPDATE，乐观锁语义 FL3）。
 *
 * 唯一约束冲突（join 记账行并发首达双插 / business_key 重复 START）与 CAS 失配同通道
 * 抛 [OptimisticConflictException]——重载纪律。
 */
interface ExecutionStore {
    /**
     * 按业务键重载实例全部行（T0 简化位：整实例重载；子树重载 = Exposed 实现期优化，语义不变）。
     * @return 无实例 = null
     */
    fun loadInstance(businessKey: String): InstanceSnapshot?

    /** 落库：按规范序执行插入 / CAS 更新 / append-only 写（见 [AggregateChangeSet] 表序声明） */
    fun apply(change: AggregateChangeSet)

    /** 任务 → businessKey 反查（任务族命令装载用；查无 = null → 40414） */
    fun taskBusinessKey(taskId: Long): String?

    /** 作业 → businessKey 反查（调度器命令装载用；查无 = 作业已终结——job DONE 单次语义幂等出口） */
    fun jobBusinessKey(jobId: Long): String?

    /** 活动实例 → businessKey 反查（SKIP 命令装载用；查无 = null → 40950） */
    fun activityInstBusinessKey(activityInstId: Long): String?
}

/**
 * 历史截尾水位（hi 三表 append-only 的「已持久化前缀」长度）。
 *
 * 聚合 flush 每次携**全量**历史行（已持久化前缀 + 本命令新增尾段），store 以本水位 `drop` 前缀、
 * 只 INSERT 尾段。前缀长度 = **装载快照时的历史行数**——装载即已持久化，故随聚合承载、随变更集
 * 交付：既不需要额外计数查询，也不依赖变更集里恰好出现哪一类行。
 *
 * 水位不得由 store 侧从变更集反推：仅 task / 仅 job 的变更（签收、转办、作业租约）携的行里
 * 没有可反推的实例锚，反推即落空 —— 而落空的后果是 `drop(0)` 整段历史重插（hi 表只有非唯一
 * 索引，重复行不报错、只在轨迹读面成倍出现）。新实例 = 零水位。
 */
data class HiWatermark(
    val activities: Int = 0,
    val tasks: Int = 0,
    val jobs: Int = 0,
)

/** 实例行快照（聚合重载产物；ir = 实例钉定的发布版 IR——规则 3 在途钉快照；历史三表随载——passedNodeKeys 单源） */
data class InstanceSnapshot(
    val ir: ProcessIr,
    val defKey: String,
    val version: Int,
    val executions: List<ExecutionRow>,
    val activityInsts: List<ActivityInstRow>,
    val tasks: List<TaskRow>,
    val jobs: List<JobRow>,
    val hiActivities: List<HiActivityRow> = emptyList(),
    val hiTasks: List<HiTaskRow> = emptyList(),
    val hiJobs: List<HiJobRow> = emptyList(),
    /** 联合发布快照钉版（R15-6 ——null = 无联合发布基线的存量实例，视图解析回落既有链）*/
    val releaseId: String? = null,
) {
    fun root(): ExecutionRow = executions.first { it.isRoot }
}

/**
 * 新实例绑定（START flush 随变更集落库——store 建 kx_flow_instance 行挂发布版 IR，F2 批）。
 * [releaseId] 与 ir/defKey/version 同位（实例头四列，仅根执行行承载）。
 */
data class InstanceBinding(
    val ir: ProcessIr,
    val defKey: String,
    val version: Int,
    val releaseId: String? = null,
)

/** CAS 失配 / 唯一约束冲突（重载纪律——与 CAS 同通道，进有界重试）*/
class OptimisticConflictException(
    message: String,
    cause: Throwable? = null,
) : RuntimeException(message, cause)

/**
 * 聚合落库变更集（规范写序——死锁纪律：聚合 flush 严格按固定表序、表内主键升序：
 * activity_inst → execution → task → job（串行化点行——join 记账 / MI 计数——恒属首表故最先）；
 * 历史 / 日志 INSERT-only 随后（无行锁，序无关））。
 */
data class AggregateChangeSet(
    val insertActivityInsts: List<ActivityInstRow> = emptyList(),
    val updateActivityInsts: List<ActivityInstRow> = emptyList(),
    val insertExecutions: List<ExecutionRow> = emptyList(),
    val updateExecutions: List<ExecutionRow> = emptyList(),
    val insertTasks: List<TaskRow> = emptyList(),
    val updateTasks: List<TaskRow> = emptyList(),
    val insertJobs: List<JobRow> = emptyList(),
    val updateJobs: List<JobRow> = emptyList(),
    val transitionLogs: List<TransitionLogRow> = emptyList(),
    val hiActivities: List<HiActivityRow> = emptyList(),
    val hiTasks: List<HiTaskRow> = emptyList(),
    val hiJobs: List<HiJobRow> = emptyList(),
    /** 历史三表已持久化前缀长度（装载快照的历史行数——store 据此截尾只写尾段；见 [HiWatermark]） */
    val hiWatermark: HiWatermark = HiWatermark(),
    /** MIGRATE 命令的目标版 IR 绑定（实例版本换钉——store 实现落 kx_flow_instance 绑定列/表，F2） */
    val migratedIr: ProcessIr? = null,
    /** START 命令的新实例绑定（首命令 flush 时建实例头） */
    val newInstanceBinding: InstanceBinding? = null,
) {
    /** 规范序落库序（表序 → 表内插入后更新、均按 id 升序） */
    fun ordered(): AggregateChangeSet =
        copy(
            insertActivityInsts = insertActivityInsts.sortedBy { it.id },
            updateActivityInsts = updateActivityInsts.sortedBy { it.id },
            insertExecutions = insertExecutions.sortedBy { it.id },
            updateExecutions = updateExecutions.sortedBy { it.id },
            insertTasks = insertTasks.sortedBy { it.id },
            updateTasks = updateTasks.sortedBy { it.id },
            insertJobs = insertJobs.sortedBy { it.id },
            updateJobs = updateJobs.sortedBy { it.id },
        )

    val isEmpty: Boolean
        get() =
            insertActivityInsts.isEmpty() &&
                updateActivityInsts.isEmpty() &&
                insertExecutions.isEmpty() &&
                updateExecutions.isEmpty() &&
                insertTasks.isEmpty() &&
                updateTasks.isEmpty() &&
                insertJobs.isEmpty() &&
                updateJobs.isEmpty() &&
                transitionLogs.isEmpty() &&
                hiActivities.isEmpty() &&
                hiTasks.isEmpty() &&
                hiJobs.isEmpty() &&
                migratedIr == null &&
                newInstanceBinding == null
}
