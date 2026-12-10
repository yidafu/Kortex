package dev.yidafu.kortex.audit.core.record

import io.kotest.assertions.withClue
import io.kotest.core.spec.IsolationMode
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.booleans.shouldBeFalse
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe

/*
 * 脱敏管道判定序单测（六步逐臂；原值不存在性 = 值级断言，
 * 落库扫描断言在 AuditRecorderIT fail-safe 用例）。
 */
class AuditMaskingPipelineTest :
    FunSpec({
        isolationMode = IsolationMode.InstancePerTest

        val pipeline = AuditMaskingPipeline()

        test("判定序 1 - null 值直通不产生掩码语义") {
            val masked = pipeline.apply(null, BuiltinMaskKeys.PHONE)
            masked.value.shouldBeNull()
            masked.masked.shouldBeFalse()
        }

        test("判定序 2 - 哨兵键不经规则解析直接全掩占位") {
            val masked = pipeline.apply("PLAINTEXT-SENTINEL", MASK_ALL_RULE_KEY)
            masked.value shouldBe AuditMaskingPipeline.ALL_PLACEHOLDER
            masked.masked.shouldBeTrue()
        }

        test("判定序 3 - 键空或 blank 非敏感直存") {
            pipeline.apply("PLAINTEXT-PUBLIC", null) shouldBe AuditMaskedValue("PLAINTEXT-PUBLIC", masked = false)
            pipeline.apply("PLAINTEXT-PUBLIC", "   ") shouldBe AuditMaskedValue("PLAINTEXT-PUBLIC", masked = false)
        }

        test("判定序 4a - phone 保前 3 后 4") {
            val masked = pipeline.apply("13812345678", BuiltinMaskKeys.PHONE)
            masked.value shouldBe "138****5678"
            masked.masked.shouldBeTrue()
        }

        test("判定序 4a - phone 串内逐处命中替换") {
            val masked = pipeline.apply("电话13812345678，备用13987654321", BuiltinMaskKeys.PHONE)
            masked.value shouldBe "电话138****5678，备用139****4321"
            masked.masked.shouldBeTrue()
        }

        test("判定序 4a - phone 无命中直存") {
            pipeline.apply("12345678901", BuiltinMaskKeys.PHONE) shouldBe AuditMaskedValue("12345678901", masked = false)
        }

        test("判定序 4b - email 保本地首字符与域名") {
            val masked = pipeline.apply("zhang.san@example.com", BuiltinMaskKeys.EMAIL)
            masked.value shouldBe "z***@example.com"
            masked.masked.shouldBeTrue()
        }

        test("判定序 4b - email 本地单字符全掩占位") {
            val masked = pipeline.apply("z@example.com", BuiltinMaskKeys.EMAIL)
            masked.value shouldBe AuditMaskingPipeline.ALL_PLACEHOLDER
            masked.masked.shouldBeTrue()
        }

        test("判定序 4b - email 无命中直存") {
            pipeline.apply("not-an-email", BuiltinMaskKeys.EMAIL) shouldBe AuditMaskedValue("not-an-email", masked = false)
        }

        test("判定序 4c - all 无条件全掩占位") {
            val masked = pipeline.apply("任意原文", BuiltinMaskKeys.ALL)
            masked.value shouldBe AuditMaskingPipeline.ALL_PLACEHOLDER
            masked.masked.shouldBeTrue()
        }

        test("判定序 5 - 未知键全掩占位（注册表已裁无表可查）") {
            val masked = pipeline.apply("PLAINTEXT-UNKNOWN", "custom-rule")
            masked.value shouldBe AuditMaskingPipeline.ALL_PLACEHOLDER
            masked.masked.shouldBeTrue()
        }

        test("生产缺省规则表键集封闭且三规则行为正确") {
            // 黄金向量用字面量，不引用 BuiltinMaskKeys.ALL_KEYS（否则又变成「拿生产常量测自己」）。
            val rules = AuditMaskingPipeline.defaultBuiltinRules()
            withClue("生产缺省规则表必须是封闭三键集") {
                rules.keys.toSet() shouldBe setOf("phone", "email", "all")
            }
            rules.getValue("phone")("13812345678") shouldBe AuditMaskedValue("138****5678", masked = true)
            rules.getValue("email")("zhang.san@example.com") shouldBe AuditMaskedValue("z***@example.com", masked = true)
            rules.getValue("all")("任意原文") shouldBe AuditMaskedValue("***", masked = true)
        }

        test("判定序 4 异常臂 - 求值异常 fail-safe 全掩不回滚") {
            // 阳性对照：先注入一条可观测规则并断言它确实被求值，证明构造器注入生效
            // （否则「全掩占位」也可能只是走了未知键分支，注入是否生效无从判断）。
            var invoked = false
            val observable =
                AuditMaskingPipeline(
                    mapOf(
                        BuiltinMaskKeys.PHONE to { value: String ->
                            invoked = true
                            AuditMaskedValue(value, masked = false)
                        },
                    ),
                )
            observable.apply("13812345678", BuiltinMaskKeys.PHONE) shouldBe AuditMaskedValue("13812345678", masked = false)
            invoked.shouldBe(true, "注入规则必须被 apply 求值（阳性对照）")

            val throwing =
                AuditMaskingPipeline(
                    mapOf(
                        BuiltinMaskKeys.PHONE to { _: String -> error("规则求值崩溃（防御臂模拟）") },
                    ),
                )
            val masked = throwing.apply("13812345678", BuiltinMaskKeys.PHONE)
            masked.value shouldBe AuditMaskingPipeline.ALL_PLACEHOLDER
            masked.masked.shouldBeTrue()
        }
    })
