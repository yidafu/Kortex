package dev.yidafu.kortex.dispatch.config.web

import dev.yidafu.kortex.dispatch.api.RuleInputDataType
import dev.yidafu.kortex.dispatch.api.RunIf
import dev.yidafu.kortex.dispatch.api.StepOp
import dev.yidafu.kortex.dispatch.api.VarDecl
import dev.yidafu.kortex.dispatch.api.model.CopyDispatchRuleRequest
import dev.yidafu.kortex.dispatch.api.model.DispatchBindingCheckRequest
import dev.yidafu.kortex.dispatch.api.model.DispatchBindingCheckResult
import dev.yidafu.kortex.dispatch.api.model.DispatchRole as WireDispatchRole
import dev.yidafu.kortex.dispatch.api.model.DispatchRule
import dev.yidafu.kortex.dispatch.api.model.DispatchRuleMutationResult
import dev.yidafu.kortex.dispatch.api.model.DispatchRulePage
import dev.yidafu.kortex.dispatch.api.model.DispatchRuleStatus as WireRuleStatus
import dev.yidafu.kortex.dispatch.api.model.DispatchRuleUpsert
import dev.yidafu.kortex.dispatch.api.model.DispatchStep as WireStep
import dev.yidafu.kortex.dispatch.api.model.RuleInputDataType as WireInputDataType
import dev.yidafu.kortex.dispatch.api.model.RuleInputVar
import dev.yidafu.kortex.dispatch.api.model.StepOp as WireStepOp
import dev.yidafu.kortex.dispatch.api.model.StepRunIf as WireStepRunIf
import dev.yidafu.kortex.dispatch.api.rest.DispatchRulesApi
import dev.yidafu.kortex.dispatch.config.core.DispatchRuleService
import dev.yidafu.kortex.dispatch.config.core.RuleDraftPayload
import dev.yidafu.kortex.dispatch.config.domain.table.DispatchRuleRow
import dev.yidafu.kortex.dispatch.config.domain.table.DispatchRuleStatus
import dev.yidafu.kortex.dispatch.config.domain.table.DispatchStep
import dev.yidafu.kortex.dispatch.geo.web.RegionListController
import java.time.OffsetDateTime
import kotlinx.datetime.Instant
import kotlinx.serialization.json.JsonObject
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.RestController

/*
 * 规则族控制器（config/web——10 端点；生成接口薄协议适配 + wire 投影）。
 * wire/model 与 domain 同名冲突按别名 import（规则 6：Wire* 前缀）。
 */

