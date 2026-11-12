package dev.yidafu.kortex.runtime.api

import kotlinx.serialization.json.JsonObject

/*
 * 提交包与规范化提交数据集（K2 运行态契约；语义承原仓 binding.api BindingSubmitModels，
 * 换轨：Jackson ObjectNode → kotlinx JsonObject、variableWrites 随去流程化裁、孙表嵌套随
 * 发布校验 #7 两层上限裁——表单域核心设计 §4.3-21/§4.8 取材覆盖矩阵）。
 *
 * SubmitPackage = 前端提交线格式（对齐 form-runtime SubmitPayload main/subtables/clearedKeys
 * + rowOperations 显式行操作声明）；NormalizedSubmitSet = 按发布快照绑定解析后的产出物
 * （表/列/行操作清单），默认级联 writeCascade 单事务消费。
 */

/** 提交字段数据（form-runtime SubmitPayload.main/subtables/clearedKeys 同名同形） */
data class SubmitFields(
    /** 主表字段值（字段路径 → 值） */
    val main: JsonObject = JsonObject(emptyMap()),
    /** 子表行载荷（两层上限，发布校验 #7） */
    val subtables: List<SubtablePayload> = emptyList(),
    /** 清值显式清单（主表字段键 / 子表 `子表键.列键` 路径——空值语义 = 键缺席 + clearedKeys 声明，写 NULL） */
    val clearedKeys: List<String> = emptyList(),
)

/** 子表行载荷 */
data class SubtablePayload(
    val key: String,
    val rows: List<JsonObject> = emptyList(),
)

/** 行操作类型（线格式 add/delete/edit/import/primarySwitch） */
enum class RowOpType { ADD, DELETE, EDIT, IMPORT, PRIMARY_SWITCH }

/** 行操作请求（子表键 × 操作类型 × 行集） */
data class RowOperationRequest(
    val subtableKey: String,
    val op: RowOpType,
    val rowIds: List<Long> = emptyList(),
)

/** 提交包（前端线格式；FormDataSubmitRequest.payload 的服务端解析形态） */
data class SubmitPackage(
    val fields: SubmitFields = SubmitFields(),
    val rowOperations: List<RowOperationRequest> = emptyList(),
) {
    /** 空载荷判定（字段三段 + 行操作全空 = 纯意见包） */
    val isEmptyPayload: Boolean
        get() = fields.main.isEmpty() && fields.subtables.isEmpty() && fields.clearedKeys.isEmpty() && rowOperations.isEmpty()
}

/**
 * 规范化提交数据集（提交校验管线产出；默认级联消费——表/列/行操作已按快照绑定解析）。
 */
data class NormalizedSubmitSet(
    /** 主表列写（rowRef = null 即主表行） */
    val mainWrites: List<ColumnWrite> = emptyList(),
    /** 子表写集（两层） */
    val subWrites: List<SubtableWriteSet> = emptyList(),
    /** 非严格模式被丢弃的越界/只读字段路径（严格模式 42292 拒绝不走此载体） */
    val droppedFields: List<String> = emptyList(),
)

data class ColumnWrite(
    val table: String,
    val column: String,
    val value: kotlinx.serialization.json.JsonElement,
)

/** 子表写集（行 upsert + 行删除；表 = 子表字段绑定表） */
data class SubtableWriteSet(
    val table: String,
    /** 行 upsert（rowId = null 即新增行） */
    val upserts: List<RowUpsert> = emptyList(),
    /** 行删除（行 id 集） */
    val deletes: List<Long> = emptyList(),
)

data class RowUpsert(
    /** null = 新增行；非 null = 已存在行更新 */
    val rowId: Long?,
    /** 列写（列名 → 值，已按绑定解析） */
    val cells: JsonObject,
)
