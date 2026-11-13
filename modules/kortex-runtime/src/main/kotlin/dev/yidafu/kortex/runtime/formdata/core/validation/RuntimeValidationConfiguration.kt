package dev.yidafu.kortex.runtime.formdata.core.validation

import dev.yidafu.kortex.script.BoundScriptEvaluator
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration

/*
 * 提交校验链装配（十一规则缺省序：10/20/30/40/50/60/65/70/80/90/100——§4.3-25 + P3.2 三键
 * 60 默认值填充 / 65 计算重算〔defaultValue → compute → validateScript 链序〕；可增规则入链 =
 * 替换 SubmitValidator bean 整体注入）。视图权限缺省 = 全可编辑（R12-a 槽位缺省链，
 * 流程域表驱动实现经 app 装配替换）。
 */
@Configuration(proxyBeanMethods = false)
class RuntimeValidationConfiguration {
    @Bean
    @ConditionalOnMissingBean(PermissionSetProvider::class)
    fun greenFieldPermissionProvider(): PermissionSetProvider = GreenFieldPermissionProvider

    @Bean
    @ConditionalOnMissingBean(SubmitValidator::class)
    fun submitValidator(
        permissionProvider: PermissionSetProvider,
        evaluator: BoundScriptEvaluator,
    ): SubmitValidator =
        SubmitValidator(
            permissionProvider,
            listOf(
                ViewPermissionRule(),
                FieldExistenceRule(),
                DeadlineLockRule(),
                EditableScopeRule(),
                MaskValueStripRule(),
                DefaultValueFillRule(evaluator),
                ComputeRecalcRule(evaluator),
                RequiredFieldRule(),
                BusinessValidationRule(evaluator),
                TamperDetectRule(),
                RowOperationRule(),
            ),
        )
}
