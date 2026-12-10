package dev.yidafu.kortex.design.modeling.form.core.widget

import dev.yidafu.kortex.common.actor.ActorContext
import dev.yidafu.kortex.common.actor.ActorSnapshot
import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.common.api.audit.NoOpAuditRecorder
import dev.yidafu.kortex.design.modeling.form.domain.repository.FormWidgetRepository
import dev.yidafu.kortex.design.modeling.form.domain.table.WidgetStatus
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.IsolationMode
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.types.shouldBeSameInstanceAs
import java.sql.SQLException

/*
 * 写路径服务裸单测（仓 = 无依赖 @Component 可直构；仅打先于仓调用的前置校验段与 23505 分流纯函数——
 * 事务面/竞态面归 FormWidgetRegistrationIT 真 PG）。
 */

/** 自引用因果环（反序列化可现态；cause 直返自身——takeUnless 同引用守卫终止探针） */
private class SelfCycled : SQLException() {
    override val cause: Throwable?
        get() = this
}

private fun registerCmd(
    widgetKey: String = "it-w-ok",
    name: String = "组件",
): RegisterWidgetCommand =
    RegisterWidgetCommand(
        widgetKey,
        name,
        null,
        null,
        null,
        0,
        listOf("string"),
        null,
        null,
        null,
        null,
    )

private fun updateCmd(version: Long = 0): UpdateWidgetCommand =
    UpdateWidgetCommand(null, null, null, null, null, null, null, null, null, null, version)

class WidgetRegistrationServiceTest :
    FunSpec({
        isolationMode = IsolationMode.InstancePerTest

        val service = WidgetRegistrationService(FormWidgetRepository(), NoOpAuditRecorder)

        afterTest { ActorContext.clear() }

        test("register 前置臂——空名与键形") {
            ActorContext.set(ActorSnapshot(username = "unit"))
            val blank = shouldThrow<KortexException> { service.register(registerCmd(name = "  ")) }
            blank.errorCode.code shouldBe 42201
            blank.issues
                .orEmpty()
                .first()
                .field shouldBe "name"
            val badKey = shouldThrow<KortexException> { service.register(registerCmd(widgetKey = "Bad_Key")) }
            badKey.errorCode.code shouldBe 42201
            val longKey = shouldThrow<KortexException> { service.register(registerCmd(widgetKey = "w".repeat(65))) }
            longKey.errorCode.code shouldBe 42201
        }

        test("register 未装配操作人 40101") {
            val ex = shouldThrow<KortexException> { service.register(registerCmd()) }
            ex.errorCode.code shouldBe 40101
        }

        test("update 未装配操作人 40101") {
            val ex = shouldThrow<KortexException> { service.update("any", updateCmd()) }
            ex.errorCode.code shouldBe 40101
        }

        test("changeStatus 未装配操作人 40101") {
            val ex = shouldThrow<KortexException> { service.changeStatus("any", WidgetStatus.ENABLED, 0) }
            ex.errorCode.code shouldBe 40101
        }

        test("23505 分流——默认组件索引归 42239") {
            val dup =
                SQLException("ERROR: duplicate key value violates unique constraint \"uk_form_widget_default_enum_multi\"")
            val ex = shouldThrow<KortexException> { throw widgetUniqueConflictRethrow(dup, "it-w") }
            ex.errorCode.code shouldBe 42239
            ex.issues
                .orEmpty()
                .first()
                .field shouldBe "defaultFor"
            ex.message!! shouldContain "enum_multi"
        }

        test("23505 分流——键索引归 42201") {
            val dup = SQLException("ERROR: duplicate key value violates unique constraint \"uk_form_widget_key\"")
            val ex = shouldThrow<KortexException> { throw widgetUniqueConflictRethrow(dup, "it-w") }
            ex.errorCode.code shouldBe 42201
            ex.issues
                .orEmpty()
                .first()
                .field shouldBe "widgetKey"
        }

        test("23505 分流——包裹因果链穿透与非本表约束原样") {
            // ExposedSQLException → PSQLException 因果链取消息（防包裹丢约束名）
            val leaf = SQLException("detail: constraint \"uk_form_widget_default_string\" violated")
            val wrapped = SQLException("Exposed SQLException", leaf)
            val ex = shouldThrow<KortexException> { throw widgetUniqueConflictRethrow(wrapped, "it-w") }
            ex.errorCode.code shouldBe 42239
            // 非唯一约束异常原样穿透（同一异常实例）
            val other = SQLException("connection refused")
            widgetUniqueConflictRethrow(other, "it-w") shouldBeSameInstanceAs other
        }

        test("23505 分流——因果环守卫与空消息穿透") {
            val cycled = SelfCycled() // message null + cause 自环——两防御臂一并覆盖
            widgetUniqueConflictRethrow(cycled, "it-w") shouldBeSameInstanceAs cycled
        }
    })
