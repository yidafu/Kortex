package dev.yidafu.kortex.message.core

import dev.yidafu.kortex.common.api.ErrorCode

/*
 * 消息域错误码段位（错误码占用表「消息通知域」行——原仓让段重编终态码名 + 码值双继承；
 * 消息通知域核心设计 §2.6.2 逐码清单。段位纪律：不得落入 4043x/4093x/4225x〔分派域段〕）。
 * 运行态渠道失败 errorCode 字符串（CHANNEL_DISABLED / SEND_TIMEOUT 等）不占五位码段（§2.5.5）。
 */
object MessageErrorCodes {
    /** 消息规则不存在（规则面 404 权威码——管理端 get/publish/enable/disable 族） */
    val MSG_RULE_NOT_FOUND = ErrorCode(40403, "MSG_RULE_NOT_FOUND")

    /** 消息模板不存在（模板管理面族） */
    val MSG_TEMPLATE_NOT_FOUND = ErrorCode(40404, "MSG_TEMPLATE_NOT_FOUND")

    /** 消息渠道未注册（渠道端点族随 N4 消费） */
    val MSG_CHANNEL_NOT_FOUND = ErrorCode(40405, "MSG_CHANNEL_NOT_FOUND")

    /** 通知不存在或不属于当前操作人（越权同码防枚举——通知中心随 N3） */
    val NOTIFICATION_NOT_FOUND = ErrorCode(40406, "NOTIFICATION_NOT_FOUND")

    /** 死信记录不存在（死信管理面——含引用消息行缺失的漂移守卫） */
    val MSG_DEAD_LETTER_NOT_FOUND = ErrorCode(40407, "MSG_DEAD_LETTER_NOT_FOUND")

    /** 审计消息不存在（审计详情面） */
    val MSG_AUDIT_MESSAGE_NOT_FOUND = ErrorCode(40408, "MSG_AUDIT_MESSAGE_NOT_FOUND")

    /** 规则键冲突（rule_key UQ——服务层先查 + UQ 23505 兜底双保险） */
    val MSG_RULE_KEY_CONFLICT = ErrorCode(40970, "MSG_RULE_KEY_CONFLICT")

    /** 模板已发布不可变（仅 DRAFT 可编辑；publish-on-PUBLISHED 同码拒） */
    val MSG_TEMPLATE_PUBLISHED_IMMUTABLE = ErrorCode(40971, "MSG_TEMPLATE_PUBLISHED_IMMUTABLE")

    /** 规则未发布启用被拒（locked_template_version 非空 = 已发布判据） */
    val MSG_RULE_NOT_PUBLISHED = ErrorCode(40972, "MSG_RULE_NOT_PUBLISHED")

    /** 死信已处理不可重复操作（resend/discard 前置 DEAD ∧ UNHANDLED——§2.5.5 40973） */
    val MSG_DEAD_LETTER_ALREADY_HANDLED = ErrorCode(40973, "MSG_DEAD_LETTER_ALREADY_HANDLED")

    /** 接收人规则配置不完整（FIXED_USERS 缺 users / DISPATCH_RESULT 缺 roleKey / EXPRESSION 缺 script 族） */
    val MSG_INVALID_RECIPIENT_RULE = ErrorCode(42220, "MSG_INVALID_RECIPIENT_RULE")
}
