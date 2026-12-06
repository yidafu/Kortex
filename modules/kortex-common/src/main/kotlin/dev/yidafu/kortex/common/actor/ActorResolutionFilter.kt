package dev.yidafu.kortex.common.actor

import dev.yidafu.kortex.common.api.ApiEnvelope
import dev.yidafu.kortex.common.api.ErrorCode
import dev.yidafu.kortex.common.json.KJson
import jakarta.servlet.FilterChain
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import kotlinx.serialization.builtins.serializer
import org.springframework.beans.factory.ObjectProvider
import org.springframework.core.Ordered
import org.springframework.core.annotation.Order
import org.springframework.stereotype.Component
import org.springframework.web.filter.OncePerRequestFilter

/*
 * 操作人主数据解析过滤器（D3 校验档，人员组织域核心设计 §2.6——原仓 ActorInterceptor + ActorValidator
 * 委托链的 K2 形态）：在最小载体过滤器（web.ActorContextFilter，裸快照透传）之后运行，经
 * [ActorResolutionPort]（实现 = workforce 域双面单实现）做双标识解析并回填规范快照。
 *
 * 行为矩阵（既有最小载体语义不破坏——缺位降级三档）：
 * - X-Actor-Id 缺失 → 不装配不拒绝（匿名），需要身份的端点经 [ActorContext.require] 显式 40101
 *   （机器通道回调/健康探活不受影响）；
 * - SYSTEM 键 → 豁免主数据校验，固定系统快照（M01 §4.2 系统触发口径）；
 * - 解析 NotFound → 40102 / Resigned → 40103，就地写同构错误信封并终止链（离职透传即时拒绝）；
 * - 端口 bean 缺位（workforce 域未装配）→ 保持现最小载体行为（裸快照透传，不校验）。
 *
 * 生命周期归属：外层 web.ActorContextFilter 持有 ActorContext 清理职责（更低 order 其 finally 后执行），
 * 本过滤器拒绝路径直接 return 即由外层统一清理。
 */
@Component
@Order(ActorResolutionFilter.ORDER)
class ActorResolutionFilter(
    private val resolutionProvider: ObjectProvider<ActorResolutionPort>,
) : OncePerRequestFilter(),
    Ordered {
    override fun doFilterInternal(
        request: HttpServletRequest,
        response: HttpServletResponse,
        filterChain: FilterChain,
    ) {
        val actorId = request.getHeader(ActorSnapshot.ACTOR_HEADER)?.trim()
        if (actorId.isNullOrEmpty()) {
            filterChain.doFilter(request, response)
            return
        }
        if (actorId == ActorContext.SYSTEM_ACTOR_KEY) {
            ActorContext.set(ActorContext.SYSTEM)
            filterChain.doFilter(request, response)
            return
        }
        val port = resolutionProvider.getIfAvailable()
        if (port == null) {
            // 供给域缺位：保持最小载体行为（裸快照已由外层过滤器装配）
            filterChain.doFilter(request, response)
            return
        }
        when (val outcome = port.resolve(actorId)) {
            is ActorResolutionOutcome.Resolved -> {
                ActorContext.set(outcome.snapshot)
                filterChain.doFilter(request, response)
            }

            ActorResolutionOutcome.NotFound -> {
                reject(response, ActorErrorCodes.ACTOR_NOT_FOUND, "操作人不存在：$actorId")
            }

            ActorResolutionOutcome.Resigned -> {
                reject(response, ActorErrorCodes.ACTOR_RESIGNED, "操作人已离职：$actorId")
            }
        }
    }

    /** 过滤器层无全局异常处理器兜底——错误信封就地写线（与 GlobalExceptionHandler 同构格式） */
    private fun reject(
        response: HttpServletResponse,
        errorCode: ErrorCode,
        message: String,
    ) {
        response.status = errorCode.code / HTTP_STATUS_DIVISOR
        response.contentType = CONTENT_TYPE_JSON
        response.characterEncoding = Charsets.UTF_8.name()
        val envelope = ApiEnvelope<Unit>(code = errorCode.code, message = message, messageKey = errorCode.messageKey)
        response.writer.write(KJson.default.encodeToString(ApiEnvelope.serializer(Unit.serializer()), envelope))
    }

    override fun getOrder(): Int = ORDER

    companion object {
        /** 紧随最小载体过滤器（web.KortexWebConfiguration.ACTOR_FILTER_ORDER = HIGHEST_PRECEDENCE + 100）之后 */
        const val ORDER = Ordered.HIGHEST_PRECEDENCE + 101

        private const val HTTP_STATUS_DIVISOR = 100

        private const val CONTENT_TYPE_JSON = "application/json"
    }
}
