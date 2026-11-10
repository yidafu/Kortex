package dev.yidafu.kortex.common.web

import dev.yidafu.kortex.common.actor.ActorContext
import dev.yidafu.kortex.common.actor.ActorSnapshot
import jakarta.servlet.FilterChain
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.web.filter.OncePerRequestFilter

/**
 * 平台统一身份头装配过滤器：X-Actor-Id → [ActorContext]（auth 面落码前的最小身份载体；
 * 身份校验/角色装饰随人员组织域 W 批补齐）。头缺席 = 不装配（匿名），由端点按需
 * ActorContext.require() 显式拒绝——过滤器不做强制，机器通道回调/系统内部路径不经过此语义。
 */
class ActorContextFilter : OncePerRequestFilter() {
    override fun doFilterInternal(
        request: HttpServletRequest,
        response: HttpServletResponse,
        filterChain: FilterChain,
    ) {
        val actorId = request.getHeader(ActorSnapshot.ACTOR_HEADER)?.trim()
        try {
            if (!actorId.isNullOrBlank()) {
                ActorContext.set(ActorSnapshot(username = actorId))
            }
            filterChain.doFilter(request, response)
        } finally {
            ActorContext.clear()
        }
    }
}
