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
