package dev.yidafu.kortex.sla.policy.core

import dev.yidafu.kortex.common.api.ErrorCodes
import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.sla.clock.core.BusinessCalendar
import dev.yidafu.kortex.sla.policy.domain.table.ClockType
import dev.yidafu.kortex.sla.policy.domain.table.SlaClockSpec
import dev.yidafu.kortex.sla.policy.domain.table.SlaPauseSpec

/*
 * 策略资产值域校验（§2.3.9 / SlaPolicyModels.kt:98-144 行为锚）：键格式 / 口径分侧值域
 * （TTO: DURATION/AT 拒 ABSOLUTE；TTR: ABSOLUTE/DURATION 拒 AT）/ pause.suspended 恒 true
 * 门口拒（资产毒化修复语义）/ tto_breach_action 四值域。校验失败一律 422 VALIDATION_FAILED。
 */

/** TTO 越限动作四值域（SlaTtoBreachActions.ALL；缺省 REMIND——升级链档位动作由升级链承载） */
object SlaTtoBreachActions {
    const val REMIND = "REMIND"
    const val ESCALATION = "ESCALATION"
    const val AUTO_ASSIGN = "AUTO_ASSIGN"
    const val RECALL_REDISPATCH = "RECALL_REDISPATCH"

    val ALL = setOf(REMIND, ESCALATION, AUTO_ASSIGN, RECALL_REDISPATCH)
}

/** 结论词表常量（判定权威在本域——kx_wo_deadline.conclusion 值域；统计域消费零复制） */
object SlaConclusions {
    const val NONE = "NONE"
    const val ON_TIME = "ON_TIME"
    const val OVERDUE = "OVERDUE"
}

/** 策略创建命令（wire → domain 收口后形态；enabled 缺省 true） */
data class SlaPolicyUpsertCommand(
    val slaKey: String,
    val name: String,
    val enabled: Boolean,
    val tto: SlaClockSpec,
    val ttr: SlaClockSpec,
    val calendarKey: String?,
    val pause: SlaPauseSpec,
    val ttoBreachAction: String,
    val escalationKey: String?,
    val description: String?,
    /** PUT 乐观锁版本（create = null） */
    val version: Long?,
)

/** 键格式（创建后不可改；PUT 时与路径一致性在服务层核对） */
private val KEY_REGEX = Regex("^[A-Za-z0-9][A-Za-z0-9._-]{0,63}$")

/** 策略口径/键/暂停规则分侧校验（校验失败 = KortexException 422 VALIDATION_FAILED） */
internal object SlaSpecValidator {
    fun validateKey(slaKey: String) {
        if (!KEY_REGEX.matches(slaKey)) {
            throw KortexException(ErrorCodes.VALIDATION_FAILED, "sla_key 格式非法：$slaKey")
        }
    }

    fun validateName(name: String) {
        if (name.isBlank()) {
            throw KortexException(ErrorCodes.VALIDATION_FAILED, "策略显示名不可为空")
        }
    }

    /** TTO 侧：值域 DURATION/AT（拒 ABSOLUTE）；DURATION 需可解析时长、AT 需可解析时刻 */
    fun validateTto(tto: SlaClockSpec) {
        when (tto.type) {
            ClockType.DURATION -> {
                if (BusinessCalendar.parseDuration(tto.duration) == null) {
                    throw KortexException(ErrorCodes.VALIDATION_FAILED, "TTO DURATION 口径缺可解析时长（ISO-8601，如 PT2H）")
                }
            }

            ClockType.AT -> {
                if (BusinessCalendar.parseAtTime(tto.at) == null) {
                    throw KortexException(ErrorCodes.VALIDATION_FAILED, "TTO AT 口径需合法 HH:mm 时刻")
                }
            }

            ClockType.ABSOLUTE -> {
                throw KortexException(ErrorCodes.VALIDATION_FAILED, "TTO 口径不支持 ABSOLUTE（ABSOLUTE 为 TTR 缺省口径）")
            }
        }
    }

    /** TTR 侧：值域 ABSOLUTE（缺省）/DURATION（拒 AT）；DURATION 需可解析时长 */
    fun validateTtr(ttr: SlaClockSpec) {
        when (ttr.type) {
            ClockType.DURATION -> {
                if (BusinessCalendar.parseDuration(ttr.duration) == null) {
                    throw KortexException(ErrorCodes.VALIDATION_FAILED, "TTR DURATION 口径缺可解析时长（ISO-8601）")
                }
            }

            ClockType.AT -> {
                throw KortexException(ErrorCodes.VALIDATION_FAILED, "TTR 口径不支持 AT（AT 为 TTO 专属）")
            }

            ClockType.ABSOLUTE -> {
                Unit
            }
        }
    }

    /** tto_breach_action 四值域 */
    fun validateBreachAction(action: String) {
        if (action !in SlaTtoBreachActions.ALL) {
            throw KortexException(ErrorCodes.VALIDATION_FAILED, "ttoBreachAction 值域非法：$action")
        }
    }

    /** pause.suspended 恒 true 门口拒（载体 init require 之外的服务层第一道；false = 资产毒化） */
    fun validatePause(pause: SlaPauseSpec) {
        if (!pause.suspended) {
            throw KortexException(ErrorCodes.VALIDATION_FAILED, "pause.suspended 恒 true（实例挂起恒暂停，§2.4.2）")
        }
    }

    /** 创建/更新载荷全量校验（返回 escalationKey 空白归一 null 形态） */
    fun normalized(cmd: SlaPolicyUpsertCommand): SlaPolicyUpsertCommand {
        validateKey(cmd.slaKey)
        validateName(cmd.name)
        validateTto(cmd.tto)
        validateTtr(cmd.ttr)
        validateBreachAction(cmd.ttoBreachAction)
        validatePause(cmd.pause)
        return cmd.copy(escalationKey = cmd.escalationKey?.trim()?.ifBlank { null })
    }
}
