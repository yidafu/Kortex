package dev.yidafu.kortex.common.web

import io.kotest.core.spec.IsolationMode
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import java.lang.reflect.Proxy
import java.sql.Connection
import java.sql.SQLException
import javax.sql.DataSource

/**
 * /api/health 探测逻辑纯 JVM 单测（信封与端点接线由 kortex-app ScaffoldBootIT 起服全链断言）。
 * stub = JDK 动态代理（本仓不引 mock 库；接口面只收敛 isValid/getConnection/close 三方法）。
 */
class HealthControllerTest :
    FunSpec({
        isolationMode = IsolationMode.InstancePerTest

        // ---------------------------------------------------------------- stub（动态代理，三方法面）

        fun stubConnection(isValid: Boolean?): Connection =
            Proxy.newProxyInstance(
                HealthControllerTest::class.java.classLoader,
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

        fun stubDataSource(isValid: Boolean?): DataSource =
            Proxy.newProxyInstance(
                HealthControllerTest::class.java.classLoader,
                arrayOf(DataSource::class.java),
            ) { _, method, args ->
                when (method.name) {
                    "getConnection" -> stubConnection(isValid)
                    "unwrap" -> args?.getOrNull(0)
                    "isWrapperFor" -> false
                    else -> null
                }
            } as DataSource

        test("db 连通探活返回 UP") {
            probeDb(stubDataSource(isValid = true)) shouldBe true
        }

        test("isValid 返回 false 判 DOWN") {
            probeDb(stubDataSource(isValid = false)) shouldBe false
        }

        test("探测抛异常判 DOWN（fail-safe 宁报 DOWN 不误报 UP）") {
            probeDb(stubDataSource(isValid = null)) shouldBe false
        }

        test("DataSource 缺位判 DOWN") {
            probeDb(null) shouldBe false
        }

        test("健康载荷双态常量与 HTTP 语义一致") {
            HealthStatus.UP shouldBe "UP"
            HealthStatus.DOWN shouldBe "DOWN"
        }
    })
