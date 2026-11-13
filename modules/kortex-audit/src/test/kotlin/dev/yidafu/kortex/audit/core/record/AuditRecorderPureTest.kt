package dev.yidafu.kortex.audit.core.record

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

/*
 * 写入管线纯函数单测（值截断 §2-13-② / 通用记录缝 log_type 推导）；同事务三表写与上限 IT
 * 断言在 AuditRecorderIT（MANDATORY 事务语义需真库装配）。
 */
class AuditRecorderPureTest {
    @Test
    fun `值截断 - null 直通`() {
        assertNull(AuditRecorderImpl.truncate(null))
    }

    @Test
    fun `值截断 - 等长边界不截断`() {
        val exact = "x".repeat(AuditRecorderImpl.VALUE_LIMIT)
        assertEquals(exact, AuditRecorderImpl.truncate(exact))
    }

    @Test
    fun `值截断 - 超限 take 4000 加尾标记`() {
        val truncated = AuditRecorderImpl.truncate("x".repeat(AuditRecorderImpl.VALUE_LIMIT + 1))
        assertEquals(AuditRecorderImpl.VALUE_LIMIT + "…[truncated]".length, truncated!!.length)
        assertEquals("x".repeat(AuditRecorderImpl.VALUE_LIMIT) + "…[truncated]", truncated)
    }

    @Test
    fun `log_type 推导 - 前缀族与缺省`() {
        assertEquals(AuditLogType.FORM_DATA, AuditRecorderImpl.logTypeOf("FORM_DATA_CREATE"))
        assertEquals(AuditLogType.DOCUMENT_OP, AuditRecorderImpl.logTypeOf("WO_TRANSITION"))
        assertEquals(AuditLogType.CONFIG, AuditRecorderImpl.logTypeOf("CONFIG_UPDATE"))
        assertEquals(AuditLogType.AUDIT_ACCESS, AuditRecorderImpl.logTypeOf("EXPORT_CREATE"))
        assertEquals(AuditLogType.AUDIT_ACCESS, AuditRecorderImpl.logTypeOf("ARCHIVE_RUN"))
        assertEquals(AuditLogType.AUDIT_ACCESS, AuditRecorderImpl.logTypeOf("AUDIT_ACCESS_VIEW"))
        assertEquals(AuditLogType.DOCUMENT_OP, AuditRecorderImpl.logTypeOf("GENERIC_ACTION"))
    }
}
