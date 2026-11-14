package dev.yidafu.kortex.intake.api

import dev.yidafu.kortex.intake.api.model.OpenFormDataCreateRequest

/*
 * 开放面建单端口契约（接入集成域核心设计 §2-3-1：开放面（API 通道）= web/open 控制器直调
 * Document* 端口——载荷 = 标准提交集不走映射/去重管道；进程内调用表单域创建步序，不走 HTTP 自环。
 * 模块解耦裁定跨域走契约接口：契约落本包（intake 侧调用），实现落 kortex-runtime
 * core/OpenFormDataSubmitAdapter（app 装配层 @Component 扫描即生效，域间零编译依赖））。
 *
 * 幂等判定单点 = 表单域创建步序内建（idemKey 透传 DocumentSubmitService.idemGuard——§2-4-3：
 * /open/form-data 的创建幂等不挂切面、HTTP 层仅供料键；控制器仅守缺键 42202，不重复挂幂等层）。
 */

/** 验签通过后的凭证上下文（盖戳四元组供料源；与 intake infra VerifiedCredential 同构解耦——端口稳定面不透传 infra 类型） */
data class OpenIntakeCredential(
    /** 接入标识（ak- 前缀——凭证锚，留痕/对账用） */
    val appKey: String,
    /** 对接系统业务标识（= R5 source_system 列值权威源 + sys:* 主体键源） */
    val systemKey: String,
    /** 通道显示名（started_by_name 快照源） */
    val displayName: String,
    /** 接入通道（机器四值；开放面建单 sourceChannel 权威 = API 通道定值——本列仅凭证属性溯源参考，§2-1 渠道矩阵行） */
    val channel: String,
)

/** 机器建单结果（对齐 intake.yaml OpenFormDataCreated——businessKey 单字段；分派细节不外透开放面） */
data class OpenSubmissionResult(
    val businessKey: String,
)

/**
 * 开放面机器建单端口（I3 最小建单开放面）：AK 验签通过后由 intake OpenApiController 调用，
 * runtime 适配器执行 R5 机器主体盖戳并复用 DocumentSubmitService 创建步序全量
 * （幂等 → 校验管线 → 发号 → 主表骨架盖戳 → 接管/默认级联 → 事件/审计 → 自动派单触发）。
 */
interface OpenWorkOrderIntakePort {
    /**
     * API 通道建单（§2-1 渠道矩阵「盖戳 channel=API / source_system=system_key /
     * started_by = 「sys:」+ system_key / started_by_name = display_name」行）：
     * sourceChannel 强制 API 通道定值（开放面即 API 通道——凭证 channel 不改写盖戳），
     * 主体 = sys:<system_key>（R5 机器主体，§2-1-4 system_key 粒度）。
     *
     * @param formData 建单载荷（生成 DTO OpenFormDataCreateRequest——payload 为标准提交集线格式）
     * @param credential 验签通过凭证上下文（盖戳供料源）
     * @param idemKey 幂等键（控制器已守缺键 42202 与 ≤64 长度；判定单点在创建步序内建）
     * @return businessKey（发号结果；幂等命中 = 回放首单 businessKey）
     * @throws dev.yidafu.kortex.common.api.KortexException 表单域校验管线透传（422 族 / 404 无已发布快照 / 40903 幂等冲突 / 42264 截止过期）
     */
    fun submit(
        formData: OpenFormDataCreateRequest,
        credential: OpenIntakeCredential,
        idemKey: String,
    ): OpenSubmissionResult
}
