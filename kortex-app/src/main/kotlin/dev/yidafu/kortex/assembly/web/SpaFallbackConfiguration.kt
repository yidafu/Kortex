package dev.yidafu.kortex.assembly.web

import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.boot.autoconfigure.condition.ConditionalOnResource
import org.springframework.context.annotation.Configuration
import org.springframework.web.servlet.HandlerExceptionResolver
import org.springframework.web.servlet.ModelAndView
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer
import org.springframework.web.servlet.resource.NoResourceFoundException

/**
 * SPA 路由回退装配（单 JAR 部署面，tools/package.sh 打包链专用——app 只做装配不做业务）：
 * 浏览器直开/硬刷新前端深链（如 /workbench/orders、/design/forms/{formKey}）时后端无对应文件，
 * 资源处理器抛 NoResourceFoundException——本面在异常解析链最前拦截无点深链转发 index.html，
 * 交 TanStack Router 客户端接管（未知路径由前端 NotFoundView 兜底）。根路径 / 由 Boot
 * welcome page 机制直供（启动日志可证 static/index.html 被登记为 welcome page）。
 *
 * 激活条件：classpath:/static/index.html 存在（@ConditionalOnResource）——bootRun 纯后端形态
 * （未打前端包）整体不激活，零行为扰动。
 *
 * 边界不变式（放行分支一律 return null 走原链，既有语义零扰动）：
 * - /api 不回退：/api 前缀请求放行 → GlobalExceptionHandler.handleNoResource → 40401 错误信封
 *   （既有语义，EnvelopeWire 面固化）——前端 ApiError 面不被 HTML 200 污染；
 * - 带点路径不回退：vite 产物末段均带扩展名（assets 目录下 .js/.css、favicon.ico、vite.svg），
 *   静态资源正常命中不进异常面；缺失资源（点在末段）放行 → 40401，资产 404 可诊断；
 * - 转发目标 /index.html 自身正常命中资源处理器（媒体类型/缓存头完整），无自引用环。
 *
 * 模式选择注记：不用 ViewControllerRegistry/@RequestMapping 深链模式——Spring 7 PathPattern
 * 禁止 `*` 出现在模式中段（"placed at the start or end"，bootRun 实证 Invalid mapping pattern），
 * 多级深链无合法单模式表达；异常解析链拦截是深度无关的统一入口。
 * forward 通道：返回 "forward:/index.html" 视图名经 Boot 兜底 InternalResourceViewResolver
 * 解析（ViewControllerRegistry 同款机制），DispatcherServlet 正常 render，无双写无异常泄漏。
 */
@Configuration
@ConditionalOnResource(resources = ["classpath:/static/index.html"])
class SpaFallbackConfiguration : WebMvcConfigurer {
    override fun extendHandlerExceptionResolvers(resolvers: MutableList<HandlerExceptionResolver>) {
        // 链首插入：其余分支 return null 顺序放行至 ExceptionHandlerExceptionResolver
        // （GlobalExceptionHandler 40401 信封）——仅无点深链被本面截走
        resolvers.add(0, SpaFallbackResolver())
    }
}

/** 资源未命中拦截器：非 NoResourceFoundException / /api / 带点路径全部放行 */
private class SpaFallbackResolver : HandlerExceptionResolver {
    override fun resolveException(
        request: HttpServletRequest,
        response: HttpServletResponse,
        handler: Any?,
        ex: Exception,
    ): ModelAndView? {
        if (ex !is NoResourceFoundException) return null
        val uri = request.requestURI
        if (uri == API_PREFIX || uri.startsWith("$API_PREFIX/")) return null
        val resourcePath = ex.resourcePath
        if (resourcePath.contains('.')) return null
        return ModelAndView(FORWARD_INDEX)
    }

    private companion object {
        const val API_PREFIX = "/api"
        const val FORWARD_INDEX = "forward:/index.html"
    }
}
