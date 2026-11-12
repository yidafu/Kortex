package dev.yidafu.kortex.design.wotype.core

/*
 * AABBCC 三级路径码规则（行为对齐原仓 WoTypeCodes.kt；表单域 §5.3）：
 * 编码即层级即路径——一级 AA0000 / 二级 AABB00 / 三级 AABBCC；段值 01–99（00 仅父级占位）；
 * parentOf 由定长码推导（至多两跳）。
 */

object WoTypeCodes {
    private const val SEG = "(0[1-9]|[1-9]\\d)"
    private val LEVEL1 = Regex("^${SEG}0000$")
    private val LEVEL2 = Regex("^${SEG}${SEG}00$")
    private val LEVEL3 = Regex("^${SEG}${SEG}$SEG$")
    private val DIGITS6 = Regex("^\\d{6}$")

    /** 6 位数字形态（段级合法性另见 [levelOf]） */
    fun isDigits6(code: String): Boolean = DIGITS6.matches(code)

    /** 层级判定：1/2/3；形态不符返回 null（调用方以 42234 语义拒绝——A2 读面仅作防御） */
    fun levelOf(code: String): Int? =
        when {
            LEVEL1.matches(code) -> 1
            LEVEL2.matches(code) -> 2
            LEVEL3.matches(code) -> 3
            else -> null
        }

    /** 父码推导：二级取前两段、三级取前三段；一级无父（空串哨兵） */
    fun parentOf(code: String): String =
        when (levelOf(code)) {
            2 -> code.take(2) + "0000"
            3 -> code.take(4) + "00"
            else -> ""
        }
}
