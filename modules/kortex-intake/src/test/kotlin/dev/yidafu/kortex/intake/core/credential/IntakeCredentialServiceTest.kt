package dev.yidafu.kortex.intake.core.credential

import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.common.api.audit.NoOpAuditRecorder
import dev.yidafu.kortex.common.crypto.CryptoBox
import dev.yidafu.kortex.intake.domain.repository.IntakeCredentialRepository
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.IsolationMode
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import org.mockito.Mockito

/*
 * 凭证服务防御臂单测（kover 补强——IT 不可达：行不存在 40445 各操作入口）。
 */
class IntakeCredentialServiceTest :
    FunSpec({
        isolationMode = IsolationMode.InstancePerTest

        val repository = Mockito.mock(IntakeCredentialRepository::class.java)
        val cryptoBox = CryptoBox("service-test-key-0123456789")
        val service = IntakeCredentialService(repository, cryptoBox, NoOpAuditRecorder)

        fun assertNotFound(block: () -> Unit) {
            shouldThrow<KortexException> { block() }.errorCode.code shouldBe 40445
        }

        test("凭证不存在 40445 全操作入口") {
            Mockito.`when`(repository.findById(999L)).thenReturn(null)
            assertNotFound { service.disable(999L) }
            assertNotFound { service.enable(999L) }
            assertNotFound { service.revoke(999L) }
            assertNotFound { service.rotate(999L) }
        }
    })
