package dev.yidafu.kortex.workforce.org.domain.table

import dev.yidafu.kortex.common.db.AuditColumns
import dev.yidafu.kortex.common.json.KJson
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.dao.id.LongIdTable
import org.jetbrains.exposed.v1.javatime.timestampWithTimeZone
import org.jetbrains.exposed.v1.json.jsonb

/*
 * 人员组织域「组织/人员」W1/W2 面五表（人员组织域核心设计 §2.3.2–§2.3.5；列集对齐原仓 OrgTables.kt，
 * 行为基线冻结取材）：kx_org_unit / kx_crew_tree / kx_person / kx_person_org / kx_person_skill。
 * Table 对象仅运行时映射声明（D21 禁 SchemaUtils）；结构唯一权威 = 迁移 V10__workforce_core.sql。
 * 枚举列 varchar 无 CHECK（§2.3.1 加值免 DDL），值域权威 = 就近 enum、与契约生成枚举同源；
 * 四枚举（OrgType/OrgStatus/PersonStatus/PersonOrgRelType）挂各自首表声明。
 * kx_role/kx_person_role/kx_proxy_config/kx_workload_snapshot 随 W3/W4 批（§2.4.5 文件树空位即裁剪声明）。
 */

/** 组织单元类型（层级矩阵入参，§2.4.1） */
enum class OrgType { GROUP, COMPANY, DEPT, CREW, POSITION }

/** 组织/班组树状态（停用 ⇄ 启用可逆；组织与树共用） */
enum class OrgStatus { ENABLED, DISABLED }

/** 人员状态（离职不可逆——状态机见 §2.4.2 迁移表） */
enum class PersonStatus { ACTIVE, LEAVE, RESIGNED }

/** 人员-组织关系类型（主属唯一 / 兼职可多个） */
enum class PersonOrgRelType { PRIMARY, CONCURRENT }

/** kx_person.service_region_keys 载体（§2.3.10）：元素非空白 + 去重（原仓同构） */
@Serializable
data class ServiceRegionKeys(
    val values: List<String>,
) {
    init {
        require(values.all { it.isNotBlank() }) { "service_region_keys 元素不可为空白" }
        require(values.distinct().size == values.size) { "service_region_keys 元素不可重复" }
    }
}

/** JSONB 编解码单源（KJson 统一配置；Table DSL 与仓读写共用） */
object ServiceRegionKeysCarrier {
    fun serialize(value: ServiceRegionKeys): String = KJson.default.encodeToString(ServiceRegionKeys.serializer(), value)

    fun deserialize(raw: String): ServiceRegionKeys = KJson.default.decodeFromString(ServiceRegionKeys.serializer(), raw)
}

/** ext_json 自由载荷边界（§7-6）：裸 JSON 树载体（JsonElement），非托管扩展、消费方不得依赖结构 */
object ExtJsonCarrier {
    fun serialize(value: JsonElement): String = KJson.default.encodeToString(JsonElement.serializer(), value)

    fun deserialize(raw: String): JsonElement = KJson.default.parseToJsonElement(raw)
}

/** kx_org_unit 组织单元：org_key UQ 不可改、path 物化路径（行政树）、班组树双轨（D17）、leader 任意类型可配 */
object OrgUnitTable : LongIdTable("kx_org_unit"), AuditColumns {
    val tenantId = varchar("tenant_id", 32).default("DEFAULT")
    val orgKey = varchar("org_key", 64)
    val name = varchar("name", 128)
    val orgType = varchar("org_type", 16)
    val parentId = long("parent_id").nullable()
    val path = varchar("path", 512)
    val crewTreeKey = varchar("crew_tree_key", 64).nullable()
    val crewParentId = long("crew_parent_id").nullable()
    val sortOrder = integer("sort_order").default(0)
    val status = varchar("status", 16).default(OrgStatus.ENABLED.name)
    val dispatchCenterActor = varchar("dispatch_center_actor", 64).nullable()
    val departureHandoverPolicy = varchar("departure_handover_policy", 24).default("PROMPT_MANUAL")
    val leaderId = long("leader_id").nullable()
    val crewGroupRosterEnabled = bool("crew_group_roster_enabled").default(true)
    val versionNo = long("version_no").default(0)
    override val createBy = varchar("create_by", 64)
    override val createTime = timestampWithTimeZone("create_time")
    override val updateBy = varchar("update_by", 64)
    override val updateTime = timestampWithTimeZone("update_time")

