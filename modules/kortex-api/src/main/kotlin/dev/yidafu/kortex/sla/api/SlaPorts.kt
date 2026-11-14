package dev.yidafu.kortex.sla.api

/*
 * SLA 域手写跨域契约包（kortex-api——表单域 FormDataWriteHandler 先例：跨域端口接口落 api，
 * 实现一律消费域/装配层注入，域间零编译依赖）。时间载体 = ISO-8601 字符串（与 runtime.api
 * SlaDocumentClockPort 同口径——OffsetDateTime.toString 形，消费侧 parse 还原）。
 */

/**
 * 单据维度读端口（表单运行态实现——§7-15 裁定②：页内批装 live 现值语义保真，对齐原仓 D40
 * listByBusinessKeys 批查形）。权威列均在 kx_work_order 主表（R4），SLA 域禁直读。
 * 缺位（kortex-sla 独立运行期）= ③B DURATION 分支降级跳过（预滤上界仍在，权威判定随接线批生效）。
 */
interface SlaDocumentReadPort {
    /** 批量单据维度值（按 businessKey；查无 = 不入 map——调用方缺值降级跳过该行） */
    fun byBusinessKeys(businessKeys: Collection<String>): Map<String, DocumentDimensions>
}

/** 单据维度值投影（startedAt = DURATION 起算锚〔主表 started_at〕；startedBy/handler = 升级目标相对人锚随 S4；title = 催办载荷随 S3） */
data class DocumentDimensions(
    val startedAt: String? = null,
    val startedBy: String? = null,
    val handlerActor: String? = null,
    val title: String? = null,
)

/**
 * SLA 策略资产存在性端口（发布期存在性闸——表单域发布校验 #15 消费端，kortex-sla 生产端；
 * 域间零编译依赖，承本文件同款手写契约口径）。声明源 = kx_form_def.publish_config 的
 * slaKey / escalationKey（PublishConfigView C4 并入面）；资产权威 = kx_sla_policy /
 * kx_escalation_policy 注册表。存在性闸非可用性闸——停用行在注册表即在场（停用缺位退化由
 * 运行期 resolveEnabled 承接）。消费侧端口 bean 缺位 = 声明键 fail-closed（发布面不静默放行）。
 */
interface SlaPolicyExistencePort {
    /** 声明键集内不在策略注册表的键（全部在场 = 空集；只读短事务自持，可并入调用方事务） */
    fun missingSlaKeys(keys: Collection<String>): Set<String>

    /** 声明键集内不在升级链注册表的键（全部在场 = 空集；只读短事务自持，可并入调用方事务） */
    fun missingEscalationKeys(keys: Collection<String>): Set<String>
}
