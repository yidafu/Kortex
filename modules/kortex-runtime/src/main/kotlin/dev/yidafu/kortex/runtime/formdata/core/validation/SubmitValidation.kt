package dev.yidafu.kortex.runtime.formdata.core.validation

import dev.yidafu.kortex.common.api.ErrorCode
import dev.yidafu.kortex.runtime.api.FormScriptContract
import dev.yidafu.kortex.runtime.api.PublishedSnapshot
import dev.yidafu.kortex.runtime.api.RowOpType
import dev.yidafu.kortex.runtime.api.SubmitPackage
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

/*
 * 提交校验管线（§4.3-25 Chain——M05 §4.2 规则链的 K2 换轨：HANDLER_CHECK → 视图权限装载
 * （PermissionSetProvider 端口）；VARIABLE_TARGET_GUARD 裁掉（无流程域）；P3.2 增三键求值两步
 * 〔60 默认值填充 / 65 计算重算——defaultValue → compute → validateScript 链序〕）。
 * 三态裁决：Pass / Strip[paths 渐进收窄] / Reject[code]；产出 = NormalizedSubmitSet。
 */

/** 提交视图权限集（§4.4 M05 去节点化——默认全可编辑，宿主/流程域注入收紧） */
data class SubmitView(
    /** 能否提交本单（isHandler 等价语义） */
    val canSubmit: Boolean = true,
    /** 可编辑路径集（空集 = 全可编辑——绿地缺省；含子表路径 `父键.子键`） */
    val editablePaths: Set<String> = emptySet(),
    /** 可编辑域严格模式（true = 越界 42292 拒；false = Strip 进 droppedFields） */
    val strictScope: Boolean = false,
    /** 子表行操作开关（逐级 add/delete/edit/import/primarySwitch） */
    val rowOperationFlags: Map<String, Set<RowOpType>> = emptyMap(),
    /** 篡改检测严格模式（默认 false——§4.3-25 TAMPER_DETECT 仅严格模式拒） */
    val strictTamperCheck: Boolean = false,
    /** 掩码策略（字段 → maskRuleKey；掩码值提交视同未修改——MASK_VALUE_STRIP） */
    val maskPolicy: Map<String, String> = emptyMap(),
    /** 敏感级 fail-open 掩码字段集 */
    val sensitiveFields: Set<String> = emptySet(),
)

/** 视图权限端口（E8 槽位——R12-a SpiRegistry 化缺省全可编辑；流程域表驱动实现替换） */
fun interface PermissionSetProvider {
    fun resolve(request: SubmitViewRequest): SubmitView
}

/** 视图装载请求（提交时点 + 单据锚 + 操作人） */
data class SubmitViewRequest(
    val trigger: dev.yidafu.kortex.runtime.api.FormDataWriteTrigger,
    val businessKey: String?,
    val actor: String,
)

/** 三态裁决（Pass / Strip / Reject——§4.3-25） */
sealed interface SubmitVerdict {
    data object Pass : SubmitVerdict

    data class Strip(
        val paths: List<String>,
    ) : SubmitVerdict

    data class Reject(
        val code: ErrorCode,
        val message: String,
    ) : SubmitVerdict
}

/** 校验规则 SPI（注册表有序执行；与发布校验链同构——两链共用「规则注册表 + order + issue 聚合」形态） */
interface SubmitRule {
    val order: Int

    fun validate(
        snapshot: PublishedSnapshot,
        pkg: SubmitPackage,
        state: SubmitState,
    ): SubmitVerdict
}

/** 提交管线累积态（规则间通信：视图 + 渐进收窄的存活键集 + 当前树投影） */
@Suppress("LongParameterList") // 管线累积态 = 提交包四段投影 + 视图/触发面/当前树（规则通信总线——收对象只加解包层）
class SubmitState(
    /** 提交视图（PermissionSetProvider 装配——规则消费） */
    val view: SubmitView,
    /** 提交时点（创建/更新——规则按触发面分支，免每态重建规则链） */
    val trigger: dev.yidafu.kortex.runtime.api.FormDataWriteTrigger,
    /** 存活主字段键 → 值（Strip 从此摘除） */
    val mainValues: MutableMap<String, JsonElement>,
    /** 存活子表容器 → 行集（行 = 列键 → 值 + rowId） */
    val subtableRows: MutableMap<String, MutableList<SubmitState.SubmitRow>>,
    /** 清值显式清单 */
    val clearedKeys: MutableList<String>,
    /** 行操作声明（DELETE → deletes 映射源） */
    val rowOperations: List<dev.yidafu.kortex.runtime.api.RowOperationRequest>,
    /** 被丢弃字段路径（非严格 Strip 显式差异报告） */
    val droppedFields: MutableList<String>,
    /** 当前数据树投影（更新时点——篡改检测/必填合并判定源；创建时点 = 空树） */
    val currentTree: JsonObject,
) {
    data class SubmitRow(
        val rowId: Long?,
        val cells: MutableMap<String, JsonElement>,
    )
}

