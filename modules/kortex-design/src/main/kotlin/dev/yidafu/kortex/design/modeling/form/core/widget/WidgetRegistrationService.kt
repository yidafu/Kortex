package dev.yidafu.kortex.design.modeling.form.core.widget

import dev.yidafu.kortex.common.actor.ActorContext
import dev.yidafu.kortex.common.api.ErrorCode
import dev.yidafu.kortex.common.api.ErrorCodes
import dev.yidafu.kortex.common.api.FieldIssue
import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.common.api.audit.AuditEntry
import dev.yidafu.kortex.common.api.audit.AuditRecorder
import dev.yidafu.kortex.design.modeling.form.core.FormErrorCodes
import dev.yidafu.kortex.design.modeling.form.core.requireCas
import dev.yidafu.kortex.design.modeling.form.core.spec.WidgetSpecs
import dev.yidafu.kortex.design.modeling.form.domain.repository.FormWidgetRepository
import dev.yidafu.kortex.design.modeling.form.domain.table.FormWidgetRow
import dev.yidafu.kortex.design.modeling.form.domain.table.WidgetStatus
import java.sql.SQLException
import java.time.OffsetDateTime
import java.time.ZoneOffset
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

/*
 * 组件注册表写路径（表单域 §2.4-1/§2.7.2；行为对齐原仓 WidgetRegistryService.kt:95-144/314-341 写半壁）：
 * register = 键校验 + 唯一预检 + dataType 封闭集（42238）+ 默认组件作用域唯一（42239）+ schema 形态（42240）
 *   + 23505 竞态分流；update = WidgetSourcePolicy.assertUpdatable（40920，§2.4-2）+ Specs 前置 + CAS；
 * changeStatus = DefaultDisableSpec（40921）+ CAS。查询门面见 WidgetRegistryService（双职责拆分）。
 * source 由服务端固定 CUSTOM（契约 FormWidgetRegister 不含来源面；PLUGIN 行走描述符装配，非本入口）。
 */

