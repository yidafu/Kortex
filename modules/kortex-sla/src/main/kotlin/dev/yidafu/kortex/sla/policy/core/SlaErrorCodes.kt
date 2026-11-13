package dev.yidafu.kortex.sla.policy.core

import dev.yidafu.kortex.common.api.ErrorCode

/*
 * SLA 域错误码（§2.6.2 逐码清单——码值掘取自原仓 WorkorderErrorCodes.kt / RuntimeErrorCodes.kt，
 * 掘取核对存档纪律已消账；42264 WO_DEADLINE_PAST 与 RuntimeErrorCodes 同码值同键名
 * 双对象共存——40101 UNAUTHORIZED 先例）；40950/40975 随 S3、40490 复用 common 平台段。
 */
object SlaErrorCodes {
    /** SLA 策略不存在（详情 / 更新 / 删除 / resolveEnabled 前置——严格键引用态） */
    val SLA_POLICY_NOT_FOUND = ErrorCode(40492, "SLA_POLICY_NOT_FOUND")

    /** sla_key 已存在（服务层先查 + UQ 兜底） */
    val SLA_POLICY_KEY_CONFLICT = ErrorCode(40993, "SLA_POLICY_KEY_CONFLICT")

    /** 策略已被他人修改（乐观锁 CAS 0 行——更新 / 删除） */
    val SLA_POLICY_VERSION_CONFLICT = ErrorCode(40994, "SLA_POLICY_VERSION_CONFLICT")

    /** 升级链不存在（详情 / 更新 / 删除） */
    val ESCALATION_POLICY_NOT_FOUND = ErrorCode(40453, "RUNTIME_ESCALATION_POLICY_NOT_FOUND")

    /** escalation_key 已存在 */
    val ESCALATION_POLICY_KEY_CONFLICT = ErrorCode(40954, "ESCALATION_POLICY_KEY_CONFLICT")

    /** 升级链已被他人修改（乐观锁 CAS 0 行） */
    val ESCALATION_POLICY_VERSION_CONFLICT = ErrorCode(40955, "ESCALATION_POLICY_VERSION_CONFLICT")

    /** 档位校验失败（触发/动作/目标值域、阈值、档位数 1..20） */
    val ESCALATION_TIER_INVALID = ErrorCode(42278, "ESCALATION_TIER_INVALID")

    /** 截止时间早于当前时刻（onCreated 同事务拒，回滚提交——42264 与 RuntimeErrorCodes 同码值） */
    val WO_DEADLINE_PAST = ErrorCode(42264, "WO_DEADLINE_PAST")
}
