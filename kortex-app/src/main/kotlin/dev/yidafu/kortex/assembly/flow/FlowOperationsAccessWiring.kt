package dev.yidafu.kortex.assembly.flow

import dev.yidafu.kortex.dispatch.api.PersonProfileApi
import dev.yidafu.kortex.dispatch.api.PersonStatus
import dev.yidafu.kortex.flow.core.kernel.ports.FlowOperationsAccess
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration

@Configuration(proxyBeanMethods = false)
class FlowOperationsAccessWiring {
    @Bean
    fun flowOperationsAccess(people: PersonProfileApi): FlowOperationsAccess =
        FlowOperationsAccess { username ->
            val person = people.byUsername(username)
            person?.status == PersonStatus.ACTIVE && person.roleKeys.any(ADMIN_ROLES::contains)
        }

    private companion object {
        val ADMIN_ROLES = setOf("admin", "sysadmin", "process-admin")
    }
}
