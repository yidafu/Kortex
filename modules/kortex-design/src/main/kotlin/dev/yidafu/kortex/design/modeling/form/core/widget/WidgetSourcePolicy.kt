package dev.yidafu.kortex.design.modeling.form.core.widget

import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.design.modeling.form.core.FormErrorCodes
import dev.yidafu.kortex.design.modeling.form.domain.table.WidgetSource
import kotlinx.serialization.json.JsonElement

/*
 * 组件三来源可改性策略（表单域 §2.4-2 Strategy；M03 §3.7 管理边界三分支逐字保留——
 * BUILTIN 结构列锁定 / CUSTOM 全量可改（widget_key 除外） / PLUGIN 仅 sort_no）。
 * 替代原仓 WidgetRegistryService.update:156-168 三分支 when + lockedFields(withMetadata) 布尔分叉。
 */

/** 更新指令（web 层 Wire → Domain 映射目标；null = 列未出现——载体全 nullable 无缺省参，与「可改但置空」无歧义） */
data class UpdateWidgetCommand(
    val name: String?,
    val description: String?,
    val icon: String?,
    val category: String?,
    val sortNo: Int?,
    val dataTypes: List<String>?,
    val defaultFor: List<String>?,
    val dictStructure: String?,
    val configSchema: JsonElement?,
    val renderer: String?,
    val version: Long,
)

/** 来源更新策略（越界列拒绝 40920 WIDGET_SOURCE_FIELD_LOCKED，message 内插越界列清单） */
interface WidgetSourcePolicy {
    val source: WidgetSource

    fun assertUpdatable(cmd: UpdateWidgetCommand)
}

/** BUILTIN：结构列锁定（dataTypes/defaultFor/dictStructure/configSchema/renderer 随平台 seed 演进），元数据可改 */
object BuiltinSourcePolicy : WidgetSourcePolicy {
    override val source = WidgetSource.BUILTIN

    override fun assertUpdatable(cmd: UpdateWidgetCommand) {
        rejectLocked(
            lockedFields(cmd, withMetadata = false),
            "BUILTIN 组件结构列锁定（随平台 seed 演进），越界列：",
        )
    }
}

/** CUSTOM：全量可改（widget_key 除外——键即行锚，契约载荷不含变更面） */
object CustomSourcePolicy : WidgetSourcePolicy {
    override val source = WidgetSource.CUSTOM

    override fun assertUpdatable(cmd: UpdateWidgetCommand) = Unit
}

/** PLUGIN：仅 sort_no（结构列与元数据随描述符同步，管理面唯一可改列） */
object PluginSourcePolicy : WidgetSourcePolicy {
    override val source = WidgetSource.PLUGIN

    override fun assertUpdatable(cmd: UpdateWidgetCommand) {
        rejectLocked(
            lockedFields(cmd, withMetadata = true),
            "PLUGIN 组件结构列与元数据随描述符同步，管理面仅 sort_no；越界列：",
        )
    }
}

/** 按来源取策略（三实现封闭映射——来源枚举封闭集同型） */
fun policyOf(source: WidgetSource): WidgetSourcePolicy =
    when (source) {
        WidgetSource.BUILTIN -> BuiltinSourcePolicy
        WidgetSource.CUSTOM -> CustomSourcePolicy
        WidgetSource.PLUGIN -> PluginSourcePolicy
    }

/** 来源锁定列检查：出现即越界（withMetadata = 连元数据全锁——PLUGIN 臂；sort_no 两臂均放行） */
private fun lockedFields(
    cmd: UpdateWidgetCommand,
    withMetadata: Boolean,
): List<String> =
    buildList {
        if (withMetadata) {
            if (cmd.name != null) add("name")
            if (cmd.description != null) add("description")
            if (cmd.icon != null) add("icon")
            if (cmd.category != null) add("category")
        }
        if (cmd.dataTypes != null) add("dataTypes")
        if (cmd.defaultFor != null) add("defaultFor")
        if (cmd.dictStructure != null) add("dictStructure")
        if (cmd.configSchema != null) add("configSchema")
        if (cmd.renderer != null) add("renderer")
    }

/** 越界更新拒绝（40920；messagePrefix 由调用方组装、越界列清单内插） */
private fun rejectLocked(
    locked: List<String>,
    messagePrefix: String,
) {
    if (locked.isNotEmpty()) {
        throw KortexException(FormErrorCodes.WIDGET_SOURCE_FIELD_LOCKED, messagePrefix + locked.joinToString(","))
    }
}
