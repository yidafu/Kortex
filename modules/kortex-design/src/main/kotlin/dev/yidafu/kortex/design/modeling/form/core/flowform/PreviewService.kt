package dev.yidafu.kortex.design.modeling.form.core.flowform

import dev.yidafu.kortex.design.modeling.form.core.snapshot.SnapshotBlock
import dev.yidafu.kortex.design.modeling.form.domain.repository.FormFieldRepository
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

/*
 * 设计态按节点预览（R15 §10.4/§12.1#14——结构段裁剪 + 可见/可编辑块投影；不落库不走运行态权限）：
 * viewMode 词表 START / TASK / HISTORY（空 = START 发起语义）——START = 全块可见全编辑；
 * HISTORY = 全块可见零编辑；TASK = 仅 nodeKey 绑定块可见，editableBlockKeys = 其中 EDIT 块。
 * nodeKey 不在绑定集（或未绑流程）= 空投影诚实降级（前端空态注记）。
 * 样例数据 = 空 object（当前草稿值投影一期空态——表单尚未有运行态值，§10.4 空态注记）。
 */

/** 预览投影（§12.1#14 PreviewView wire 逐字段同构——core 载体） */
data class PreviewValue(
    val formKey: String,
    val nodeKey: String?,
    val viewMode: String?,
    /** 可见块序（块目录声明序） */
    val visibleBlocks: List<SnapshotBlock>,
    val editableBlockKeys: List<String>,
    /** 裁剪后结构段（fields + blocks 投影 JSON——未绑定块不下发） */
    val schema: JsonElement?,
    /** 样例数据（一期空 object——运行态草稿值随 R15-6 详情渲染接入） */
    val sampleData: JsonElement?,
)

@Service
class PreviewService(
    private val readService: FlowFormReadService,
    private val fieldRepo: FormFieldRepository,
) {
    @Transactional(readOnly = true)
    fun preview(
        formKey: String,
        nodeKey: String?,
        viewMode: String?,
    ): PreviewValue {
        val aggregate = readService.getDetail(formKey)
        val blocks = aggregate.blocks
        val mode =
            when (viewMode?.uppercase()) {
                "TASK" -> Mode.TASK
                "HISTORY" -> Mode.HISTORY
                else -> Mode.START // null / 空 / START / 未知词 = START 发起语义
            }
        val binding = nodeKey?.let { key -> aggregate.nodeBindings.firstOrNull { it.nodeKey == key } }
        val visible: List<String>
        val editable: List<String>
        when (mode) {
            Mode.HISTORY -> {
                visible = blocks.map { it.blockKey }
                editable = emptyList()
            }

            Mode.TASK -> {
                if (binding == null) {
                    visible = emptyList()
                    editable = emptyList()
                } else {
                    visible = binding.blocks.map { it.blockKey }
                    editable = binding.blocks.filter { it.mode == "EDIT" }.map { it.blockKey }
                }
            }

            Mode.START -> {
                visible = blocks.map { it.blockKey }
                editable = blocks.map { it.blockKey }
            }
        }
        val visibleSet = visible.toSet()
        return PreviewValue(
            formKey = formKey,
            nodeKey = nodeKey,
            viewMode = mode.name,
            visibleBlocks = blocks.filter { it.blockKey in visibleSet },
            editableBlockKeys = editable,
            schema = schemaOf(formKey, aggregate.blocks, visibleSet),
            sampleData = JsonObject(emptyMap()),
        )
    }

    /** 结构段裁剪（fields 按可见块归属 + blocks 段拷贝——FormDesignSchema 投影子集） */
    private fun schemaOf(
        formKey: String,
        blocks: List<SnapshotBlock>,
        visibleBlocks: Set<String>,
    ): JsonElement =
        buildJsonObject {
            putJsonArray("blocks") {
                blocks
                    .filter { it.blockKey in visibleBlocks }
                    .forEach { block ->
                        add(
                            buildJsonObject {
                                put("blockKey", block.blockKey)
                                put("title", block.title)
                                put("sortNo", block.sortNo)
                            },
                        )
                    }
            }
            putJsonArray("fields") {
                fieldRepo
                    .listByFormKey(formKey, includeDeprecated = false)
                    .forEach { row ->
                        // 归属守卫先行（null / 不可见块不入投影——局部值非空收口，免 checkNotNull 合成臂）
                        val group = row.groupName
                        if (group != null && group in visibleBlocks) {
                            add(
                                buildJsonObject {
                                    put("fieldKey", row.fieldKey)
                                    put("label", row.label)
                                    put("dataType", row.dataType)
                                    put("widget", row.widget)
                                    put("groupName", group)
                                },
                            )
                        }
                    }
            }
            putJsonObject("layout") {
                put("fields", buildJsonArray {})
            }
        }

    private enum class Mode { START, TASK, HISTORY }
}
