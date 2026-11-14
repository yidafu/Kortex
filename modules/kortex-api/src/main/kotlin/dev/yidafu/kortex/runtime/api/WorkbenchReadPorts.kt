package dev.yidafu.kortex.runtime.api

/*
 * 工单工作台读面跨域端口族（切片 C8 WB 批——工单工作台读面核心设计 §2-8 端口表；kortex-api 手写
 * 契约包，域间零依赖；实现由 SLA 域 / 流程域装配层注入）。缺位语义 = 消费侧降级：SlaProjectionPort
 * 缺位/异常 → deadlineMark 退化三态 {EXTENSION_PENDING, OVERDUE 主表直判, NONE} + slaDegraded=true；
 * FlowExecutionApi 缺位/异常 → 详情 flow 段 null 段省略（runCatching 语义，不阻断聚合）。
 */

/**
 * SLA 投影读取端口（SLA 域实现——表单域核心设计 §2-8 消费面落位；投影标记 = deadlineMark 四态的
 * SLA 侧权威臂；BREACHED 键集 = 投影行 escalated_at 在场，基数天然有界不产生无界 IN）。
 */
interface SlaProjectionPort {
    /** 投影过滤键集（filter = deadlineFilter 词表 UPCOMING/BREACHED/OVERDUE；本域只消费 BREACHED） */
    fun businessKeysByFilter(filter: String): Set<String>

    /** 批量投影（页内批装 ≤50——SlaDocumentReadPort §7-15 裁定②同形；查无 = 不入 map） */
    fun projectionsOf(businessKeys: Collection<String>): Map<String, SlaDocumentProjection>
}

/**
 * 单据 SLA 投影（mark = deadlineMark 投影标记 URGED/OVERDUE——SLA 域判定权威；conclusion =
 * ON_TIME/OVERDUE/NONE 词表，详情 deadline 段消费；escalated = 升级链越限在场）。
 */
data class SlaDocumentProjection(
    val conclusion: String? = null,
    val escalated: Boolean = false,
    val mark: String? = null,
)

/** 流程执行进度端口（流程域实现——详情聚合 flow 段单点；工单无流程实例 = resolveProgress 返回 null） */
interface FlowExecutionApi {
    fun resolveProgress(businessKey: String): FlowProgressView?
}

/** 流程进度摘要（图形化 di/bpmnXml 不进聚合——流程域端点直调，工单工作台读面 §2-4-1） */
data class FlowProgressView(
    val instanceState: String,
    val defKey: String? = null,
    val defName: String? = null,
    val activities: List<FlowActivityView> = emptyList(),
)

/** 当前活动摘要（节点名 / 状态 / 办理人——FlowProgressCard 概览） */
data class FlowActivityView(
    val nodeName: String? = null,
    val state: String? = null,
    val assignee: String? = null,
)
