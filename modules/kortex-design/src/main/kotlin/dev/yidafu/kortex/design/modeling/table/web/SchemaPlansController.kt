package dev.yidafu.kortex.design.modeling.table.web

import dev.yidafu.kortex.common.json.KJson
import dev.yidafu.kortex.design.api.model.SchemaPlan
import dev.yidafu.kortex.design.api.model.SchemaPlanDetail
import dev.yidafu.kortex.design.api.model.SchemaPlanGenerateRequest
import dev.yidafu.kortex.design.api.model.SchemaPlanPage
import dev.yidafu.kortex.design.api.model.SchemaPlanRejectRequest
import dev.yidafu.kortex.design.api.model.SchemaPlanStatus
import dev.yidafu.kortex.design.api.rest.SchemaPlansApi
import dev.yidafu.kortex.design.modeling.form.core.binding.FieldBindingService
import dev.yidafu.kortex.design.modeling.table.core.SchemaExecutionService
import dev.yidafu.kortex.design.modeling.table.core.SchemaPlanService
import dev.yidafu.kortex.design.modeling.table.core.SchemaReviewService
import dev.yidafu.kortex.design.modeling.table.domain.repository.SchemaVersionRepository
import dev.yidafu.kortex.design.modeling.table.domain.table.TableStructure
import dev.yidafu.kortex.design.modeling.table.web.mapper.schemaPlanPage
import dev.yidafu.kortex.design.modeling.table.web.mapper.toWire
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.RestController

/** /schema-plans 族（S2 方案生成 × S3 人工审核 × S4 执行；四步工作流②③④） */
@RestController
class SchemaPlansController(
    private val planService: SchemaPlanService,
    private val reviewService: SchemaReviewService,
    private val executionService: SchemaExecutionService,
    private val bindingService: FieldBindingService,
    private val versionRepo: SchemaVersionRepository,
) : SchemaPlansApi {
    // —— M04 遗留聚合面（/forms/{formKey}/schema-versions，R6 换轨语义 = 引用表结构版本集）——

    override fun listFormSchemaVersions(formKey: String): ResponseEntity<List<JsonElement>> {
        val tables = bindingService.getBindings(formKey).map { it.tableName }.distinct()
        val items =
            tables.flatMap { t -> versionRepo.findByTable(t) }.map { v ->
                buildJsonObject {
                    put("tableName", v.tableName)
                    put("version", v.version)
                    put("planNo", v.planNo)
                    put("createTime", v.createTime.toInstant().toString())
                }
            }
        return ResponseEntity.ok(items)
    }

    override fun getFormSchemaVersion(
        formKey: String,
        version: String,
    ): ResponseEntity<JsonElement> {
        val tables = bindingService.getBindings(formKey).map { it.tableName }.distinct()
        val matched = tables.flatMap { t -> versionRepo.findByTable(t) }.filter { it.version.toString() == version }
        val snapshot =
            buildJsonObject {
                put("formKey", formKey)
                put("version", version)
                put(
                    "tables",
                    buildJsonArray {
                        matched.forEach { v ->
                            add(
                                buildJsonObject {
                                    put("tableName", v.tableName)
                                    put(
                                        "structure",
                                        KJson.default.encodeToJsonElement(
                                            TableStructure
                                                .serializer(),
                                            v.structureSnapshot,
                                        ),
                                    )
                                },
                            )
                        }
                    },
                )
            }
        return ResponseEntity.ok(snapshot)
    }

    override fun generateSchemaPlan(
        schemaPlanGenerateRequest: SchemaPlanGenerateRequest,
        idempotencyKey: String?,
    ): ResponseEntity<SchemaPlan> = ResponseEntity.ok(planService.generate(schemaPlanGenerateRequest.tableName).toWire())

    override fun listSchemaPlans(
        page: Int,
        size: Int,
        status: SchemaPlanStatus?,
        tableName: String?,
    ): ResponseEntity<SchemaPlanPage> {
        val (plans, total) = planService.listPlans(page, size, status, tableName)
        return ResponseEntity.ok(schemaPlanPage(plans.map { it.toWire() }, page, size.coerceIn(1, 200), total))
    }

    override fun getSchemaPlan(planId: Long): ResponseEntity<SchemaPlanDetail> = ResponseEntity.ok(planService.detail(planId).toWire())

    override fun approveSchemaPlan(planId: Long): ResponseEntity<SchemaPlan> = ResponseEntity.ok(reviewService.approve(planId).toWire())

    override fun rejectSchemaPlan(
        planId: Long,
        schemaPlanRejectRequest: SchemaPlanRejectRequest,
    ): ResponseEntity<SchemaPlan> = ResponseEntity.ok(reviewService.reject(planId, schemaPlanRejectRequest.reason).toWire())

    override fun executeSchemaPlan(planId: Long): ResponseEntity<SchemaPlan> = ResponseEntity.ok(executionService.execute(planId).toWire())
}
