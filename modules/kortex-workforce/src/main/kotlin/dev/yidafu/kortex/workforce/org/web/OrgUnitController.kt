package dev.yidafu.kortex.workforce.org.web

import dev.yidafu.kortex.common.api.ErrorCodes
import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.workforce.api.model.CompanyConfigRequest
import dev.yidafu.kortex.workforce.api.model.CrewConfigRequest
import dev.yidafu.kortex.workforce.api.model.ImportReport
import dev.yidafu.kortex.workforce.api.model.LeaderRequest
import dev.yidafu.kortex.workforce.api.model.OrgBlockingItems
import dev.yidafu.kortex.workforce.api.model.OrgMoveRequest
import dev.yidafu.kortex.workforce.api.model.OrgSortRequest
import dev.yidafu.kortex.workforce.api.model.OrgStatusChangeRequest
import dev.yidafu.kortex.workforce.api.model.OrgType
import dev.yidafu.kortex.workforce.api.model.OrgUnit
import dev.yidafu.kortex.workforce.api.model.OrgUnitUpsert
import dev.yidafu.kortex.workforce.api.rest.OrgUnitsApi
import dev.yidafu.kortex.workforce.org.core.OrgService
import dev.yidafu.kortex.workforce.org.core.PersonService
import dev.yidafu.kortex.workforce.org.domain.table.OrgType as DomainOrgType
import dev.yidafu.kortex.workforce.org.web.mapper.toCreateCommand
import dev.yidafu.kortex.workforce.org.web.mapper.toUpdateCommand
import dev.yidafu.kortex.workforce.org.web.mapper.toWire
import org.springframework.core.io.Resource
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.multipart.MultipartFile

/*
 * /org-units 14 path 16 op 控制器（§2.5.1 #1-14）：W1 面全量实现；
 * Excel 族三端点（#9/10/11）契约照落、实现延后 §7-5——挂 50101 显式可辨占位（不落 500 假象）。
 * 结构校验在 core；此处仅 wire↔domain 映射与枚举换轨。
 */

@RestController
class OrgUnitController(
    private val orgService: OrgService,
    private val personService: PersonService,
) : OrgUnitsApi {
    override fun getOrgUnitTree(
        parentId: Long?,
        type: OrgType?,
        keyword: String?,
    ): ResponseEntity<List<OrgUnit>> {
        val rows = orgService.tree(parentId, type?.let { DomainOrgType.valueOf(it.name) }, keyword)
        val leaderNames = personService.namesByIds(rows.mapNotNull { it.leaderId })
        return ResponseEntity.ok(rows.map { it.toWire(leaderNames[it.id]) })
    }

    override fun createOrgUnit(
        orgUnitUpsert: OrgUnitUpsert,
        idempotencyKey: String?,
    ): ResponseEntity<OrgUnit> = ResponseEntity.ok(orgService.create(orgUnitUpsert.toCreateCommand()).toWire())

    override fun getOrgUnit(id: Long): ResponseEntity<OrgUnit> {
        val row = orgService.get(id)
        val leaderName = row.leaderId?.let { personService.namesByIds(listOf(it))[it] }
        return ResponseEntity.ok(row.toWire(leaderName))
    }

    override fun updateOrgUnit(
        id: Long,
        orgUnitUpsert: OrgUnitUpsert,
        idempotencyKey: String?,
    ): ResponseEntity<OrgUnit> {
        val version = orgUnitUpsert.version ?: 0L
        return ResponseEntity.ok(orgService.update(id, orgUnitUpsert.toUpdateCommand(version)).toWire())
    }

    override fun deleteOrgUnit(id: Long): ResponseEntity<Unit> {
        orgService.delete(id)
        return ResponseEntity.ok().build()
    }

    override fun moveOrgUnit(
        id: Long,
        orgMoveRequest: OrgMoveRequest,
    ): ResponseEntity<OrgUnit> =
        ResponseEntity.ok(
            orgService.move(id, orgMoveRequest.targetParentId, orgMoveRequest.version).toWire(),
        )

    override fun sortOrgUnits(
        id: Long,
        orgSortRequest: OrgSortRequest,
    ): ResponseEntity<Unit> {
        orgService.sort(orgSortRequest.orderedIds)
        return ResponseEntity.ok().build()
    }

    override fun disableOrgUnit(
        id: Long,
        orgStatusChangeRequest: OrgStatusChangeRequest,
    ): ResponseEntity<OrgUnit> = ResponseEntity.ok(orgService.disable(id, orgStatusChangeRequest.version).toWire())

    override fun enableOrgUnit(
        id: Long,
        orgStatusChangeRequest: OrgStatusChangeRequest,
    ): ResponseEntity<OrgUnit> = ResponseEntity.ok(orgService.enable(id, orgStatusChangeRequest.version).toWire())

    override fun listOrgUnitBlockingItems(id: Long): ResponseEntity<OrgBlockingItems> =
        ResponseEntity.ok(orgService.blockingItems(id).toWire())

    override fun setOrgUnitCompanyConfig(
        id: Long,
        companyConfigRequest: CompanyConfigRequest,
    ): ResponseEntity<OrgUnit> =
        ResponseEntity.ok(
            orgService
                .companyConfig(
                    id = id,
                    dispatchCenterActor = companyConfigRequest.dispatchCenterActor,
                    departureHandoverPolicy = companyConfigRequest.departureHandoverPolicy,
                    version = companyConfigRequest.version,
                ).toWire(),
        )

    override fun setOrgUnitLeader(
        id: Long,
        leaderRequest: LeaderRequest,
    ): ResponseEntity<OrgUnit> = ResponseEntity.ok(orgService.leader(id, leaderRequest.leaderId, leaderRequest.version).toWire())

    override fun setOrgUnitCrewConfig(
        id: Long,
        crewConfigRequest: CrewConfigRequest,
    ): ResponseEntity<OrgUnit> =
        ResponseEntity.ok(
            orgService.crewConfig(id, crewConfigRequest.crewGroupRosterEnabled, crewConfigRequest.version).toWire(),
        )

    // ------------------------------------------------------------ Excel 族（§7-5 延后面——显式可辨占位）

    override fun importOrgUnits(file: MultipartFile): ResponseEntity<ImportReport> =
        throw KortexException(ErrorCodes.NOT_IMPLEMENTED, "组织 Excel 导入随 §7-5 批实现")

    override fun exportOrgUnits(): ResponseEntity<Resource> = throw KortexException(ErrorCodes.NOT_IMPLEMENTED, "组织 Excel 导出随 §7-5 批实现")

    override fun getOrgUnitImportTemplate(): ResponseEntity<Resource> =
        throw KortexException(ErrorCodes.NOT_IMPLEMENTED, "组织导入模板随 §7-5 批实现")
}
