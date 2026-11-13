package dev.yidafu.kortex.runtime.api

/*
 * E6 表单脚本三键契约（表单域核心设计 §4.7 E6 / §6 前后端共享真相「脚本三键」；形态唯一
 * function evaluate(ctx){ ... }——设计态发布校验 #9 编译 + 零值试算，运行态提交链求值收口）。
 * 与载体 B 写接管脚本（[FormDataWriteScriptContract]）共用 QuickJS 求值底座、KxError 结构化
 * 拒绝通道与互操作三契约（§4.13.2）；前端不经手（计算字段服务端提交时重算——D2）。
 */

/** 表单脚本三键契约常量（ext_json 键名——脚本作者面与运行态执行面单源） */
object FormScriptContract {
    /** 脚本入口：三键形态唯一 `function evaluate(ctx){ ... }` 纯函数（ctx = 本表单字段值扁平面） */
    const val ENTRY_FUNCTION = "evaluate"

    /**
     * 校验脚本（提交管线步 80）：返回值丢弃；业务拒绝 = `throw new KxError(messageKey, detail)`
     * → 提交拒 42296（messageKey 透出 i18n 检索）；无前缀求值异常同拒（§4.13.2 契约②）。
     */
    const val VALIDATE = "validateScript"

    /**
     * 计算脚本（提交管线步 65）：提交时服务端以合并上下文（当前树 ∪ 提交集）求值并覆写字段值
     * ——客户端提交值永不采信；前序计算结果可被后序计算字段级联引用。
     * 求值拒绝/失败 = 按域降级口径字段值 null（不阻塞提交，40958 面告警——D2 降级谱）。
     */
    const val COMPUTE = "computeScript"

    /**
     * 默认值脚本（提交管线步 60）：仅创建面——空值字段（未提交或空形态）求值填充，显式提交值
     * 不覆盖；计算字段不填充（归 COMPUTE 权威重算）。求值拒绝/失败 = 保持空值不阻塞提交。
     */
    const val DEFAULT_VALUE = "defaultValueScript"

    /** 三键全集 */
    val ALL = listOf(VALIDATE, COMPUTE, DEFAULT_VALUE)
}
