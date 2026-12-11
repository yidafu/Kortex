package dev.yidafu.kortex.design.modeling.form.core

import dev.yidafu.kortex.common.actor.ActorContext
import dev.yidafu.kortex.common.api.ErrorCodes
import dev.yidafu.kortex.common.api.FieldIssue
import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.common.api.audit.AuditEntry
import dev.yidafu.kortex.common.api.audit.AuditRecorder
import dev.yidafu.kortex.design.api.model.TableStatus
import dev.yidafu.kortex.design.modeling.form.core.port.TableRegistryReadPort
import dev.yidafu.kortex.design.modeling.form.core.port.WoTypeQueryPort
import dev.yidafu.kortex.design.modeling.form.core.spec.FieldKeySpecs
import dev.yidafu.kortex.design.modeling.form.core.state.FormEvent
import dev.yidafu.kortex.design.modeling.form.core.state.FormStateMachine
import dev.yidafu.kortex.design.modeling.form.domain.repository.FieldBindingRepository
import dev.yidafu.kortex.design.modeling.form.domain.repository.FormDefRepository
import dev.yidafu.kortex.design.modeling.form.domain.repository.FormFieldRepository
import dev.yidafu.kortex.design.modeling.form.domain.table.FormDefRow
import dev.yidafu.kortex.design.modeling.form.domain.table.FormStatus
import dev.yidafu.kortex.design.wotype.core.WoTypeErrorCodes
import dev.yidafu.kortex.design.wotype.domain.table.WoTypeStatus
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.Objects
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

/*
 * 表单主表服务（表单域方法面；行为对齐原仓 FormDefService 230 行收窄面）：
 * create = 键校验 + 绑定候选预检；updateMeta/changeBinding/discard 走 CAS + 状态机；
 * 分页钳制在服务层（page ≥ 1、size 1..200）。
 */

