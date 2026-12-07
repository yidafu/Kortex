package dev.yidafu.kortex.flow.api

import java.time.OffsetDateTime

/*
 * 联合发布端口（R15 §8.2/§12.1#10-#13/§14.1——kortex-api 手写契约包 flow.api；方向 design → flow：
 * FlowFormsController（design web）经此消费 FlowFormReleaseService（flow core 编排），app 装配桥
 * 注入（FlowFormAssetReadPort 同款桥形态——域间零编译依赖）。
 * 实现落 kortex-flow（编排事务 + 台账 + 编译），design/dispatch 实现经 FormReleasePort /
 * DispatchRuleCompilePort 反向注入（§14.1 双向端口单源）。
 */

/** 联合发布结果（§8.4 响应——ReleaseResult wire 逐字段同构） */
data class ReleaseResultValue(
    val releaseVersion: Int,
    val formVersion: Int,
    val processVersion: Int,
    val irHash: String,
    val manifestHash: String,
    /** release_version == 1（首次联合发布——发起目录首次指向） */
    val firstPublish: Boolean,
    val warnings: List<String>,
)

/** 发布历史条目（§12.1#12 出参——ReleaseSummary wire 逐字段同构） */
data class ReleaseSummaryValue(
    val releaseVersion: Int,
    val formVersion: Int,
    val processVersion: Int,
    val irHash: String,
    val manifestHash: String,
    val publishedBy: String,
    val publishedAt: OffsetDateTime,
)

interface FlowFormReleasePort {
    /**
     * 联合发布（§8.2 单事务：表单版本 + 流程版本 + 分派规则版本 + 节点绑定行 + release 台账行 +
     * outbox/audit 同事务——任一子步失败全回滚零落行）。
     * 幂等：[idempotencyKey] 非空且命中台账 = 回放首结果（ReleaseResult 投影，零新版本）；
     * 空 + 该表单已有发布基线 = 40981；空 + 无基线 = 放行（首发兼容形态）。
     */
    fun release(
        formKey: String,
        idempotencyKey: String?,
        actor: String,
    ): ReleaseResultValue

    /** 发布历史分页（release_version 倒序；[FlowFormReleaseApi] 页口径 page ≥ 1） */
    fun listReleases(
        formKey: String,
        page: Int,
        size: Int,
    ): Pair<List<ReleaseSummaryValue>, Long>

    /** 发布快照详情（40440 收口在消费方——查无 = null） */
    fun releaseDetail(
        formKey: String,
        releaseVersion: Int,
    ): ReleaseDetailValue?

    /**
     * 发布前校验 flow 侧臂（§8.1 #20 流程可编译段——发布档编译 V1–V6 + V2 跨域族 + IR 生成只读，
     * 零落行；草稿缺位 = 空集〔流程未配置由表单侧 readiness 报〕）。[CompileIssueValue.severity]
     * = ERROR/WARN（发布档 WARN 放行）。
     */
    fun validateForRelease(formKey: String): List<CompileIssueValue>
}

/** 编译诊断投影（CompileIssue wire 对偶——checkId = 规则锚〔PARSE/V1…/V2-…〕，step 归 "3" 流程步） */
data class CompileIssueValue(
    val checkId: String,
    val severity: String,
    val message: String,
)

/** 发布快照详情（§12.1#13——manifest 全量只读投影；jsonb 段 = JsonElement 直透） */
data class ReleaseDetailValue(
    val releaseId: String,
    val releaseVersion: Int,
    val formKey: String,
    val processDefKey: String,
    val formVersion: Int,
    val processVersion: Int,
    val tableVersions: Map<String, Int>,
    val tableGroup: kotlinx.serialization.json.JsonElement,
    val blocks: kotlinx.serialization.json.JsonElement,
    val nodeBindings: kotlinx.serialization.json.JsonElement,
    val dispatchRefs: kotlinx.serialization.json.JsonElement,
    val irHash: String,
    val manifestHash: String,
    val publishedBy: String,
    val publishedAt: OffsetDateTime,
    val woDispatchRef: NodeRuleRef? = null,
)
