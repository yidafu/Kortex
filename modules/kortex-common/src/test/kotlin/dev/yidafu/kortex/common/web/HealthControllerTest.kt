package dev.yidafu.kortex.common.web

import java.lang.reflect.Proxy
import java.sql.Connection
import java.sql.SQLException
import javax.sql.DataSource
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * /api/health 探测逻辑纯 JVM 单测（信封与端点接线由 kortex-app ScaffoldBootIT 起服全链断言）。
 * stub = JDK 动态代理（本仓不引 mock 库；接口面只收敛 isValid/getConnection/close 三方法）。
 */
class HealthControllerTest {
    @Test
    fun `db 连通探活返回 UP`() {
        assertTrue(probeDb(stubDataSource(isValid = true)))
    }

    @Test
    fun `isValid 返回 false 判 DOWN`() {
        assertFalse(probeDb(stubDataSource(isValid = false)))
    }

    @Test
    fun `探测抛异常判 DOWN（fail-safe 宁报 DOWN 不误报 UP）`() {
        assertFalse(probeDb(stubDataSource(isValid = null)))
    }

    @Test
    fun `DataSource 缺位判 DOWN`() {
        assertFalse(probeDb(null))
    }

    @Test
    fun `健康载荷双态常量与 HTTP 语义一致`() {
        assertEquals("UP", HealthStatus.UP)
        assertEquals("DOWN", HealthStatus.DOWN)
    }

    // ---------------------------------------------------------------- stub（动态代理，三方法面）

    private fun stubDataSource(isValid: Boolean?): DataSource =
        Proxy.newProxyInstance(
            javaClass.classLoader,
            arrayOf(DataSource::class.java),
        ) { _, method, args ->
            when (method.name) {
                "getConnection" -> stubConnection(isValid)
                "unwrap" -> args?.getOrNull(0)
                "isWrapperFor" -> false
                else -> null
            }
        } as DataSource

    private fun stubConnection(isValid: Boolean?): Connection =
        Proxy.newProxyInstance(
            javaClass.classLoader,
            arrayOf(Connection::class.java),
        ) { _, method, args ->
            when (method.name) {
                // isValid = null 表示探测路径直接抛异常（连接已坏语义）
                "isValid" -> {
                    if (isValid == null) {
                        throw SQLException("connection broken")
                    } else {
                        isValid
                    }
                }

                "close" -> {
                    Unit
                }

                "unwrap" -> {
                    args?.getOrNull(0)
                }

                "isWrapperFor" -> {
                    false
                }

                else -> {
                    null
                }
            }
        } as Connection
}
