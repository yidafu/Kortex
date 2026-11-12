package dev.yidafu.kortex.design.modeling.table.core

import dev.yidafu.kortex.design.modeling.table.domain.table.TableStructure

/** 执行后再比对纯函数（S4 防护第 4 步）：建模定义 vs live——缺表/缺列/缺索引三类差异描述 */
object LiveVerifier {
    fun failures(
        def: TableStructure,
        live: LiveStructure,
    ): List<String> {
        if (!live.exists) return listOf("live 库不存在表")
        val liveColumns = live.columns.map { it.columnName }.toSet()
        val missingColumns = def.columns.map { it.columnName }.filter { it !in liveColumns }
        val liveIndexes = live.indexes.map { it.indexName }.toSet()
        val missingIndexes = def.indexes.map { it.indexName }.filter { it !in liveIndexes }
        return buildList {
            if (missingColumns.isNotEmpty()) add("缺列：$missingColumns")
            if (missingIndexes.isNotEmpty()) add("缺索引：$missingIndexes")
        }
    }
}
