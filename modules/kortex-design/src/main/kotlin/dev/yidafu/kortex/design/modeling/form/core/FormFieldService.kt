package dev.yidafu.kortex.design.modeling.form.core

import dev.yidafu.kortex.common.actor.ActorContext
import dev.yidafu.kortex.common.api.ErrorCodes
import dev.yidafu.kortex.common.api.FieldIssue
import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.common.api.audit.AuditEntry
import dev.yidafu.kortex.common.api.audit.AuditRecorder
import dev.yidafu.kortex.design.modeling.form.core.event.FormDomainEvent
import dev.yidafu.kortex.design.modeling.form.core.snapshot.SnapshotAssembler
import dev.yidafu.kortex.design.modeling.form.core.spec.FieldKeySpecs
import dev.yidafu.kortex.design.modeling.form.core.spec.FieldSaveCmd
import dev.yidafu.kortex.design.modeling.form.core.spec.toSaveCmd
import dev.yidafu.kortex.design.modeling.form.core.state.FormEvent
import dev.yidafu.kortex.design.modeling.form.core.state.FormStateMachine
import dev.yidafu.kortex.design.modeling.form.domain.repository.FormDefRepository
import dev.yidafu.kortex.design.modeling.form.domain.repository.FormFieldRepository
import dev.yidafu.kortex.design.modeling.form.domain.repository.FormVersionRepository
import dev.yidafu.kortex.design.modeling.form.domain.table.FormDefRow
import dev.yidafu.kortex.design.modeling.form.domain.table.FormFieldRow
import dev.yidafu.kortex.message.api.OutboxPublisher
import java.time.OffsetDateTime
import java.time.ZoneOffset
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

/*
 * 字段行服务（原仓 saveFields 94 行五职拆小）：
 * saveFields 写序 = 谓词族前置（草稿拦一次）→ casDraftWrite 主锁 CAS（冲突 40922 整体回滚）
 * → 逐行 insert/update → 缺席行 markDeprecated（uk 含废弃行，键永不复用）→ 审计摘要。
 */

