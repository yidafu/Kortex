package dev.yidafu.kortex.flow.it

/*
 * 契约替身（IT 面的 kortex-api 端口 stub——真实供给 = app 装配桥 design/runtime 域；
 * 本替身仅承载 IT 侧块目录 / 单据 rel 反查语义）。
 */
import dev.yidafu.kortex.flow.api.FlowFormDirectoryPort
import dev.yidafu.kortex.flow.api.FormDirectoryRef
import dev.yidafu.kortex.flow.api.FormVersionStructure

/** 单据 rel 反查替身（runtime.api DocumentRelApi 形） */
class DocumentRelApiStub : dev.yidafu.kortex.runtime.api.DocumentRelApi {
    private val rels = mutableMapOf<String, Pair<String, Int>>()

    fun register(
        businessKey: String,
        formKey: String,
        version: Int,
    ) {
        rels[businessKey] = formKey to version
    }

    override fun relOf(businessKey: String): dev.yidafu.kortex.runtime.api.DocumentRelRef? =
        rels[businessKey]?.let { (formKey, version) ->
            dev.yidafu.kortex.runtime.api
                .DocumentRelRef(formKey, version)
        }
}

/** 表单目录替身（flow.api FlowFormDirectoryPort 形） */
class FormDirectoryStub : FlowFormDirectoryPort {
    data class Entry(
        val version: Int?,
        val disabled: Boolean = false,
        val blocks: List<String> = emptyList(),
        val fieldsByBlock: Map<String, List<String>> = emptyMap(),
    )

    private val forms = mutableMapOf<String, Entry>()

    fun register(
        formKey: String,
        version: Int? = 1,
        disabled: Boolean = false,
        blocks: List<String>,
        fieldsByBlock: Map<String, List<String>> = emptyMap(),
    ) {
        forms[formKey] = Entry(version, disabled, blocks, fieldsByBlock)
    }

    override fun resolve(formKey: String): FormDirectoryRef? =
        forms[formKey]?.let { FormDirectoryRef(formKey, it.version, it.disabled, it.blocks, emptyMap()) }

    override fun blocksOf(
        formKey: String,
        version: Int,
    ): List<String>? = forms[formKey]?.takeIf { it.version == version }?.blocks

    override fun structureOf(
        formKey: String,
        version: Int,
    ): FormVersionStructure? = forms[formKey]?.takeIf { it.version == version }?.let { FormVersionStructure(it.blocks, it.fieldsByBlock) }
}
