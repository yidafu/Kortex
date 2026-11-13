package dev.yidafu.kortex.workforce.org.web

import dev.yidafu.kortex.workforce.api.model.PersonProfileList
import dev.yidafu.kortex.workforce.api.rest.PersonProfilesApi
import dev.yidafu.kortex.workforce.org.core.PersonService
import dev.yidafu.kortex.workforce.org.web.mapper.toProfileList
import kotlinx.datetime.Instant
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.RestController

/*
 * GET /person-profiles 批量画像控制器（§2.5.1 #30）：组织/技能一次聚合（无 N+1）；
 * moment 入参收下但 onDuty/workload 恒 null（RosterViewApi/WorkloadApi 供给随 W4/排班域接管——缺位期语义）。
 * 入参上限随 §7-9 裁定后钳制（当前 personIds 必填即生成器 @NotNull 兜底）。
 */

@RestController
class PersonProfileController(
    private val personService: PersonService,
) : PersonProfilesApi {
    override fun listPersonProfiles(
        personIds: List<Long>,
        moment: Instant?,
    ): ResponseEntity<PersonProfileList> = ResponseEntity.ok(personService.profiles(personIds.distinct()).toProfileList())
}