@Service
class FormFieldService(
    private val defRepo: FormDefRepository,
    private val fieldRepo: FormFieldRepository,
    private val versionRepo: FormVersionRepository,
    private val outbox: OutboxPublisher,
    private val audit: AuditRecorder,
) {
    @Transactional(readOnly = true)
    fun listFieldRows(formKey: String): List<FormFieldRow> {
        defRepo.findByKey(formKey) ?: throw KortexException(FormErrorCodes.FORM_DEF_NOT_FOUND, "表单不存在：$formKey")
        return fieldRepo.listByFormKey(formKey, includeDeprecated = true)
    }

    @Transactional
    fun saveFields(
        formKey: String,
        cmds: List<FieldSaveCmd>,
    ) {
        val def =
            defRepo.findByKey(formKey) ?: throw KortexException(FormErrorCodes.FORM_DEF_NOT_FOUND, "表单不存在：$formKey")
        FormStateMachine.assertCan(def.status, FormEvent.EDIT_DRAFT)
        validateFields(def, cmds)
        val actor = ActorContext.require().username
        val now = OffsetDateTime.now(ZoneOffset.UTC)
        requireCas(
            defRepo.casDraftWrite(def.id, def.versionNo, actor, now),
            FormErrorCodes.FORM_VERSION_CONFLICT,
            "表单已被并发修改，请刷新后重试（version=${def.versionNo}）",
        )
        applyFields(formKey, cmds, actor, now)
    }

    /**
     * 字段谓词族校验（草稿单事务保存复用；不写行、不推版本）：
     * 键/ dataType / 截止标记 / 废弃键复用 / 已发布 dataType 不可变。
     */
    internal fun validateFields(
        def: FormDefRow,
        cmds: List<FieldSaveCmd>,
    ) {
        val keyIssues = FieldKeySpecs.keyIssues(cmds)
        if (keyIssues.isNotEmpty()) {
            throw KortexException(ErrorCodes.VALIDATION_FAILED, "字段校验未通过（${keyIssues.size} 项）", keyIssues)
        }
        // dataType 封闭集同属参数校验族（42201）：保存期即拦，不拖到绑定列才报类型不相容
        val dataTypeIssues = FieldKeySpecs.dataTypeIssues(cmds)
        if (dataTypeIssues.isNotEmpty()) {
            throw KortexException(ErrorCodes.VALIDATION_FAILED, "字段 dataType 不合法（${dataTypeIssues.size} 项）", dataTypeIssues)
        }
        val deadlineIssues = FieldKeySpecs.deadlineIssues(cmds)
        if (deadlineIssues.isNotEmpty()) {
            throw KortexException(FormErrorCodes.FORM_DEADLINE_MARKER_INVALID, "截止时间标记非法（${deadlineIssues.size} 项）", deadlineIssues)
        }
        val existing = fieldRepo.listByFormKey(def.formKey, includeDeprecated = true)
        assertNoDeprecatedReuse(cmds, existing.associateBy { it.fieldKey })
        assertPublishedImmutability(def, cmds)
    }

    /** 字段行写入段（草稿单事务保存复用；调用方已持有事务与主锁）：逐行 upsert + 缺席置废弃 + 审计 */
    internal fun applyFields(
        formKey: String,
        cmds: List<FieldSaveCmd>,
        actor: String,
        now: OffsetDateTime,
    ) {
        val existing = fieldRepo.listByFormKey(formKey, includeDeprecated = true)
        val existingByKey = existing.associateBy { it.fieldKey }
        val cmdKeys = cmds.map { it.fieldKey }.toSet()
        for (cmd in cmds) {
            val current = existingByKey[cmd.fieldKey]
            if (current == null) {
                insertRow(formKey, cmd, actor, now)
            } else {
                updateRow(current, cmd, actor, now)
            }
        }
        val deprecatedKeys = existing.filter { !it.deprecated && it.fieldKey !in cmdKeys }.map { it.fieldKey }
        fieldRepo.markDeprecated(formKey, deprecatedKeys, actor, now)

        // 审计摘要（新增/废弃键计数，不塞全文）
        audit.record(
            AuditEntry(
                "FORM_FIELDS_SAVE",
                formKey,
                actor,
                buildJsonObject {
                    put("saved", cmds.size)
                    put("deprecated", deprecatedKeys.size)
                },
            ),
        )
    }

    /** 定稿 = 非空校验 + 标记 + FORM_FIELD_FINALIZED 入箱（Outbox 持久化档 MANDATORY） */
    @Transactional
    fun finalizeFields(formKey: String) {
        val def =
            defRepo.findByKey(formKey) ?: throw KortexException(FormErrorCodes.FORM_DEF_NOT_FOUND, "表单不存在：$formKey")
        FormStateMachine.assertCan(def.status, FormEvent.EDIT_DRAFT)
        val rows = fieldRepo.listByFormKey(formKey, includeDeprecated = false)
        if (rows.isEmpty()) {
            throw KortexException(ErrorCodes.VALIDATION_FAILED, "无字段可定稿：$formKey")
        }
        val deadlineIssues = FieldKeySpecs.deadlineIssues(rows.map { it.toSaveCmd() })
        if (deadlineIssues.isNotEmpty()) {
            throw KortexException(FormErrorCodes.FORM_DEADLINE_MARKER_INVALID, deadlineIssues.first().message, deadlineIssues)
        }
        val actor = ActorContext.require().username
        val now = OffsetDateTime.now(ZoneOffset.UTC)
        requireCas(
            defRepo.casFinalize(def.id, def.versionNo, actor, now),
            FormErrorCodes.FORM_VERSION_CONFLICT,
            "表单已被并发修改，请刷新后重试（version=${def.versionNo}）",
        )
        outbox.publish(FormDomainEvent.FormFieldFinalized(formKey, rows.size, actor).toKEvent())
        audit.record(
            AuditEntry(
                "FORM_FIELD_FINALIZED",
                formKey,
                actor,
                buildJsonObject { put("fieldCount", rows.size) },
            ),
        )
    }

    /** 废弃键复用拦截（uk 含废弃行——键永不复生） */
    private fun assertNoDeprecatedReuse(
        cmds: List<FieldSaveCmd>,
        existingByKey: Map<String, FormFieldRow>,
    ) {
        val reused = cmds.filter { existingByKey[it.fieldKey]?.deprecated == true }
        if (reused.isNotEmpty()) {
            throw KortexException(
                ErrorCodes.VALIDATION_FAILED,
                "已废弃字段键不可复用（改名 = 新增行）：${reused.map { it.fieldKey }}",
                reused.map { FieldIssue(it.fieldKey, "已废弃字段键不可复用") },
            )
        }
    }

    /** 已发布 dataType 不可变（42242；对 currentVersion 快照兜底，草稿期即拦） */
    private fun assertPublishedImmutability(
        def: FormDefRow,
        cmds: List<FieldSaveCmd>,
    ) {
        if (def.currentVersion == 0) return
        val publishedTypes =
            try {
                versionRepo
                    .findByVersion(def.formKey, def.currentVersion)
                    ?.let { row ->
                        SnapshotAssembler.fieldsOf(SnapshotAssembler.parse(row.snapshot))
                    }?.associate { it.fieldKey to it.dataType }
            } catch (ignored: Exception) {
                null
            } ?: return
        val conflicts = FieldKeySpecs.immutabilityConflicts(cmds, publishedTypes)
        if (conflicts.isNotEmpty()) {
            throw KortexException(
                FormErrorCodes.FORM_FIELD_IMMUTABLE,
                "已发布字段 dataType 不可变（${conflicts.size} 项冲突）",
                conflicts.map { (key, c) -> FieldIssue(key, "dataType 不可变：${c.first} → ${c.second}") },
            )
        }
    }

    private fun insertRow(
        formKey: String,
        cmd: FieldSaveCmd,
        actor: String,
        now: OffsetDateTime,
    ) {
        fieldRepo.insert(
            formKey = formKey,
            fieldKey = cmd.fieldKey,
            parentFieldKey = cmd.parentFieldKey,
            label = cmd.label,
            dataType = cmd.dataType,
            widget = cmd.widget,
            required = cmd.required,
            readonly = cmd.readonly,
            hidden = cmd.hidden,
            dictKey = cmd.dictKey,
            dictLeafOnly = cmd.dictLeafOnly,
            semanticRole = cmd.semanticRole,
            sensitivityLevel = cmd.sensitivityLevel,
            sortNo = cmd.sortNo,
            groupName = cmd.groupName,
            extJson = cmd.extJson,
            actor = actor,
            now = now,
        )
    }

    private fun updateRow(
        current: FormFieldRow,
        cmd: FieldSaveCmd,
        actor: String,
        now: OffsetDateTime,
    ) {
        fieldRepo.update(
            current.id,
            parentFieldKey = cmd.parentFieldKey,
            label = cmd.label,
            dataType = cmd.dataType,
            widget = cmd.widget,
            required = cmd.required,
            readonly = cmd.readonly,
            hidden = cmd.hidden,
            dictKey = cmd.dictKey,
            dictLeafOnly = cmd.dictLeafOnly,
            semanticRole = cmd.semanticRole,
            sensitivityLevel = cmd.sensitivityLevel,
            sortNo = cmd.sortNo,
            groupName = cmd.groupName,
            extJson = cmd.extJson,
            actor = actor,
            now = now,
        )
    }
}
