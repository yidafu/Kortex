package dev.yidafu.kortex.design.modeling.form.core.event

import io.kotest.core.spec.IsolationMode
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import kotlinx.serialization.json.JsonPrimitive

/** 事件词表（值与原仓 DesignEvents 逐字对齐：design.form.published / design.form.field.finalized） */
class FormEventsTest :
    FunSpec({
        isolationMode = IsolationMode.InstancePerTest

        test("发布事件形态（含 wotype 与前缀载荷）") {
            val event = FormDomainEvent.FormPublished("wo-form-a", 2, "010203", "ABCD", "alice")
            val kEvent = event.toKEvent()
            kEvent.eventType shouldBe "design.form.published"
            kEvent.scope.businessKey shouldBe "wo-form-a"
            kEvent.scope.formKey shouldBe "wo-form-a"
            // docVersion 平铺字段随 N1 载体收窄退役——payload version 键即该值
            (kEvent.payload!!["version"] as JsonPrimitive).content.toInt() shouldBe 2
            kEvent.actor!!.username shouldBe "alice"
            kEvent.eventId.isNotBlank() shouldBe true
            val payload = kEvent.payload!!
            (payload["formKey"] as JsonPrimitive).content shouldBe "wo-form-a"
            (payload["bizPrefix"] as JsonPrimitive).content shouldBe "ABCD"
        }

        test("发布事件空 wotype 载荷省略") {
            val event = FormDomainEvent.FormPublished("form-b", 1, null, null, "bob")
            val payload = event.toKEvent().payload!!
            ("bizPrefix" in payload) shouldBe false
            ("woTypeCode" in payload) shouldBe false
        }

        test("定稿事件形态") {
            val event = FormDomainEvent.FormFieldFinalized("form-c", 5, "carol")
            val kEvent = event.toKEvent()
            kEvent.eventType shouldBe "design.form.field.finalized"
            (kEvent.payload!!["fieldCount"] as JsonPrimitive).content.toInt() shouldBe 5
        }
    })