@Service
class WidgetRegistrationService(
    private val repo: FormWidgetRepository,
    private val audit: AuditRecorder,
) {
    @Transactional(rollbackFor = [Exception::class])
    fun register(cmd: RegisterWidgetCommand): FormWidgetRow {
        val actor = ActorContext.require().username
        val now = OffsetDateTime.now(ZoneOffset.UTC)
        if (cmd.name.isBlank()) {
            throw validationError("name", "组件名称不可为空")
        }
        assertIssues(WidgetSpecs.keyIssues(cmd.widgetKey), ErrorCodes.VALIDATION_FAILED)
        // 查重含全部来源行——BUILTIN/CUSTOM/PLUGIN 同键不可复用
        repo.findByKey(cmd.widgetKey)?.let {
            throw validationError("widgetKey", "widget_key 已存在：${cmd.widgetKey}")
        }
        val dataTypes = cmd.dataTypes.distinct()
        assertIssues(WidgetSpecs.dataTypeIssues(dataTypes, "dataTypes"), FormErrorCodes.WIDGET_DATATYPE_INVALID)
        val defaultFor = cmd.defaultFor.orEmpty().distinct()
        if (defaultFor.isNotEmpty()) {
            assertIssues(
                WidgetSpecs.defaultForIssues(defaultFor, dataTypes, cmd.dictStructure, cmd.widgetKey, repo.listWithDefault()),
                FormErrorCodes.WIDGET_DEFAULT_CONFLICT,
            )
        }
        assertIssues(WidgetSpecs.configSchemaIssues(cmd.configSchema), FormErrorCodes.WIDGET_CONFIG_SCHEMA_INVALID)
        // 23505 竞态分流（并发窗口败方）：预检与插入之间撞 uk_form_widget_key / uk_form_widget_default_<wire>
        try {
            repo.insertCustom(
                cmd.widgetKey,
                cmd.name.trim(),
                cmd.description,
                cmd.icon,
                cmd.category,
                cmd.sortNo,
                dataTypes,
                defaultFor.takeIf { it.isNotEmpty() },
                cmd.dictStructure,
                cmd.configSchema,
                cmd.renderer,
                actor,
                now,
            )
        } catch (dup: SQLException) {
            throw widgetUniqueConflictRethrow(dup, cmd.widgetKey)
        }
        audit.record(
            AuditEntry(
                "FORM_WIDGET_REGISTERED",
                cmd.widgetKey,
                actor,
                buildJsonObject {
                    put("dataTypes", dataTypes.joinToString(","))
                    if (defaultFor.isNotEmpty()) put("defaultFor", defaultFor.joinToString(","))
                },
            ),
        )
        return requireWidget(cmd.widgetKey)
    }

    /** 更新（F-M03-10-03）：来源可改性策略（40920）→ 结构列封闭集/作用域校验 → CAS（40902） */
    @Transactional(rollbackFor = [Exception::class])
    fun update(
        widgetKey: String,
        cmd: UpdateWidgetCommand,
    ): FormWidgetRow {
        val actor = ActorContext.require().username
        val now = OffsetDateTime.now(ZoneOffset.UTC)
        val row = requireWidget(widgetKey)
        policyOf(row.source).assertUpdatable(cmd)
        val dataTypes =
            cmd.dataTypes?.let { values ->
                values.distinct().also { distinct ->
                    assertIssues(WidgetSpecs.dataTypeIssues(distinct, "dataTypes"), FormErrorCodes.WIDGET_DATATYPE_INVALID)
                }
            }
        val effectiveDataTypes = dataTypes ?: row.dataTypes
        val effectiveDictStructure = cmd.dictStructure ?: row.dictStructure
        // 默认组件唯一性校验入口（42239）：除显式改 defaultFor 外，单独改 dictStructure 同样强制重跑——
        // dictStructure 变更会把既有 default_for 挪进新作用域，可制造双默认组件（resolveDefault 退化 firstOrNull）
        val defaultFor: List<String>? =
            when {
                cmd.defaultFor != null -> {
                    val distinct = cmd.defaultFor.distinct()
                    if (distinct.isNotEmpty()) {
                        assertIssues(
                            WidgetSpecs.defaultForIssues(
                                distinct,
                                effectiveDataTypes,
                                effectiveDictStructure,
                                widgetKey,
                                repo.listWithDefault(),
                            ),
                            FormErrorCodes.WIDGET_DEFAULT_CONFLICT,
                        )
                    }
                    distinct
                }

                cmd.dictStructure != null && !row.defaultFor.isNullOrEmpty() -> {
                    assertIssues(
                        WidgetSpecs.defaultForIssues(
                            row.defaultFor,
                            effectiveDataTypes,
                            effectiveDictStructure,
                            widgetKey,
                            repo.listWithDefault(),
                        ),
                        FormErrorCodes.WIDGET_DEFAULT_CONFLICT,
                    )
                    row.defaultFor
                }

                else -> {
                    null
                }
            }
        val schemaIssues = cmd.configSchema?.let(WidgetSpecs::configSchemaIssues)
        assertIssues(schemaIssues.orEmpty(), FormErrorCodes.WIDGET_CONFIG_SCHEMA_INVALID)
        // 更新撞唯一索引同口分流：改 defaultFor/dictStructure 的并发窗口败方撞 uk_form_widget_default_*
        val updated =
            try {
                repo.update(
                    widgetKey,
                    cmd.name,
                    cmd.description,
                    cmd.icon,
                    cmd.category,
                    cmd.sortNo,
                    dataTypes,
                    defaultFor,
                    cmd.dictStructure,
                    cmd.configSchema,
                    cmd.renderer,
                    cmd.version,
                    actor,
                    now,
                )
            } catch (dup: SQLException) {
                throw widgetUniqueConflictRethrow(dup, widgetKey)
            }
        requireCas(updated, ErrorCodes.VERSION_CONFLICT, "组件已被并发修改（version ${cmd.version} 已过期），请刷新后重试")
        audit.record(
            AuditEntry(
                "FORM_WIDGET_UPDATED",
                widgetKey,
                actor,
                buildJsonObject { put("version", cmd.version) },
            ),
        )
        return requireWidget(widgetKey)
    }

    /** 启用 / 停用（F-M03-10-04）：default_for 非空条目停用拒绝（40921）；停用不删；CAS（40902） */
    @Transactional(rollbackFor = [Exception::class])
    fun changeStatus(
        widgetKey: String,
        target: WidgetStatus,
        expectedVersion: Long,
    ): FormWidgetRow {
        val actor = ActorContext.require().username
        val now = OffsetDateTime.now(ZoneOffset.UTC)
        val row = requireWidget(widgetKey)
        if (target == WidgetStatus.DISABLED) {
            WidgetSpecs.defaultDisableIssue(row.defaultFor)?.let { issue ->
                throw KortexException(FormErrorCodes.WIDGET_DEFAULT_DISABLE_DENIED, issue.message, listOf(issue))
            }
        }
        requireCas(
            repo.updateStatus(widgetKey, target, expectedVersion, actor, now),
            ErrorCodes.VERSION_CONFLICT,
            "组件已被并发修改（version $expectedVersion 已过期），请刷新后重试",
        )
        audit.record(
            AuditEntry(
                if (target == WidgetStatus.ENABLED) "FORM_WIDGET_ENABLED" else "FORM_WIDGET_DISABLED",
                widgetKey,
                actor,
                buildJsonObject { put("status", target.name) },
            ),
        )
        return requireWidget(widgetKey)
    }

    private fun requireWidget(widgetKey: String): FormWidgetRow =
        repo.findByKey(widgetKey)
            ?: throw KortexException(FormErrorCodes.FORM_WIDGET_NOT_FOUND, "组件类型不存在：$widgetKey")

    private fun assertIssues(
        issues: List<FieldIssue>,
        error: ErrorCode,
    ) {
        if (issues.isNotEmpty()) {
            throw KortexException(error, issues.first().message, issues)
        }
    }

    private fun validationError(
        field: String,
        message: String,
    ): KortexException = KortexException(ErrorCodes.VALIDATION_FAILED, message, listOf(FieldIssue(field, message)))
}

