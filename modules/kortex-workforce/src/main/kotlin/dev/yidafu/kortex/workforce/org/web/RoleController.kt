package dev.yidafu.kortex.workforce.org.web

import dev.yidafu.kortex.workforce.api.model.Role
import dev.yidafu.kortex.workforce.api.model.RolePage
import dev.yidafu.kortex.workforce.api.model.RoleReferences
import dev.yidafu.kortex.workforce.api.model.RoleUpsert
import dev.yidafu.kortex.workforce.api.rest.RolesApi
import dev.yidafu.kortex.workforce.org.core.RolePageQuery
import dev.yidafu.kortex.workforce.org.core.RoleService
import dev.yidafu.kortex.workforce.org.web.mapper.toCreateCommand
import dev.yidafu.kortex.workforce.org.web.mapper.toUpdateCommand
import dev.yidafu.kortex.workforce.org.web.mapper.toWire
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.RestController

/*
 * /roles 3 path 4 op 控制器（§2.5.1 #31-33 + 引用反查）：C3 W3 面接线。
 * controller 只做协议适配——DSL 解析（白名单 42201）在 core RolePageQuery，命令/事务在 RoleService。
 */
@RestController
class RoleController(
    private val roleService: RoleService,
) : RolesApi {
    override fun listRoles(
        page: Int,
        size: Int,
        sort: String?,
        filter: String?,
    ): ResponseEntity<RolePage> {
        val query = RolePageQuery.parse(page, size, sort, filter)
        val (rows, total) = roleService.page(query)
        return ResponseEntity.ok(
            RolePage(
                items = rows.map { it.toWire() },
                page = query.page,
                propertySize = query.size,
                total = total,
                totalPages = if (total == 0L) 0 else ((total + query.size - 1) / query.size).toInt(),
            ),
        )
    }

    override fun createRole(
        roleUpsert: RoleUpsert,
        idempotencyKey: String?,
    ): ResponseEntity<Role> = ResponseEntity.ok(roleService.create(roleUpsert.toCreateCommand()).toWire())

    override fun getRole(id: Long): ResponseEntity<Role> = ResponseEntity.ok(roleService.get(id).toWire())

    override fun updateRole(
        id: Long,
        roleUpsert: RoleUpsert,
    ): ResponseEntity<Role> = ResponseEntity.ok(roleService.update(id, roleUpsert.toUpdateCommand()).toWire())

    override fun listRoleReferences(id: Long): ResponseEntity<RoleReferences> = ResponseEntity.ok(roleService.references(id).toWire())
}
