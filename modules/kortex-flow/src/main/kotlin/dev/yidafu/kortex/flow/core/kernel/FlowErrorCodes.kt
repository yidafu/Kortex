package dev.yidafu.kortex.flow.core.kernel

import dev.yidafu.kortex.common.api.ErrorCode
import dev.yidafu.kortex.common.api.ErrorCodes

/**
 * 流程域内核错误码段（错误码占用表「流程域（流程域核心设计 §2.10；2026-11-07 评审修复批改段后段位）」逐码对齐；
 * 段内序号一经占用不得复用，新码先查占用表再取号）。
 */
object FlowErrorCodes {
    /** 定义 / 版本不存在（40412） */
    val DEF_NOT_FOUND: ErrorCode = ErrorCode(40412, "PROC_DEF_OR_VERSION_NOT_FOUND")

    /** 实例不存在（40413） */
    val INSTANCE_NOT_FOUND: ErrorCode = ErrorCode(40413, "FLOW_INSTANCE_NOT_FOUND")

    /** 任务不存在（40414） */
    val TASK_NOT_FOUND: ErrorCode = ErrorCode(40414, "FLOW_TASK_NOT_FOUND")

    /** 守卫拒绝（40950，DenyReason 四类随 data） */
    val OPERATION_NOT_ALLOWED: ErrorCode = ErrorCode(40950, "OPERATION_NOT_ALLOWED")

    /** 定义挂起拒新发起（40951，M4①） */
    val PROC_DEF_SUSPENDED: ErrorCode = ErrorCode(40951, "PROC_DEF_SUSPENDED")

    /** 实例挂起态操作拒（40960，detail = INSTANCE_SUSPENDED） */
    val INSTANCE_SUSPENDED: ErrorCode = ErrorCode(40960, "INSTANCE_SUSPENDED_OPERATION")

    /** 同 businessKey 重复 START 撞 uk_flow_business_key（40961，一单据一实例终身制 §2.5.4a） */
    val INSTANCE_ALREADY_EXISTS: ErrorCode = ErrorCode(40961, "INSTANCE_ALREADY_EXISTS")

    /** 并发冲突重试耗尽 / 推进步数上界（40964，§2.5.1 重试语义三出口之显式失败） */
    val CONCURRENT_MODIFICATION: ErrorCode = ErrorCode(40964, "CONCURRENT_MODIFICATION")

    /** 任务已签收（40965，双签收 = 条件 UPDATE 影响行数判定） */
    val TASK_ALREADY_CLAIMED: ErrorCode = ErrorCode(40965, "TASK_ALREADY_CLAIMED")

    /** 任务非活动（已完 / 已取消的完成拒绝，40966，I4） */
    val TASK_NOT_ACTIVE: ErrorCode = ErrorCode(40966, "TASK_NOT_ACTIVE")

    /** 驳回目标非法（∉ rejectToNodes ∩ 已经过节点集，40967） */
    val REJECT_TARGET_INVALID: ErrorCode = ErrorCode(40967, "REJECT_TARGET_INVALID")

    /** 迁移预检 BLOCKING（issues 随 data，42260——dry-run 与单单执行同规则单源 §2.5.8⑦） */
    val MIGRATION_PRECHECK_BLOCKING: ErrorCode = ErrorCode(42260, "MIGRATION_PRECHECK_BLOCKING")

    /** 发布校验 ERROR（V1–V5 + 发布管线 V2 跨域族，issues 明细随 data，42271——§2.10 提案值） */
    val PUBLISH_VALIDATION: ErrorCode = ErrorCode(42271, "PROC_PUBLISH_VALIDATION_FAILED")

    /** BPMN 解析失败（DOCTYPE 禁收 / XSD / 结构，42304——§2.10 提案值，原仓 PROC_BPMN_INVALID 同码） */
    val BPMN_INVALID: ErrorCode = ErrorCode(42304, "PROC_BPMN_INVALID")

    /** 流程图草稿乐观锁冲突（40980——R15 §5/§11.4 草稿轴 draft_version_no CAS 失配；错误码占用表「流程域」行 §2.10 同源登记） */
    val PROC_DRAFT_CONFLICT: ErrorCode = ErrorCode(40980, "PROC_DRAFT_CONFLICT")

    /** 重复发布（40981——R15 §8.2：无幂等键 + 已有发布基线；并发发布 UK 兜底同码） */
    val RELEASE_DUPLICATE: ErrorCode = ErrorCode(40981, "FLOW_FORM_RELEASE_DUPLICATE")

    /** 运行期防御出口（复用平台公共段 50001——无真无默认边残余 / IR 引用缺失等 V1 拦截面外纵深） */
    val KERNEL_DEFENSIVE: ErrorCode = ErrorCodes.INTERNAL_ERROR
}