/** 提交校验器（规则注册表有序执行 → 归一化 NormalizedSubmitSet） */
class SubmitValidator(
    private val permissionProvider: PermissionSetProvider,
    rules: List<SubmitRule>,
) {
    private val ordered: List<SubmitRule> = rules.sortedBy { it.order }

    fun validate(
        snapshot: PublishedSnapshot,
        pkg: SubmitPackage,
        viewRequest: SubmitViewRequest,
    ): SubmitValidationOutcome {
        val view = permissionProvider.resolve(viewRequest)
        val state = initialStateOf(pkg, view, viewRequest.trigger)
        ordered.forEach { rule ->
            when (val verdict = rule.validate(snapshot, pkg, state)) {
                SubmitVerdict.Pass -> {
                    Unit
                }

                is SubmitVerdict.Strip -> {
                    verdict.paths.forEach { path -> strip(state, path) }
                }

                is SubmitVerdict.Reject -> {
                    throw dev.yidafu.kortex.common.api
                        .KortexException(verdict.code, verdict.message)
                }
            }
        }
        return SubmitValidationOutcome(view, normalize(snapshot, state))
    }

    private fun initialStateOf(
        pkg: SubmitPackage,
        view: SubmitView,
        trigger: dev.yidafu.kortex.runtime.api.FormDataWriteTrigger,
    ): SubmitState =
        SubmitState(
            view = view,
            trigger = trigger,
            mainValues = pkg.fields.main.toMutableMap(),
            subtableRows =
                pkg.fields.subtables
                    .associate { sub ->
                        sub.key to
                            sub.rows
                                .map { row ->
                                    val rowId =
                                        row["rowId"]?.let {
                                            (it as? kotlinx.serialization.json.JsonPrimitive)
                                                ?.content
                                                ?.toLongOrNull()
                                        }
                                    SubmitState.SubmitRow(rowId, row.filterKeys { it != "rowId" }.toMutableMap())
                                }.toMutableList()
                    }.toMutableMap(),
            clearedKeys = pkg.fields.clearedKeys.toMutableList(),
            rowOperations = pkg.rowOperations,
            droppedFields = mutableListOf(),
            currentTree = JsonObject(emptyMap()),
        )

    private fun strip(
        state: SubmitState,
        path: String,
    ) {
        val dot = path.indexOf('.')
        if (dot < 0) {
            if (state.mainValues.remove(path) != null) state.droppedFields.add(path)
        } else {
            val container = path.substring(0, dot)
            val column = path.substring(dot + 1)
            state.subtableRows[container]?.forEach { row -> row.cells.remove(column) }
            state.droppedFields.add(path)
        }
    }

    /** 归一化（存活键 → 绑定表列写集；行操作 DELETE → deletes；未绑定字段不产写） */
    private fun normalize(
        snapshot: PublishedSnapshot,
        state: SubmitState,
    ): dev.yidafu.kortex.runtime.api.NormalizedSubmitSet {
        val bindingByField = snapshot.bindings.associateBy { it.fieldKey }
        val fieldByKey = snapshot.fields.associateBy { it.fieldKey }
        val mainWrites = mutableListOf<dev.yidafu.kortex.runtime.api.ColumnWrite>()
        state.mainValues.forEach { (key, value) ->
            val binding = bindingByField[key] ?: return@forEach
            if (fieldByKey[key]?.parentFieldKey == null) {
                mainWrites.add(
                    dev.yidafu.kortex.runtime.api
                        .ColumnWrite(binding.tableName, binding.columnName, value),
                )
            }
        }
        state.clearedKeys.forEach { key ->
            val binding = bindingByField[key] ?: return@forEach
            mainWrites.add(
                dev.yidafu.kortex.runtime.api
                    .ColumnWrite(binding.tableName, binding.columnName, kotlinx.serialization.json.JsonNull),
            )
        }
        val subWrites = mutableListOf<dev.yidafu.kortex.runtime.api.SubtableWriteSet>()
        state.subtableRows.forEach { (container, rows) ->
            // 子表定位：容器绑定（容器字段绑其表）优先，回退子字段任一绑定的表
            val resolvedTable =
                bindingByField[container]?.tableName
                    ?: fieldByKey[container]?.let { containerField ->
                        snapshot.fields.firstOrNull { it.parentFieldKey == containerField.fieldKey }?.let { child ->
                            bindingByField[child.fieldKey]?.tableName
                        }
                    }
                    ?: return@forEach
            val upserts =
                rows.map { row ->
                    dev.yidafu.kortex.runtime.api.RowUpsert(
                        rowId = row.rowId,
                        cells =
                            kotlinx.serialization.json.JsonObject(
                                row.cells
                                    .mapNotNull { (key, value) ->
                                        bindingByField[key]?.let { b -> b.columnName to value }
                                    }.toMap(),
                            ),
                    )
                }
            val deletes =
                state.rowOperations
                    .filter { it.subtableKey == container && it.op == RowOpType.DELETE }
                    .flatMap { it.rowIds }
            if (upserts.isNotEmpty() || deletes.isNotEmpty()) {
                subWrites.add(
                    dev.yidafu.kortex.runtime.api
                        .SubtableWriteSet(resolvedTable, upserts, deletes),
                )
            }
        }
        return dev.yidafu.kortex.runtime.api
            .NormalizedSubmitSet(mainWrites, subWrites, state.droppedFields.toList())
    }
}

/** 校验产出（视图回显 + 归一化提交集） */
data class SubmitValidationOutcome(
    val view: SubmitView,
    val normalized: dev.yidafu.kortex.runtime.api.NormalizedSubmitSet,
)

/** 缺省视图权限（全可编辑——绿地语义；R12-a 槽位缺省链） */
object GreenFieldPermissionProvider : PermissionSetProvider {
    override fun resolve(request: SubmitViewRequest): SubmitView = SubmitView()
}

/** 脚本三键（extJson 键名——契约单源 kortex-api FormScriptContract〔E6〕，跨模块不引设计域） */
object RuntimeScriptKeys {
    const val VALIDATE = FormScriptContract.VALIDATE
    const val COMPUTE = FormScriptContract.COMPUTE
    const val DEFAULT_VALUE = FormScriptContract.DEFAULT_VALUE
}
