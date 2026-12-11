package dev.yidafu.kortex.design.modeling.form.core.snapshot

import dev.yidafu.kortex.common.json.KJson
import dev.yidafu.kortex.design.modeling.form.domain.table.FormDefRow
import dev.yidafu.kortex.design.modeling.form.domain.table.FormFieldRow
import dev.yidafu.kortex.runtime.api.PublishConfigView
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

/*
 * 快照装配（表单域算法条目①-⑥评审对照锚）：
 * ① assemble 行重组树（含 R6 增补成员 bindings + tableVersions——二元锁定载体面；
 *   R13 增补成员 blocks——块目录随快照冻结，C7 P6.3）
 * ② deprecatedKeys = 上版字段键集 − 本版字段键集（字段键集口径，U3 修正）
 * ③ serialize SnapshotPayload { json, dictKeys, deprecatedKeys }——KJson 单例编码
 * ④ flatten 树→扁平行（FieldNode 承载）
 * ⑥ 二元锁定：快照冻结 (formKey, version) + Σ(tableName → structureVersion)
 * ⑦ 读侧缓存 Caffeine 随 C 批补（A2 直读——设计态低频面，缓存为优化非行为）
 */

/** 快照字段节点（树形态；子表列挂 children，两层上限由发布校验 #7 保证） */
@Serializable
data class SnapshotField(
    val fieldKey: String,
    val label: String,
    val dataType: String,
    val widget: String,
    val required: Boolean = false,
    val readonly: Boolean = false,
    val hidden: Boolean = false,
    val parentFieldKey: String? = null,
    val dictKey: String? = null,
    val dictLeafOnly: Boolean = true,
    val semanticRole: String? = null,
    val sensitivityLevel: String = "NONE",
    val sortNo: Int = 0,
    val groupName: String? = null,
    /** 块内跨列数（1..块 columns；缺省 1 = 单列占位） */
    val span: Int = 1,
    val extJson: JsonElement? = null,
    val children: List<SnapshotField> = emptyList(),
)

/** 字段↔列绑定清单成员（R6 快照成员） */
@Serializable
data class BindingEntry(
    val fieldKey: String,
    val tableName: String,
    val columnName: String,
)

/** 内容块目录成员（R13-c 块随 form_version 快照，不独立成版本轴；C7 P6.3） */
@Serializable
data class SnapshotBlock(
    val blockKey: String,
    val title: String,
    val sortNo: Int = 0,
    /** 块栏栅格列数（1/2/3；缺省 1 = 单列直排） */
    val columns: Int = 1,
)

/** 表组快照成员（表组定义拷贝随 form_version 不可变；structureVersion = 发布时注册中心现状）*/
@Serializable
data class SnapshotTableGroupEntry(
    val tableName: String,
    val role: String,
    val parentTableName: String? = null,
    val joinColumn: String? = null,
    val displayName: String? = null,
    val sortNo: Int = 0,
    val structureVersion: Int? = null,
)

/** 发布快照本体（json 载体） */
@Serializable
data class FormSnapshot(
    val formKey: String,
    val version: Int,
    /** 交换格式版本（M03 快照骨架成员；v1 = R6 增补成员同体携带）*/
    val schemaVersion: Int = 1,
    val woTypeCode: String? = null,
    val bizPrefix: String? = null,
    val fields: List<SnapshotField> = emptyList(),
    val layout: JsonElement? = null,
    /** 块目录（R13：layout blocks 段投影，块随快照冻结——流程侧块绑定词表的解析权威） */
    val blocks: List<SnapshotBlock> = emptyList(),
    /** 表组定义拷贝（R15：结构+版本集随快照冻结——空表组 = 独立表单，encodeDefaults=false 零线格式扰动）*/
    val tableGroup: List<SnapshotTableGroupEntry> = emptyList(),
    /** 叶子列绑定（运行态唯一消费面） */
    val bindings: List<BindingEntry> = emptyList(),
    /** 设计器整表声明行（主表 / 容器；不参与运行态列绑定，随快照冻结以支撑草稿脏稿判定与交换回读） */
    val declarations: List<BindingEntry> = emptyList(),
    val tableVersions: Map<String, Int> = emptyMap(),
)

