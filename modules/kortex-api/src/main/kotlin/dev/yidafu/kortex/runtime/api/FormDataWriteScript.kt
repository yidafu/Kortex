package dev.yidafu.kortex.runtime.api

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.longOrNull

/*
 * 载体 B 脚本契约（表单域核心设计 §4.3-24；语义承原仓 FormDataWriteScript.kt 逐行同构迁移，
 * 换轨：Jackson → kotlinx JsonElement）。三件单源：契约常量（脚本作者面与执行面同源）+
 * 密封变更集 + codec（结构校验 + $ref 静态校验）。
 */

/** 载体 B 脚本契约常量（脚本作者面与执行面单源） */
object FormDataWriteScriptContract {
    /** 脚本入口：`function buildWriteData(ctx){ ... }` 纯函数，返回结构化变更集 */
    const val ENTRY_FUNCTION = "buildWriteData"

    /** 占位前缀：cells 值精确等于 `$ref:<key>` 时由执行器解析回指同批 insert 生成主键 */
    const val REF_PREFIX = "\$ref:"

    /** 保留 ref：`$ref:order` 特指总表行 id（执行器以 orderRow.id 解析；insert 声明 ref=order 即拒） */
    const val REF_ORDER = "order"

    /** ctx 只读子对象（queryRows / readTree 两个白名单宿主函数） */
    const val CTX_READ = "read"

    /**
     * ctx 面（载体 B，全部只读无副作用）：`ctx.form`（提交集规范化投影 JSON 文本——脚本侧
     * `JSON.parse`）、`ctx.orderRow`（总表行投影 JSON 文本）、`ctx.businessKey`（原生 string）、
     * `ctx.actor`（操作人快照 JSON 文本）、`ctx.read`。集合/对象一律 JSON 文本交接
     * （quickjs-kt 集合跨边界产宿主对象而非 JS 数组——平台钉先例）。
     */
    const val CTX_FORM = "form"

    const val CTX_ORDER_ROW = "orderRow"
    const val CTX_BUSINESS_KEY = "businessKey"
    const val CTX_ACTOR = "actor"
}

/** 变更集行操作（载体 B：insert 带 ref 临时键 / update 带 CAS / delete） */
sealed interface FormDataWriteRowChange {
    /**
     * 插行；[ref] 非空时登记临时键 → 生成主键（本批后续 op 的 `$ref:<key>` 回指）。
     * cells 值可为 `$ref:*` 占位（递归扫描嵌套结构），执行器统一解析为真实主键。
     */
    data class Insert(
        val ref: String?,
        val cells: JsonObject,
    ) : FormDataWriteRowChange

    /** 更新行（expectedVersionNo 非空且表声明乐观锁列时 CAS，失配 40902——与载体 A 同底座） */
    data class Update(
        val rowId: Long,
        val cells: JsonObject,
        val expectedVersionNo: Long?,
    ) : FormDataWriteRowChange

    /** 删行（表声明逻辑删列 = 逻辑删，否则物理删——与载体 A 同底座） */
    data class Delete(
        val rowId: Long,
    ) : FormDataWriteRowChange
}

/** 单表变更（table = 本表组成员表；越域/管控列由 Port 统一闸拒绝——两载体同一执行器底座） */
data class FormDataWriteTableChanges(
    val table: String,
    val ops: List<FormDataWriteRowChange>,
)

/** 结构化变更集（载体 B 脚本返回值的解析产物；空 tables = 无操作放行，口径与载体 A 空集一致） */
data class FormDataWriteChangeset(
    val tables: List<FormDataWriteTableChanges>,
) {
    val isEmpty: Boolean get() = tables.all { it.ops.isEmpty() }
}

