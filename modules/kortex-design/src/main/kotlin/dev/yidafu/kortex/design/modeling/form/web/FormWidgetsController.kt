package dev.yidafu.kortex.design.modeling.form.web

import dev.yidafu.kortex.common.api.ErrorCodes
import dev.yidafu.kortex.common.api.FieldIssue
import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.design.api.model.FormWidgetDetail
import dev.yidafu.kortex.design.api.model.FormWidgetPage
import dev.yidafu.kortex.design.api.model.FormWidgetRegister
import dev.yidafu.kortex.design.api.model.FormWidgetUpdate
import dev.yidafu.kortex.design.api.model.StatusChangeRequest
import dev.yidafu.kortex.design.api.rest.FormWidgetsApi
import dev.yidafu.kortex.design.modeling.form.core.widget.WidgetRegistryService
import dev.yidafu.kortex.design.modeling.form.domain.table.WidgetSource
import dev.yidafu.kortex.design.modeling.form.domain.table.WidgetStatus
import dev.yidafu.kortex.design.modeling.form.web.mapper.toDetail
import dev.yidafu.kortex.design.modeling.form.web.mapper.toWire
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.RestController

/*
 * /form-widgets 族（D20 注册表读面；A2 = GET 2 端点，写面〔注册/更新/启停 + 三来源策略〕随 C1）。
 */

@RestController
class FormWidgetsController(
    private val registry: WidgetRegistryService,
) : FormWidgetsApi {
    override fun listFormWidgets(
        page: Int,
        size: Int,
        source: String?,
        status: String?,
        category: String?,
        keyword: String?,
    ): ResponseEntity<FormWidgetPage> {
        val sourceEnum =
            source?.let { s -> runCatching { WidgetSource.valueOf(s) }.getOrElse { throw invalidFilter("source", s) } }
        val statusEnum =
            status?.let { s -> runCatching { WidgetStatus.valueOf(s) }.getOrElse { throw invalidFilter("status", s) } }
        val (rows, total) = registry.list(page, size, sourceEnum, statusEnum, category, keyword)
        val safePage = if (page < 1) 1 else page
        val safeSize = size.coerceIn(1, 200)
        return ResponseEntity.ok(
            FormWidgetPage(
                items = rows.map { it.toWire() },
                page = safePage,
                propertySize = safeSize,
                total = total,
                totalPages = if (total == 0L) 0 else ((total + safeSize - 1) / safeSize).toInt(),
            ),
        )
    }

    override fun getFormWidget(widgetKey: String): ResponseEntity<FormWidgetDetail> {
        val (row, references) = registry.detail(widgetKey)
        return ResponseEntity.ok(row.toDetail(references))
    }

    // ---- 写面：随 C1（WidgetRegistrationService + 三来源策略），50101 占位 ----

    override fun registerFormWidget(
        formWidgetRegister: FormWidgetRegister,
        idempotencyKey: String?,
    ): ResponseEntity<FormWidgetDetail> = throw KortexException(ErrorCodes.NOT_IMPLEMENTED, "组件注册写面随 C1 批实现（WidgetRegistrationService）")

    override fun updateFormWidget(
        widgetKey: String,
        formWidgetUpdate: FormWidgetUpdate,
    ): ResponseEntity<FormWidgetDetail> = throw KortexException(ErrorCodes.NOT_IMPLEMENTED, "组件更新写面随 C1 批实现（WidgetSourcePolicy）")

    override fun changeFormWidgetStatus(
        widgetKey: String,
        statusChangeRequest: StatusChangeRequest,
    ): ResponseEntity<FormWidgetDetail> = throw KortexException(ErrorCodes.NOT_IMPLEMENTED, "组件启停随 C1 批实现（DefaultDisableSpec 40921）")

    private fun invalidFilter(
        field: String,
        value: String,
    ): KortexException =
        KortexException(
            ErrorCodes.VALIDATION_FAILED,
            "过滤值不合法：$value",
            listOf(FieldIssue(field, "过滤值不合法（$field）")),
        )
}
