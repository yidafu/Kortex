package dev.yidafu.kortex.flow.core.definition

import kotlinx.serialization.Serializable

/*
 * 发布快照 JSONB 载体（@Serializable 结构——kortex-common KJson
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

/** 流程级配置快照（FlowConfigSnapshot——不承载 slaKey 声明，仅可引用键值）*/
@Serializable
data class FlowConfigSnapshot(
    val revokeEnabled: Boolean = true,
    val transferredHandlerVisibility: String = "ALL",
)

/**
 * 发布产物（publish 返回值——版本号 + ir_hash + 发布这一刻的两条事实）。
 *
 * `firstPublish` 与 `hasInFlightInstances` 都在发布事务内观测：前者数版本行（版本号虽由本管线
 * 无洞递增、首号等价于「此前零版本行」，但那是分配规则的性质，不该让调用方拿号数反推事实）；
 * 后者根本不在定义面上——在途实例住在执行树里，作者面那句「新版本不影响在途实例」必须有真身
 * 支撑，取不到就不该报一个常量 false 冒充「没有在途」。
 */
data class PublishResult(
    val defKey: String,
    val version: Int,
    val irHash: String?,
    val warnings: List<String> = emptyList(),
    /** 发布前该定义版本行数为零 = 首次发布 */
    val firstPublish: Boolean,
    /** 发布这一刻该定义存在未落终值的实例 */
    val hasInFlightInstances: Boolean,
)
