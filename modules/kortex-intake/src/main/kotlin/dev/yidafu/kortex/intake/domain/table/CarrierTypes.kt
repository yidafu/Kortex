package dev.yidafu.kortex.intake.domain.table

import dev.yidafu.kortex.common.json.KJson
import kotlinx.serialization.Serializable

/*
 * 接入凭证 JSONB 载体（接入集成域核心设计 §2-1-3 声明式映射配置——零脚本；kotlinx @Serializable
 * 强类型承载，禁 String/Map 裸承载）：payload_mapping（推/开通道）+ pull_config（拉模式源参数）。
 * 结构生效语义：经管理端点保存即时生效（无草稿无版本——接入配置为运维面资产非发布快照，
 * CONFIG 审计留痕可回溯）。
 */

/** 提交集字段映射单项（from = 载荷 JSONPath 或 value = 固定值，二选一） */
@Serializable
data class FieldMappingCarrier(
    /** 表单字段路径（提交集写入位） */
    val path: String,
    /** 载荷取值 JSONPath（与 value 二选一） */
    val from: String? = null,
    /** 固定注入值（与 from 二选一） */
    val value: String? = null,
)

/** payload_mapping 载体（§2-1-3：formKey 必填 + fieldMap 可空数组 = 零映射直通；指纹字段开窗凭证必填） */
@Serializable
data class PayloadMappingCarrier(
    /** 建单目标表单键（提交时表单域校验存在性 + 已发布快照） */
    val formKey: String,
    /** 提交集字段映射（可空数组） */
    val fieldMap: List<FieldMappingCarrier> = emptyList(),
    /** 主表维度列初值（JSONPath 或固定值；R4 主表列集消费） */
    val woTypeCode: String? = null,
    val deptCode: String? = null,
    val title: String? = null,
    /** 源侧业务键 JSONPath（推模式幂等键缺省源 / 拉模式 externalId 缺省取连接器 id-path） */
    val businessKeyPath: String? = null,
    /** 事件级幂等键源 JSONPath（缺省回退 businessKeyPath——§2-4-3 键表） */
    val idemKeyPath: String? = null,
    /** 去重指纹字段声明（开窗凭证必填——§2-6-1；声明序即拼接序） */
    val fingerprintFields: List<String>? = null,
)

/** pull_config 载体（仅 POLL_PULL 凭证可携——签发校验；连接器配置面与原仓 RestSourceConnector 逐键同构） */
@Serializable
data class PullConfigCarrier(
    /** 源列表端点 */
    val endpoint: String,
    /** 调度表达式（per 源） */
    val cron: String,
    /** 记录列表 JSONPath */
    val listPath: String,
    /** 记录主键 JSONPath（记录级幂等键 externalId 源——缺主键即 error） */
    val idPath: String,
    /** 游标请求参数名 */
    val cursorParam: String,
    /** 页大小请求参数名 */
    val pageSizeParam: String,
    /** 请求方法（缺省 GET） */
    val method: String = "GET",
    /** 分页形态（page-cursor 游标 / watermark 水位；缺省 page-cursor） */
    val pagination: String = "PAGE_CURSOR",
    /** 页大小（声明优先，平台缺省 500） */
    val pageSize: Int? = null,
    /** 单轮页数上限（平台缺省 100） */
    val maxPagesPerRun: Int? = null,
    /** 下一页游标 JSONPath */
    val cursorPath: String? = null,
    /** 源侧静态鉴权头名 */
    val headerName: String? = null,
    /** 源侧静态鉴权头值（CryptoBox 密文，明文仅调用瞬间） */
    val headerValue: String? = null,
)

/** payload_mapping 列绑定边界（jsonb 序列化单源） */
object PayloadMappingCarrierCodec {
    fun encode(mapping: PayloadMappingCarrier): String = KJson.default.encodeToString(PayloadMappingCarrier.serializer(), mapping)

    fun decode(raw: String): PayloadMappingCarrier = KJson.default.decodeFromString(PayloadMappingCarrier.serializer(), raw)
}

/** pull_config 列绑定边界（jsonb 序列化单源） */
object PullConfigCarrierCodec {
    fun encode(config: PullConfigCarrier): String = KJson.default.encodeToString(PullConfigCarrier.serializer(), config)

    fun decode(raw: String): PullConfigCarrier = KJson.default.decodeFromString(PullConfigCarrier.serializer(), raw)
}
