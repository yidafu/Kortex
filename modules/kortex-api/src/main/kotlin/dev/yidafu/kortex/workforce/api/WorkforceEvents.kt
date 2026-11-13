package dev.yidafu.kortex.workforce.api

/*
 * workforce 域事件类型常量（人员组织域核心设计 §2.4-5 词表——只增不改；原仓同位 WorkforceEvents.kt）。
 * 物理落 kortex-api 手写契约包：跨域消费方可引用（分派域动态重派订阅 person.status.changed），
 * 域间零编译期依赖由本模块承载。
 *
 * roster 族事件不入本表（排班值班域 RosterEvents 承接，其 §2.4-5；本域不占位——拆分裁定）。
 * person.edited 为 K2 事件记录面（原仓无此值：属性编辑/调动仅缓存失效不发事件——K2 画像读面
 * 有缓存包裹后以本值留调试观测面，非消费契约，分派域不得订阅依赖）。
 */
object WorkforceEvents {
    /** 组织结构/班组树变更（action ∈ CREATED/UPDATED/MOVED/SORTED/DISABLED/ENABLED/DELETED/…；org 树缓存族失效触发源） */
    const val ORG_CHANGED = "workforce.org.changed"

    /** 人员状态变迁（含离职）——唯一有零漏发消费方的事件（分派动态重派，分派域 §3.1） */
    const val PERSON_STATUS_CHANGED = "workforce.person.status.changed"

    /** 人员属性/关系编辑（调动不发 PERSON_STATUS_CHANGED，§2.4.2——person 缓存族失效触发源） */
    const val PERSON_EDITED = "workforce.person.edited"

    /** 角色变更（新增/编辑/启停）——role 缓存族失效触发源 */
    const val ROLE_CHANGED = "workforce.role.changed"
}
