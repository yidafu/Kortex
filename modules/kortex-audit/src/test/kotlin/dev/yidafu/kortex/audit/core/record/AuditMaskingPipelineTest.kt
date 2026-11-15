package dev.yidafu.kortex.audit.core.record

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/*
 * 脱敏管道判定序单测（审计域核心设计 §2-3 / §2-13-① 六步逐臂；原值不存在性 = 值级断言，
 * 落库扫描断言在 AuditRecorderIT fail-safe 用例）。
 */
class AuditMaskingPipelineTest {
    private val pipeline = AuditMaskingPipeline()

    @Test
    fun `判定序 1 - null 值直通不产生掩码语义`() {
        val masked = pipeline.apply(null, BuiltinMaskKeys.PHONE)
        assertNull(masked.value)
        assertFalse(masked.masked)
    }

    @Test
    fun `判定序 2 - 哨兵键不经规则解析直接全掩占位`() {
        val masked = pipeline.apply("PLAINTEXT-SENTINEL", MASK_ALL_RULE_KEY)
        assertEquals(AuditMaskingPipeline.ALL_PLACEHOLDER, masked.value)
        assertTrue(masked.masked)
    }

    @Test
    fun `判定序 3 - 键空或 blank 非敏感直存`() {
        assertEquals(AuditMaskedValue("PLAINTEXT-PUBLIC", masked = false), pipeline.apply("PLAINTEXT-PUBLIC", null))
        assertEquals(AuditMaskedValue("PLAINTEXT-PUBLIC", masked = false), pipeline.apply("PLAINTEXT-PUBLIC", "   "))
    }

    @Test
    fun `判定序 4a - phone 保前 3 后 4`() {
        val masked = pipeline.apply("13812345678", BuiltinMaskKeys.PHONE)
        assertEquals("138****5678", masked.value)
        assertTrue(masked.masked)
    }

    @Test
    fun `判定序 4a - phone 串内逐处命中替换`() {
        val masked = pipeline.apply("电话13812345678，备用13987654321", BuiltinMaskKeys.PHONE)
        assertEquals("电话138****5678，备用139****4321", masked.value)
        assertTrue(masked.masked)
    }

    @Test
    fun `判定序 4a - phone 无命中直存`() {
        assertEquals(AuditMaskedValue("12345678901", masked = false), pipeline.apply("12345678901", BuiltinMaskKeys.PHONE))
    }

    @Test
    fun `判定序 4b - email 保本地首字符与域名`() {
        val masked = pipeline.apply("zhang.san@example.com", BuiltinMaskKeys.EMAIL)
        assertEquals("z***@example.com", masked.value)
        assertTrue(masked.masked)
    }

    @Test
    fun `判定序 4b - email 本地单字符全掩占位`() {
        val masked = pipeline.apply("z@example.com", BuiltinMaskKeys.EMAIL)
        assertEquals(AuditMaskingPipeline.ALL_PLACEHOLDER, masked.value)
        assertTrue(masked.masked)
    }

    @Test
    fun `判定序 4b - email 无命中直存`() {
        assertEquals(AuditMaskedValue("not-an-email", masked = false), pipeline.apply("not-an-email", BuiltinMaskKeys.EMAIL))
    }

    @Test
    fun `判定序 4c - all 无条件全掩占位`() {
        val masked = pipeline.apply("任意原文", BuiltinMaskKeys.ALL)
        assertEquals(AuditMaskingPipeline.ALL_PLACEHOLDER, masked.value)
        assertTrue(masked.masked)
    }

    @Test
    fun `判定序 5 - 未知键全掩占位（注册表已裁无表可查）`() {
        val masked = pipeline.apply("PLAINTEXT-UNKNOWN", "custom-rule")
        assertEquals(AuditMaskingPipeline.ALL_PLACEHOLDER, masked.value)
        assertTrue(masked.masked)
    }

    @Test
    fun `生产缺省规则表键集封闭且三规则行为正确`() {
        // 黄金向量用字面量，不引用 BuiltinMaskKeys.ALL_KEYS（否则又变成「拿生产常量测自己」）。
        val rules = AuditMaskingPipeline.defaultBuiltinRules()
        assertEquals(setOf("phone", "email", "all"), rules.keys.toSet(), "生产缺省规则表必须是封闭三键集")
        assertEquals(
            AuditMaskedValue("138****5678", masked = true),
            rules.getValue("phone")("13812345678"),
        )
        assertEquals(
            AuditMaskedValue("z***@example.com", masked = true),
            rules.getValue("email")("zhang.san@example.com"),
        )
        assertEquals(
            AuditMaskedValue("***", masked = true),
            rules.getValue("all")("任意原文"),
        )
    }

    @Test
    fun `判定序 4 异常臂 - 求值异常 fail-safe 全掩不回滚`() {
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
        assertEquals(AuditMaskedValue("13812345678", masked = false), observable.apply("13812345678", BuiltinMaskKeys.PHONE))
        assertTrue(invoked, "注入规则必须被 apply 求值（阳性对照）")

        val throwing =
            AuditMaskingPipeline(
                mapOf(
                    BuiltinMaskKeys.PHONE to { _: String -> error("规则求值崩溃（防御臂模拟）") },
                ),
            )
        val masked = throwing.apply("13812345678", BuiltinMaskKeys.PHONE)
        assertEquals(AuditMaskingPipeline.ALL_PLACEHOLDER, masked.value)
        assertTrue(masked.masked)
    }
}
