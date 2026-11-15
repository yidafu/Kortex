package dev.yidafu.kortex.audit.core.record

import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.stereotype.Component

/**
 * 写入侧脱敏管道（审计域核心设计 §2-3 / §2-13-①——内建三规则，不建注册表）：record 管线内、
 * 批量 INSERT 前逐值执行；原值不落只追加表（落库不可修复）。
 *
 * 判定序六步（§2-3）：① null 直通（不产生掩码语义）② 哨兵 [MASK_ALL_RULE_KEY] → `***` + masked
 * （不经任何规则解析——元数据读不出 = 敏感级不可判定）③ 键空/blank → 非敏感直存 ④ 内建三键
 * （phone 保前 3 后 4 / email 保本地首字符 + 域名 / all 无条件）求值——异常 fail-safe 全掩占位
 * 不回滚（宁掩勿漏，掩码降级不是写入失败）⑤ 未知键 → 全掩占位 + masked（注册表已裁 §6-3，
 * 无表可查 = 敏感级不可判定）⑥ 行级 masked = before ∨ after（AuditRecorderImpl 装配）。
 *
 * config 类敏感字段「changed」字面量在调用方侧脱敏（值直存、键空走第 3 步——两模式并存照原仓）；
 * kx_op_log.error_msg 为唯一无映射通道（调用方自净 + 500 截断）。观测点位
 * （kortex.audit.write.masked.count / mask.failsafe.count）随观测面落码另议（§2-1-3——actuator 未引入）。
 */
@Component
class AuditMaskingPipeline internal constructor(
    /** 规则表在构造期绑定、此后只读（2026-11-15 审查：替代 protected open 的可覆写后门）。 */
    private val builtinRules: Map<String, (String) -> AuditMaskedValue>,
) {
    private val log = LoggerFactory.getLogger(AuditMaskingPipeline::class.java)

    /**
     * Spring 生产装配口：封闭内建规则表（键集 = [BuiltinMaskKeys.ALL_KEYS]）。
     * 显式 @Autowired 消歧——本类两个构造器，若让 Spring 去解析 Map 型主构造器，
     * `Map<String, X>` 会被当作「按 bean 名收集所有 X」而注入空表，掩码将全线失效。
     */
    @Autowired
    constructor() : this(defaultBuiltinRules())

    /** 单值掩码入口（§2-13-① 判定序执行体） */
    fun apply(
        value: String?,
        maskRuleKey: String?,
    ): AuditMaskedValue {
        val rule = if (maskRuleKey == null) null else builtinRules[maskRuleKey]
        return when {
            value == null -> AuditMaskedValue(null, masked = false)
            maskRuleKey == MASK_ALL_RULE_KEY -> AuditMaskedValue(ALL_PLACEHOLDER, masked = true)
            maskRuleKey.isNullOrBlank() -> AuditMaskedValue(value, masked = false)
            rule != null -> evalFailSafe(rule, maskRuleKey, value)
            else -> AuditMaskedValue(ALL_PLACEHOLDER, masked = true)
        }
    }

    /** 规则求值 + fail-safe（§2-3 判定序 4——求值异常全掩占位 + masked，不回滚业务事务） */
    private fun evalFailSafe(
        rule: (String) -> AuditMaskedValue,
        maskRuleKey: String,
        value: String,
    ): AuditMaskedValue =
        try {
            rule(value)
        } catch (ex: Exception) {
            log.warn("脱敏求值异常，fail-safe 全掩码占位（ruleKey={}）", maskRuleKey, ex)
            AuditMaskedValue(ALL_PLACEHOLDER, masked = true)
        }

    companion object {
        /** 全掩码占位（§2-3 内建 `all` 规则与 fail-safe 共用形态） */
        const val ALL_PLACEHOLDER = "***"

        private const val MASK_SEGMENT = "***"

        /** 邮箱本地部分单字符阈值（≤1 → 全掩码占位） */
        private const val SINGLE_CHAR_LOCAL = 1

        private val PHONE_HIT_REGEX = Regex("""1[3-9]\d{9}""")

        private val PHONE_MASK_REGEX = Regex("""(\d{3})\d{4}(\d{4})""")

        private val EMAIL_HIT_REGEX = Regex("""[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}""")

        /** 手机号：`1[3-9]\d{9}` 串内逐处命中替换，保前 3 后 4（`(\d{3})\d{4}(\d{4})` → `$1****$2`） */
        private fun maskPhone(value: String): AuditMaskedValue {
            var masked = false
            val output =
                PHONE_HIT_REGEX.replace(value) { hit ->
                    masked = true
                    PHONE_MASK_REGEX.replace(hit.value, "$1****$2")
                }
            return AuditMaskedValue(output, masked)
        }

        /** 邮箱：本地部分首字符 + `***` + 域名完整；本地单字符 → 全掩码占位（不裸露唯一字符） */
        private fun maskEmail(value: String): AuditMaskedValue {
            var masked = false
            val output =
                EMAIL_HIT_REGEX.replace(value) { hit ->
                    masked = true
                    val at = hit.value.indexOf('@')
                    val local = hit.value.substring(0, at)
                    if (local.length <= SINGLE_CHAR_LOCAL) ALL_PLACEHOLDER else local.first() + MASK_SEGMENT + hit.value.substring(at)
                }
            return AuditMaskedValue(output, masked)
        }

        /**
         * 封闭内建规则表 = 生产缺省（键集 = [BuiltinMaskKeys.ALL_KEYS]）。
         * internal 主构造器允许 IT 注入异常规则验证 fail-safe 分支，但生产 bean 固定走本表。
         * 用工厂函数而非 val：val 会生成一个构造器不调用的 getter，成为零覆盖死指令。
         */
        internal fun defaultBuiltinRules(): Map<String, (String) -> AuditMaskedValue> =
            mapOf(
                BuiltinMaskKeys.PHONE to { value: String -> maskPhone(value) },
                BuiltinMaskKeys.EMAIL to { value: String -> maskEmail(value) },
                BuiltinMaskKeys.ALL to { _: String -> AuditMaskedValue(ALL_PLACEHOLDER, masked = true) },
            )
    }
}

/** 管线掩码结果（值为 null = 直通 null，不产生掩码语义） */
data class AuditMaskedValue(
    val value: String?,
    val masked: Boolean,
)
