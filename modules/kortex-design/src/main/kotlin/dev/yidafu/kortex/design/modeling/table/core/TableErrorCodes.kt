package dev.yidafu.kortex.design.modeling.table.core

import dev.yidafu.kortex.common.api.ErrorCode

/*
 * 表结构子域错误码（表单域段位，占用表 2026-11-12 登记；表单域核心设计 §4.10.4 定案⑦）。
 */

object TableErrorCodes {
    /** 表不存在（40423） */
    val TABLE_NOT_FOUND = ErrorCode(40423, "TABLE_NOT_FOUND")

    /** 方案不存在（40424） */
    val SCHEMA_PLAN_NOT_FOUND = ErrorCode(40424, "SCHEMA_PLAN_NOT_FOUND")

    /** 表状态冲突：非草稿受限操作 / 平台资产只读（40923） */
    val TABLE_STATE_CONFLICT = ErrorCode(40923, "TABLE_STATE_CONFLICT")

    /** 方案状态机前置不符 / 活跃方案存在拒重复生成（40924） */
    val SCHEMA_PLAN_STATE_CONFLICT = ErrorCode(40924, "SCHEMA_PLAN_STATE_CONFLICT")

    /** 平台级执行锁占用——全局同时仅一个 EXECUTING（40925） */
    val SCHEMA_PLAN_EXECUTE_LOCKED = ErrorCode(40925, "SCHEMA_PLAN_EXECUTE_LOCKED")

    /** 表名已存在（40926） */
    val TABLE_NAME_EXISTS = ErrorCode(40926, "TABLE_NAME_EXISTS")

    /** checksum 锁定/重算不符拒执行（40963——承测试用例-表单域 §8-2 既定对照值） */
    val CHECKSUM_MISMATCH = ErrorCode(40963, "CHECKSUM_MISMATCH")

    /** 白名单外结构变更：删列/改名/收窄/跨类型族（42247） */
    val TABLE_CHANGE_NOT_ALLOWED = ErrorCode(42247, "TABLE_CHANGE_NOT_ALLOWED")

    /** 建模定义非法：标识符/保留字/类型参数/结构完整性（42248） */
    val TABLE_DEF_INVALID = ErrorCode(42248, "TABLE_DEF_INVALID")

    /** 跨 form_key 共表拦截（owner_form_key 首绑锁定，42249） */
    val TABLE_OWNER_LOCKED = ErrorCode(42249, "TABLE_OWNER_LOCKED")
}
