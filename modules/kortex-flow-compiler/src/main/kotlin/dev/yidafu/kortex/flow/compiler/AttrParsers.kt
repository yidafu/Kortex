package dev.yidafu.kortex.flow.compiler

import dev.yidafu.kortex.flow.core.definition.ir.ApprovalPolicyIr
import dev.yidafu.kortex.flow.core.definition.ir.RejectModeIr
import dev.yidafu.kortex.flow.core.definition.ir.ServiceTaskCarrierIr
import dev.yidafu.kortex.flow.core.definition.ir.ServiceTaskFailureModeIr
import dev.yidafu.kortex.flow.core.definition.ir.TimeoutActionIr
import dev.yidafu.kortex.flow.core.definition.ir.TransferredHandlerVisibilityIr
import dev.yidafu.kortex.flow.core.definition.ir.VersionPolicyIr

/**
 * kortex 扩展属性值域解析单源：校验（[BpmnValidator] 判值域 issue）与 IR 映射（[IrEmitter] 落 typed 值）
 * 经同一组函数解析——「校验判定的值域」与「落 IR 的值」不可能漂移。
 *
 * 约定：null 入参 = 属性缺省（由调用方取缺省值）；返回 null = 值非法（由调用方记 issue + 取缺省值）。
 */
internal object AttrParsers {
    fun parseApprovalPolicy(value: String?): ApprovalPolicyIr? =
        when (value) {
            "ALL" -> ApprovalPolicyIr.ALL
            "ANY" -> ApprovalPolicyIr.ANY
            "M_OF_N" -> ApprovalPolicyIr.M_OF_N
            else -> null
        }

    fun parseRejectMode(value: String?): RejectModeIr? =
        when (value) {
            "JUMP" -> RejectModeIr.JUMP
            "TERMINATE" -> RejectModeIr.TERMINATE
            else -> null
        }

    /** 任一段非法 → null 整体非法（V3 单条 issue；不逐段部分采纳） */
    fun parseTimeoutActions(value: String?): List<TimeoutActionIr>? {
        if (value.isNullOrBlank()) return null
        val result = mutableListOf<TimeoutActionIr>()
        for (item in splitCsv(value)) {
            val action = TimeoutActionIr.entries.firstOrNull { it.name == item }
            if (action == null) return null
            result += action
        }
        return result
    }

    fun parseVersionPolicy(value: String?): VersionPolicyIr? =
        when (value) {
            "FIXED" -> VersionPolicyIr.FIXED
            "FOLLOW_LATEST" -> VersionPolicyIr.FOLLOW_LATEST
            else -> null
        }

    fun parseVisibility(value: String?): TransferredHandlerVisibilityIr? =
        when (value) {
            "ALL" -> TransferredHandlerVisibilityIr.ALL
            "CURRENT" -> TransferredHandlerVisibilityIr.CURRENT
            else -> null
        }

    /** T1 serviceTask 载体值域（缺省 SPI 由调用方取——null 入参 = 属性缺省约定） */
    fun parseServiceTaskCarrier(value: String?): ServiceTaskCarrierIr? =
        when (value) {
            "SPI" -> ServiceTaskCarrierIr.SPI
            "HTTP" -> ServiceTaskCarrierIr.HTTP
            else -> null
        }

    /** T1 serviceTask 失败处置值域（ROUTE 值合法但首批编译期拦——调用方单判） */
    fun parseServiceTaskFailureMode(value: String?): ServiceTaskFailureModeIr? =
        when (value) {
            "CONTINUE" -> ServiceTaskFailureModeIr.CONTINUE
            "ROUTE" -> ServiceTaskFailureModeIr.ROUTE
            else -> null
        }

    fun parseInt(value: String): Int? = value.toIntOrNull()

    fun parseBoolStrict(value: String): Boolean? = value.toBooleanStrictOrNull()

    /** 逗号线格式拆分（trim + 去空段；null / 空 = 空表） */
    fun splitCsv(value: String?): List<String> {
        if (value.isNullOrBlank()) return emptyList()
        return value.split(',').map { it.trim() }.filter { it.isNotEmpty() }
    }

    /** 逗号线格式含空段（"a,,b" / "a, ,b"——配置噪音记 issue 不静默清洗） */
    fun hasBlankSegment(value: String?): Boolean {
        if (value == null) return false
        return value.split(',').any { it.isBlank() }
    }
}
