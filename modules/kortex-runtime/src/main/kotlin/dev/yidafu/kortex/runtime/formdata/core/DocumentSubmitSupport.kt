package dev.yidafu.kortex.runtime.formdata.core

import dev.yidafu.kortex.common.api.ErrorCodes
import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.common.crypto.CryptoBox
import dev.yidafu.kortex.dispatch.api.GeoPoint
import dev.yidafu.kortex.runtime.api.PublishedSnapshot
import dev.yidafu.kortex.runtime.api.SubmitPackage
import dev.yidafu.kortex.runtime.formdata.core.workorder.WoState
import java.time.OffsetDateTime
import java.util.UUID
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.slf4j.LoggerFactory

/*
 * 建单编排纯函数族（2026-12-07 行数预算拆分批自 DocumentSubmitService 移出）：
 * A-10 外部初始态映射 / 初始终态 close_reason / 自动派单规则入参投影 / 坐标搬运。
 * 2026-12-08 全限定名清理批追加：deadline 提取 / 宽松时间解析 / 坐标钳制 / 业务号发号
 * （四件均无实例依赖，纯入参纯返回；同包内解析，故 RuntimeErrorCodes 不 import）。
 */
internal object DocumentSubmitSupport {
    private val log = LoggerFactory.getLogger(DocumentSubmitSupport::class.java)

    /**
     * A-10 建单初始态收敛映射（20100）：外部报文码 0/1/2/3/99 + 六态名；未知值兜底待派 + 留痕。
     * 审批绑定单拒绝外部初始态——审批前置段必须先走（否则可绕过 PRE 审批）。
     */
    fun initialStatusOf(
        raw: String?,
        approvalBound: Boolean,
        formKey: String,
    ): WoState? {
        val value = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        if (approvalBound) {
            throw KortexException(ErrorCodes.VALIDATION_FAILED, "审批绑定单据不接受外部初始态（须经 PRE 审批）")
        }
        return when (value.uppercase()) {
            "0", "PENDING_DISPATCH" -> WoState.PENDING_DISPATCH
            "1", "PROCESSING" -> WoState.PROCESSING
            "2", "CLOSED" -> WoState.CLOSED
            "3", "99", "CANCELLED" -> WoState.CANCELLED
            "PENDING_ACCEPT" -> WoState.PENDING_ACCEPT
            "PENDING_APPROVAL" -> throw KortexException(ErrorCodes.VALIDATION_FAILED, "外部建单不可直置待审批态")
            else -> {
                log.warn("unknown external initialStatus={} formKey={} — fallback PENDING_DISPATCH", value, formKey)
                WoState.PENDING_DISPATCH
            }
        }
    }

    /** 初始终态 close_reason 收敛（2 → RESOLVED；3 挂起 → OTHER；99 作废 → INVALID） */
    fun terminalCloseReasonOf(
        status: String,
        raw: String?,
    ): String? =
        when (status) {
            WoState.CLOSED.name -> "RESOLVED"
            WoState.CANCELLED.name -> if (raw?.trim() == "99") "INVALID" else "OTHER"
            else -> null
        }

    /** 自动派单规则入参投影：表单主表扁平 + 主表列（title/priority/deadlineAt） */
    fun dispatchRuleInputsOf(
        cmd: DocumentSubmitCommand,
        deadlineAt: OffsetDateTime?,
    ): JsonObject =
        buildJsonObject {
            cmd.payload.fields.main
                .forEach { (key, value) -> put(key, value) }
            cmd.title?.let { put("title", it) }
            cmd.priority?.let { put("priority", it) }
            deadlineAt?.let { put("deadlineAt", it.toString()) }
        }

    /** 分派坐标（GCJ02 归一由分派域入口处理；此处只搬运） */
    fun coordinateOf(cmd: DocumentSubmitCommand): GeoPoint? =
        if (cmd.longitude != null && cmd.latitude != null) GeoPoint(cmd.longitude, cmd.latitude) else null

    /** 创建摘要（幂等键同键异参判定——标题/描述/优先级/截止/坐标/初始态/处理人/子表/行操作全覆盖） */
    fun digestOf(cmd: DocumentSubmitCommand): String =
        CryptoBox.sha256Hex(
            listOf(
                cmd.formKey,
                cmd.businessKey.orEmpty(),
                cmd.title.orEmpty(),
                cmd.description.orEmpty(),
                cmd.priority.orEmpty(),
                cmd.deadlineAt?.toString().orEmpty(),
                cmd.longitude?.toString().orEmpty(),
                cmd.latitude?.toString().orEmpty(),
                cmd.coordSystem.orEmpty(),
                cmd.initialStatus.orEmpty(),
                cmd.assignee.orEmpty(),
                cmd.payload.fields.main
                    .toString(),
                cmd.payload.fields.subtables
                    .toString(),
                cmd.payload.fields.clearedKeys
                    .toString(),
                cmd.payload.rowOperations.toString(),
            ).joinToString("|"),
        )

    /** deadline 提取（快照 semantic_role='deadline' 字段值——extractDeadlineAt 同构） */
    fun extractDeadline(
        snapshot: PublishedSnapshot,
        payload: SubmitPackage,
    ): OffsetDateTime? {
        val field = snapshot.fields.firstOrNull { it.semanticRole == "deadline" } ?: return null
        val value = payload.fields.main[field.fieldKey] ?: return null
        val text = (value as? JsonPrimitive)?.content ?: return null
        return parseInstantOrNull(text)
    }

    @Suppress("SwallowedException") // 宽松提取面：非 ISO 形态 = 无值（extractDeadlineAt 同构语义）
    fun parseInstantOrNull(text: String): OffsetDateTime? =
        try {
            OffsetDateTime.parse(text)
        } catch (ex: Exception) {
            null
        }

    /** 坐标入参钳制（±180 / ±90；null = 未提供，不校验） */
    fun checkCoord(
        longitude: Double?,
        latitude: Double?,
    ) {
        if (longitude != null && (longitude < -180.0 || longitude > 180.0)) {
            throw KortexException(RuntimeErrorCodes.WO_COORD_INVALID, "经度越界（±180）：$longitude")
        }
        if (latitude != null && (latitude < -90.0 || latitude > 90.0)) {
            throw KortexException(RuntimeErrorCodes.WO_COORD_INVALID, "纬度越界（±90）：$latitude")
        }
    }

    /** 发号（编排内置壳件 ——前缀 + 日期 + 随机尾；uk 兜底唯一性）*/
    fun issueNo(
        prefix: String,
        now: OffsetDateTime,
    ): String {
        val date = now.toLocalDate().toString().replace("-", "")
        val tail =
            UUID
                .randomUUID()
                .toString()
                .replace("-", "")
                .take(10)
                .uppercase()
        return "$prefix$date$tail"
    }
}
