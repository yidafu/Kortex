package dev.yidafu.kortex.design.api

import dev.yidafu.kortex.dispatch.api.DispatchDslSpec
import java.time.OffsetDateTime
import kotlinx.serialization.json.JsonElement

/*
 * 表单发布端口（kortex-api 手写契约包 design.api；方向 flow → design：
 * FlowFormReleaseService 联合发布单事务内直调，kortex-design 供给。MANDATORY 事务语义 =
 * 实现零自开事务零自提交（调用方 @Transactional 内 REQUIRED 加入同一事务），任一失败抛异常
 * 全群回滚——无半套 form_version 无孤儿快照行）。
 *
 * 副作用面：实现在校验通过后同事务 CAS 锁表组 owner（一表一次独占定案点，他族抢先 42249）。
 */

/** 工单族编译共用的内部键，不是 BPMN 节点 ID。 */
const val WORK_ORDER_DISPATCH_NODE_KEY = "workOrder"

/** 表单发布产物（release manifest 供源——拷贝段 + form_version 指针）*/
data class FormReleaseArtifact(
    /** 绑定流程定义键（publish_config.approvalKey 投影——R11-f 单值绑定权威；未绑 = null 消费方 40412） */
    val processDefKey: String?,
    /** 锁定的表单版本（脏稿 +1 / 无脏稿复用最新——复用口径）*/
    val formVersion: Int,
    /** 无脏稿复用 = true（本次未新增版本行） */
    val reused: Boolean,
    /** 表结构版本集（tableName → structureVersion——R6 三元快照成员） */
    val tableVersions: Map<String, Int>,
    /** 表组定义拷贝（快照段 JSON——结构版本随本次发布冻结）*/
    val tableGroup: JsonElement,
    /** 块目录拷贝（R13 快照段 JSON） */
    val blocks: JsonElement,
    /** 发布 WARN 族（放行进 ReleaseResult.warnings——WARN 不阻断）*/
    val warnings: List<String>,
    /** 当前经校验的工单族草稿，由联合发布单独钉版。 */
    val woDispatchSpec: DispatchDslSpec? = null,
)

interface FormReleasePort {
    /**
     * 联合发布的表单侧步序（伪代码 formArtifact 一段）：
     * 表单有脏稿 = 走既有发布管线（校验链同事务重跑——防「校验后改稿」窗口；issues 非空
     * 抛 42271 携 issues 全群回滚）；无脏稿 = 复用最新 form_version（**同一条校验链照样重跑**——
     * 块目录 / 表组 / 节点绑定 / 节点分派不属表单脏稿判据，复用臂不跑链即等于放行未校验发布）。
     */
    fun publishForRelease(
        formKey: String,
        actor: String,
        now: OffsetDateTime,
    ): FormReleaseArtifact

    /**
     * 表单绑定声明读面（`publish_config.approvalKey` 单值权威投影——从未联合发布的表单在发布前
     * 校验时唯一可用的流程键锚）。未绑定 / 表单查无 = null（调用侧回落既有台账锚）。
     */
    fun boundProcessDefKey(formKey: String): String?
}
