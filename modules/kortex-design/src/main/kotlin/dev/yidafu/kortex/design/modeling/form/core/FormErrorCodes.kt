package dev.yidafu.kortex.design.modeling.form.core

import dev.yidafu.kortex.common.api.ErrorCode
import dev.yidafu.kortex.common.api.KortexException

/*
 * 表单子域错误码（表单域段位，占用表 2026-11-12 A2 批登记；原仓码值 40423/40424/40923/40924/42247
 * 已被表结构子域 P6.2 批占用——K2 取新号，语义对照见错误码占用表表单域行）：
 *  - 40422 = 类型绑定换绑守卫族（wotype 表单单值绑定四守卫，测试用例-表单域 §3.6 既定族码）
 *  - 40927 = FORM_STATUS_INVALID 族定值（占用表「待补登记」项——随 P2 落码定值，本批补登）
 */

object FormErrorCodes {
    /** 表单定义不存在（原仓 40424 撞表结构子域，K2 取 40425） */
    val FORM_DEF_NOT_FOUND = ErrorCode(40425, "FORM_DEF_NOT_FOUND")

    /** 表单版本快照不存在（原仓 40425 撞位，K2 取 40426） */
    val FORM_VERSION_NOT_FOUND = ErrorCode(40426, "FORM_VERSION_NOT_FOUND")

    /** 组件类型不存在（原仓 40423 撞位，K2 取 40427） */
    val FORM_WIDGET_NOT_FOUND = ErrorCode(40427, "FORM_WIDGET_NOT_FOUND")

    /** 工单类型节点不存在（原仓 40422 已被 K2 守卫族占用，节点不存在取 40428） */
    val WOTYPE_NOT_FOUND = ErrorCode(40428, "WOTYPE_NOT_FOUND")

    /** 类型绑定换绑守卫族：目标停用 / 限二三级 / 已被其他表单占用 / 解绑非草稿（40422 族，§3.6） */
    val WOTYPE_BINDING_GUARD = ErrorCode(40422, "WOTYPE_BINDING_GUARD")

    /** 表单状态机前置不符：DISABLED 拒写 / 重复发布 / 废弃限 DRAFT（40927，族码本批定值） */
    val FORM_STATUS_INVALID = ErrorCode(40927, "FORM_STATUS_INVALID")

    /** 草稿乐观锁 CAS 失配（占用表 40922 表单域行既有登记，常量随 A2 落码收编本文件） */
    val FORM_VERSION_CONFLICT = ErrorCode(40922, "FORM_VERSION_CONFLICT")

    /** 已发布字段 dataType 不可变（占用表 42242 表单域行既有登记，常量随 A2 落码收编本文件） */
    val FORM_FIELD_IMMUTABLE = ErrorCode(42242, "FORM_FIELD_IMMUTABLE")

    /** 截止时间标记非法（占用表 42246 表单域行既有登记，常量随 A2 落码收编本文件） */
    val FORM_DEADLINE_MARKER_INVALID = ErrorCode(42246, "FORM_DEADLINE_MARKER_INVALID")

    /** 交换面载荷非法（导入快照解码失败——C6 交换批新增；42279/42280 为原仓对照引用位避让，段内顺延取 42281） */
    val FORM_EXCHANGE_PAYLOAD_INVALID = ErrorCode(42281, "FORM_EXCHANGE_PAYLOAD_INVALID")

    /** 表单未发布（占用表 42241「留给 requirePublished」预留位——C9 桥接适配器 publishedSnapshot 落码收编） */
    val FORM_NOT_PUBLISHED = ErrorCode(42241, "FORM_NOT_PUBLISHED")

    /** 发布校验 ERROR（R15-4 联合发布——#1–#19 issues 随 data，42271 与 FlowErrorCodes.PUBLISH_VALIDATION 同值行；§12.3 复用统一） */
    val RELEASE_VALIDATION = ErrorCode(42271, "PROC_PUBLISH_VALIDATION_FAILED")
}

/**
 * CAS 0 行统一收口：服务层内读版本号的草稿锁（saveFields/layout/binding/publish）单线程不可构造
 * 失配态——分支上收本函数一处，单测双臂覆盖（表建模批 markExeceted 仓抛口径的服务侧对偶）。
 */
fun requireCas(
    updated: Boolean,
    error: ErrorCode,
    message: String,
) {
    if (!updated) {
        throw KortexException(error, message)
    }
}
