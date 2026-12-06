package dev.yidafu.kortex.runtime.formdata.core.takeover

import dev.yidafu.kortex.common.api.ErrorCodes
import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.common.spi.SpiRegistry
import dev.yidafu.kortex.common.spi.SpiTypeKeys
import dev.yidafu.kortex.runtime.api.ActorInfo
import dev.yidafu.kortex.runtime.api.DocumentSource
import dev.yidafu.kortex.runtime.api.FormDataWriteChangesetCodec
import dev.yidafu.kortex.runtime.api.FormDataWriteContext
import dev.yidafu.kortex.runtime.api.FormDataWriteHandler
import dev.yidafu.kortex.runtime.api.FormDataWriteRowChange
import dev.yidafu.kortex.runtime.api.FormDataWriteScriptContract
import dev.yidafu.kortex.runtime.api.FormDataWriteTrigger
import dev.yidafu.kortex.runtime.api.NormalizedSubmitSet
import dev.yidafu.kortex.runtime.api.OrderRowSnapshot
import dev.yidafu.kortex.runtime.api.PublishConfigView
import dev.yidafu.kortex.runtime.formdata.core.RuntimeErrorCodes
import dev.yidafu.kortex.runtime.formdata.infra.gateway.GatewayBusinessDataWritePort
import dev.yidafu.kortex.script.BoundScriptEvaluator
import dev.yidafu.kortex.script.ScriptEvaluationException
import dev.yidafu.kortex.script.ScriptRejectException
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.stereotype.Component

/*
 * 写接管分派单点（§4.3-20 Strategy + Dispatcher）：载体三路互斥判定（script/key/默认）+
 * 双声明互斥纵深闸 + 接管键归一（spiKeyOf 三处共用）。载体 A = SPI lookup（未备案 40956）；
 * 载体 B = QuickJS 求值（脚本返回 JSON 文本——quickjs-kt 对象返回值不跨 JNI，JSON.stringify
 * 平台钉先例）→ ChangesetCodec（非法 40957）→ 逐 op 经 Port 落库（$ref 同批解析）；未声明 =
 * 默认级联（Null Object §4.3-27）。三路写均经 Port——列级 diff 审计壳在 Port 内同管道收口。
 */

