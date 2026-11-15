package dev.yidafu.kortex.design.modeling.form.core.publish

import dev.yidafu.kortex.design.api.model.NodeBindingView
import dev.yidafu.kortex.design.modeling.form.core.snapshot.SnapshotBlock
import dev.yidafu.kortex.design.modeling.form.core.snapshot.SnapshotField
import dev.yidafu.kortex.design.modeling.form.domain.table.FieldBindingRow
import dev.yidafu.kortex.design.modeling.form.domain.table.FormDefRow
import dev.yidafu.kortex.design.modeling.form.domain.table.FormFieldRow
import dev.yidafu.kortex.design.modeling.form.domain.table.FormTableGroupRow
import dev.yidafu.kortex.design.modeling.form.domain.table.FormWidgetRow
import dev.yidafu.kortex.design.modeling.table.domain.table.TableRegistryRow
import dev.yidafu.kortex.design.wotype.domain.table.WoTypeRow
import dev.yidafu.kortex.dispatch.api.DispatchDslSpec

/*
 * 发布校验链 SPI（表单域 §2.4-5 责任链 + §2.7.3 链表）：
 * Spring 注入 List<FormPublishCheck>，order 为运行时唯一排序权威（M03 §4.6 编号沿语义供前端检索定位）；
 * issue 聚合顺序不变、ERROR 一票否决 published=false / WARN 放行进结果（R15 §8.1 修正；HTTP 200 不抛错）。
 * A2 落 #1/#2/#3·4/#5/#7/#8/#10/#11/#12；#6 字典引用随 C1（dict 子域）、#9 脚本试算随 A3（P3.1）。
 */

/** 发布校验 issue（与线格式 PublishIssue 同构；checkId = M03 §4.6 编号字符串；step/tableName/blockKey/nodeKey = R15 §8.1 issue 定位扩展——定位面随 R15-5 前端消费） */
data class PublishIssueValue(
    val checkId: String,
    val level: String,
    val fieldKey: String?,
    val message: String,
    val step: String? = null,
    val tableName: String? = null,
    val blockKey: String? = null,
    val nodeKey: String? = null,
) {
    companion object {
        /** WARN 放行词表值（R15-4 §8.1——ERROR 一票否决 / WARN 放行进结果；publish 闸按 level 过滤） */
        const val LEVEL_WARN = "WARN"

        fun error(
            checkId: String,
            message: String,
            fieldKey: String? = null,
        ): PublishIssueValue = PublishIssueValue(checkId, "ERROR", fieldKey, message)
    }
}

/** 校验上下文（对草稿现态只读；惰性成员由 publish 编排注入） */
@Suppress("LongParameterList") // 上下文一次性装配（§2.4-5 PublishContext 既定形态）
class PublishContext(
    val def: FormDefRow,
    val rows: List<FormFieldRow>,
    val bindings: List<FieldBindingRow>,
    val tableEntries: List<TableRegistryRow>,
    val woType: WoTypeRow?,
    val woTypeLaunchable: Boolean,
    val enabledWidget: (String) -> FormWidgetRow?,
    /** 上版快照扁平字段集（currentVersion=0 或解析失败 → null；#2 兜底用） */
    val previousFields: List<SnapshotField>?,
    /** 块目录（layout blocks 段预载投影——#13 块归属 + 快照 blocks 成员同源，R13） */
    val blocks: List<SnapshotBlock>,
    /** 表组草稿行（R15-2——#16/#17 消费；空 = 独立表单零回归口径，两检查同跳过） */
    val tableGroup: List<FormTableGroupRow> = emptyList(),
    /** 流程草稿 userTask 键序（R15-3——#18/#19 未绑臂判定锚；未绑流程 = 空集） */
    val userTasks: List<String> = emptyList(),
    /** 节点绑定草稿集（R15-3——#18 消费；未绑流程 = 空集） */
    val nodeBindings: List<NodeBindingView> = emptyList(),
    /** 节点分派草稿集（R15-3——#19 消费，DispatchDslSpec 单源载体；未绑流程 = 空集） */
    val nodeDispatchSpecs: List<DispatchDslSpec> = emptyList(),
)

interface FormPublishCheck {
    val order: Int

    fun check(ctx: PublishContext): List<PublishIssueValue>
}
