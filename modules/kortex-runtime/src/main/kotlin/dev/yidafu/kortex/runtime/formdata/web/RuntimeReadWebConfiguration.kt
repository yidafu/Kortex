package dev.yidafu.kortex.runtime.formdata.web

import dev.yidafu.kortex.common.api.ApiEnvelope
import dev.yidafu.kortex.common.api.ErrorCodes
import dev.yidafu.kortex.common.api.FieldIssue
import java.time.OffsetDateTime
import kotlinx.datetime.Instant
import org.springframework.context.annotation.Configuration
import org.springframework.core.convert.converter.Converter
import org.springframework.format.FormatterRegistry
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.RestControllerAdvice
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer

/*
 * WB 读面 web 装配（切片 C8）：① kotlinx.datetime.Instant 查询参数转换器——生成接口
 * startedFrom/startedTo 以 kotlinx Instant 承载，Spring @DateTimeFormat 注解工厂不覆盖
 * kotlinx 类型（仅 java.time 族），无转换器即绑定失败；② runtime 包作用域类型失配 advice——
 * 枚举/数值 query 参数非法值 → 42201（读面参数校验全集「枚举非法」语义；scoped 到
 * dev.yidafu.kortex.runtime 控制器，不外溢其他域）。
 */

@Configuration(proxyBeanMethods = false)
class RuntimeReadWebConfiguration : WebMvcConfigurer {
    override fun addFormatters(registry: FormatterRegistry) {
        // 显式 Class 对注册（lambda Converter 泛型擦除——Spring 无法自推 S/T，须走 addConverter(Class, Class, ·) 通道）
        registry.addConverter(
            String::class.java,
            Instant::class.java,
            Converter { source -> Instant.parse(source.trim()) },
        )
        registry.addConverter(
            String::class.java,
            OffsetDateTime::class.java,
            Converter { source -> OffsetDateTime.parse(source.trim()) },
        )
    }
}

/** 读面参数类型失配收口（runtime 控制器作用域——枚举/时间/数值 query 非法值 → 42201 FieldIssue） */
@RestControllerAdvice(basePackages = ["dev.yidafu.kortex.runtime"])
class RuntimeReadTypeMismatchAdvice {
    @ExceptionHandler(MethodArgumentTypeMismatchException::class)
    fun handleTypeMismatch(ex: MethodArgumentTypeMismatchException): ResponseEntity<ApiEnvelope<List<FieldIssue>>> {
        val field = ex.name
        return ResponseEntity
            .status(422)
            .body(
                ApiEnvelope(
                    code = ErrorCodes.VALIDATION_FAILED.code,
                    message = "参数类型失配：$field（${ex.value}）",
                    data = listOf(FieldIssue(field, "类型失配")),
                    messageKey = ErrorCodes.VALIDATION_FAILED.messageKey,
                ),
            )
    }
}
