package dev.yidafu.kortex.design.modeling.form.core.widget

import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.design.modeling.form.domain.table.WidgetSource
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonPrimitive

/** 三来源可改性策略矩阵（表单域 §2.4-2；M03 §3.7 管理边界三分支——越界列 40920 逐臂） */
class WidgetSourcePolicyTest {
    private fun cmd(
        name: String? = null,
        description: String? = null,
        icon: String? = null,
        category: String? = null,
        sortNo: Int? = null,
        dataTypes: List<String>? = null,
        defaultFor: List<String>? = null,
        dictStructure: String? = null,
        configSchema: kotlinx.serialization.json.JsonElement? = null,
        renderer: String? = null,
    ): UpdateWidgetCommand =
        UpdateWidgetCommand(
            name,
            description,
            icon,
            category,
            sortNo,
            dataTypes,
            defaultFor,
            dictStructure,
            configSchema,
            renderer,
            version = 0,
        )

    @Test
    fun `BUILTIN——元数据与 sort_no 可改`() {
        val cmd = cmd(name = "新名", description = "新描述", icon = "i", category = "c", sortNo = 3)
        assertEquals(Unit, BuiltinSourcePolicy.assertUpdatable(cmd))
    }

    @Test
    fun `BUILTIN——结构列逐列锁定`() {
        for (locked in listOf(
            cmd(dataTypes = listOf("string")),
            cmd(defaultFor = listOf("string")),
            cmd(dictStructure = "FLAT"),
            cmd(configSchema = JsonPrimitive(1)),
            cmd(renderer = "x"),
        )) {
            val ex = assertFailsWith<KortexException> { BuiltinSourcePolicy.assertUpdatable(locked) }
            assertEquals(40920, ex.errorCode.code)
            assertTrue(ex.message!!.contains("BUILTIN 组件结构列锁定"))
        }
    }

    @Test
    fun `BUILTIN——多列越界清单内插`() {
        val ex =
            assertFailsWith<KortexException> {
                BuiltinSourcePolicy.assertUpdatable(cmd(dataTypes = listOf("string"), renderer = "x"))
            }
        assertTrue(ex.message!!.contains("dataTypes,renderer"), "message=${ex.message}")
    }

    @Test
    fun `CUSTOM——全量可改`() {
        val cmd =
            cmd(
                name = "n",
                description = "d",
                icon = "i",
                category = "c",
                sortNo = 1,
                dataTypes = listOf("string"),
                defaultFor = listOf("string"),
                dictStructure = "FLAT",
                configSchema = JsonPrimitive(1),
                renderer = "r",
            )
        assertEquals(Unit, CustomSourcePolicy.assertUpdatable(cmd))
    }

    @Test
    fun `PLUGIN——仅 sort_no 其余全锁`() {
        assertEquals(Unit, PluginSourcePolicy.assertUpdatable(cmd(sortNo = 9)))
        val ex = assertFailsWith<KortexException> { PluginSourcePolicy.assertUpdatable(cmd(name = "改元数据")) }
        assertEquals(40920, ex.errorCode.code)
        assertTrue(ex.message!!.contains("PLUGIN") && ex.message!!.contains("name"))
        val multi =
            assertFailsWith<KortexException> {
                PluginSourcePolicy.assertUpdatable(cmd(description = "d", icon = "i", category = "c", defaultFor = listOf("string")))
            }
        assertTrue(multi.message!!.contains("description,icon,category,defaultFor"), "message=${multi.message}")
    }

    @Test
    fun `policyOf——三来源封闭映射`() {
        assertEquals(BuiltinSourcePolicy, policyOf(WidgetSource.BUILTIN))
        assertEquals(CustomSourcePolicy, policyOf(WidgetSource.CUSTOM))
        assertEquals(PluginSourcePolicy, policyOf(WidgetSource.PLUGIN))
        assertEquals(WidgetSource.BUILTIN, BuiltinSourcePolicy.source)
        assertEquals(WidgetSource.CUSTOM, CustomSourcePolicy.source)
        assertEquals(WidgetSource.PLUGIN, PluginSourcePolicy.source)
    }
}
