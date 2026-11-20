package dev.yidafu.kortex.design.modeling.form.core.widget

import dev.yidafu.kortex.common.actor.ActorContext
import dev.yidafu.kortex.common.actor.ActorSnapshot
import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.common.api.audit.NoOpAuditRecorder
import dev.yidafu.kortex.design.modeling.form.domain.repository.FormWidgetRepository
import dev.yidafu.kortex.design.modeling.form.domain.table.WidgetStatus
import java.sql.SQLException
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertSame
import kotlin.test.assertTrue

/*
 * 写路径服务裸单测（仓 = 无依赖 @Component 可直构；仅打先于仓调用的前置校验段与 23505 分流纯函数——
 * 事务面/竞态面归 FormWidgetRegistrationIT 真 PG）。
 */
class WidgetRegistrationServiceTest {
    private val service = WidgetRegistrationService(FormWidgetRepository(), NoOpAuditRecorder)

    @AfterTest
    fun clearActor() {
        ActorContext.clear()
    }

    @Test
    fun `register 前置臂——空名与键形`() {
        ActorContext.set(ActorSnapshot(username = "unit"))
        val blank = assertFailsWith<KortexException> { service.register(registerCmd(name = "  ")) }
        assertEquals(42201, blank.errorCode.code)
        assertTrue(
            blank.issues
                .orEmpty()
                .first()
                .field == "name",
        )
        val badKey = assertFailsWith<KortexException> { service.register(registerCmd(widgetKey = "Bad_Key")) }
        assertEquals(42201, badKey.errorCode.code)
        val longKey = assertFailsWith<KortexException> { service.register(registerCmd(widgetKey = "w".repeat(65))) }
        assertEquals(42201, longKey.errorCode.code)
    }

    @Test
    fun `register 未装配操作人 40101`() {
        val ex = assertFailsWith<KortexException> { service.register(registerCmd()) }
        assertEquals(40101, ex.errorCode.code)
    }

    @Test
    fun `update 未装配操作人 40101`() {
        val ex = assertFailsWith<KortexException> { service.update("any", updateCmd()) }
        assertEquals(40101, ex.errorCode.code)
    }

    @Test
    fun `changeStatus 未装配操作人 40101`() {
        val ex = assertFailsWith<KortexException> { service.changeStatus("any", WidgetStatus.ENABLED, 0) }
        assertEquals(40101, ex.errorCode.code)
    }

    @Test
    fun `23505 分流——默认组件索引归 42239`() {
        val dup =
            SQLException("ERROR: duplicate key value violates unique constraint \"uk_form_widget_default_enum_multi\"")
        val ex = assertFailsWith<KortexException> { throw widgetUniqueConflictRethrow(dup, "it-w") }
        assertEquals(42239, ex.errorCode.code)
        assertTrue(
            ex.issues
                .orEmpty()
                .first()
                .field == "defaultFor",
        )
        assertTrue(ex.message!!.contains("enum_multi"))
    }

    @Test
    fun `23505 分流——键索引归 42201`() {
        val dup = SQLException("ERROR: duplicate key value violates unique constraint \"uk_form_widget_key\"")
        val ex = assertFailsWith<KortexException> { throw widgetUniqueConflictRethrow(dup, "it-w") }
        assertEquals(42201, ex.errorCode.code)
        assertTrue(
            ex.issues
                .orEmpty()
                .first()
                .field == "widgetKey",
        )
    }

    @Test
    fun `23505 分流——包裹因果链穿透与非本表约束原样`() {
        // ExposedSQLException → PSQLException 因果链取消息（防包裹丢约束名）
        val leaf = SQLException("detail: constraint \"uk_form_widget_default_string\" violated")
        val wrapped = SQLException("Exposed SQLException", leaf)
        val ex = assertFailsWith<KortexException> { throw widgetUniqueConflictRethrow(wrapped, "it-w") }
        assertEquals(42239, ex.errorCode.code)
        // 非唯一约束异常原样穿透（同一异常实例）
        val other = SQLException("connection refused")
        assertSame(other, widgetUniqueConflictRethrow(other, "it-w"))
    }

    /** 自引用因果环（反序列化可现态；cause 直返自身——takeUnless 同引用守卫终止探针） */
    private class SelfCycled : SQLException() {
        override val cause: Throwable?
            get() = this
    }

    @Test
    fun `23505 分流——因果环守卫与空消息穿透`() {
        val cycled = SelfCycled() // message null + cause 自环——两防御臂一并覆盖
        assertSame(cycled, widgetUniqueConflictRethrow(cycled, "it-w"))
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
}