@RestController
class DispatchRuleController(
    private val ruleService: DispatchRuleService,
) : DispatchRulesApi {
    override fun checkDispatchRuleBinding(
        dispatchBindingCheckRequest: DispatchBindingCheckRequest,
    ): ResponseEntity<List<DispatchBindingCheckResult>> {
        val provided: List<String> =
            dispatchBindingCheckRequest.propertyEntries
                .flatMap { entry -> entry.inputMappings?.keys.orEmpty() }
        val results =
            dispatchBindingCheckRequest.propertyEntries.map { entry ->
                val rule = ruleService.listVersions(entry.ruleKey).firstOrNull()
                DispatchBindingCheckResult(
                    ruleKey = entry.ruleKey,
                    role = WireDispatchRole.valueOf(entry.role.name),
                    rulePublished = rule?.status == DispatchRuleStatus.PUBLISHED,
                    missingRequiredVars =
                        rule
                            ?.inputVars
                            ?.filter { it.required }
                            ?.map { it.varKey }
                            ?.filter { it !in provided }
                            ?: listOf("规则不存在"),
                    incompatibleTypes = emptyList(),
                    roleSupported = true,
                )
            }
        return ResponseEntity.ok(results)
    }

    override fun copyDispatchRule(
        id: Long,
        copyDispatchRuleRequest: CopyDispatchRuleRequest,
        idempotencyKey: String?,
    ): ResponseEntity<DispatchRule> =
        ResponseEntity.ok(ruleService.copy(id, copyDispatchRuleRequest.newRuleKey, RegionListController.actor()).toWire())

    override fun createDispatchRule(
        dispatchRuleUpsert: DispatchRuleUpsert,
        idempotencyKey: String?,
    ): ResponseEntity<DispatchRule> =
        ResponseEntity.ok(
            ruleService
                .create(
                    ruleKey = dispatchRuleUpsert.ruleKey ?: RegionListController.newKey("rule"),
                    payload = dispatchRuleUpsert.toPayload(),
                    actor = RegionListController.actor(),
                ).toWire(),
        )

    override fun deleteDispatchRule(id: Long): ResponseEntity<Unit> {
        val row = ruleService.get(id)
        ruleService.delete(id, row.versionNo, RegionListController.actor())
        return ResponseEntity.ok().build()
    }

    override fun disableDispatchRule(id: Long): ResponseEntity<DispatchRuleMutationResult> {
        val row = ruleService.disable(id, ruleService.get(id).versionNo, RegionListController.actor())
        return ResponseEntity.ok(DispatchRuleMutationResult(rule = row.toWire(), impactHint = "已停用（= 空结果参与组合）"))
    }

    override fun enableDispatchRule(id: Long): ResponseEntity<DispatchRule> =
        ResponseEntity.ok(ruleService.enable(id, ruleService.get(id).versionNo, RegionListController.actor()).toWire())

    override fun getDispatchRule(id: Long): ResponseEntity<DispatchRule> = ResponseEntity.ok(ruleService.get(id).toWire())

    override fun listDispatchRuleVersions(id: Long): ResponseEntity<List<DispatchRule>> =
        ResponseEntity.ok(ruleService.listVersions(ruleService.get(id).ruleKey).map { it.toWire() })

    override fun listDispatchRules(
        page: Int,
        size: Int,
        keyword: String?,
        status: WireRuleStatus?,
    ): ResponseEntity<DispatchRulePage> {
        val domainStatus = status?.let { DispatchRuleStatus.valueOf(it.name) }
        val (rows, total) = ruleService.page(keyword, domainStatus, page, size)
        return ResponseEntity.ok(
            DispatchRulePage(
                items = rows.map { it.toWire() },
                page = page,
                propertySize = size,
                total = total,
                totalPages = if (total == 0L) 0 else ((total + size - 1) / size).toInt(),
            ),
        )
    }

    override fun publishDispatchRule(
        id: Long,
        idempotencyKey: String?,
    ): ResponseEntity<DispatchRule> =
        ResponseEntity.ok(ruleService.publish(id, ruleService.get(id).versionNo, RegionListController.actor()).toWire())

    override fun updateDispatchRule(
        id: Long,
        dispatchRuleUpsert: DispatchRuleUpsert,
        idempotencyKey: String?,
    ): ResponseEntity<DispatchRule> =
        ResponseEntity.ok(
            ruleService
                .update(
                    id = id,
                    payload = dispatchRuleUpsert.toPayload(),
                    expectedVersionNo = dispatchRuleUpsert.versionNo ?: 0,
                    actor = RegionListController.actor(),
                ).toWire(),
        )
}

private fun DispatchRuleUpsert.toPayload(): RuleDraftPayload =
    RuleDraftPayload(
        name = name,
        steps = steps.map(WireStep::toDomain),
        inputVars = inputVars.orEmpty().map(RuleInputVar::toDomain),
        condition = condition,
        conditionScript = conditionScript,
        geoListKeys = geoListKeys,
    )

private fun WireStep.toDomain(): DispatchStep =
    DispatchStep(
        dispatcher = dispatcher,
        config = config as? JsonObject,
        op =
            StepOp
                .valueOf(op.name),
        runIf =
            RunIf
                .valueOf((runIf ?: WireStepRunIf.ALWAYS).name),
    )

private fun RuleInputVar.toDomain(): VarDecl =
    VarDecl(
        varKey = varKey,
        name = name,
        dataType =
            RuleInputDataType
                .valueOf(dataType.name),
        dictKey = dictKey,
        required = required ?: false,
        defaultValue = defaultValue,
        description = description,
    )

private fun DispatchRuleRow.toWire(): DispatchRule =
    DispatchRule(
        id = id,
        ruleKey = ruleKey,
        version = version,
        name = name,
        status = WireRuleStatus.valueOf(status.name),
        steps =
            steps.map { step ->
                WireStep(
                    dispatcher = step.dispatcher,
                    config = step.config ?: JsonObject(emptyMap()),
                    op = WireStepOp.valueOf(step.op.name),
                    runIf = WireStepRunIf.valueOf(step.runIf.name),
                )
            },
        versionNo = versionNo,
        inputVars =
            inputVars.map { v ->
                RuleInputVar(
                    varKey = v.varKey,
                    name = v.name,
                    dataType = WireInputDataType.valueOf(v.dataType.name),
                    dictKey = v.dictKey,
                    required = v.required,
                    defaultValue = v.defaultValue,
                    description = v.description,
                )
            },
        condition = condition,
        conditionScript = conditionScript,
        geoListKeys = geoListKeys,
        effectiveFrom = effectiveFrom?.toInstantKx(),
        effectiveTo = effectiveTo?.toInstantKx(),
        createBy = createBy,
        createTime = createTime.toInstantKx(),
        updateBy = updateBy,
        updateTime = updateTime.toInstantKx(),
    )

private fun OffsetDateTime.toInstantKx(): Instant = Instant.fromEpochMilliseconds(toInstant().toEpochMilli())
