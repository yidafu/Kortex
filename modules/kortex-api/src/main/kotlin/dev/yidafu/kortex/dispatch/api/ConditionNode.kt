package dev.yidafu.kortex.dispatch.api

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonClassDiscriminator
import kotlinx.serialization.json.JsonElement

/**
 * 结构化条件树节点（spec: dispatch.yaml ConditionNode，oneOf + discriminator=op）。
 * spec 仍是形态唯一来源（oneOf + discriminator 供前端类型生成与文档）；后端单一密封类贯穿
 * wire → 领域 → jsonb 边界（承原仓 kortex-api 手写口径——原 Jackson @JsonTypeInfo/@JsonSubTypes
 * 在 kotlinx 全仓栈下改为 @JsonClassDiscriminator + @SerialName）。
 *
 * kotlinx「一个具体类一个序列名」约束下，叶子 8 个操作符展开为 8 个零负担子类（共用 [Leaf] 基类），
 * wire 形态与 spec 逐字段一致（`{"op":"eq","var":...,"value":...}`）。
 * `op` 在各子类为只读 getter（不进序列描述符）——判别键由 @SerialName 写出，避免同名属性双写。
 * value 期望值（标量或数组）以 [JsonElement] 贯穿：null 与缺省在 KJson explicitNulls=false 语义下同形。
 */
@OptIn(ExperimentalSerializationApi::class)
@JsonClassDiscriminator("op")
@Serializable
sealed interface ConditionNode {
    /** 判别键（AND/OR/NOT 或八比较操作符；亦即 jsonb 载体的 discriminator） */
    val op: String

    /** 全部子条件满足（空组 = 恒满足） */
    @Serializable
    @SerialName("AND")
    data class And(
        val children: List<ConditionNode> = emptyList(),
    ) : ConditionNode {
        override val op: String get() = "AND"
    }

    /** 任一子条件满足（空组 = 恒不满足） */
    @Serializable
    @SerialName("OR")
    data class Or(
        val children: List<ConditionNode> = emptyList(),
    ) : ConditionNode {
        override val op: String get() = "OR"
    }

    /** 子条件取反 */
    @Serializable
    @SerialName("NOT")
    data class Not(
        val child: ConditionNode,
    ) : ConditionNode {
        override val op: String get() = "NOT"
    }

    /** 叶子比较基类：变量 × 操作符 × 期望值 */
    @Serializable
    sealed interface Leaf : ConditionNode {
        /** 入参变量键或 kx: 内置上下文键（kx:time / kx:date_type / kx:slot_type / kx:coordinate / kx:initiator / kx:prev_handler） */
        val `var`: String

        /** 期望值（标量或数组，按操作符语义比较；in 取数组成员、contains 取子串） */
        val value: JsonElement?
    }

    /** 等于 */
    @Serializable
    @SerialName("eq")
    data class Eq(
        override val `var`: String,
        override val value: JsonElement? = null,
    ) : Leaf {
        override val op: String get() = "eq"
    }

    /** 不等于 */
    @Serializable
    @SerialName("ne")
    data class Ne(
        override val `var`: String,
        override val value: JsonElement? = null,
    ) : Leaf {
        override val op: String get() = "ne"
    }

    /** 大于 */
    @Serializable
    @SerialName("gt")
    data class Gt(
        override val `var`: String,
        override val value: JsonElement? = null,
    ) : Leaf {
        override val op: String get() = "gt"
    }

    /** 大于等于 */
    @Serializable
    @SerialName("ge")
    data class Ge(
        override val `var`: String,
        override val value: JsonElement? = null,
    ) : Leaf {
        override val op: String get() = "ge"
    }

    /** 小于 */
    @Serializable
    @SerialName("lt")
    data class Lt(
        override val `var`: String,
        override val value: JsonElement? = null,
    ) : Leaf {
        override val op: String get() = "lt"
    }

    /** 小于等于 */
    @Serializable
    @SerialName("le")
    data class Le(
        override val `var`: String,
        override val value: JsonElement? = null,
    ) : Leaf {
        override val op: String get() = "le"
    }

    /** 属于（value 取数组成员比对） */
    @Serializable
    @SerialName("in")
    data class In(
        override val `var`: String,
        override val value: JsonElement? = null,
    ) : Leaf {
        override val op: String get() = "in"
    }

    /** 包含（value 取子串比对） */
    @Serializable
    @SerialName("contains")
    data class Contains(
        override val `var`: String,
        override val value: JsonElement? = null,
    ) : Leaf {
        override val op: String get() = "contains"
    }
}