@Component
class WriteTakeoverDispatcher(
    private val scriptEvaluator: BoundScriptEvaluator,
    private val spi: SpiRegistry,
    @Autowired(required = false) private val writeHandlers: List<FormDataWriteHandler> = emptyList(),
) {
    init {
        writeHandlers.forEach { handler ->
            spi.register(SpiTypeKeys.FORM_DATA_WRITE, FormDataWriteHandler.spiKeyOf(handler.writeKey), handler)
        }
    }

    /** 写调用（三路互斥；写后树由编排层经 port.readTree 读回——版本快照/汇总投影源） */
    fun dispatch(invocation: WriteInvocation) {
        val config = invocation.publishConfig
        val script = config.dataWriteScript
        val key = config.dataWriteKey
        if (key != null && script != null) {
            throw KortexException(ErrorCodes.VALIDATION_FAILED, "写接管双声明互斥（dataWriteKey 与 dataWriteScript 不得同时声明）")
        }
        when {
            script != null -> scriptPath(invocation, script)
            key != null -> handlerPath(invocation, key)
            else -> invocation.portImpl.cascade(invocation.normalized)
        }
    }

    // ------------------------------------------------------------ 载体 A：SPI handler

    private fun handlerPath(
        invocation: WriteInvocation,
        declaredKey: String,
    ) {
        val registration =
            spi.lookup<FormDataWriteHandler>(SpiTypeKeys.FORM_DATA_WRITE, FormDataWriteHandler.spiKeyOf(declaredKey))
                ?: throw KortexException(RuntimeErrorCodes.WRITE_KEY_UNKNOWN, "写接管键未备案：$declaredKey")
        registration.implementation.write(invocation.toContext())
    }

    // ------------------------------------------------------------ 载体 B：QuickJS 变更集

    @Suppress("SwallowedException") // 三段 catch 均已还原语义进 40958/40957 错误面（messageKey/detail/文案）——cause 叠加冗余
    private fun scriptPath(
        invocation: WriteInvocation,
        script: String,
    ) {
        val raw =
            try {
                scriptEvaluator.evaluate(
                    script,
                    entryFunction = FormDataWriteScriptContract.ENTRY_FUNCTION,
                    variables = ScriptContextProjector.project(invocation),
                )
            } catch (ex: ScriptRejectException) {
                // 结构化拒绝已还原为 messageKey/detail 双字段——cause 不再叠加（信封面单义）
                throw KortexException(RuntimeErrorCodes.WRITE_SCRIPT_FAILED, "写接管脚本拒绝：${ex.messageKey}（${ex.detail}）")
            } catch (ex: ScriptEvaluationException) {
                throw KortexException(RuntimeErrorCodes.WRITE_SCRIPT_FAILED, "写接管脚本失败：${ex.message}")
            }
        if (raw == null) return // 无返回 = 无操作放行（与空 tables 同口径）
        if (raw !is String) {
            throw KortexException(RuntimeErrorCodes.WRITE_CHANGESET_INVALID, "buildWriteData 返回值须为 JSON 文本（JSON.stringify）")
        }
        val changeset =
            try {
                FormDataWriteChangesetCodec.parse(raw)
            } catch (ex: IllegalArgumentException) {
                // 校验文案即错误面（codec 契约）——cause 冗余不再叠加
                throw KortexException(RuntimeErrorCodes.WRITE_CHANGESET_INVALID, ex.message ?: "变更集非法")
            }
        if (changeset == null) return // 空 tables = 无操作放行（与载体 A 空集口径一致）
        val refs = mutableMapOf<String, Long>()
        changeset.tables.forEach { tableChanges ->
            tableChanges.ops.forEach { op -> applyOp(invocation.portImpl, invocation.orderRow.id, tableChanges.table, op, refs) }
        }
    }

    private fun applyOp(
        port: GatewayBusinessDataWritePort.PortImpl,
        orderRowId: Long,
        table: String,
        op: FormDataWriteRowChange,
        refs: MutableMap<String, Long>,
    ) {
        when (op) {
            is FormDataWriteRowChange.Insert -> {
                val id = port.insertRow(table, resolveRefCells(op.cells, refs, orderRowId))
                val refKey = op.ref
                if (refKey != null) refs[refKey] = id
            }

            is FormDataWriteRowChange.Update -> {
                port.updateRow(
                    table,
                    op.rowId,
                    resolveRefCells(op.cells, refs, orderRowId),
                    op.expectedVersionNo,
                )
            }

            is FormDataWriteRowChange.Delete -> {
                port.deleteRow(table, op.rowId)
            }
        }
    }

    /** `$ref:<key>` 占位解析（$ref:order 特指总表行 id——§4.3-24） */
    private fun resolveRefCells(
        cells: JsonObject,
        refs: Map<String, Long>,
        orderRowId: Long,
    ): JsonObject =
        JsonObject(
            cells.mapValues { (_, value) ->
                if (value is JsonPrimitive && value.isString && value.content.startsWith(FormDataWriteScriptContract.REF_PREFIX)) {
                    val key = value.content.removePrefix(FormDataWriteScriptContract.REF_PREFIX)
                    val resolved = if (key == FormDataWriteScriptContract.REF_ORDER) orderRowId else refs[key]
                    resolved ?: throw KortexException(RuntimeErrorCodes.WRITE_CHANGESET_INVALID, "悬挂占位 \$ref:$key（同批 insert 未定义该 ref）")
                    JsonPrimitive(resolved)
                } else {
                    value
                }
            },
        )
}

/** 写调用装配（编排层组装；portImpl = 编排事务内 Port 实例；orderRowId = $ref:order 解析锚） */
data class WriteInvocation(
    val trigger: FormDataWriteTrigger,
    val businessKey: String,
    val orderRow: OrderRowSnapshot,
    val actor: ActorInfo,
    val documentSource: DocumentSource,
    val normalized: NormalizedSubmitSet,
    val publishConfig: PublishConfigView,
    val portImpl: GatewayBusinessDataWritePort.PortImpl,
) {
    fun toContext(): FormDataWriteContext =
        FormDataWriteContext(
            trigger = trigger,
            businessKey = businessKey,
            orderRow = orderRow,
            actor = actor,
            documentSource = documentSource,
            formData = normalized,
            data = portImpl,
        )
}