/** 注册 CUSTOM 组件命令（契约 FormWidgetRegister 同构；source 由服务端固定 CUSTOM，载体不含） */
data class RegisterWidgetCommand(
    val widgetKey: String,
    val name: String,
    val description: String?,
    val icon: String?,
    val category: String?,
    val sortNo: Int,
    val dataTypes: List<String>,
    val defaultFor: List<String>?,
    val dictStructure: String?,
    val configSchema: JsonElement?,
    val renderer: String?,
)

/** uk_form_widget_default_ 部分唯一索引名前缀（V2 迁移逐 dataType 建索引） */
internal const val WIDGET_DEFAULT_INDEX_PREFIX = "uk_form_widget_default_"

/** uk_form_widget_key 键唯一索引名（V2 迁移） */
internal const val WIDGET_KEY_INDEX = "uk_form_widget_key"

/**
 * 23505 唯一约束分流（并发窗口败方收口；internal 直测位——workforce rethrowMapped 先例同款纯函数）：
 * 默认组件部分唯一索引 → 42239；键唯一索引 → 预检同形 42201；其余异常原样穿透。
 * PG 事务已中止不可续语句——调用方立即抛出不再执行本事务任何 SQL。
 */
internal fun widgetUniqueConflictRethrow(
    dup: SQLException,
    widgetKey: String,
): Exception {
    val messages =
        generateSequence<Throwable>(dup) { prev -> prev.cause?.takeUnless { it === prev } }
            .joinToString("\n") { it.message.orEmpty() }
    val defaultWire = Regex("$WIDGET_DEFAULT_INDEX_PREFIX(\\w+)").find(messages)?.groupValues?.get(1)
    return when {
        defaultWire != null -> {
            KortexException(
                FormErrorCodes.WIDGET_DEFAULT_CONFLICT,
                "dataType $defaultWire 的默认组件已被其它组件声明（同 dataType × 字典形态全表唯一），请刷新后重试",
                listOf(
                    FieldIssue(
                        "defaultFor",
                        "dataType $defaultWire 的默认组件已被其它组件声明（同 dataType × 字典形态全表唯一）",
                    ),
                ),
            )
        }

        messages.contains(WIDGET_KEY_INDEX) -> {
            KortexException(ErrorCodes.VALIDATION_FAILED, "widget_key 已存在：$widgetKey", listOf(FieldIssue("widgetKey", "widget_key 已存在")))
        }

        else -> {
            dup
        }
    }
}
