package dev.yidafu.kortex.design.modeling.table

import dev.yidafu.kortex.common.json.KJson
import dev.yidafu.kortex.design.api.model.CompatMatrixEntriesInner
import dev.yidafu.kortex.design.api.model.DataType
import dev.yidafu.kortex.design.api.model.PgColumnDef
import dev.yidafu.kortex.design.api.model.PgColumnType
import io.kotest.core.spec.IsolationMode
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

/**
 * 生成枚举的 wire 值口径回归（2026-11-16 真缺陷修复锚点）。
 *
 * 上下文：kotlin-spring 生成器只出 Jackson `@JsonValue`，全仓 JSON 栈是 kotlinx.serialization（Jackson 已排除），
 * 枚举默认按**常量名**进出 wire（`VARCHAR`）→ 与契约小写值（`varchar`）背离：入向 40001 请求体不可读、
 * 出向前端小写字面量比对静默失效。修复 = kortex-api 生成后统一补 `@SerialName`（见该模块 build.gradle.kts
 * `annotateEnumWireValues`）。本用例钉住双向：契约值可解、回写仍是契约值——生成器换版/正则失配即红。
 */
class WireEnumSerializationTest :
    FunSpec({
        isolationMode = IsolationMode.InstancePerTest

        test("PgColumnDef 双向走契约小写值——建表请求 40001 的复现锚点") {
            val body = """{"columnName":"business_key","columnType":"varchar","nullable":false,"length":64}"""
            val def = KJson.default.decodeFromString(PgColumnDef.serializer(), body)

            def.columnType shouldBe PgColumnType.VARCHAR
            KJson.default.encodeToString(PgColumnDef.serializer(), def) shouldBe body
        }

        test("全部列类型常量出线均为契约小写字面量") {
            PgColumnType.entries.forEach { type ->
                KJson.default.encodeToString(PgColumnType.serializer(), type) shouldBe "\"${type.value}\""
                KJson.default.decodeFromString(PgColumnType.serializer(), "\"${type.value}\"") shouldBe type
            }
        }

        test("相容矩阵条目双向走契约小写值——前端 dataType 比对与 allowedTypes 命中依赖") {
            val body =
                """{"dataType":"string","allowedTypes":["varchar","text","jsonb"]}"""
            val entry = KJson.default.decodeFromString(CompatMatrixEntriesInner.serializer(), body)

            entry.dataType shouldBe DataType.STRING
            entry.allowedTypes shouldBe listOf(PgColumnType.VARCHAR, PgColumnType.TEXT, PgColumnType.JSONB)
            KJson.default.encodeToString(CompatMatrixEntriesInner.serializer(), entry) shouldBe body
        }
    })