/** kx_form_version.snapshot 列载体（冗余清单免解析全量快照）*/
@Serializable
data class SnapshotPayload(
    val json: JsonObject,
    val dictKeys: List<String> = emptyList(),
    val deprecatedKeys: List<String> = emptyList(),
    /** Absent in legacy versions. An explicit empty object is a validated configuration without declarations. */
    val publishConfig: PublishConfigView? = null,
)

object SnapshotAssembler {
    private val payloadSerializer = SnapshotPayload.serializer()

    /** ① 行重组树 + R6 二元成员装配（bizPrefix 由发布编排经 WoTypeQueryPort 解析一次传入；blocks 同源发布 ctx 预载；tableGroup R15 表组拷贝）*/
    @Suppress("LongParameterList") // 装配输入 = 算法签名（收参数对象只加解包噪音——表建模批同款口径）
    fun assemble(
        def: FormDefRow,
        rows: List<FormFieldRow>,
        layout: JsonElement?,
        nextVersion: Int,
        bizPrefix: String?,
        bindings: List<BindingEntry>,
        tableVersions: Map<String, Int>,
        blocks: List<SnapshotBlock>,
        tableGroup: List<SnapshotTableGroupEntry> = emptyList(),
        declarations: List<BindingEntry> = emptyList(),
        fieldSpans: Map<String, Int> = emptyMap(),
    ): FormSnapshot =
        FormSnapshot(
            formKey = def.formKey,
            version = nextVersion,
            woTypeCode = def.woTypeCode,
            bizPrefix = bizPrefix,
            fields = FieldNode.build(rows, fieldSpans),
            layout = layout,
            blocks = blocks,
            tableGroup = tableGroup,
            bindings = bindings,
            declarations = declarations,
            tableVersions = tableVersions,
        )

    /** dictRefs 投影：非废弃 ∧ 有 dictKey 的 distinct（形态悬空不阻断导出——发布校验 #6 随 C1） */
    fun dictKeysOf(rows: List<FormFieldRow>): List<String> = rows.mapNotNull { it.dictKey }.distinct()

    /** ② 废弃键 = 上版键集 − 本版键集 */
    fun deprecatedKeysOf(
        previousKeys: Set<String>?,
        currentRows: List<FormFieldRow>,
    ): List<String> {
        val prev = previousKeys ?: return emptyList()
        val current = currentRows.map { it.fieldKey }.toSet()
        return (prev - current).sorted()
    }

    /** ③ 序列化（snapshot 列写入形态） */
    fun serialize(
        snapshot: FormSnapshot,
        dictKeys: List<String>,
        deprecatedKeys: List<String>,
        publishConfig: PublishConfigView? = null,
    ): JsonElement {
        val json = KJson.default.encodeToJsonElement(FormSnapshot.serializer(), snapshot)
        val payload = SnapshotPayload(json as JsonObject, dictKeys, deprecatedKeys, publishConfig)
        return KJson.default.encodeToJsonElement(payloadSerializer, payload)
    }

    /** 解析（读侧；解析失败由调用方 runCatching 降级） */
    fun parse(snapshotColumn: JsonElement): SnapshotPayload = KJson.default.decodeFromJsonElement(payloadSerializer, snapshotColumn)

    /** 快照字段集扁平化（#2 不可变校验 / 指纹比对 / deprecatedKeys 供源） */
    fun fieldsOf(payload: SnapshotPayload): List<SnapshotField> =
        KJson.default
            .decodeFromJsonElement(FormSnapshot.serializer(), payload.json)
            .let { FieldNode.flatten(it.fields) }
}
