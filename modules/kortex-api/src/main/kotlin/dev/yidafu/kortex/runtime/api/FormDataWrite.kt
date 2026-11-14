package dev.yidafu.kortex.runtime.api

import kotlinx.serialization.json.JsonObject

/*
 * 写接管载体 A 契约（表单域核心设计 §4.3-20/21/22；语义承原仓 workorder.api FormDataWrite.kt，
 * 换轨：Jackson ObjectNode → kotlinx JsonObject、nodeKey/defKey/processVersion 收敛 documentSource、
 * trigger 两值 = 创建/更新——去流程化）。
 */

/** Port 行查询算子（值域与数据行查询一致——同一执行底座） */
enum class PortRowOp { EQ, NE, CONTAINS, GT, GE, LT, LE, BETWEEN, IN, HAS_ANY }

/** Port 行查询条件（column = 成员表绑定列白名单；BETWEEN 恰两值、IN 1..100、其余恰一值） */
data class PortRowCondition(
    val column: String,
    val op: PortRowOp,
    val values: List<String>,
)

/** Port 行排序（column 同白名单；缺省 id 序） */
data class PortRowSort(
    val column: String,
    val descending: Boolean = false,
)

/** Port 行读出（cells 键 = 绑定列白名单；versionNo 为表声明乐观锁列时携带——CAS 前读用） */
data class PortRow(
    val rowId: Long,
    val cells: JsonObject,
    val versionNo: Long? = null,
)

/**
 * 工单总表行投影（单据维度权威快照——FormDataWriteContext.orderRow 载体；创建时点 = 平台壳
 * 骨架行写毕后的现态，更新时点 = 库内现态）。列集 = §4.9.1 主表列集（去流程列）。
 */
data class OrderRowSnapshot(
    val id: Long,
    val businessKey: String,
    val formKey: String,
    val formVersion: Int,
    val woTypeCode: String,
    val woTypeSubCode: String?,
    val deptCode: String,
    val deptName: String,
    val status: String,
    val title: String?,
    val startedBy: String,
    val startedByName: String?,
    val priority: String?,
    val docVersion: Int,
    val versionNo: Long,
    val longitude: Double? = null,
    val latitude: Double? = null,
    val coordSystem: String? = null,
    /** 当前处理人（R11 办理面——工单工作台读面 §2-4 order 段既定字段，切片 D 补列） */
    val handlerActor: String? = null,
    /** 当前工单池（落池未指派态可见） */
    val poolKey: String? = null,
)

/** 单据来源描述（原 nodeKey/defKey/processVersion 收敛语义：表单锚 + 类型归属 + 发号前缀） */
data class DocumentSource(
    val formKey: String,
    val woTypeCode: String?,
    val bizPrefix: String?,
)

/**
 * 业务数据写 Port（载体 A 执行面）：FormDataWriteHandler 唯一业务数据读写通道。
 *
 * 读写域 = 本表组成员表白名单（总表根 ORDER 不可达——平台壳对代码不可达）；**单据行界 B1**
 * （行原语只能触及本单自己的行——SQL 侧 WHERE 强制 business_key 谓词，他单行 = 40490 行不存在）；
 * 列白名单 = 本表单绑定列集；平台管控列（id / business_key / 声明乐观锁列）写硬拒绝；
 * updateRow 支持声明列 expectedVersionNo 乐观锁 CAS（失配 40902）；deleteRow = 声明逻辑删列时
 * 逻辑删、否则物理删；全部写（含 cascadeDefault）产列级前后值 diff → kx_form_data_change
 * （与提交集写同管道同口径——审计底线）。
 *
 * 实现纪律：底层 = DynamicTableGateway 原语（SQL 唯一收口）；事务随调用方编排事务（MANDATORY），
 * Port 不自开事务、异常原样透出随编排事务整体回滚。
 */
interface BusinessDataWritePort {
    /** 单据树读（边驱动 BFS 组装，与详情默认读同构；businessKey 无业务表行 → 40490） */
    fun readTree(businessKey: String): JsonObject

