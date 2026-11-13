package dev.yidafu.kortex.design.modeling.form.core.event

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** 事件词表（值与原仓 DesignEvents 逐字对齐：design.form.published / design.form.field.finalized） */
class FormEventsTest {
    @Test
    fun `发布事件形态（含 wotype 与前缀载荷）`() {
        val event = FormDomainEvent.FormPublished("wo-form-a", 2, "010203", "ABCD", "alice")
        val kEvent = event.toKEvent()
        assertEquals("design.form.published", kEvent.eventType)
        assertEquals("wo-form-a", kEvent.scope.businessKey)
        assertEquals("wo-form-a", kEvent.scope.formKey)
        // docVersion 平铺字段随 N1 载体收窄退役——payload version 键即该值
        assertEquals(2, (kEvent.payload!!["version"] as kotlinx.serialization.json.JsonPrimitive).content.toInt())
        assertEquals("alice", kEvent.actor!!.username)
        assertTrue(kEvent.eventId.isNotBlank())
        val payload = kEvent.payload!!
        assertEquals("wo-form-a", (payload["formKey"] as kotlinx.serialization.json.JsonPrimitive).content)
        assertEquals("ABCD", (payload["bizPrefix"] as kotlinx.serialization.json.JsonPrimitive).content)
    }

    @Test
    fun `发布事件空 wotype 载荷省略`() {
        val event = FormDomainEvent.FormPublished("form-b", 1, null, null, "bob")
        val payload = event.toKEvent().payload!!
        assertTrue("bizPrefix" !in payload)
        assertTrue("woTypeCode" !in payload)
    }

    @Test
    fun `定稿事件形态`() {
        val event = FormDomainEvent.FormFieldFinalized("form-c", 5, "carol")
        val kEvent = event.toKEvent()
        assertEquals("design.form.field.finalized", kEvent.eventType)
        assertEquals(5, (kEvent.payload!!["fieldCount"] as kotlinx.serialization.json.JsonPrimitive).content.toInt())
    }
}
