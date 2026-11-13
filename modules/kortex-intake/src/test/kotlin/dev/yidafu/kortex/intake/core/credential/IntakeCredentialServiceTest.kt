package dev.yidafu.kortex.intake.core.credential

import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.common.api.audit.NoOpAuditRecorder
import dev.yidafu.kortex.common.crypto.CryptoBox
import dev.yidafu.kortex.intake.domain.repository.IntakeCredentialRepository
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.mockito.Mockito

/*
 * 凭证服务防御臂单测（kover 补强——IT 不可达：行不存在 40445 各操作入口）。
 */
class IntakeCredentialServiceTest {
    private val repository = Mockito.mock(IntakeCredentialRepository::class.java)
    private val cryptoBox = CryptoBox("service-test-key-0123456789")
    private val service = IntakeCredentialService(repository, cryptoBox, NoOpAuditRecorder)

    private fun assertNotFound(block: () -> Unit) {
        val ex = assertThrows<KortexException> { block() }
        assertEquals(40445, ex.errorCode.code)
    }

    @Test
    fun `凭证不存在 40445 全操作入口`() {
        Mockito.`when`(repository.findById(999L)).thenReturn(null)
        assertNotFound { service.disable(999L) }
        assertNotFound { service.enable(999L) }
        assertNotFound { service.revoke(999L) }
        assertNotFound { service.rotate(999L) }
    }
}
