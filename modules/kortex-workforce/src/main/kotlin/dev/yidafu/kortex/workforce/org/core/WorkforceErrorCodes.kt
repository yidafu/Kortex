package dev.yidafu.kortex.workforce.org.core

import dev.yidafu.kortex.common.api.ErrorCode

/*
 * workforce 域段错误码（W0/W1/W2 面；码值掘取自原仓 WorkforceErrorCodes.kt:13-19 实码，§2.5.2 清单权威）：
 * 五位 = 三位 HTTP 状态 + 段内序号；公共段复用（40401/40901/40902/42201 = kortex-common ErrorCodes）。
 * 排班/同步族码（ROSTER_x / SYNC_x / ROLE_SLOT_x 族 42213–42219、40904–40919、42203、40411）不入本域
 * （排班值班域 §2.5.2 / 同步族 §7-4 承接）。
 */
object WorkforceErrorCodes {
    /** 层级矩阵不允许 / 移入自身或子孙 / 上级为自身子孙（W1） */
    val ORG_HIERARCHY_VIOLATION = ErrorCode(42210, "ORG_HIERARCHY_VIOLATION")

    /** 在册人员（未离职）或启用中子组织非零，停用阻断（W1） */
    val ORG_DISABLE_BLOCKED = ErrorCode(40910, "ORG_DISABLE_BLOCKED")

    /** 班组树不存在或已停用（W1） */
    val CREW_TREE_NOT_FOUND = ErrorCode(40410, "CREW_TREE_NOT_FOUND")

    /** 班组必须归属唯一班组树（缺 tree_key；树头例外不含本码——树头缺键走 42210，§2.4.1）（W1） */
    val ORG_CREW_TREE_REQUIRED = ErrorCode(42211, "ORG_CREW_TREE_REQUIRED")

    /** 树内上级须为同树 CREW 且不成环（上溯 ≤64 层）（W1） */
    val ORG_CREW_PARENT_MISMATCH = ErrorCode(42212, "ORG_CREW_PARENT_MISMATCH")

    /** 树内仍存在班组，删除阻断（W1） */
    val CREW_TREE_DELETE_BLOCKED = ErrorCode(40911, "CREW_TREE_DELETE_BLOCKED")
}
