package dev.yidafu.kortex.design.api

import dev.yidafu.kortex.dispatch.api.DispatchDslSpec
import java.time.OffsetDateTime
import kotlinx.serialization.json.JsonElement

/*
 * 表单发布端口（R15 §8.2/§14.1——kortex-api 手写契约包 design.api；方向 flow → design：
 * FlowFormReleaseService 联合发布单事务内直调，kortex-design 供给。MANDATORY 事务语义 =
 * 实现零自开事务零自提交（调用方 @Transactional 内 REQUIRED 加入同一事务），任一失败抛异常
 * 全群回滚——无半套 form_version 无孤儿快照行）。
 */

/** 工单族编译共用的内部键，不是 BPMN 节点 ID。 */
const val WORK_ORDER_DISPATCH_NODE_KEY = "workOrder"

/** 表单发布产物（release manifest 供源——§8.3 拷贝段 + form_version 指针） */
data class FormReleaseArtifact(
    /** 绑定流程定义键（publish_config.approvalKey 投影——R11-f 单值绑定权威；未绑 = null 消费方 40412） */
    val processDefKey: String?,
    /** 锁定的表单版本（脏稿 +1 / 无脏稿复用最新——§8.2 复用口径） */
    val formVersion: Int,
    /** 无脏稿复用 = true（本次未新增版本行） */
    val reused: Boolean,
    /** 表结构版本集（tableName → structureVersion——R6 三元快照成员） */
    val tableVersions: Map<String, Int>,
    /** 表组定义拷贝（§3.4 快照段 JSON——结构版本随本次发布冻结） */
    val tableGroup: JsonElement,
    /** 块目录拷贝（R13 快照段 JSON） */
    val blocks: JsonElement,
    /** 发布 WARN 族（放行进 ReleaseResult.warnings——§8.1 WARN 不阻断） */
    val warnings: List<String>,
    /** 当前经校验的工单族草稿，由联合发布单独钉版。 */
    val woDispatchSpec: DispatchDslSpec? = null,
)

interface FormReleasePort {
    /**
     * 联合发布的表单侧步序（§8.2 伪代码 formArtifact 一段）：
     * 表单有脏稿 = 走既有发布管线（校验链 #1–#19 同事务重跑——防「校验后改稿」窗口；issues 非空
     * 抛 42271 携 issues 全群回滚）；无脏稿 = 复用最新 form_version（从未发布 = 42271）。
     */
    fun publishForRelease(
        formKey: String,
        actor: String,
        now: OffsetDateTime,
    ): FormReleaseArtifact
}
