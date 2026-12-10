package dev.yidafu.kortex.design.modeling.form.core.widget

import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.design.modeling.form.domain.table.WidgetSource
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.withClue
import io.kotest.core.spec.IsolationMode
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive

/** 三来源可改性策略矩阵（M03 管理边界三分支——越界列 40920 逐臂）*/
class WidgetSourcePolicyTest :
    FunSpec({
        isolationMode = IsolationMode.InstancePerTest

        fun cmd(
            name: String? = null,
            description: String? = null,
            icon: String? = null,
            category: String? = null,
            sortNo: Int? = null,
            dataTypes: List<String>? = null,
            defaultFor: List<String>? = null,
            dictStructure: String? = null,
            configSchema: JsonElement? = null,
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

        test("BUILTIN——元数据与 sort_no 可改") {
            val cmd = cmd(name = "新名", description = "新描述", icon = "i", category = "c", sortNo = 3)
            BuiltinSourcePolicy.assertUpdatable(cmd) shouldBe Unit
        }

        test("BUILTIN——结构列逐列锁定") {
            for (locked in listOf(
                cmd(dataTypes = listOf("string")),
                cmd(defaultFor = listOf("string")),
                cmd(dictStructure = "FLAT"),
                cmd(configSchema = JsonPrimitive(1)),
                cmd(renderer = "x"),
            )) {
                val ex = shouldThrow<KortexException> { BuiltinSourcePolicy.assertUpdatable(locked) }
                ex.errorCode.code shouldBe 40920
                ex.message!! shouldContain "BUILTIN 组件结构列锁定"
            }
        }

        test("BUILTIN——多列越界清单内插") {
            val ex =
                shouldThrow<KortexException> {
                    BuiltinSourcePolicy.assertUpdatable(cmd(dataTypes = listOf("string"), renderer = "x"))
                }
            withClue("message=${ex.message}") { ex.message!! shouldContain "dataTypes,renderer" }
        }

        test("CUSTOM——全量可改") {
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
            CustomSourcePolicy.assertUpdatable(cmd) shouldBe Unit
        }

        test("PLUGIN——仅 sort_no 其余全锁") {
            PluginSourcePolicy.assertUpdatable(cmd(sortNo = 9)) shouldBe Unit
            val ex = shouldThrow<KortexException> { PluginSourcePolicy.assertUpdatable(cmd(name = "改元数据")) }
            ex.errorCode.code shouldBe 40920
            (ex.message!!.contains("PLUGIN") && ex.message!!.contains("name")) shouldBe true
            val multi =
                shouldThrow<KortexException> {
                    PluginSourcePolicy.assertUpdatable(cmd(description = "d", icon = "i", category = "c", defaultFor = listOf("string")))
                }
            withClue("message=${multi.message}") { multi.message!! shouldContain "description,icon,category,defaultFor" }
        }

        test("policyOf——三来源封闭映射") {
            policyOf(WidgetSource.BUILTIN) shouldBe BuiltinSourcePolicy
            policyOf(WidgetSource.CUSTOM) shouldBe CustomSourcePolicy
            policyOf(WidgetSource.PLUGIN) shouldBe PluginSourcePolicy
            BuiltinSourcePolicy.source shouldBe WidgetSource.BUILTIN
            CustomSourcePolicy.source shouldBe WidgetSource.CUSTOM
            PluginSourcePolicy.source shouldBe WidgetSource.PLUGIN
        }
    })
