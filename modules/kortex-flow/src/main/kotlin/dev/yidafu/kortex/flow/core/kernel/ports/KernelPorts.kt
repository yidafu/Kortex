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

/** 候选集与 MI 基数唯一解析入口（供给方 = 分派域 TaskAssignmentPort 适配，§7-8） */
fun interface AssignmentPort {
    /** @return 候选集（MI 基数 = 候选集 size——不开放 loopCardinality 字面量，§2.3） */
    fun resolve(
        node: IrNode,
        projection: JsonObject,
    ): List<String>
}

/** 事件发布端口（供给方 = 消息域平台 kx_outbox_event；事务内收集、事务尾写入，§2.5.5） */
fun interface EventPublisherPort {
    fun publish(event: dev.yidafu.kortex.common.outbox.KEvent)
}

/** 发布定义装载端口（START 钉定 IR + 定义态守卫；供给方 = core/definition 发布面，F1 批） */
interface DefinitionSnapshotPort {
    /** defKey → 最新发布版定义（不存在 / 无发布版 = null → 40412） */
    fun latestPublished(defKey: String): PublishedDefinition?
}

/** 发布定义（快照三元成员之一：流程版本 + IR；表单 / 表结构版本集随发布快照走，内核只读 IR） */
data class PublishedDefinition(
    val version: Int,
    val ir: ProcessIr,
    val suspended: Boolean,
)

/** 行主键分配端口（bigint 行 id 单源；DB 实现取序列，单测用内存计数器） */
fun interface RowIdSequence {
    fun next(): Long
}
