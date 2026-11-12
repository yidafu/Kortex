package dev.yidafu.kortex.design.dict.core

import dev.yidafu.kortex.design.modeling.form.domain.repository.FormFieldRepository
import org.springframework.stereotype.Component

/*
 * 字典引用探针实现（kx_form_field.dict_key → (formKey, fieldKey)——停用提示清单数据源；
 * dict 子域不反向依赖 form 仓：探针接口在 dict/core，实现在 form 侧数据面就近装配）。
 */
@Component
class FormDictReferenceProbe(
    private val formFieldRepository: FormFieldRepository,
) : DictReferenceProbe {
    override fun referencesOfDict(dictKey: String): List<Pair<String, String>> = formFieldRepository.referencesOfDict(dictKey)
}
