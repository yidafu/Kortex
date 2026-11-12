package dev.yidafu.kortex.design.modeling.form.core.widget

import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.design.modeling.form.core.FormErrorCodes
import dev.yidafu.kortex.design.modeling.form.domain.repository.FormFieldRepository
import dev.yidafu.kortex.design.modeling.form.domain.repository.FormWidgetRepository
import dev.yidafu.kortex.design.modeling.form.domain.table.FormWidgetRow
import dev.yidafu.kortex.design.modeling.form.domain.table.WidgetSource
import dev.yidafu.kortex.design.modeling.form.domain.table.WidgetStatus
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

/*
 * 组件注册表查询门面（D20；表单域 §2.4-1/§2.7.2——原仓 454 行准 god class 的读面半壁）：
 * 写路径（register/update/changeStatus + 三来源策略）随 C1；A2 = 种子驱动的查询面。
 */

@Service
class WidgetRegistryService(
    private val repo: FormWidgetRepository,
    private val fieldRepo: FormFieldRepository,
) {
    @Transactional(readOnly = true)
    @Suppress("LongParameterList") // 查询门面过滤面（契约 query 参数直传）
    fun list(
        page: Int,
        size: Int,
        source: WidgetSource?,
        status: WidgetStatus?,
        category: String?,
        keyword: String?,
    ): Pair<List<FormWidgetRow>, Long> {
        val safePage = if (page < 1) 1 else page
        val safeSize = size.coerceIn(1, 200)
        return repo.list(safePage, safeSize, source, status, category, keyword)
    }

    @Transactional(readOnly = true)
    fun get(widgetKey: String): FormWidgetRow =
        repo.findByKey(widgetKey)
            ?: throw KortexException(FormErrorCodes.FORM_WIDGET_NOT_FOUND, "组件类型不存在：$widgetKey")

    @Transactional(readOnly = true)
    fun findEnabled(widgetKey: String): FormWidgetRow? = repo.findByKey(widgetKey)?.takeIf { it.status == WidgetStatus.ENABLED }

    /** 详情 + 引用反查（含废弃行 = 历史引用仍可见；FormWidgetDetail 供给） */
    @Transactional(readOnly = true)
    fun detail(widgetKey: String): Pair<FormWidgetRow, List<Pair<String, String>>> {
        val row = get(widgetKey)
        return row to fieldRepo.referencesOfWidget(widgetKey)
    }

    /** 默认组件解析（渲染降级）：精确 dict_structure 匹配优先、NULL 通用条目兜底（§5.4 作用域语义） */
    @Transactional(readOnly = true)
    fun resolveDefault(
        dataType: String,
        dictStructure: String?,
    ): FormWidgetRow? =
        repo
            .listEnabled()
            .filter { it.defaultFor?.contains(dataType) == true }
            .let { candidates ->
                candidates.firstOrNull { it.dictStructure == dictStructure }
                    ?: candidates.firstOrNull { it.dictStructure == null }
            }
}
