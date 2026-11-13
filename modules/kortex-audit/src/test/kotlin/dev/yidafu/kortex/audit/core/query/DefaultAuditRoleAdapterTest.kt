package dev.yidafu.kortex.audit.core.query

import dev.yidafu.kortex.audit.api.AuditRolePort
import dev.yidafu.kortex.common.api.audit.AuditRecorder
import dev.yidafu.kortex.common.api.audit.AuditRecorderConfiguration
import dev.yidafu.kortex.common.api.audit.NoOpAuditRecorder
import java.util.function.Supplier
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.springframework.boot.test.context.runner.ApplicationContextRunner

/*
 * 端口降级装配测试（§2-1-5 安全缺省 / §2-1-3 NoOp 降级——纯 JVM）：
 * 缺席装配 = 缺省 bean 落位不阻断；绑定侧真实现优先、缺省退位。
 */
class DefaultAuditRoleAdapterTest {
    private val roleRunner = ApplicationContextRunner().withUserConfiguration(AuditRoleAdapterConfiguration::class.java)

    @Test
    fun `AuditRolePort 缺席 - 域内缺省恒 false 落位（PARTICIPANT 安全缺省）`() {
        roleRunner.run { context ->
            assertThat(context).hasSingleBean(AuditRolePort::class.java)
            assertFalse(context.getBean(AuditRolePort::class.java).isAuditor())
        }
    }

    @Test
    fun `AuditRolePort 绑定侧真实现优先 - 缺省退位`() {
        roleRunner
            .withBean(
                AuditRolePort::class.java,
                Supplier {
                    object : AuditRolePort {
                        override fun isAuditor() = true
                    }
                },
            ).run { context ->
                assertThat(context).hasSingleBean(AuditRolePort::class.java)
                assertTrue(context.getBean(AuditRolePort::class.java).isAuditor())
            }
    }

    @Test
    fun `AuditRecorder 审计域缺席 - common NoOp 降级装配不阻断`() {
        ApplicationContextRunner()
            .withUserConfiguration(AuditRecorderConfiguration::class.java)
            .run { context ->
                assertThat(context).hasSingleBean(AuditRecorder::class.java)
                assertSame(NoOpAuditRecorder, context.getBean(AuditRecorder::class.java))
            }
    }
}
