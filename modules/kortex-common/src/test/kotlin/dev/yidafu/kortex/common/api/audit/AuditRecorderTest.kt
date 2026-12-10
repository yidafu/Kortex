package dev.yidafu.kortex.common.api.audit

import io.kotest.assertions.withClue
import io.kotest.core.spec.IsolationMode
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import io.kotest.matchers.types.shouldBeSameInstanceAs
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.springframework.boot.test.context.runner.ApplicationContextRunner
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration

/*
 *  审计端口壳单元级用例化（2026-11-14 P3 收口批——三行提案；
 * 随调用方事务语义 = 实现侧 kortex-audit A1+A2 勾稽承载，本文只测端口壳）。
 */
class AuditRecorderTest :
    FunSpec({
        isolationMode = IsolationMode.InstancePerTest

        test("AuditEntry 载体——businessKey-detail-traceId 可空缺省（A2 扩展前字段面冻结锚）") {
            val minimal = AuditEntry(action = "WO_TRANSITION", actor = "alice")
            minimal.businessKey.shouldBeNull()
            minimal.detail.shouldBeNull()
            minimal.traceId.shouldBeNull()
            val full =
                AuditEntry(
                    action = "FORM_PUBLISH",
                    businessKey = "BK-1",
                    actor = "bob",
                    detail = buildJsonObject { put("version", 3) },
                    traceId = "t-1",
                )
            requireNotNull(full.detail)["version"].toString().toInt() shouldBe 3
            full.traceId shouldBe "t-1"
        }

        test("NoOp 缺省装配——@ConditionalOnMissingBean 降级面且 record 零抛") {
            NoOpAuditRecorder.record(AuditEntry(action = "NOOP", actor = "sys")) // 不抛即过
            ApplicationContextRunner()
                .withUserConfiguration(AuditRecorderConfiguration::class.java)
                .run { context ->
                    withClue("缺省 NoOp") {
                        context.getBean(AuditRecorder::class.java) shouldBeSameInstanceAs NoOpAuditRecorder
                    }
                }
        }

        test("域实现顶替——自定义 AuditRecorder bean 生效（NoOp 退场）") {
            // 域实现先注册——@ConditionalOnMissingBean 评估见既有 bean 即让位（装配顺序敏感）
            ApplicationContextRunner()
                .withUserConfiguration(DomainRecorderConfiguration::class.java, AuditRecorderConfiguration::class.java)
                .run { context ->
                    val recording =
                        withClue("域实现顶替后 NoOp 退场") {
                            context.getBean(AuditRecorder::class.java).shouldBeInstanceOf<RecordingRecorder>()
                        }
                    recording.record(AuditEntry(action = "REAL", actor = "carol"))
                    recording.recorded.single().action shouldBe "REAL"
                }
        }
    })

/** 顶替用记录桩（域实现位） */
private class RecordingRecorder : AuditRecorder {
    val recorded = mutableListOf<AuditEntry>()

    override fun record(entry: AuditEntry) {
        recorded += entry
    }
}

@Configuration(proxyBeanMethods = false)
private class DomainRecorderConfiguration {
    @Bean
    fun domainRecorder(): AuditRecorder = RecordingRecorder()
}