    init {
        uniqueIndex(customIndexName = "uk_org_unit_key", orgKey)
        index(customIndexName = "idx_org_unit_parent", isUnique = false, parentId)
        index(customIndexName = "idx_org_unit_path", isUnique = false, path)
        index(customIndexName = "idx_org_unit_status", isUnique = false, status)
        index(customIndexName = "idx_org_unit_crew_tree", isUnique = false, crewTreeKey)
        index(customIndexName = "idx_org_unit_crew_parent", isUnique = false, crewParentId)
    }

    fun typeOf(row: ResultRow): OrgType = OrgType.valueOf(row[orgType])

    fun statusOf(row: ResultRow): OrgStatus = OrgStatus.valueOf(row[status])
}

data class OrgUnitRow(
    val id: Long,
    val orgKey: String,
    val name: String,
    val orgType: OrgType,
    val parentId: Long?,
    val path: String,
    val crewTreeKey: String?,
    val crewParentId: Long?,
    val sortOrder: Int,
    val status: OrgStatus,
    val dispatchCenterActor: String?,
    val departureHandoverPolicy: String,
    val leaderId: Long?,
    val crewGroupRosterEnabled: Boolean,
    val versionNo: Long,
) {
    companion object {
        fun of(r: ResultRow): OrgUnitRow =
            OrgUnitRow(
                id = r[OrgUnitTable.id].value,
                orgKey = r[OrgUnitTable.orgKey],
                name = r[OrgUnitTable.name],
                orgType = OrgUnitTable.typeOf(r),
                parentId = r[OrgUnitTable.parentId],
                path = r[OrgUnitTable.path],
                crewTreeKey = r[OrgUnitTable.crewTreeKey],
                crewParentId = r[OrgUnitTable.crewParentId],
                sortOrder = r[OrgUnitTable.sortOrder],
                status = OrgUnitTable.statusOf(r),
                dispatchCenterActor = r[OrgUnitTable.dispatchCenterActor],
                departureHandoverPolicy = r[OrgUnitTable.departureHandoverPolicy],
                leaderId = r[OrgUnitTable.leaderId],
                crewGroupRosterEnabled = r[OrgUnitTable.crewGroupRosterEnabled],
                versionNo = r[OrgUnitTable.versionNo],
            )
    }
}

/** kx_crew_tree 班组树主数据（D17）：tree_key kebab-case UQ 不可改；deleted 逻辑删与 status 正交 */
object CrewTreeTable : LongIdTable("kx_crew_tree"), AuditColumns {
    val tenantId = varchar("tenant_id", 32).default("DEFAULT")
    val treeKey = varchar("tree_key", 64)
    val name = varchar("name", 128)
    val description = varchar("description", 512).nullable()
    val status = varchar("status", 16).default(OrgStatus.ENABLED.name)
    val versionNo = long("version_no").default(0)
    val deleted = bool("deleted").default(false)
    override val createBy = varchar("create_by", 64)
    override val createTime = timestampWithTimeZone("create_time")
    override val updateBy = varchar("update_by", 64)
    override val updateTime = timestampWithTimeZone("update_time")

    init {
        uniqueIndex(customIndexName = "uk_crew_tree_key", treeKey)
        index(customIndexName = "idx_crew_tree_status", isUnique = false, status)
    }

    fun statusOf(row: ResultRow): OrgStatus = OrgStatus.valueOf(row[status])
}

data class CrewTreeRow(
    val id: Long,
    val treeKey: String,
    val name: String,
    val description: String?,
    val status: OrgStatus,
    val versionNo: Long,
) {
    companion object {
        fun of(r: ResultRow): CrewTreeRow =
            CrewTreeRow(
                id = r[CrewTreeTable.id].value,
                treeKey = r[CrewTreeTable.treeKey],
                name = r[CrewTreeTable.name],
                description = r[CrewTreeTable.description],
                status = CrewTreeTable.statusOf(r),
                versionNo = r[CrewTreeTable.versionNo],
            )
    }
}

/** kx_person 人员：username UQ 不可改（D23 全平台规范键）；区域字段弱引用承载；RESIGNED 终态代逻辑删 */
object PersonTable : LongIdTable("kx_person"), AuditColumns {
    val tenantId = varchar("tenant_id", 32).default("DEFAULT")
    val username = varchar("username", 64)
    val employeeNo = varchar("employee_no", 64).nullable()
    val name = varchar("name", 64)
    val status = varchar("status", 16).default(PersonStatus.ACTIVE.name)
    val superiorId = long("superior_id").nullable()
    val homeRegionKey = varchar("home_region_key", 64).nullable()
    val serviceRegionKeys =
        jsonb(
            "service_region_keys",
            ServiceRegionKeysCarrier::serialize,
            ServiceRegionKeysCarrier::deserialize,
        ).nullable()
    val mobile = varchar("mobile", 32).nullable()
    val email = varchar("email", 128).nullable()
    val extJson =
        jsonb(
            "ext_json",
            ExtJsonCarrier::serialize,
            ExtJsonCarrier::deserialize,
        ).nullable()
    val versionNo = long("version_no").default(0)
    override val createBy = varchar("create_by", 64)
    override val createTime = timestampWithTimeZone("create_time")
    override val updateBy = varchar("update_by", 64)
    override val updateTime = timestampWithTimeZone("update_time")

