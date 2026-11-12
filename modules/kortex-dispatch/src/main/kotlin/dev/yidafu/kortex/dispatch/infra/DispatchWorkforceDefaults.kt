package dev.yidafu.kortex.dispatch.infra

import dev.yidafu.kortex.dispatch.api.OrgQueryApi
import dev.yidafu.kortex.dispatch.api.OrgUnitView
import dev.yidafu.kortex.dispatch.api.PersonProfileApi
import dev.yidafu.kortex.dispatch.api.PersonProfileView
import dev.yidafu.kortex.dispatch.api.PersonStatus
import dev.yidafu.kortex.dispatch.api.PersonSummaryView
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration

/*
 * workforce 端口缺省装配（§2.1 端口表：起步 = dev 最小供给适配器，真实供给随人员组织域
 * W 批换装——@ConditionalOnMissingBean 让位注入）。语义基线：
 * - PersonProfileApi = assume-active（请求即在职画像）——dev 无 workforce 时安全网不误杀；
 * - OrgQueryApi = 空组织世界（无成员/无树）——圈人面空结果进兜底链；
 * - RosterViewApi / WorkloadApi / ProxyApi **不设缺省 bean**——能力缺位经 ObjectProvider
 *   探测走既有跳过语义（§11-7：班表缺位跳过 / 无快照不比较 / 无代理策略=LEAVE 过滤）。
 */

@Configuration
class DispatchWorkforceDefaults {
    @Bean
    @ConditionalOnMissingBean(PersonProfileApi::class)
    fun devPersonProfileApi(): PersonProfileApi =
        object : PersonProfileApi {
            override fun byUsername(username: String): PersonProfileView =
                PersonProfileView(username = username, status = PersonStatus.ACTIVE)

            override fun batchByUsername(usernames: Collection<String>): List<PersonProfileView> =
                usernames.distinct().map { username -> PersonProfileView(username = username, status = PersonStatus.ACTIVE) }

            override fun listByRoleKey(roleKey: String): List<PersonSummaryView> = emptyList()
        }

    @Bean
    @ConditionalOnMissingBean(OrgQueryApi::class)
    fun devOrgQueryApi(): OrgQueryApi =
        object : OrgQueryApi {
            override fun getOrgByKey(orgKey: String): OrgUnitView? = null

            override fun listOrgMembers(orgKey: String): List<PersonSummaryView> = emptyList()

            override fun listSubtreeOrgKeys(orgKey: String): List<String> = listOf(orgKey)

            override fun resolveCompany(orgKey: String): OrgUnitView? = null

            override fun listByCrewTree(treeKey: String): List<OrgUnitView> = emptyList()
        }
}