/** ctx → 脚本变量投影适配器（§4.3-21 Adapter——ctx 键常量单源，新增 ctx 字段改一处） */
object ScriptContextProjector {
    fun project(invocation: WriteInvocation): Map<String, Any?> =
        project(
            businessKey = invocation.businessKey,
            orderRow = invocation.orderRow,
            actor = invocation.actor.username,
            normalized = invocation.normalized,
        )

    fun project(
        businessKey: String,
        orderRow: OrderRowSnapshot,
        actor: String,
        normalized: NormalizedSubmitSet,
    ): Map<String, Any?> =
        mapOf(
            FormDataWriteScriptContract.CTX_FORM to normalized.toJsonText(),
            FormDataWriteScriptContract.CTX_ORDER_ROW to orderRow.toJsonText(),
            FormDataWriteScriptContract.CTX_BUSINESS_KEY to businessKey,
            FormDataWriteScriptContract.CTX_ACTOR to actor,
        )
}

/** NormalizedSubmitSet JSON 文本投影（quickjs-kt 集合 JSON 文本交接——平台钉先例） */
fun NormalizedSubmitSet.toJsonText(): String =
    kotlinx.serialization.json.Json
        .encodeToString(NormalizedSubmitSetJson.serializer(), toJson())

private fun NormalizedSubmitSet.toJson(): NormalizedSubmitSetJson =
    NormalizedSubmitSetJson(
        mainWrites = mainWrites.map { ColumnWriteJson(it.table, it.column, it.value) },
        subWrites = subWrites.map { s -> SubtableWriteSetJson(s.table, s.upserts.map { u -> RowUpsertJson(u.rowId, u.cells) }, s.deletes) },
        droppedFields = droppedFields,
    )

@kotlinx.serialization.Serializable
private data class ColumnWriteJson(
    val table: String,
    val column: String,
    val value: kotlinx.serialization.json.JsonElement,
)

@kotlinx.serialization.Serializable
private data class RowUpsertJson(
    val rowId: Long? = null,
    val cells: JsonObject,
)

@kotlinx.serialization.Serializable
private data class SubtableWriteSetJson(
    val table: String,
    val upserts: List<RowUpsertJson> = emptyList(),
    val deletes: List<Long> = emptyList(),
)

@kotlinx.serialization.Serializable
private data class NormalizedSubmitSetJson(
    val mainWrites: List<ColumnWriteJson> = emptyList(),
    val subWrites: List<SubtableWriteSetJson> = emptyList(),
    val droppedFields: List<String> = emptyList(),
)

/** OrderRowSnapshot JSON 文本投影 */
fun OrderRowSnapshot.toJsonText(): String =
    kotlinx.serialization.json.Json
        .encodeToString(OrderRowJson.serializer(), toOrderRowJson())

private fun OrderRowSnapshot.toOrderRowJson(): OrderRowJson =
    OrderRowJson(
        id = id,
        businessKey = businessKey,
        formKey = formKey,
        woTypeCode = woTypeCode,
        deptCode = deptCode,
        deptName = deptName,
        status = status,
        title = title,
        startedBy = startedBy,
        priority = priority,
        docVersion = docVersion,
        longitude = longitude,
        latitude = latitude,
        coordSystem = coordSystem,
    )

@kotlinx.serialization.Serializable
private data class OrderRowJson(
    val id: Long,
    val businessKey: String,
    val formKey: String,
    val woTypeCode: String,
    val deptCode: String,
    val deptName: String,
    val status: String,
    val title: String?,
    val startedBy: String,
    val priority: String?,
    val docVersion: Int,
    val longitude: Double? = null,
    val latitude: Double? = null,
    val coordSystem: String? = null,
)