    init {
        // uk_person_employee_no 依 PG 默认 NULLS DISTINCT：多个 NULL 工号不冲突（§2.3.4）
        uniqueIndex(customIndexName = "uk_username", username)
        uniqueIndex(customIndexName = "uk_person_employee_no", employeeNo)
        index(customIndexName = "idx_person_status", isUnique = false, status)
        index(customIndexName = "idx_person_superior", isUnique = false, superiorId)
    }

    fun statusOf(row: ResultRow): PersonStatus = PersonStatus.valueOf(row[status])
}

data class PersonRow(
    val id: Long,
    val username: String,
    val employeeNo: String?,
    val name: String,
    val status: PersonStatus,
    val superiorId: Long?,
    val homeRegionKey: String?,
    val serviceRegionKeys: ServiceRegionKeys?,
    val mobile: String?,
    val email: String?,
    val extJson: JsonElement?,
    val versionNo: Long,
) {
    companion object {
        fun of(r: ResultRow): PersonRow =
            PersonRow(
                id = r[PersonTable.id].value,
                username = r[PersonTable.username],
                employeeNo = r[PersonTable.employeeNo],
                name = r[PersonTable.name],
                status = PersonTable.statusOf(r),
                superiorId = r[PersonTable.superiorId],
                homeRegionKey = r[PersonTable.homeRegionKey],
                serviceRegionKeys = r[PersonTable.serviceRegionKeys],
                mobile = r[PersonTable.mobile],
                email = r[PersonTable.email],
                extJson = r[PersonTable.extJson],
                versionNo = r[PersonTable.versionNo],
            )
    }
}

/** kx_person_org 人员-组织关系：主属唯一 = 部分唯一索引 uk_person_org_primary（迁移 raw SQL，§2.3.5） */
object PersonOrgTable : LongIdTable("kx_person_org"), AuditColumns {
    val tenantId = varchar("tenant_id", 32).default("DEFAULT")
    val personId = long("person_id")
    val orgId = long("org_id")
    val relType = varchar("rel_type", 16)
    override val createBy = varchar("create_by", 64)
    override val createTime = timestampWithTimeZone("create_time")
    override val updateBy = varchar("update_by", 64)
    override val updateTime = timestampWithTimeZone("update_time")

    init {
        uniqueIndex(customIndexName = "uk_person_org", personId, orgId)
        index(customIndexName = "idx_person_org_org", isUnique = false, orgId)
    }

    fun relTypeOf(row: ResultRow): PersonOrgRelType = PersonOrgRelType.valueOf(row[relType])
}

data class PersonOrgRow(
    val id: Long,
    val personId: Long,
    val orgId: Long,
    val relType: PersonOrgRelType,
) {
    companion object {
        fun of(r: ResultRow): PersonOrgRow =
            PersonOrgRow(
                id = r[PersonOrgTable.id].value,
                personId = r[PersonOrgTable.personId],
                orgId = r[PersonOrgTable.orgId],
                relType = PersonOrgTable.relTypeOf(r),
            )
    }
}

/** kx_person_skill 技能：无主数据表，在册键集即目录（GET /skill-keys 去重聚合 + 持有人数） */
object PersonSkillTable : LongIdTable("kx_person_skill"), AuditColumns {
    val tenantId = varchar("tenant_id", 32).default("DEFAULT")
    val personId = long("person_id")
    val skillKey = varchar("skill_key", 64)
    val level = integer("level")
    override val createBy = varchar("create_by", 64)
    override val createTime = timestampWithTimeZone("create_time")
    override val updateBy = varchar("update_by", 64)
    override val updateTime = timestampWithTimeZone("update_time")

    init {
        uniqueIndex(customIndexName = "uk_person_skill", personId, skillKey)
    }
}

data class PersonSkillRow(
    val personId: Long,
    val skillKey: String,
    val level: Int,
) {
    companion object {
        fun of(r: ResultRow): PersonSkillRow =
            PersonSkillRow(
                personId = r[PersonSkillTable.personId],
                skillKey = r[PersonSkillTable.skillKey],
                level = r[PersonSkillTable.level],
            )
    }
}

/** 技能键目录条目（skill_key 去重聚合 + 持有人数，字典序） */
data class SkillKeyUsageRow(
    val skillKey: String,
    val personCount: Long,
)
