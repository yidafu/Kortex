package dev.yidafu.kortex.design.dict.core

import dev.yidafu.kortex.common.api.ErrorCode

/*
 * 字典子域错误码（表单域 §5.2——占用表 2026-11-12 C1 批登记）：
 *  - 42230/42231/42232/42233 契约既定（design.yaml / 表单域 §5.2 原文码）
 *  - 40437/40438 = K2 取新号（40429 段位经分派域 40430-40436 占用后表单域段下一可用位）
 */

object DictErrorCodes {
    /** 字典类型不存在 */
    val DICT_TYPE_NOT_FOUND = ErrorCode(40437, "DICT_TYPE_NOT_FOUND")

    /** 字典项不存在 */
    val DICT_ITEM_NOT_FOUND = ErrorCode(40438, "DICT_ITEM_NOT_FOUND")

    /** structure 创建后不可改（传值与现值不同） */
    val DICT_STRUCTURE_IMMUTABLE = ErrorCode(42230, "DICT_STRUCTURE_IMMUTABLE")

    /** FLAT 字典拒挂父级（42231 族——parent 形态不符） */
    val DICT_PARENT_MISMATCH = ErrorCode(42231, "DICT_PARENT_MISMATCH")

    /** 字典项子树移动成环（42232） */
    val DICT_MOVE_CYCLE = ErrorCode(42232, "DICT_MOVE_CYCLE")

    /** 字典树层级超上限（42233——缺省 4） */
    val DICT_DEPTH_EXCEEDED = ErrorCode(42233, "DICT_DEPTH_EXCEEDED")
}