@Service
class FormDefService(
    private val defRepo: FormDefRepository,
    private val fieldRepo: FormFieldRepository,
    private val bindingRepo: FieldBindingRepository,
    private val tableRegistry: TableRegistryReadPort,
    private val woTypePort: WoTypeQueryPort,
    private val audit: AuditRecorder,
) {
    /** 表单键 kebab-case（行为对齐原仓 DesignKeys：2–64 位） */
    private val formKeyPattern = Regex("^[a-z][a-z0-9]*(-[a-z0-9]+)*$")

    data class CreateCmd(
        val formKey: String,
        val name: String,
        val category: String?,
        val description: String?,
        val woTypeCode: String?,
    )

    data class MetaUpdateCmd(
        val name: String?,
        val description: String?,
        val category: String?,
        val expectedVersion: Long,
    )

    /** 详情投影（bizPrefix = 绑定节点前缀只读派生；schemaReady = 绑定完备性换轨语义，换轨清单）*/
    data class FormDetailView(
        val row: FormDefRow,
        val bizPrefix: String?,
        val schemaReady: Boolean,
    )

    @Transactional
    fun create(cmd: CreateCmd): FormDefRow {
        val actor = ActorContext.require().username
        val now = OffsetDateTime.now(ZoneOffset.UTC)
        if (cmd.name.isBlank()) {
            throw KortexException(ErrorCodes.VALIDATION_FAILED, "表单名称不可为空", listOf(FieldIssue("name", "表单名称不可为空")))
        }
        if (cmd.formKey.length !in 2..64 || !formKeyPattern.matches(cmd.formKey)) {
            throw KortexException(
                ErrorCodes.VALIDATION_FAILED,
                "表单键不合法（kebab-case，2-64 位）：${cmd.formKey}",
                listOf(FieldIssue("formKey", "表单键不合法（kebab-case，2-64 位）")),
            )
        }
        // 查重含已废弃行——废弃 key 不复用
        defRepo.findByKey(cmd.formKey, includeDeleted = true)?.let {
            throw KortexException(
                ErrorCodes.VALIDATION_FAILED,
                "表单键已存在：${cmd.formKey}",
                listOf(FieldIssue("formKey", "表单键已存在")),
            )
        }
        cmd.woTypeCode?.let { assertBindingCandidate(it, cmd.formKey) }
        defRepo.insert(cmd.formKey, cmd.name, cmd.category, cmd.description, cmd.woTypeCode, actor, now)
        audit.record(AuditEntry("FORM_CREATE", cmd.formKey, actor, buildJsonObject { put("woTypeCode", cmd.woTypeCode) }))
        return Objects.requireNonNull<FormDefRow>(defRepo.findByKey(cmd.formKey))
    }

    @Transactional(readOnly = true)
    fun require(formKey: String): FormDefRow =
        defRepo.findByKey(formKey)
            ?: throw KortexException(FormErrorCodes.FORM_DEF_NOT_FOUND, "表单不存在：$formKey")

    @Transactional(readOnly = true)
    fun list(
        page: Int,
        size: Int,
        category: String?,
        status: String?,
    ): Pair<List<FormDefRow>, Long> {
        val statusEnum = parseStatusFilter(status)
        val safePage = if (page < 1) 1 else page
        val safeSize = size.coerceIn(1, 200)
        return defRepo.list(safePage, safeSize, category, statusEnum)
    }

    /** 状态过滤解析（显式枚举臂——与 FormStatus.valueOf 同值域；非法值 42201 字段级收口） */
    private fun parseStatusFilter(status: String?): FormStatus? =
        when (status) {
            null -> {
                null
            }

            "DRAFT" -> {
                FormStatus.DRAFT
            }

            "PUBLISHED" -> {
                FormStatus.PUBLISHED
            }

            "DISABLED" -> {
                FormStatus.DISABLED
            }

            else -> {
                throw KortexException(
                    ErrorCodes.VALIDATION_FAILED,
                    "状态过滤值不合法：$status",
                    listOf(FieldIssue("status", "状态过滤值不合法（DRAFT/PUBLISHED/DISABLED）")),
                )
            }
        }

    @Transactional(readOnly = true)
    fun getDetail(formKey: String): FormDetailView {
        val def = require(formKey)
        val bizPrefix = def.woTypeCode?.let { woTypePort.get(it)?.prefix }
        val rows = fieldRepo.listByFormKey(formKey, includeDeprecated = false)
        val schemaReady =
            if (rows.isEmpty()) {
                false
            } else {
                val bindings = bindingRepo.listByFormKey(formKey).associateBy { it.fieldKey }
                val columnFields = rows.filter { it.dataType != FieldKeySpecs.DATA_TYPE_SUBTABLE }
                val entries = tableRegistry.entriesOf(bindings.values.map { it.tableName }.distinct()).associateBy { it.tableName }
                columnFields.all { row ->
                    val binding = bindings[row.fieldKey]
                    binding != null && entries[binding.tableName]?.status == TableStatus.ACTIVE
                }
            }
        return FormDetailView(def, bizPrefix, schemaReady)
    }

    @Transactional
    fun updateMeta(
        formKey: String,
        cmd: MetaUpdateCmd,
    ): FormDefRow {
        val def = require(formKey)
        val actor = ActorContext.require().username
        val now = OffsetDateTime.now(ZoneOffset.UTC)
        val nextName = cmd.name ?: def.name
        if (nextName.isBlank()) {
            throw KortexException(ErrorCodes.VALIDATION_FAILED, "表单名称不可为空", listOf(FieldIssue("name", "表单名称不可为空")))
        }
        val updated =
            defRepo.updateMeta(
                def.id,
                cmd.expectedVersion,
                nextName,
                cmd.description ?: def.description,
                cmd.category ?: def.category,
                actor,
                now,
            )
        if (!updated) {
            throw KortexException(FormErrorCodes.FORM_VERSION_CONFLICT, "表单已被并发修改，请刷新后重试（version=${cmd.expectedVersion}）")
        }
        audit.record(AuditEntry("FORM_META_UPDATE", formKey, actor, buildJsonObject { put("expectedVersion", cmd.expectedVersion) }))
        return Objects.requireNonNull<FormDefRow>(defRepo.findByKey(formKey))
    }

    /** 绑定/换绑唯一入口（置空 = 解绑，仅草稿态）；四守卫 = 目标启用 ∧ 限二/三级 ∧ 未被占用 ∧ UQ 单值 */
    @Transactional
    fun changeBinding(
        formKey: String,
        typeCode: String?,
    ): FormDefRow {
        val def = require(formKey)
        val actor = ActorContext.require().username
        val now = OffsetDateTime.now(ZoneOffset.UTC)
        if (typeCode == null) {
            FormStateMachine.assertCan(def.status, FormEvent.UNBIND)
            requireCas(
                defRepo.casChangeBinding(def.id, def.versionNo, null, actor, now),
                FormErrorCodes.FORM_VERSION_CONFLICT,
                "表单已被并发修改，请刷新后重试",
            )
            audit.record(AuditEntry("FORM_BINDING_CHANGE", formKey, actor, buildJsonObject { put("woTypeCode", "") }))
            return Objects.requireNonNull<FormDefRow>(defRepo.findByKey(formKey))
        }
        assertBindingCandidate(typeCode, formKey)
        requireCas(
            defRepo.casChangeBinding(def.id, def.versionNo, typeCode, actor, now),
            FormErrorCodes.FORM_VERSION_CONFLICT,
            "表单已被并发修改，请刷新后重试",
        )
        audit.record(AuditEntry("FORM_BINDING_CHANGE", formKey, actor, buildJsonObject { put("woTypeCode", typeCode) }))
        return Objects.requireNonNull<FormDefRow>(defRepo.findByKey(formKey))
    }

    /** 草稿废弃（逻辑删除 + 清绑定；仅 DRAFT——已发布请停用） */
    @Transactional
    fun discard(formKey: String) {
        val def = require(formKey)
        FormStateMachine.assertCan(def.status, FormEvent.DISCARD)
        val actor = ActorContext.require().username
        val now = OffsetDateTime.now(ZoneOffset.UTC)
        requireCas(defRepo.markDeleted(def.id, def.versionNo, actor, now), FormErrorCodes.FORM_VERSION_CONFLICT, "表单已被并发修改，请刷新后重试")
        audit.record(AuditEntry("FORM_DISCARD", formKey, actor))
    }

    /** 绑定候选校验（40422 守卫族在 form；40428 节点不存在随子域归位 wotype） */
    private fun assertBindingCandidate(
        typeCode: String,
        selfFormKey: String,
    ) {
        val node =
            woTypePort.get(typeCode)
                ?: throw KortexException(WoTypeErrorCodes.WOTYPE_NOT_FOUND, "工单类型节点不存在：$typeCode")
        if (node.level < 2) {
            throw KortexException(FormErrorCodes.WOTYPE_BINDING_GUARD, "绑定节点限二级/三级（当前 ${node.level} 级）：$typeCode")
        }
        if (node.status != WoTypeStatus.ENABLED) {
            throw KortexException(FormErrorCodes.WOTYPE_BINDING_GUARD, "绑定节点已停用：$typeCode")
        }
        defRepo.findByWoTypeCode(typeCode)?.let { holder ->
            if (holder.formKey != selfFormKey) {
                throw KortexException(
                    FormErrorCodes.WOTYPE_BINDING_GUARD,
                    "工单类型已被表单 ${holder.formKey}（${holder.name}）绑定",
                )
            }
        }
    }
}
