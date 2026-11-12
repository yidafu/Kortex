package dev.yidafu.kortex.design.modeling.table.core

import dev.yidafu.kortex.design.api.model.PgColumnType

/*
 * 类型相容矩阵唯一出处（表单域核心设计 §4.10.2/§4.10.4 定案④）：
 * dataType 封闭集（20 值）↔ PG 列类型（11 值调色板）可绑集合——绑定编辑器与发布校验同源消费
 * （经 GET /tables/compat-matrix 暴露），两侧不各写一份。
 */

object CompatMatrix {
    /** dataType → 可绑 PG 列类型集合（geo_point→jsonb〔GeoJSON，不引 PostGIS〕；subtable 无列——整表绑定） */
    val entries: Map<String, Set<PgColumnType>> =
        mapOf(
            "string" to setOf(PgColumnType.VARCHAR),
            "text" to setOf(PgColumnType.TEXT, PgColumnType.VARCHAR),
            "integer" to setOf(PgColumnType.SMALLINT, PgColumnType.INT, PgColumnType.BIGINT),
            "decimal" to setOf(PgColumnType.DECIMAL),
            "money" to setOf(PgColumnType.DECIMAL),
            "boolean" to setOf(PgColumnType.BOOLEAN),
            "date" to setOf(PgColumnType.DATE),
            "datetime" to setOf(PgColumnType.TIMESTAMP, PgColumnType.TIMESTAMPTZ),
            "enum" to setOf(PgColumnType.VARCHAR),
            "enum_multi" to setOf(PgColumnType.JSONB, PgColumnType.VARCHAR),
            "attachment" to setOf(PgColumnType.JSONB),
            "richtext" to setOf(PgColumnType.TEXT),
            "person" to setOf(PgColumnType.VARCHAR, PgColumnType.BIGINT),
            "person_multi" to setOf(PgColumnType.JSONB),
            "org" to setOf(PgColumnType.VARCHAR, PgColumnType.BIGINT),
            "org_multi" to setOf(PgColumnType.JSONB),
            "geo_point" to setOf(PgColumnType.JSONB),
            "address" to setOf(PgColumnType.VARCHAR, PgColumnType.TEXT),
            "region" to setOf(PgColumnType.VARCHAR),
            "subtable" to emptySet(),
        )

    fun allowedTypesOf(dataType: String): Set<PgColumnType> = entries[dataType].orEmpty()

    fun isCompatible(
        dataType: String,
        columnType: PgColumnType,
    ): Boolean = columnType in allowedTypesOf(dataType)
}
