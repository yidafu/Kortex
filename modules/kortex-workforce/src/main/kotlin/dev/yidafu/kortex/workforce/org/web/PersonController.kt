package dev.yidafu.kortex.workforce.org.web

import dev.yidafu.kortex.common.api.ErrorCodes
import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.workforce.api.model.ImportReport
import dev.yidafu.kortex.workforce.api.model.Person
import dev.yidafu.kortex.workforce.api.model.PersonDetail
import dev.yidafu.kortex.workforce.api.model.PersonPage
import dev.yidafu.kortex.workforce.api.model.PersonStatusChangeRequest
import dev.yidafu.kortex.workforce.api.model.PersonUpsert
import dev.yidafu.kortex.workforce.api.model.ReplaceOrgRelationsRequest
import dev.yidafu.kortex.workforce.api.model.ReplaceOrgRelationsRequestRelationsInner
import dev.yidafu.kortex.workforce.api.model.ReplaceRolesRequest
import dev.yidafu.kortex.workforce.api.model.ReplaceServiceRegionsRequest
import dev.yidafu.kortex.workforce.api.model.ReplaceSkillsRequest
import dev.yidafu.kortex.workforce.api.model.SkillKeyCatalogItem
import dev.yidafu.kortex.workforce.api.rest.PersonsApi
import dev.yidafu.kortex.workforce.org.core.PersonPageQuery
import dev.yidafu.kortex.workforce.org.core.PersonService
import dev.yidafu.kortex.workforce.org.core.PersonSkillView
import dev.yidafu.kortex.workforce.org.core.PersonStatusChangeCommand
import dev.yidafu.kortex.workforce.org.domain.table.PersonOrgRelType
import dev.yidafu.kortex.workforce.org.domain.table.PersonStatus
import dev.yidafu.kortex.workforce.org.web.mapper.toCreateCommand
import dev.yidafu.kortex.workforce.org.web.mapper.toUpdateCommand
import dev.yidafu.kortex.workforce.org.web.mapper.toWire
import org.springframework.core.io.Resource
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.multipart.MultipartFile

/*
 * /persons + /skill-keys 12 path 14 op 控制器（§2.5.1 #19-29）：W2 面实现（含技能目录）；
 * 角色分配替换（#26）随 C3 W3 角色批接线；Excel 族三端点（#27/28/29）契约照落、实现延后 §7-5。
 */

@RestController
class PersonController(
    private val personService: PersonService,
) : PersonsApi {
    override fun listPersons(
        page: Int,
        size: Int,
        sort: String?,
        filter: String?,
    ): ResponseEntity<PersonPage> {
        val query = PersonPageQuery.parse(page, size, sort, filter)
        val (rows, total) = personService.page(query)
        val safeSize = query.size
        return ResponseEntity.ok(
            PersonPage(
                items = rows.map { it.toWire() },
                page = query.page,
                propertySize = safeSize,
                total = total,
                totalPages = if (total == 0L) 0 else ((total + safeSize - 1) / safeSize).toInt(),
            ),
        )
    }

    override fun createPerson(
        personUpsert: PersonUpsert,
        idempotencyKey: String?,
    ): ResponseEntity<Person> = ResponseEntity.ok(personService.create(personUpsert.toCreateCommand()).toWire())

    override fun getPerson(id: Long): ResponseEntity<PersonDetail> = ResponseEntity.ok(personService.get(id).toWire())

    override fun updatePerson(
        id: Long,
        personUpsert: PersonUpsert,
    ): ResponseEntity<Person> {
        val version = personUpsert.version ?: 0L
        return ResponseEntity.ok(personService.update(id, personUpsert.toUpdateCommand(version)).toWire())
    }

    override fun changePersonStatus(
        id: Long,
        personStatusChangeRequest: PersonStatusChangeRequest,
    ): ResponseEntity<Person> =
        ResponseEntity.ok(
            personService
                .changeStatus(
                    id,
                    PersonStatusChangeCommand(
                        status = PersonStatus.valueOf(personStatusChangeRequest.status.name),
                        version = personStatusChangeRequest.version,
                    ),
                ).toWire(),
        )

    override fun replacePersonSkills(
        id: Long,
        replaceSkillsRequest: ReplaceSkillsRequest,
    ): ResponseEntity<Unit> {
        personService.replaceSkills(
            id,
            replaceSkillsRequest.skills.map { PersonSkillView(it.skillKey, it.level) },
        )
        return ResponseEntity.ok().build()
    }

    override fun listSkillKeys(): ResponseEntity<List<SkillKeyCatalogItem>> =
        ResponseEntity.ok(personService.listSkillKeys().map { it.toWire() })

    override fun replacePersonServiceRegions(
        id: Long,
        replaceServiceRegionsRequest: ReplaceServiceRegionsRequest,
    ): ResponseEntity<Unit> {
        personService.replaceServiceRegions(id, replaceServiceRegionsRequest.regionKeys, replaceServiceRegionsRequest.version)
        return ResponseEntity.ok().build()
    }

    override fun replacePersonOrgRelations(
        id: Long,
        replaceOrgRelationsRequest: ReplaceOrgRelationsRequest,
    ): ResponseEntity<Unit> {
        personService.replaceOrgRelations(
            id,
            replaceOrgRelationsRequest.relations.map { it.toDomainPair() },
        )
        return ResponseEntity.ok().build()
    }

    override fun replacePersonRoles(
        id: Long,
        replaceRolesRequest: ReplaceRolesRequest,
    ): ResponseEntity<Unit> {
        personService.replaceRoles(id, replaceRolesRequest.roleIds)
        return ResponseEntity.ok().build()
    }

    // ------------------------------------------------------------ Excel 族（§7-5 延后面——显式可辨占位）

    override fun importPersons(file: MultipartFile): ResponseEntity<ImportReport> =
        throw KortexException(ErrorCodes.NOT_IMPLEMENTED, "人员 Excel 导入随 §7-5 批实现")

    override fun exportPersons(): ResponseEntity<Resource> = throw KortexException(ErrorCodes.NOT_IMPLEMENTED, "人员 Excel 导出随 §7-5 批实现")

    override fun getPersonImportTemplate(): ResponseEntity<Resource> = throw KortexException(ErrorCodes.NOT_IMPLEMENTED, "人员导入模板随 §7-5 批实现")

    private fun ReplaceOrgRelationsRequestRelationsInner.toDomainPair(): Pair<Long, PersonOrgRelType> =
        orgId to PersonOrgRelType.valueOf(relType.name)
}
