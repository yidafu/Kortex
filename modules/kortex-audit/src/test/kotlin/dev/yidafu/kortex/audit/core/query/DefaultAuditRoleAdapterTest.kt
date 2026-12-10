package dev.yidafu.kortex.audit.core.query

import dev.yidafu.kortex.audit.api.AuditRolePort
import dev.yidafu.kortex.common.api.audit.AuditRecorder
import dev.yidafu.kortex.common.api.audit.AuditRecorderConfiguration
import dev.yidafu.kortex.common.api.audit.NoOpAuditRecorder
import io.kotest.core.spec.IsolationMode
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.booleans.shouldBeFalse
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.types.shouldBeSameInstanceAs
import java.util.function.Supplier
import org.assertj.core.api.Assertions.assertThat
import org.springframework.boot.test.context.runner.ApplicationContextRunner

/*
 * 端口降级装配测试（安全缺省 / NoOp 降级——纯 JVM）：
 * 缺席装配 = 缺省 bean 落位不阻断；绑定侧真实现优先、缺省退位。
 * 容器面断言（hasSingleBean）留 AssertJ——Spring 只提供 AssertJ 风格的 ApplicationContextAssertProvider，
 * kotest 无对应物；此处混用是技术边界，不是风格不统一。
 */
class DefaultAuditRoleAdapterTest :
    FunSpec({
        isolationMode = IsolationMode.InstancePerTest

        val roleRunner = ApplicationContextRunner().withUserConfiguration(AuditRoleAdapterConfiguration::class.java)

        test("AuditRolePort 缺席 - 域内缺省恒 false 落位（PARTICIPANT 安全缺省）") {
            roleRunner.run { context ->
                assertThat(context).hasSingleBean(AuditRolePort::class.java)
                context.getBean(AuditRolePort::class.java).isAuditor().shouldBeFalse()
            }
        }

        test("AuditRolePort 绑定侧真实现优先 - 缺省退位") {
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
                    context.getBean(AuditRolePort::class.java).isAuditor().shouldBeTrue()
                }
        }

        test("AuditRecorder 审计域缺席 - common NoOp 降级装配不阻断") {
            ApplicationContextRunner()
                .withUserConfiguration(AuditRecorderConfiguration::class.java)
                .run { context ->
                    assertThat(context).hasSingleBean(AuditRecorder::class.java)
                    context.getBean(AuditRecorder::class.java) shouldBeSameInstanceAs NoOpAuditRecorder
                }
        }
    })
