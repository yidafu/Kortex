package dev.yidafu.kortex.dispatch.config.core

import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.dispatch.api.AtomicDispatcher
import dev.yidafu.kortex.dispatch.api.BuiltinDispatcherKeys
import dev.yidafu.kortex.dispatch.api.DispatchRole
import dev.yidafu.kortex.dispatch.api.StepOp
import dev.yidafu.kortex.dispatch.api.VarDecl
import dev.yidafu.kortex.dispatch.config.domain.repository.DispatchRuleRepository
import dev.yidafu.kortex.dispatch.config.domain.table.DispatchRuleRow
import dev.yidafu.kortex.dispatch.config.domain.table.DispatchRuleStatus
import dev.yidafu.kortex.dispatch.core.DispatchErrorCodes
import dev.yidafu.kortex.dispatch.decision.domain.repository.DispatchDecisionRepository
import dev.yidafu.kortex.dispatch.infra.DispatchRegistrar
import java.time.OffsetDateTime
import java.time.ZoneOffset
import kotlinx.serialization.json.JsonObject
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

/*
 * 分派器目录服务（分派器目录页 2026-11-15——清单 GET /dispatch-dispatchers + 详情 GET
 * /dispatch-dispatchers/{typeKey}）。清单源 = 注册表全量含停用（前端零硬编码唯一源——
 * 代码新增一类即自动出现）；title/入参声明/配置键全部取自代码注册面（AtomicDispatcher
 * SPI title + inputSchema + configSchema 字段级 properties）。
 * 页面纪律：只读——配置由代码定义，本服务零配置写路径（启停仍走 DispatcherStateService）。
 */

/** 目录分组（清单侧栏三族派生——契约 DispatcherFamily 同形词表） */
enum class DispatcherFamilyKind { GENERATING, NARROWING, SPECIAL }

/** 目录条目（清单） */
data class DispatcherCatalogEntry(
    val typeKey: String,
    val title: String,
    val family: DispatcherFamilyKind,
    val enabled: Boolean,
    val supportedRoles: Set<DispatchRole>,
    val supportedOps: Set<StepOp>,
    val inputVarCount: Int,
    val referencedRules: Int,
)

/** 引用规则行（详情「被引用」块——停用影响预览；规则不绑角色〔D14〕，无角色列） */
data class ReferencedRuleRef(
    val ruleKey: String,
    val name: String,
    val version: Int,
    val status: DispatchRuleStatus,
    val stepIndex: Int,
)

/** 目录详情（主区四块取数载体） */
data class DispatcherCatalogDetail(
    val entry: DispatcherCatalogEntry,
    val inputVars: List<VarDecl>,
    val configSchema: JsonObject,
    val mappableKeys: List<String>,
    val referencedRules: List<ReferencedRuleRef>,
    val recentDecisions7d: Int,
)

@Service
@Transactional(readOnly = true)
class DispatcherCatalogService(
    private val registrar: DispatchRegistrar,
    private val ruleRepository: DispatchRuleRepository,
    private val decisionRepository: DispatchDecisionRepository,
) {
    /** 清单（注册表全量含停用；族内按 typeKey 字典序，族间 生成型 → 收窄型 → 特殊） */
    fun catalog(): List<DispatcherCatalogEntry> =
        registrar
            .all()
            .map { it.toEntry() }
            .sortedWith(compareBy({ familyOrder(it.family) }, { it.typeKey }))

    /** 详情（未注册 typeKey = 40435——目录页取数失败面，清单源即注册表理论不可达） */
    fun detail(typeKey: String): DispatcherCatalogDetail {
        val normalized = DispatchRegistrar.normalizeKey(typeKey)
        val dispatcher =
            registrar
                .all()
                .firstOrNull { DispatchRegistrar.normalizeKey(it.typeKey) == normalized }
                ?: throw KortexException(
                    DispatchErrorCodes.DISPATCH_RESOLVER_TYPE_UNAVAILABLE,
                    "分派器未注册（目录详情不可查）：$normalized",
                )
        return DispatcherCatalogDetail(
            entry = dispatcher.toEntry(),
            inputVars = dispatcher.inputSchema,
            configSchema = dispatcher.configSchema,
            mappableKeys =
                dispatcher.configSchema
                    .propertiesOrNull()
                    ?.keys
                    ?.filter { key -> dispatcher.inputSchema.any { it.varKey == key } }
                    .orEmpty()
                    .toList(),
            referencedRules = referencedRules(normalized),
            recentDecisions7d =
                decisionRepository
                    .countByDispatcherSince(
                        normalized,
                        OffsetDateTime.now(ZoneOffset.UTC).minusDays(7),
                    ).toInt(),
        )
    }

    /** 引用规则扫描（全部非删除规则行 steps_json 含该 typeKey；≤200 单页即全量——规则资产百级）*/
    private fun referencedRules(typeKey: String): List<ReferencedRuleRef> =
        ruleRepository
            .page(null, null, 1, 200)
            .first
            .flatMap { rule ->
                rule.steps
                    .withIndex()
                    .filter { (_, step) -> DispatchRegistrar.normalizeKey(step.dispatcher) == typeKey }
                    .map { (index, _) -> rule.toRef(index) }
            }

    private fun DispatchRuleRow.toRef(stepIndex: Int): ReferencedRuleRef =
        ReferencedRuleRef(
            ruleKey = ruleKey,
            name = name,
            version = version,
            status = status,
            stepIndex = stepIndex,
        )

    private fun AtomicDispatcher.toEntry(): DispatcherCatalogEntry =
        DispatcherCatalogEntry(
            typeKey = DispatchRegistrar.normalizeKey(typeKey),
            title = title,
            family = familyOf(DispatchRegistrar.normalizeKey(typeKey), supportedOps),
            enabled = registrar.isEnabled(typeKey),
            supportedRoles = supportedRoles,
            supportedOps = supportedOps,
            inputVarCount = inputSchema.size,
            referencedRules = referencedRules(DispatchRegistrar.normalizeKey(typeKey)).size,
        )

    companion object {
        /**
         * 分组派生（2026-11-15 目录页三族）：NARROWING = 声明仅 INTERSECT（ACTIVE 安全网）；
         * SPECIAL = 启停受批闸门控（CAPACITY 停用行 / GRID 随批注册 D5）；其余 GENERATING。
         * 插件类型（未知键）按 op 词表自然归族——零硬编码面。
         */
        fun familyOf(
            typeKey: String,
            supportedOps: Set<StepOp>,
        ): DispatcherFamilyKind =
            when {
                supportedOps == setOf(StepOp.INTERSECT) -> DispatcherFamilyKind.NARROWING

                typeKey == BuiltinDispatcherKeys.CAPACITY ||
                    typeKey == BuiltinDispatcherKeys.GRID -> DispatcherFamilyKind.SPECIAL

                else -> DispatcherFamilyKind.GENERATING
            }

        private fun familyOrder(family: DispatcherFamilyKind): Int =
            when (family) {
                DispatcherFamilyKind.GENERATING -> 0
                DispatcherFamilyKind.NARROWING -> 1
                DispatcherFamilyKind.SPECIAL -> 2
            }
    }
}

/** configSchema properties 取面（字段级自描述——2026-11-15 起全部内置类为 object 形；缺 properties = 无配置键） */
private fun JsonObject.propertiesOrNull(): JsonObject? = this["properties"] as? JsonObject
