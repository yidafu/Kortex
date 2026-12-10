package dev.yidafu.kortex.audit.core.record

import io.kotest.core.spec.IsolationMode
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe

/*
 * 写入管线纯函数单测（值截断 / 通用记录缝 log_type 推导）；同事务三表写与上限 IT
 * 断言在 AuditRecorderIT（MANDATORY 事务语义需真库装配）。
 */
class AuditRecorderPureTest :
    FunSpec({
        isolationMode = IsolationMode.InstancePerTest

        test("值截断 - null 直通") {
            AuditRecorderImpl.truncate(null).shouldBeNull()
        }

        test("值截断 - 等长边界不截断") {
            val exact = "x".repeat(AuditRecorderImpl.VALUE_LIMIT)
            AuditRecorderImpl.truncate(exact) shouldBe exact
        }

        test("值截断 - 超限 take 4000 加尾标记") {
            val truncated = AuditRecorderImpl.truncate("x".repeat(AuditRecorderImpl.VALUE_LIMIT + 1))
            truncated!!.length shouldBe AuditRecorderImpl.VALUE_LIMIT + "…[truncated]".length
            truncated shouldBe "x".repeat(AuditRecorderImpl.VALUE_LIMIT) + "…[truncated]"
        }

        test("log_type 推导 - 前缀族与缺省") {
            AuditRecorderImpl.logTypeOf("FORM_DATA_CREATE") shouldBe AuditLogType.FORM_DATA
            AuditRecorderImpl.logTypeOf("WO_TRANSITION") shouldBe AuditLogType.DOCUMENT_OP
            AuditRecorderImpl.logTypeOf("CONFIG_UPDATE") shouldBe AuditLogType.CONFIG
            AuditRecorderImpl.logTypeOf("EXPORT_CREATE") shouldBe AuditLogType.AUDIT_ACCESS
            AuditRecorderImpl.logTypeOf("ARCHIVE_RUN") shouldBe AuditLogType.AUDIT_ACCESS
            AuditRecorderImpl.logTypeOf("AUDIT_ACCESS_VIEW") shouldBe AuditLogType.AUDIT_ACCESS
            AuditRecorderImpl.logTypeOf("GENERIC_ACTION") shouldBe AuditLogType.DOCUMENT_OP
        }
    })
