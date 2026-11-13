package dev.yidafu.kortex.workforce.org.domain.table

import dev.yidafu.kortex.common.db.AuditColumns
import java.time.OffsetDateTime
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.dao.id.LongIdTable
import org.jetbrains.exposed.v1.javatime.timestampWithTimeZone

/*
 * 人员组织域 W3 面三表（人员组织域核心设计 §2.3.6/§2.3.8）：kx_role / kx_person_role / kx_proxy_config。
 * Table 对象仅运行时映射声明（D21）；结构唯一权威 = 迁移 V12__workforce_role_proxy.sql。
 * kx_role 低频配置表无 version_no（§2.3.6）；kx_proxy_config 区间行整行更新无 version_no（§2.3.8）——
 * 区间互斥双保险第二道 = btree_gist 排他约束 ex_proxy_config_person_period（迁移 raw SQL 补段）。
 */

/** kx_role 业务/分派语义角色（两层分立 D24 业务层）：role_key UQ 创建后不可改；逻辑删与 status 正交 */
object RoleTable : LongIdTable("kx_role"), AuditColumns {
    val tenantId = varchar("tenant_id", 32).default("DEFAULT")
    val roleKey = varchar("role_key", 64)
    val name = varchar("name", 128)
    val description = varchar("description", 512).nullable()
    val status = varchar("status", 16).default(OrgStatus.ENABLED.name)
    val deleted = bool("deleted").default(false)
    override val createBy = varchar("create_by", 64)
    override val createTime = timestampWithTimeZone("create_time")
    override val updateBy = varchar("update_by", 64)
    override val updateTime = timestampWithTimeZone("update_time")

    init {
        uniqueIndex(customIndexName = "uk_role_key", roleKey)
        index(customIndexName = "idx_role_name", isUnique = false, name)
    }

    fun statusOf(row: ResultRow): OrgStatus = OrgStatus.valueOf(row[status])
}

data class RoleRow(
    val id: Long,
    val roleKey: String,
    val name: String,
    val description: String?,
    val status: OrgStatus,
) {
    companion object {
        fun of(r: ResultRow): RoleRow =
            RoleRow(
                id = r[RoleTable.id].value,
                roleKey = r[RoleTable.roleKey],
                name = r[RoleTable.name],
                description = r[RoleTable.description],
                status = RoleTable.statusOf(r),
            )
    }
}

/** kx_person_role 人员-角色多对多（人员编辑页批量勾选；整组替换 PUT 语义无行级 CAS） */
object PersonRoleTable : LongIdTable("kx_person_role"), AuditColumns {
    val tenantId = varchar("tenant_id", 32).default("DEFAULT")
    val personId = long("person_id")
    val roleId = long("role_id")
    override val createBy = varchar("create_by", 64)
    override val createTime = timestampWithTimeZone("create_time")
    override val updateBy = varchar("update_by", 64)
    override val updateTime = timestampWithTimeZone("update_time")

    init {
        uniqueIndex(customIndexName = "uk_person_role", personId, roleId)
        index(customIndexName = "idx_person_role_role", isUnique = false, roleId)
    }
}

/** kx_proxy_config 代理关系（同时段仅一个有效代理 = 服务层区间校验 + 排他约束双保险，§2.3.8） */
object ProxyConfigTable : LongIdTable("kx_proxy_config"), AuditColumns {
    val tenantId = varchar("tenant_id", 32).default("DEFAULT")
    val personId = long("person_id")
    val proxyPersonId = long("proxy_person_id")
    val startAt = timestampWithTimeZone("start_at")
    val endAt = timestampWithTimeZone("end_at").nullable()
    val reason = varchar("reason", 512).nullable()
    override val createBy = varchar("create_by", 64)
    override val createTime = timestampWithTimeZone("create_time")
    override val updateBy = varchar("update_by", 64)
    override val updateTime = timestampWithTimeZone("update_time")

    init {
        index(customIndexName = "idx_proxy_person", isUnique = false, personId)
        index(customIndexName = "idx_proxy_proxy_person", isUnique = false, proxyPersonId)
        index(customIndexName = "idx_proxy_end_at", isUnique = false, endAt)
    }
}

/** 人员-角色链行（画像 roleIds/roleKeys/roleNames 与详情聚合消费形态；uk_person_role 键） */
data class PersonRoleLink(
    val personId: Long,
    val roleId: Long,
) {
    companion object {
        fun of(r: ResultRow): PersonRoleLink = PersonRoleLink(personId = r[PersonRoleTable.personId], roleId = r[PersonRoleTable.roleId])
    }
}

data class ProxyConfigRow(
    val id: Long,
    val personId: Long,
    val proxyPersonId: Long,
    val startAt: OffsetDateTime,
    val endAt: OffsetDateTime?,
    val reason: String?,
) {
    companion object {
        fun of(r: ResultRow): ProxyConfigRow =
            ProxyConfigRow(
                id = r[ProxyConfigTable.id].value,
                personId = r[ProxyConfigTable.personId],
                proxyPersonId = r[ProxyConfigTable.proxyPersonId],
                startAt = r[ProxyConfigTable.startAt],
                endAt = r[ProxyConfigTable.endAt],
                reason = r[ProxyConfigTable.reason],
            )
    }
}
