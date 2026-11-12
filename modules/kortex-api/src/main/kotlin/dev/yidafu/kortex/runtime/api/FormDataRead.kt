package dev.yidafu.kortex.runtime.api

import kotlinx.serialization.json.JsonObject

/*
 * 读接管契约（表单域核心设计 §4.5；语义承原仓 workorder.api FormDataRead.kt——SPI typeKey
 * `form-data-read`，与写接管不互斥）。详情读声明 dataReadKey 即走接管：handler 经只读 Port 读、
 * 返回根恒 JSON 对象的 DataNode 透明透传、异常透出不回落；docVersion 版本快照读不走接管。
 */

/** 读接管调用上下文（详情读时点；只读快照语义） */
data class FormDataReadContext(
    val businessKey: String,
    val orderRow: OrderRowSnapshot,
    val actor: ActorInfo,
    val documentSource: DocumentSource,
    /** 只读数据通道（readTree / queryRows；写原语不可达——实现侧只暴露读面） */
    val data: BusinessDataReadPort,
)

/** 只读数据通道（BusinessDataWritePort 的读子面——读接管 handler 唯一数据通道） */
interface BusinessDataReadPort {
    fun readTree(businessKey: String): JsonObject

    fun queryRows(
        table: String,
        conditions: List<PortRowCondition> = emptyList(),
        sorts: List<PortRowSort> = emptyList(),
        limit: Int = BusinessDataWritePort.DEFAULT_QUERY_LIMIT,
    ): List<PortRow>
}

/** Tier-1 SPI `form-data-read`：声明 dataReadKey 的表单详情读整体让位默认 readTree BFS 组装 */
interface FormDataReadHandler {
    /** 读接管键（与写接管键同命名规约） */
    val readKey: String

    /** 返回根恒 JSON 对象的数据树；异常原样透出（不回落默认读） */
    fun read(ctx: FormDataReadContext): JsonObject

    companion object {
        /** 注册键归一（与 [FormDataWriteHandler.spiKeyOf] 同规约——三处共用） */
        fun spiKeyOf(declaredKey: String): String = FormDataWriteHandler.spiKeyOf(declaredKey)
    }
}
