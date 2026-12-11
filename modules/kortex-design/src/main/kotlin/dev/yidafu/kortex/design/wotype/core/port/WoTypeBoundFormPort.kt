package dev.yidafu.kortex.design.wotype.core.port

import dev.yidafu.kortex.design.wotype.core.WoTypeBoundFormDto

/*
 * wotype 子域 → 表单子域的单值绑定读端口（模块化设计 §4.1 子域收口，批 2）：
 * 接口由消费方（wotype）声明、实现由提供方（form → infra/bridge）给出，依赖方向恒为 form → wotype。
 *
 * 语义承 R10 单值绑定：`kx_form_def.wo_type_code` UQ ⇒ 至多一条，未绑定 = null。
 * 调用方已先行校验类型存在（40428 由 wotype 自己的 `WoTypeErrorCodes` 抛），本端口只答「绑没绑」。
 */

interface WoTypeBoundFormPort {
    /** 该类型当前绑定的表单（未绑定 = null） */
    fun boundFormOf(typeCode: String): WoTypeBoundFormDto?
}
