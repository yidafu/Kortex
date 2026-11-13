package dev.yidafu.kortex.workforce.org.web

import dev.yidafu.kortex.workforce.api.model.CrewOrgUnit
import dev.yidafu.kortex.workforce.api.model.CrewTree
import dev.yidafu.kortex.workforce.api.model.CrewTreeCreate
import dev.yidafu.kortex.workforce.api.model.CrewTreeUpdate
import dev.yidafu.kortex.workforce.api.model.CrewTreeWithCount
import dev.yidafu.kortex.workforce.api.model.OrgStatusChangeRequest
import dev.yidafu.kortex.workforce.api.rest.CrewTreesApi
import dev.yidafu.kortex.workforce.org.core.CrewTreeService
import dev.yidafu.kortex.workforce.org.core.PersonService
import dev.yidafu.kortex.workforce.org.domain.table.OrgStatus
import dev.yidafu.kortex.workforce.org.web.mapper.toCommand
import dev.yidafu.kortex.workforce.org.web.mapper.toWire
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.RestController

/*
 * /crew-trees 4 path 7 op 控制器（§2.5.1 #15-18）：W1 面全量实现。
 * 树内班组层级含 leaderName 读侧装配（namesByIds 批查）。
 */

@RestController
class CrewTreeController(
    private val crewTreeService: CrewTreeService,
    private val personService: PersonService,
) : CrewTreesApi {
    override fun listCrewTrees(): ResponseEntity<List<CrewTreeWithCount>> = ResponseEntity.ok(crewTreeService.list().map { it.toWire() })

    override fun createCrewTree(
        crewTreeCreate: CrewTreeCreate,
        idempotencyKey: String?,
    ): ResponseEntity<CrewTree> = ResponseEntity.ok(crewTreeService.create(crewTreeCreate.toCommand()).toWire())

    override fun getCrewTree(treeKey: String): ResponseEntity<CrewTree> = ResponseEntity.ok(crewTreeService.get(treeKey).toWire())

    override fun updateCrewTree(
        treeKey: String,
        crewTreeUpdate: CrewTreeUpdate,
    ): ResponseEntity<CrewTree> = ResponseEntity.ok(crewTreeService.update(treeKey, crewTreeUpdate.toCommand()).toWire())

    override fun deleteCrewTree(treeKey: String): ResponseEntity<Unit> {
        crewTreeService.delete(treeKey)
        return ResponseEntity.ok().build()
    }

    override fun changeCrewTreeStatus(
        treeKey: String,
        orgStatusChangeRequest: OrgStatusChangeRequest,
    ): ResponseEntity<CrewTree> =
        ResponseEntity.ok(
            crewTreeService
                .changeStatus(
                    treeKey,
                    OrgStatus.valueOf(orgStatusChangeRequest.status.name),
                    orgStatusChangeRequest.version,
                ).toWire(),
        )

    override fun listCrewTreeOrgUnits(
        treeKey: String,
        includeDisabled: Boolean,
    ): ResponseEntity<List<CrewOrgUnit>> {
        val crews = crewTreeService.listCrews(treeKey, includeDisabled)
        val leaderNames = personService.namesByIds(crews.mapNotNull { it.leaderId })
        return ResponseEntity.ok(crews.map { it.toWire(leaderNames[it.orgId]) })
    }
}
