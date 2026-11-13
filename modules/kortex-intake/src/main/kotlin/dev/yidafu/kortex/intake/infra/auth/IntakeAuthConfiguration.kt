package dev.yidafu.kortex.intake.infra.auth

import dev.yidafu.kortex.common.crypto.CryptoBox
import dev.yidafu.kortex.intake.domain.repository.IntakeCredentialRepository
import java.time.Clock
import org.springframework.beans.factory.annotation.Value
import org.springframework.boot.web.servlet.FilterRegistrationBean
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.transaction.PlatformTransactionManager

/**
 * 接入面装配（核心设计 §2-2/§2-9）：CryptoBox（AES-GCM enc:v1:——密钥配置键 `kortex.crypto.key`
 *，经环境注入 KORTEX_CRYPTO_KEY，禁止明文配置与入库）+ 验签/摘要两过滤器挂载（app 装配层
 * 按域引入本配置；管理面控制器不挂 AK 走角色守卫）。
 *
 * 链序：OpenApiAuthFilter order=-10（/api/open/ 前缀 + /api/intake/push）先于
 * IdempotencyRequestDigestFilter order=0（/api 前缀全域携键才包装）——未鉴权请求零缓存工作。
 */
@Configuration(proxyBeanMethods = false)
class IntakeAuthConfiguration {
    @Bean
    fun cryptoBox(
        @Value("\${kortex.crypto.key:}") keyMaterial: String,
    ): CryptoBox = CryptoBox(keyMaterial)

    @Bean
    fun openApiAuthSettings(
        @Value("\${kortex.intake.open-api.signature-drift-seconds:300}") signatureDriftSeconds: Long,
        @Value("\${kortex.intake.open-api.max-body-bytes:2097152}") maxBodyBytes: Long,
    ): OpenApiAuthSettings = OpenApiAuthSettings(signatureDriftSeconds, maxBodyBytes)

    @Bean
    fun openCredentialVerifier(
        repository: IntakeCredentialRepository,
        cryptoBox: CryptoBox,
        settings: OpenApiAuthSettings,
        transactionManager: PlatformTransactionManager,
    ): OpenCredentialVerifier = OpenCredentialVerifier(repository, cryptoBox, settings, transactionManager, Clock.systemUTC())

    @Bean
    fun openApiAuthFilter(
        verifier: OpenCredentialVerifier,
        settings: OpenApiAuthSettings,
    ): FilterRegistrationBean<OpenApiAuthFilter> {
        val registration = FilterRegistrationBean(OpenApiAuthFilter(verifier, settings.maxBodyBytes))
        registration.addUrlPatterns("/api/open/*", "/api/intake/push")
        registration.order = OPEN_AUTH_FILTER_ORDER
        return registration
    }

    @Bean
    fun idempotencyRequestDigestFilter(): FilterRegistrationBean<IdempotencyRequestDigestFilter> {
        val registration = FilterRegistrationBean(IdempotencyRequestDigestFilter())
        registration.addUrlPatterns("/api/*")
        registration.order = DIGEST_FILTER_ORDER
        return registration
    }

    companion object {
        /** 验签过滤器链序（先于摘要过滤器 order=0——未鉴权零缓存工作） */
        const val OPEN_AUTH_FILTER_ORDER = -10

        const val DIGEST_FILTER_ORDER = 0
    }
}
