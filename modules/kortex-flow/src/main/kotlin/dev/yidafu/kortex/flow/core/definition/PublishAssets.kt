package dev.yidafu.kortex.flow.core.definition

import kotlinx.serialization.Serializable

/*
 * 发布快照 JSONB 载体（流程引擎核心设计 §2.6「JSONB 载体 @Serializable 结构」——kortex-common KJson
 * 单例共用；禁 String/Map 裸承载）。kx_process_publish_snapshot.snapshot_json 形态：
 * 三元锁定 = 每绑定节点 {formKey, formVersion, schemaVersions} + FlowConfigSnapshot（R6 三元 +
 * 节点绑定解析产物）。
 */

/** 发布快照本体（snapshot_json 载体——INSERT-only 随版本冻结） */
@Serializable
data class PublishSnapshot(
    /** node_key → 绑定三元（仅携 formBinding 节点） */
    val nodes: Map<String, NodeSnapshot> = emptyMap(),
    val flowConfig: FlowConfigSnapshot = FlowConfigSnapshot(),
)

/** 节点绑定三元（R6：表单版本 + 表结构版本集——运行时读面与迁移预检消费源） */
@Serializable
data class NodeSnapshot(
    val formKey: String,
    val formVersion: Int,
    /** 引用表 → 表结构版本号（R6 三元成员） */
    val schemaVersions: Map<String, Int> = emptyMap(),
)

/** 流程级配置快照（§2.6 FlowConfigSnapshot——不承载 slaKey 声明，仅可引用键值 §7-13） */
@Serializable
data class FlowConfigSnapshot(
    val revokeEnabled: Boolean = true,
    val transferredHandlerVisibility: String = "ALL",
)

/** 发布产物（publish 返回值——版本号 + ir_hash + V6 报告位一期空） */
data class PublishResult(
    val defKey: String,
    val version: Int,
    val irHash: String?,
    val warnings: List<String> = emptyList(),
)