    /** 成员表行查询（conditions 全 AND、sorts 白名单列；缺省上限内返回，行按 id 序兜底） */
    fun queryRows(
        table: String,
        conditions: List<PortRowCondition> = emptyList(),
        sorts: List<PortRowSort> = emptyList(),
        limit: Int = DEFAULT_QUERY_LIMIT,
    ): List<PortRow>

    /** 插行 → 生成行 id（主表自动挂 business_key 绑定列；越域表/管控列拒） */
    fun insertRow(
        table: String,
        cells: JsonObject,
    ): Long

    /** 更新行（expectedVersionNo 非空且表声明乐观锁列时 CAS 校验，失配 40902；行缺失/越界 40490） */
    fun updateRow(
        table: String,
        rowId: Long,
        cells: JsonObject,
        expectedVersionNo: Long? = null,
    )

    /** 删行（表声明逻辑删列 = 逻辑删，否则物理删；行缺失/越界 40490） */
    fun deleteRow(
        table: String,
        rowId: Long,
    )

    /** 委托回默认提交集级联（混合委托：writeSet 形态与未声明接管的默认级联完全一致） */
    fun cascadeDefault(writeSet: NormalizedSubmitSet)

    companion object {
        /** queryRows 缺省上限（单次调用行数） */
        const val DEFAULT_QUERY_LIMIT = 200

        /** queryRows 硬上限 */
        const val MAX_QUERY_LIMIT = 1000
    }
}

/** 写接管触发时点（两时点：创建 / 更新） */
enum class FormDataWriteTrigger { CREATE, UPDATE }

/**
 * FormDataWriteHandler 调用上下文：trigger + businessKey + 总表行投影 + 操作人 + 单据来源 +
 * 提交集规范化数据投影（未消费的默认级联入参原样携带）+ 写 Port。全部字段随编排事务只读快照语义。
 */
data class FormDataWriteContext(
    val trigger: FormDataWriteTrigger,
    val businessKey: String,
    val orderRow: OrderRowSnapshot,
    val actor: ActorInfo,
    val documentSource: DocumentSource,
    /** 提交集规范化数据投影（声明接管下未消费的默认级联入参原样携带；空集 = 无数据） */
    val formData: NormalizedSubmitSet,
    /** 业务数据读写 Port（读写域 = 本表组成员表白名单） */
    val data: BusinessDataWritePort,
)

/** 操作人快照（契约侧载体——与 common.actor.ActorSnapshot 同构；api 零项目依赖裁定） */
data class ActorInfo(
    val username: String,
    val displayName: String? = null,
)

/**
 * Tier-1 SPI `form-data-write`（载体 A）：表单经发布配置 dataWriteKey 声明写接管键（随发布锁定），
 * 运行时在创建/更新两时点于编排事务内调用——声明即整体让位默认提交集级联，handler 经
 * [FormDataWriteContext.data] 自主读写业务数据、可经 cascadeDefault 混合委托回默认级联；
 * handler 异常原样透出随编排事务整体回滚（创建 = 单据骨架/编号一并回滚，更新 = 单据不变）。
 *
 * 实现纪律：只经 BusinessDataWritePort 读写业务数据（禁直连业务动态表、禁写平台壳——发号/
 * 总表骨架/幂等/审计壳/发件箱事件对代码不可达，§4.6）。
 */
interface FormDataWriteHandler {
    /** 写接管键（内置 = `域.业务` 命名；插件同） */
    val writeKey: String

    /** 同事务写入；业务语义错误原样抛出（错误码随业务域契约，平台不重编不包装） */
    fun write(ctx: FormDataWriteContext)

    companion object {
        /**
         * SPI 注册键归一（SpiRegistry.KEY_PATTERN 限小写字母/数字/连字符）：声明键 `demo.order-write`
         * → 注册键 `demo-order-write`。**注册、发布期校验、运行期解析三处必须共用本函数**。
         */
        fun spiKeyOf(declaredKey: String): String =
            declaredKey
                .trim()
                .lowercase()
                .replace('.', '-')
                .replace('_', '-')
    }
}
