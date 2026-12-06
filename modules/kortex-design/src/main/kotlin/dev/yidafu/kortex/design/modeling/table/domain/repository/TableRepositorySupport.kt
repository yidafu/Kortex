package dev.yidafu.kortex.design.modeling.table.domain.repository

import org.jetbrains.exposed.v1.core.Op
import org.jetbrains.exposed.v1.core.and

/*
 * 表结构仓查询谓词支撑（2026-12-06 拆分批自 TableRepositories.kt——三仓共用；
 * 原 private 文件级随逐仓出文件升 internal 同包单源）。
 */

internal fun combine(ops: List<Op<Boolean>>): Op<Boolean> =
    when (ops.size) {
        0 -> Op.TRUE
        else -> ops.reduce { acc, op -> acc and op }
    }
