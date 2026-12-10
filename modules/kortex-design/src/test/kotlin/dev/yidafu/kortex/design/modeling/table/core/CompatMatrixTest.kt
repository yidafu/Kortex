package dev.yidafu.kortex.design.modeling.table.core

import dev.yidafu.kortex.design.api.model.PgColumnType
import io.kotest.core.spec.IsolationMode
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

/** 相容矩阵（唯一出处）完整性与消费面 */
class CompatMatrixTest :
    FunSpec({
        isolationMode = IsolationMode.InstancePerTest

        test("20 值 dataType 封闭集全覆盖") {
            val dataTypes =
                setOf(
                    "string",
                    "text",
                    "integer",
                    "decimal",
                    "money",
                    "boolean",
                    "date",
                    "datetime",
                    "enum",
                    "enum_multi",
                    "attachment",
                    "richtext",
                    "person",
                    "person_multi",
                    "org",
                    "org_multi",
                    "geo_point",
                    "address",
                    "region",
                    "subtable",
                )
            CompatMatrix.entries.keys shouldBe dataTypes
        }

        test("subtable 无列 geo_point 绑 jsonb") {
            CompatMatrix.allowedTypesOf("subtable").isEmpty() shouldBe true
            CompatMatrix.allowedTypesOf("geo_point") shouldBe setOf(PgColumnType.JSONB)
        }

        test("isCompatible 抽查") {
            CompatMatrix.isCompatible("string", PgColumnType.VARCHAR) shouldBe true
            CompatMatrix.isCompatible("integer", PgColumnType.BIGINT) shouldBe true
            CompatMatrix.isCompatible("integer", PgColumnType.VARCHAR) shouldBe false
            CompatMatrix.isCompatible("datetime", PgColumnType.TIMESTAMPTZ) shouldBe true
            CompatMatrix.isCompatible("boolean", PgColumnType.INT) shouldBe false
            CompatMatrix.isCompatible("unknown_type", PgColumnType.JSONB) shouldBe false
        }

        test("checksum sha256 已知值") {
            Checksums.sha256Hex("abc") shouldBe "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"
            Checksums.sha256Hex("") shouldBe "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"
        }
    })
