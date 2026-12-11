package dev.yidafu.kortex.design.modeling.form.infra.bridge

import dev.yidafu.kortex.design.dict.core.DictReferenceProbe
import dev.yidafu.kortex.design.modeling.form.core.binding.FieldBindingService
import dev.yidafu.kortex.design.modeling.form.domain.repository.FormDefRepository
import dev.yidafu.kortex.design.modeling.form.domain.repository.FormFieldRepository
import dev.yidafu.kortex.design.modeling.table.core.port.FormBindingLookupPort
import dev.yidafu.kortex.design.wotype.core.WoTypeBoundFormDto
import dev.yidafu.kortex.design.wotype.core.port.WoTypeBoundFormPort
import org.springframework.stereotype.Component
import org.springframework.transaction.annotation.Transactional

/*
 * 兄弟子域端口的 form 侧实现族（模块化设计 §4.1「不拆模块、模块内收口」，批 2）：
 * table / dict / wotype 三个子域各自声明自己需要 form 的那一小块读面，实现在此就近装配。
 * 依赖方向因此恒为 form → {table, dict, wotype}，三个兄弟子域的 → form 反向 import 归零
 * （ArchUnit `DesignSubdomainDependencyTest` 全量无例外钉住）。
 *
 * 与 `RuntimeApiBridge` 同一落位惯例：infra/bridge = 本域对外提供端口实现的地方（跨模块走 kortex-api，
 * 模块内走兄弟子域的 module-internal 端口）。
 */

/** table 消费面：DDL 审核影响报告（表 → 引用绑定）+ M04 遗留聚合面（表单 → 引用表清单） */
@Component
class FormBindingLookupAdapter(
    private val bindingService: FieldBindingService,
) : FormBindingLookupPort {
    @Transactional(readOnly = true)
    override fun boundFieldCountsOfTable(tableName: String): Map<String, Int> =
        bindingService.impactOf(tableName).groupingBy { it.formKey }.eachCount()

    @Transactional(readOnly = true)
    override fun boundTableNamesOfForm(formKey: String): List<String> = bindingService.getBindings(formKey).map { it.tableName }.distinct()
}

/** dict 消费面：停用提示的引用清单（kx_form_field.dict_key → (formKey, fieldKey)） */
@Component
class FormDictReferenceAdapter(
    private val formFieldRepository: FormFieldRepository,
) : DictReferenceProbe {
    override fun referencesOfDict(dictKey: String): List<Pair<String, String>> = formFieldRepository.referencesOfDict(dictKey)
}

/** wotype 消费面：R10 表单单值绑定（kx_form_def.wo_type_code → 至多一条） */
@Component
class WoTypeBoundFormAdapter(
    private val formDefRepository: FormDefRepository,
) : WoTypeBoundFormPort {
    @Transactional(readOnly = true)
    override fun boundFormOf(typeCode: String): WoTypeBoundFormDto? =
        formDefRepository.findByWoTypeCode(typeCode)?.let { form ->
            WoTypeBoundFormDto(formKey = form.formKey, formName = form.name, status = form.status.name)
        }
}
