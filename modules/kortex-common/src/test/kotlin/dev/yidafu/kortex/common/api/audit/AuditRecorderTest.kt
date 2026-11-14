package dev.yidafu.kortex.common.api.audit

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.springframework.boot.test.context.runner.ApplicationContextRunner
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration

/*
 * §5.4 审计端口壳单元级用例化（2026-11-14 P3 收口批——测试用例-平台底座.md 三行提案；
 * 随调用方事务语义 = 实现侧 kortex-audit A1+A2 勾稽承载，本文只测端口壳）。
 */
class AuditRecorderTest {
    @Test
    fun `AuditEntry 载体——businessKey-detail-traceId 可空缺省（A2 扩展前字段面冻结锚）`() {
        val minimal = AuditEntry(action = "WO_TRANSITION", actor = "alice")
        assertNull(minimal.businessKey)
        assertNull(minimal.detail)
        assertNull(minimal.traceId)
        val full =
            AuditEntry(
                action = "FORM_PUBLISH",
                businessKey = "BK-1",
                actor = "bob",
                detail = buildJsonObject { put("version", 3) },
                traceId = "t-1",
            )
        assertEquals(3, requireNotNull(full.detail)["version"].toString().toInt())
        assertEquals("t-1", full.traceId)
    }

    @Test
    fun `NoOp 缺省装配——@ConditionalOnMissingBean 降级面且 record 零抛`() {
        NoOpAuditRecorder.record(AuditEntry(action = "NOOP", actor = "sys")) // 不抛即过
        ApplicationContextRunner()
            .withUserConfiguration(AuditRecorderConfiguration::class.java)
            .run { context ->
                assertSame(NoOpAuditRecorder, context.getBean(AuditRecorder::class.java), "缺省 NoOp")
            }
    }

    @Test
    fun `域实现顶替——自定义 AuditRecorder bean 生效（NoOp 退场）`() {
        // 域实现先注册——@ConditionalOnMissingBean 评估见既有 bean 即让位（装配顺序敏感）
        ApplicationContextRunner()
            .withUserConfiguration(DomainRecorderConfiguration::class.java, AuditRecorderConfiguration::class.java)
            .run { context ->
                val recording = assertIs<RecordingRecorder>(context.getBean(AuditRecorder::class.java), "域实现顶替后 NoOp 退场")
                recording.record(AuditEntry(action = "REAL", actor = "carol"))
                assertEquals("REAL", recording.recorded.single().action)
            }
    }
}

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
