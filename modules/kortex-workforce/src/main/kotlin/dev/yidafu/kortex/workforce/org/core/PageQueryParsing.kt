package dev.yidafu.kortex.workforce.org.core

import dev.yidafu.kortex.common.api.ErrorCodes
import dev.yidafu.kortex.common.api.FieldIssue
import dev.yidafu.kortex.common.api.KortexException

/*
 * 分页 DSL 解析单源（§2.5.1 人员/角色两查询解析——2026-12-06 重复代码收敛批，jscpd 簇③：
 * parse 骨架 / parseSort / parseFilter 段头三段逐键同构 ×Person/Role，注释自注「同款口径」。
 * 白名单与 op→过滤类型映射留各侧 companion（词表异源）；缺值文案按侧注入——人员「过滤值缺失」/
 * 角色「过滤值不可为空」为既有测试锁定口径，不在本层统一。
 */

/** 解析期问题累积容器（field → message；收口时一次抛字段级 42201） */
internal typealias PageQueryIssues = MutableList<Pair<String, String>>

internal object PageQueryParsing {
    /** 排序段全量解析：sort = `field,asc;field,desc`——白名单外字段级问题累积 */
    fun sorts(
        sort: String?,
        sortable: Set<String>,
        issues: PageQueryIssues,
    ): List<Pair<String, Boolean>> =
        sort
            ?.takeIf { it.isNotBlank() }
            ?.split(';')
            ?.mapIndexedNotNull { index, segment -> parseSort(segment.trim(), index, sortable, issues) }
            .orEmpty()

    /** 单排序段解析（缺方向段回落 asc） */
    fun parseSort(
        segment: String,
        index: Int,
        sortable: Set<String>,
        issues: PageQueryIssues,
    ): Pair<String, Boolean>? {
        // split 产物首元素恒非缺——substringBefore/After 收口安全调用链的死臂
        val field = segment.substringBefore(',').trim()
        if (field.isEmpty() || field !in sortable) {
            issues += "sort" to "不可排序字段：$field（第 ${index + 1} 段）"
            return null
        }
        val direction = segment.substringAfter(',', "asc").trim().lowercase()
        if (direction != "asc" && direction != "desc") {
            issues += "sort" to "排序方向仅支持 asc/desc：$direction（第 ${index + 1} 段）"
            return null
        }
        return field to (direction == "asc")
    }

    /**
     * filter 段头解析：`field:op:v` 三段切分 + 白名单 + 缺值两问题——通过返回 (field, op, value)，
     * 否则问题已累积并返回 null。op 合法性与 [missingValueMessage] 文案由调用侧裁量。
     */
    fun filterHeader(
        segment: String,
        index: Int,
        filterable: Set<String>,
        missingValueMessage: String,
        issues: PageQueryIssues,
    ): Triple<String, String?, String>? {
        val parts = segment.split(':', limit = 3)
        // split 产物恒非空首元素——显式 size 判界（内联 getOrNull 探针无源行归因，K2 口径禁用）
        val field = parts[0].trim()
        val op = if (parts.size > 1) parts[1].trim().lowercase() else null
        val value = if (parts.size > 2) parts[2].trim() else null
        if (field.isEmpty() || field !in filterable) {
            issues += "filter" to "不可过滤字段：$field（第 ${index + 1} 段）"
            return null
        }
        if (value.isNullOrEmpty()) {
            issues += "filter" to "$missingValueMessage：$field（第 ${index + 1} 段）"
            return null
        }
        return Triple(field, op, value)
    }

    /** 问题收口（白名单外字段级 42201——issues 非空即抛，label = 侧专属标题文案） */
    fun reject(
        issues: PageQueryIssues,
        label: String,
    ) {
        if (issues.isNotEmpty()) {
            throw KortexException(
                ErrorCodes.VALIDATION_FAILED,
                label,
                issues.map { FieldIssue(it.first, it.second) },
            )
        }
    }
}
