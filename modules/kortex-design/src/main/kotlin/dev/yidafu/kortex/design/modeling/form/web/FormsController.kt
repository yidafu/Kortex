package dev.yidafu.kortex.design.modeling.form.web

import dev.yidafu.kortex.design.api.model.FormBindingUpdate
import dev.yidafu.kortex.design.api.model.FormCreate
import dev.yidafu.kortex.design.api.model.FormDef
import dev.yidafu.kortex.design.api.model.FormDefPage
import dev.yidafu.kortex.design.api.model.FormDiffReport
import dev.yidafu.kortex.design.api.model.FormDraftSave
import dev.yidafu.kortex.design.api.model.FormFieldBinding
import dev.yidafu.kortex.design.api.model.FormFieldBindingSave
import dev.yidafu.kortex.design.api.model.FormFieldRow
import dev.yidafu.kortex.design.api.model.FormMetaUpdate
import dev.yidafu.kortex.design.api.model.FormPreviewIssue
import dev.yidafu.kortex.design.api.model.FormPreviewRequest
import dev.yidafu.kortex.design.api.model.FormPreviewResult
import dev.yidafu.kortex.design.api.model.FormPublishRequest
import dev.yidafu.kortex.design.api.model.FormReference
import dev.yidafu.kortex.design.api.model.FormVersionSummary
import dev.yidafu.kortex.design.api.model.PublishConfigView
import dev.yidafu.kortex.design.api.model.PublishResult
import dev.yidafu.kortex.design.api.rest.FormsApi
import dev.yidafu.kortex.design.modeling.form.core.FormDefService
import dev.yidafu.kortex.design.modeling.form.core.FormDraftSaveCmd
import dev.yidafu.kortex.design.modeling.form.core.FormDraftService
import dev.yidafu.kortex.design.modeling.form.core.FormExchangeService
import dev.yidafu.kortex.design.modeling.form.core.FormFieldService
import dev.yidafu.kortex.design.modeling.form.core.FormLayoutService
import dev.yidafu.kortex.design.modeling.form.core.FormPreviewCmd
import dev.yidafu.kortex.design.modeling.form.core.FormPreviewService
import dev.yidafu.kortex.design.modeling.form.core.FormPublishService
import dev.yidafu.kortex.design.modeling.form.core.FormReferenceAnalyzer
import dev.yidafu.kortex.design.modeling.form.core.FormVersionQueryService
import dev.yidafu.kortex.design.modeling.form.core.binding.FieldBindingService
import dev.yidafu.kortex.design.modeling.form.web.mapper.toCmd
import dev.yidafu.kortex.design.modeling.form.web.mapper.toWire
import dev.yidafu.kortex.runtime.api.GateBindingView
import dev.yidafu.kortex.runtime.api.PublishConfigView as DomainPublishConfigView
import kotlinx.serialization.json.JsonElement
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.RestController

/*
 * /forms 族协议适配（架构规则 1/5：薄控制器委托 core + mapper 收口）。
 * A2 实现面 = 19 端点（清单/详情/创建/更新/废弃/类型绑定/字段/定稿/布局/草稿单事务保存/发布/启停/
 * 版本读/字段绑定读写）；交换面与引用分析 5 端点随 C6 设计器批补齐（copy/export/import/diff/references）——
 * design 24 path 全真。
 */