/**
 * 载体 B 变更集解析器（脚本返回值 JSON 文本 → [FormDataWriteChangeset]）：结构校验
 * （tables/ops/cells 形态、op 枚举）+ ref 静态校验（未定义 ref / 悬挂占位 / 占用保留
 * `order` = 拒绝）。解析失败抛 [IllegalArgumentException]（消息即校验文案），调用方
 * （运行态载体 B 执行器）统一包装错误码 40957。
 *
 * 裁定：未知键容忍（JSON 前向兼容）、必需键缺失即拒（`op` 枚举 / insert 无 cells / update
 * 或 delete 无 rowId 等机器契约形态错不放行）；ref 解析顺序语义（先定义后引用）由执行器
 * 按声明序落库时校验——本解析器只做「引用必须有定义」的静态面。
 */
object FormDataWriteChangesetCodec {
    private val json = kotlinx.serialization.json.Json

    /**
     * 解析脚本返回值。[raw] null/空白/字面 null/undefined/空 tables → null（无操作放行）；
     * 形态非法抛 [IllegalArgumentException]。
     */
    fun parse(raw: String?): FormDataWriteChangeset? {
        if (raw.isNullOrBlank() || raw == "null" || raw == "undefined") return null
        val root =
            try {
                json.parseToJsonElement(raw)
            } catch (ex: Exception) {
                throw IllegalArgumentException("变更集不是合法 JSON：${ex.message}", ex)
            }
        if (root is JsonNull) return null
        require(root is JsonObject) { "变更集须为对象：{ tables: [...] }" }
        val tablesNode = root[FIELD_TABLES] ?: return null
        if (tablesNode is JsonNull) return null
        require(tablesNode is JsonArray) { "变更集 tables 须为数组" }
        val tables = tablesNode.withIndex().map { (i, tableNode) -> parseTable(i, tableNode) }
        val changeset = FormDataWriteChangeset(tables)
        validateRefs(changeset)
        return if (changeset.isEmpty) null else changeset
    }

    private fun parseTable(
        index: Int,
        node: JsonElement,
    ): FormDataWriteTableChanges {
        require(node is JsonObject) { "tables[$index] 须为对象" }
        val text = (node[FIELD_TABLE] as? JsonPrimitive)?.takeIf { it.isString }?.content
        require(!text.isNullOrBlank()) { "tables[$index].table 须为非空表名" }
        val opsNode = node[FIELD_OPS]
        require(opsNode is JsonArray) { "tables[$index].ops 须为数组" }
        return FormDataWriteTableChanges(
            table = text,
            ops = opsNode.withIndex().map { (j, opNode) -> parseOp("$index.$j", opNode) },
        )
    }

    private fun parseOp(
        path: String,
        node: JsonElement,
    ): FormDataWriteRowChange {
        require(node is JsonObject) { "ops[$path] 须为对象" }
        val kind = (node[FIELD_OP] as? JsonPrimitive)?.takeIf { it.isString }?.content
        require(kind == OP_INSERT || kind == OP_UPDATE || kind == OP_DELETE) {
            "ops[$path].op 非法值：$kind（值域 insert/update/delete）"
        }
        return when (kind) {
            OP_INSERT -> parseInsertOp(path, node)
            OP_UPDATE -> parseUpdateOp(path, node)
            else -> FormDataWriteRowChange.Delete(rowId = requireRowId(path, node))
        }
    }

    private fun parseInsertOp(
        path: String,
        node: JsonObject,
    ): FormDataWriteRowChange.Insert {
        val refText = (node[FIELD_REF] as? JsonPrimitive)?.takeIf { it.isString }?.content
        return FormDataWriteRowChange.Insert(
            ref = refText?.takeIf { it.isNotBlank() },
            cells = requireCells(path, node, OP_INSERT),
        )
    }

    private fun parseUpdateOp(
        path: String,
        node: JsonObject,
    ): FormDataWriteRowChange.Update =
        FormDataWriteRowChange.Update(
            rowId = requireRowId(path, node),
            cells = requireCells(path, node, OP_UPDATE),
            expectedVersionNo = requireVersion(path, node),
        )

