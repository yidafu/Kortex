package dev.yidafu.kortex.assembly.flow

import dev.yidafu.kortex.flow.api.FlowOperationsAdmins
import dev.yidafu.kortex.flow.core.kernel.ports.FlowOperationsAccess
import java.util.concurrent.atomic.AtomicBoolean
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.ObjectProvider
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration

/**
 * 流程运维面准入的装配（把内核端口 `FlowOperationsAccess` 接到本产品的授权轴上）。
 *
 * 这里**只有接线，没有判据**。判据是「这个人是不是工单管理员」，它的输入是授权名单表，
 * 名单住在业务侧 ⇒ 判定跟着数据走（两臂口径见实现方 `ActorRoleFlowOperationsAdmins`：
 * 工单管理员档命中 + 人员在职）。原先这两臂写在本文件里，读的是 `PersonProfileView.roleKeys`
 * 与公司 base-service 的角色字面量 {admin, sysadmin, process-admin} 的交集 ——
 * 那是另一套角色体系，本产品从没做过「公司角色 = 工单管理员」这个决定，
 * 公司侧改一个角色名就会在这里被读成「这人不再是管理员」，且无人知晓。
 *
 * 为什么中间隔一格 `FlowOperationsAdmins` 而不是让本文件直接注业务端口：
 * 装配根对业务层的合法动作只有依赖登记与包扫描，一旦形参上出现业务类型，
 * 「核心不感知业务层」这条方向线就从装配处破口（由 `CompanyDependencyBoundaryTest` 机器钉住，
 * 本文件对它零 import）。端口签名只有登录账号与布尔，判据留在该在的地方。
 *
 * 端口缺位的口径 = **落到「非管理员」+ 一次性 WARN，不炸启动**：实现方属业务授权轴
 * （本检出为 Kortex 核心侧，没有这个 bean），而流程运维面在缺位态也必须能让上下文起来 ——
 * 装配根里任何一处硬依赖都会把「没有业务授权实现」的部署变成启动失败。
 * 缺位时的答案是「没有人是管理员」：fail-closed，运维面进不去但看得见那句 WARN，
 * 比「按公司角色放行一批没做过决定的人」安全。WARN 只发一次：这条判据每次流程运维调用都会走，
 * 逐次刷屏会把真正要看的那句淹掉。
 */
@Configuration(proxyBeanMethods = false)
class FlowOperationsAccessWiring {
    private val missingAdminsWarned = AtomicBoolean(false)

    @Bean
    fun flowOperationsAccess(admins: ObjectProvider<FlowOperationsAdmins>): FlowOperationsAccess =
        FlowOperationsAccess { username -> admins.ifAvailable?.isAdmin(username) ?: denyWithoutAdmins() }

    private fun denyWithoutAdmins(): Boolean {
        if (missingAdminsWarned.compareAndSet(false, true)) {
            log.warn(
                "流程运维面无管理员：FlowOperationsAdmins 端口没有实现 bean" +
                    "（本检出为 Kortex 核心侧，业务授权轴未提供该实现），本判据一律按非管理员处理（fail-closed）",
            )
        }
        return false
    }

    private companion object {
        private val log = LoggerFactory.getLogger(FlowOperationsAccessWiring::class.java)
    }
}
