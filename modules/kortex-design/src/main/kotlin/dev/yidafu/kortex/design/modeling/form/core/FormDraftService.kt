package dev.yidafu.kortex.design.modeling.form.core

import dev.yidafu.kortex.common.actor.ActorContext
import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.design.modeling.form.core.binding.FieldBindingService
import dev.yidafu.kortex.design.modeling.form.core.spec.FieldSaveCmd
import dev.yidafu.kortex.design.modeling.form.core.state.FormEvent
import dev.yidafu.kortex.design.modeling.form.core.state.FormStateMachine
import dev.yidafu.kortex.design.modeling.form.domain.repository.FormDefRepository
import java.time.OffsetDateTime
import java.time.ZoneOffset
import kotlinx.serialization.json.JsonElement
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

/*
 * 设计器草稿单事务保存（fields / layout / bindings 三面写一次提交）：
 * 先做 fields/layout 纯校验（失败不推版本）→ 单次 kx_form_def.version_no CAS → 依次落字段/布局/绑定。
 * 绑定校验必须晚于字段落库（同事务内可见新字段行），任一步失败整体回滚——
 * 不产生「字段已存、绑定未存」的中间态，也不会因部分成功而让前端重试撞废弃键。
 */
data class FormDraftSaveCmd(
    val fields: List<FieldSaveCmd>,
    val layout: JsonElement?,
    val bindings: List<FieldBindingService.BindingCmd>?,
)

@Service
class FormDraftService(
    private val defRepo: FormDefRepository,
    private val fieldService: FormFieldService,
    private val layoutService: FormLayoutService,
    private val bindingService: FieldBindingService,
) {
    @Transactional(rollbackFor = [Exception::class])
    fun save(
        formKey: String,
        cmd: FormDraftSaveCmd,
    ) {
        val def =
            defRepo.findByKey(formKey) ?: throw KortexException(FormErrorCodes.FORM_DEF_NOT_FOUND, "表单不存在：$formKey")
        FormStateMachine.assertCan(def.status, FormEvent.EDIT_DRAFT)

        fieldService.validateFields(def, cmd.fields)
        cmd.layout?.let { layoutService.validateLayout(it) }

        val actor = ActorContext.require().username
        val now = OffsetDateTime.now(ZoneOffset.UTC)
        requireCas(
            defRepo.casDraftWrite(def.id, def.versionNo, actor, now),
            FormErrorCodes.FORM_VERSION_CONFLICT,
            "表单已被并发修改，请刷新后重试（version=${def.versionNo}）",
        )

        fieldService.applyFields(formKey, cmd.fields, actor, now)
        cmd.layout?.let { layoutService.applyLayout(formKey, it, actor, now) }
        cmd.bindings?.let { bindingService.saveBindingsWithinForm(formKey, it, actor, now) }
    }
}