    private fun requireVersion(
        path: String,
        node: JsonObject,
    ): Long? {
        val v = node[FIELD_EXPECTED_VERSION] ?: return null
        if (v is JsonNull) return null // 显式 null = 无 CAS
        require(v is JsonPrimitive && v.longOrNull != null) { "ops[$path].expectedVersionNo 须为整数" }
        return v.longOrNull
    }

    private fun requireCells(
        path: String,
        node: JsonObject,
        opKind: String,
    ): JsonObject {
        val cellsNode = node[FIELD_CELLS]
        require(cellsNode is JsonObject) { "ops[$path].cells 缺失或非对象（$opKind 须携带 cells 对象）" }
        return cellsNode
    }

    private fun requireRowId(
        path: String,
        node: JsonObject,
    ): Long {
        val value = (node[FIELD_ROW_ID] as? JsonPrimitive)?.longOrNull
        require(value != null && value > 0) { "ops[$path].rowId 须为正整数" }
        return value
    }

    // ------------------------------------------------------------ ref 静态校验

    private fun validateRefs(changeset: FormDataWriteChangeset) {
        val defined = LinkedHashMap<String, Int>()
        changeset.tables.forEachIndexed { ti, table ->
            table.ops.forEachIndexed { oi, op ->
                if (op is FormDataWriteRowChange.Insert && op.ref != null) {
                    require(op.ref != FormDataWriteScriptContract.REF_ORDER) {
                        "ops[$ti.$oi].ref 占用保留键 order（\$ref:order 特指总表行，不可定义）"
                    }
                    require(defined.putIfAbsent(op.ref, oi) == null) {
                        "ops[$ti.$oi].ref 重复定义：${op.ref}"
                    }
                }
            }
        }
        changeset.tables.forEachIndexed { ti, table ->
            table.ops.forEachIndexed { oi, op ->
                val cells =
                    when (op) {
                        is FormDataWriteRowChange.Insert -> op.cells
                        is FormDataWriteRowChange.Update -> op.cells
                        is FormDataWriteRowChange.Delete -> JsonObject(emptyMap())
                    }
                cells.values.forEach { value ->
                    val refs = LinkedHashSet<String>()
                    walk(value, refs)
                    refs.forEach { ref ->
                        require(ref == FormDataWriteScriptContract.REF_ORDER || ref in defined) {
                            "ops[$ti.$oi] 悬挂占位 \$ref:$ref（同批 insert 未定义该 ref）"
                        }
                    }
                }
            }
        }
    }

    /** 递归扫描 JSON 值中的 `$ref:<key>` 占位（精确等于前缀+键的字符串值；嵌套对象/数组一并下钻） */
    fun scanRefs(json: String): List<String> {
        val found = LinkedHashSet<String>()
        walk(this.json.parseToJsonElement(json), found)
        return found.toList()
    }

    private fun walk(
        node: JsonElement,
        found: MutableSet<String>,
    ) {
        when {
            node is JsonPrimitive && node.isString -> {
                val text = node.content
                if (text.startsWith(FormDataWriteScriptContract.REF_PREFIX) &&
                    text.length > FormDataWriteScriptContract.REF_PREFIX.length
                ) {
                    found.add(text.removePrefix(FormDataWriteScriptContract.REF_PREFIX))
                }
            }

            node is JsonObject -> {
                node.values.forEach { walk(it, found) }
            }

            node is JsonArray -> {
                node.forEach { walk(it, found) }
            }

            else -> {
                Unit
            }
        }
    }

    private const val FIELD_TABLES = "tables"
    private const val FIELD_TABLE = "table"
    private const val FIELD_OPS = "ops"
    private const val FIELD_OP = "op"
    private const val FIELD_CELLS = "cells"
    private const val FIELD_REF = "ref"
    private const val FIELD_ROW_ID = "rowId"
    private const val FIELD_EXPECTED_VERSION = "expectedVersionNo"

    private const val OP_INSERT = "insert"
    private const val OP_UPDATE = "update"
    private const val OP_DELETE = "delete"
}
