package dev.yidafu.kortex.design.api

import dev.yidafu.kortex.design.api.model.PgColumnDef
import dev.yidafu.kortex.design.api.model.PgIndexDef
import dev.yidafu.kortex.design.api.model.PgTypeSpec
import dev.yidafu.kortex.design.api.model.TableRole
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonClassDiscriminator

/**
 * 结构化 DDL 变更集（spec: design.yaml SchemaPlanChange，oneOf + discriminator=changeType）。
 * spec 仍是形态唯一来源；后端单一密封类贯穿 wire → 领域 → jsonb 边界（形态同 dispatch ConditionNode——
 * @JsonClassDiscriminator + @SerialName）。白名单四类（R6 表结构先行，表单域 §4.10/§4.10.4）：
 * CREATE_TABLE / ADD_COLUMN / CREATE_INDEX / ALTER_COL_TYPE（仅无损放大形态可构造——
 * 放大校验在方案生成期 diff 引擎，构造即合法形态）；密封类外无变更形态可表达，外部输入 SQL 一律拒绝。
 *
 * `changeType` 在各子类为只读 getter（不进序列描述符）——判别键由 @SerialName 写出，避免同名属性双写。
 * 变体成员引用生成模型（PgColumnDef / PgIndexDef / PgTypeSpec / TableRole，api.model 包）。
 */
@OptIn(ExperimentalSerializationApi::class)
@JsonClassDiscriminator("changeType")
@Serializable
sealed interface SchemaPlanChange {
    /** 判别键（= 白名单四类常量；亦即 kx_schema_change.change_type 与 change_spec jsonb 的 discriminator） */
    val changeType: String

    /** 建表（草稿表首次方案） */
    @Serializable
    @SerialName("CREATE_TABLE")
    data class CreateTable(
        val tableName: String,
        val displayName: String? = null,
        val role: TableRole,
        val columns: List<PgColumnDef>,
        val indexes: List<PgIndexDef> = emptyList(),
    ) : SchemaPlanChange {
        override val changeType: String get() = "CREATE_TABLE"
    }

    /** 增列（新增列一律可空，不回填默认值） */
    @Serializable
    @SerialName("ADD_COLUMN")
    data class AddColumn(
        val tableName: String,
        val column: PgColumnDef,
    ) : SchemaPlanChange {
        override val changeType: String get() = "ADD_COLUMN"
    }

    /** 建索引 */
    @Serializable
    @SerialName("CREATE_INDEX")
    data class CreateIndex(
        val tableName: String,
        val index: PgIndexDef,
    ) : SchemaPlanChange {
        override val changeType: String get() = "CREATE_INDEX"
    }

    /** 列类型无损放大（仅长度/精度放大、int→bigint 升格——from→to 合法性由 diff 引擎保证） */
    @Serializable
    @SerialName("ALTER_COL_TYPE")
    data class AlterColumnType(
        val tableName: String,
        val columnName: String,
        val from: PgTypeSpec,
        val to: PgTypeSpec,
    ) : SchemaPlanChange {
        override val changeType: String get() = "ALTER_COL_TYPE"
    }

    companion object {
        const val TYPE_CREATE_TABLE = "CREATE_TABLE"
        const val TYPE_ADD_COLUMN = "ADD_COLUMN"
        const val TYPE_CREATE_INDEX = "CREATE_INDEX"
        const val TYPE_ALTER_COL_TYPE = "ALTER_COL_TYPE"
    }
}