@RestController
@Suppress("LongParameterList") // 协议适配面：/forms 族 24 path 全量委托——构造即生成接口依赖图（薄控制器收口既有口径）
class FormsController(
    private val defService: FormDefService,
    private val fieldService: FormFieldService,
    private val layoutService: FormLayoutService,
    private val draftService: FormDraftService,
    private val previewService: FormPreviewService,
    private val publishService: FormPublishService,
    private val versionQueryService: FormVersionQueryService,
    private val bindingService: FieldBindingService,
    private val exchangeService: FormExchangeService,
    private val referenceAnalyzer: FormReferenceAnalyzer,
) : FormsApi {
    override fun listForms(
        page: Int,
        size: Int,
        category: String?,
        status: String?,
    ): ResponseEntity<FormDefPage> {
        val (rows, total) = defService.list(page, size, category, status)
        return ResponseEntity.ok(
            FormDefPage(items = rows.map { it.toWire(bizPrefix = null, schemaReady = false) }, total = total),
        )
    }

    override fun createForm(
        formCreate: FormCreate,
        idempotencyKey: String?,
    ): ResponseEntity<FormDef> {
        val row =
            defService.create(
                FormDefService.CreateCmd(
                    formCreate.formKey,
                    formCreate.name,
                    formCreate.category,
                    formCreate.description,
                    formCreate.woTypeCode,
                ),
            )
        // 创建即详情投影（bizPrefix/schemaReady 现算——原仓同款）
        return ResponseEntity.ok(defService.getDetail(row.formKey).toWire())
    }

    override fun getForm(formKey: String): ResponseEntity<FormDef> = ResponseEntity.ok(defService.getDetail(formKey).toWire())

    override fun updateForm(
        formKey: String,
        formMetaUpdate: FormMetaUpdate,
    ): ResponseEntity<FormDef> =
        ResponseEntity.ok(
            defService
                .updateMeta(
                    formKey,
                    FormDefService.MetaUpdateCmd(
                        formMetaUpdate.name,
                        formMetaUpdate.description,
                        formMetaUpdate.category,
                        formMetaUpdate.version,
                    ),
                ).toWire(bizPrefix = null, schemaReady = false),
        )

    override fun discardForm(formKey: String): ResponseEntity<Unit> {
        defService.discard(formKey)
        return ResponseEntity.ok(Unit)
    }

    override fun bindFormWoType(
        formKey: String,
        formBindingUpdate: FormBindingUpdate,
    ): ResponseEntity<Unit> {
        // 置空 = 解绑（spec nullable 且非 required——wire null 与实现同义；空串兼容旧客户端）
        defService.changeBinding(formKey, formBindingUpdate.woTypeCode?.takeIf { it.isNotBlank() })
        return ResponseEntity.ok(Unit)
    }

    override fun listFormFields(formKey: String): ResponseEntity<List<FormFieldRow>> =
        ResponseEntity.ok(fieldService.listFieldRows(formKey).map { it.toWire() })

    override fun saveFormFields(
        formKey: String,
        formFieldRow: List<FormFieldRow>,
    ): ResponseEntity<Unit> {
        fieldService.saveFields(formKey, formFieldRow.map { it.toCmd() })
        return ResponseEntity.ok(Unit)
    }

    override fun finalizeFormFields(
        formKey: String,
        idempotencyKey: String?,
    ): ResponseEntity<Unit> {
        fieldService.finalizeFields(formKey)
        return ResponseEntity.ok(Unit)
    }

    override fun getFormLayout(formKey: String): ResponseEntity<JsonElement> = ResponseEntity.ok(layoutService.getLayout(formKey))

    override fun saveFormLayout(
        formKey: String,
        body: JsonElement,
    ): ResponseEntity<Unit> {
        layoutService.saveLayout(formKey, body)
        return ResponseEntity.ok(Unit)
    }

    override fun saveFormDraft(
        formKey: String,
        formDraftSave: FormDraftSave,
    ): ResponseEntity<Unit> {
        draftService.save(
            formKey,
            FormDraftSaveCmd(
                fields = formDraftSave.fields.map { it.toCmd() },
                layout = formDraftSave.layout,
                bindings = formDraftSave.bindings?.map { it.toCmd() },
            ),
        )
        return ResponseEntity.ok(Unit)
    }

    override fun previewFormDraft(
        formKey: String,
        formPreviewRequest: FormPreviewRequest,
    ): ResponseEntity<FormPreviewResult> {
        val result =
            previewService.preview(
                formKey,
                FormPreviewCmd(
                    fields = formPreviewRequest.fields.map { it.toCmd() },
                    layout = formPreviewRequest.layout,
                ),
            )
        return ResponseEntity.ok(
            FormPreviewResult(
                renderPackage = result.renderPackage,
                issues = result.issues.map { FormPreviewIssue(it.field, it.message) },
            ),
        )
    }

    override fun publishForm(
        formKey: String,
        idempotencyKey: String?,
        formPublishRequest: FormPublishRequest?,
    ): ResponseEntity<PublishResult> =
        ResponseEntity.ok(
            publishService
                .publish(formKey, formPublishRequest?.publishConfig?.toDomainConfig())
                .toWire(),
        )

    /** 生成 PublishConfigView → runtime.api 域载体（同名异包别名 import——字段一一对应直映；闸位声明数组）*/
    private fun PublishConfigView.toDomainConfig(): DomainPublishConfigView =
        DomainPublishConfigView(
            dataWriteKey = dataWriteKey,
            dataWriteScript = dataWriteScript,
            dataReadKey = dataReadKey,
            slaKey = slaKey,
            escalationKey = escalationKey,
            approvalKey = approvalKey,
            approvalGates =
                approvalGates.orEmpty().map {
                    GateBindingView(gate = it.gate.value, approvalKey = it.approvalKey)
                },
        )

    override fun disableForm(formKey: String): ResponseEntity<Unit> {
        publishService.disable(formKey)
        return ResponseEntity.ok(Unit)
    }

    override fun enableForm(formKey: String): ResponseEntity<Unit> {
        publishService.enable(formKey)
        return ResponseEntity.ok(Unit)
    }

    override fun listFormVersions(formKey: String): ResponseEntity<List<FormVersionSummary>> =
        ResponseEntity.ok(versionQueryService.listVersions(formKey).map { it.toWire() })

    override fun getFormVersion(
        formKey: String,
        version: String,
    ): ResponseEntity<JsonElement> = ResponseEntity.ok(versionQueryService.getVersionSnapshot(formKey, version))

    override fun listFormFieldBindings(formKey: String): ResponseEntity<List<FormFieldBinding>> =
        ResponseEntity.ok(bindingService.getBindings(formKey).map { it.toWire() })

    override fun saveFormFieldBindings(
        formKey: String,
        formFieldBindingSave: FormFieldBindingSave,
    ): ResponseEntity<Unit> {
        bindingService.saveBindings(formKey, formFieldBindingSave.bindings.map { it.toCmd() })
        return ResponseEntity.ok(Unit)
    }

    // ---- 交换面 / 引用分析（C6 设计器消费批：M03 语义——另存/导入不继承绑定与前缀）----

    override fun importForm(body: JsonElement): ResponseEntity<FormDef> =
        ResponseEntity.ok(defService.getDetail(exchangeService.import(body, formKey = null).formKey).toWire())

    override fun copyForm(
        formKey: String,
        idempotencyKey: String?,
    ): ResponseEntity<FormDef> = ResponseEntity.ok(defService.getDetail(exchangeService.copy(formKey).formKey).toWire())

    override fun exportForm(formKey: String): ResponseEntity<JsonElement> = ResponseEntity.ok(exchangeService.export(formKey))

    override fun diffFormVersions(
        formKey: String,
        base: String,
        target: String,
    ): ResponseEntity<FormDiffReport> = ResponseEntity.ok(versionQueryService.diff(formKey, base, target).toWire())

    override fun listFormReferences(
        dictKey: String?,
        dataType: String?,
        fieldKey: String?,
        widget: String?,
        sensitiveLevel: String?,
    ): ResponseEntity<List<FormReference>> =
        ResponseEntity.ok(referenceAnalyzer.references(dictKey, dataType, fieldKey, widget, sensitiveLevel).map { it.toWire() })
}
