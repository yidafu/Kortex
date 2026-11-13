package dev.yidafu.kortex.workforce.org.core

import dev.yidafu.kortex.common.actor.ActorContext
import dev.yidafu.kortex.common.api.ErrorCodes
import dev.yidafu.kortex.common.api.FieldIssue
import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.workforce.org.domain.repository.CrewTreeRepository
import dev.yidafu.kortex.workforce.org.domain.repository.OrgUnitRepository
import dev.yidafu.kortex.workforce.org.domain.repository.PersonRepository
import dev.yidafu.kortex.workforce.org.domain.table.OrgStatus
import dev.yidafu.kortex.workforce.org.domain.table.OrgType
import dev.yidafu.kortex.workforce.org.domain.table.OrgUnitRow
import dev.yidafu.kortex.workforce.org.domain.table.PersonStatus
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

/*
 * 组织应用服务（原仓 OrgService 530 行编排对齐；OrgConfigAudit 不携带 §2.4-5——审计四件套承载）：
 * 树双模型（parent_id 直亲 + path 子树）、层级矩阵 + 班组树头例外（§2.4.8④）、班组树字段校验（§2.4.8⑤）、
 * move 五步单事务（§2.4.6）、停用前置清单（§2.4.8⑥）、删除硬校验（42201 字段级——§2.4.1 实码口径）。
 * @Transactional 只挂 core（仓不发起新事务）；CAS 0 行 → 40902。
 */

@Service
class OrgService(
    private val orgRepo: OrgUnitRepository,
    private val crewTreeRepo: CrewTreeRepository,
    private val personRepo: PersonRepository,
    private val properties: WorkforceProperties,
    private val notifier: WorkforceEventNotifier,
) {
    // ------------------------------------------------------------ 查询

    @Transactional(readOnly = true, rollbackFor = [Exception::class])
    fun tree(
        parentId: Long?,
        type: OrgType?,
        keyword: String?,
    ): List<OrgUnitRow> =
        if (type != null || !keyword.isNullOrBlank()) {
            orgRepo.search(type, keyword)
        } else {
            orgRepo.findChildren(parentId, includeDisabled = true)
        }

    @Transactional(readOnly = true, rollbackFor = [Exception::class])
    fun get(id: Long): OrgUnitRow = orgRepo.findById(id) ?: throw notFound()

    @Transactional(readOnly = true, rollbackFor = [Exception::class])
    fun blockingItems(id: Long): OrgBlockingItems {
        val self = get(id)
        val subtree = orgRepo.findSubtree(self.path, includeDisabled = true)
        val orgIds = subtree.map { it.id }.toSet()
        val inSubtree = personRepo.listByOrgIn(orgIds)
        val persons =
            personRepo
                .findByIds(inSubtree.map { it.personId }.distinct())
                .filter { it.status != PersonStatus.RESIGNED }
                .map { PersonBrief(it.id, it.username, it.name, it.status) }
        val enabledSubOrgs =
            subtree
                .filter { it.id != self.id && it.status == OrgStatus.ENABLED }
                .map { OrgBrief(it.id, it.orgKey, it.name, it.orgType) }
        return OrgBlockingItems(persons, enabledSubOrgs)
    }

    // ------------------------------------------------------------ 写路径

    @Transactional(rollbackFor = [Exception::class])
    fun create(cmd: CreateOrgCommand): OrgUnitRow {
        val orgKey = cmd.orgKey.trim()
        requireField(orgKey.isNotEmpty(), "orgKey", "org_key 不可为空")
        requireField(orgKey.length <= 64, "orgKey", "org_key 长度上限 64")
        requireField(cmd.name.isNotBlank(), "name", "组织名称不可为空")
        requireField(orgRepo.findByKey(orgKey) == null, "orgKey", "org_key 已存在：$orgKey")
        val parent = cmd.parentId?.let { requireOrg(it) }
        validateHierarchy(cmd.orgType, parent, cmd.crewTreeKey)
        validateCrewFields(cmd.orgType, cmd.crewTreeKey, cmd.crewParentId, selfId = null)
        validatePersonRefs(cmd.leaderId, cmd.dispatchCenterActor)

        val path = parent?.let { "${it.path}$orgKey/" } ?: "/$orgKey/"
        val actor = currentActor()
        val id =
            orgRepo.insert(
                orgKey = orgKey,
                name = cmd.name,
                orgType = cmd.orgType,
                parentId = cmd.parentId,
                path = path,
                crewTreeKey = cmd.crewTreeKey,
                crewParentId = cmd.crewParentId,
                sortOrder = cmd.sortOrder,
                dispatchCenterActor = cmd.dispatchCenterActor,
                departureHandoverPolicy = cmd.departureHandoverPolicy,
                leaderId = cmd.leaderId,
                crewGroupRosterEnabled = cmd.crewGroupRosterEnabled,
                actor = actor,
            )
        // 后置条件（刚插入行必在库）——throw 臂收口 requireInserted 单点（直测面），调用点无分支
        val row = requireInserted(orgRepo.findById(id), id)
        notifier.orgChanged("CREATED", id, orgKey)
        return row
    }

    @Transactional(rollbackFor = [Exception::class])
    fun update(
        id: Long,
        cmd: UpdateOrgCommand,
    ): OrgUnitRow {
        val self = get(id)
        requireField(cmd.name.isNotBlank(), "name", "组织名称不可为空")
        val parent = cmd.parentId?.let { requireOrg(it) }
        if (parent != null) {
            if (parent.id == self.id) {
                throw fieldError("parentId", "上级不可为自身")
            }
            // 与 move() 同式守卫：父指自身子孙 → path 自嵌套成环，下游上溯死循环（§2.4.8②）
            if (parent.path.startsWith(self.path)) {
                throw KortexException(WorkforceErrorCodes.ORG_HIERARCHY_VIOLATION, "上级不可为自身子孙节点")
            }
        }
        validateHierarchy(cmd.orgType, parent, cmd.crewTreeKey)
        validateCrewFields(cmd.orgType, cmd.crewTreeKey, cmd.crewParentId, selfId = id)
        validatePersonRefs(cmd.leaderId, cmd.dispatchCenterActor)

        val newPath = parent?.let { "${it.path}${self.orgKey}/" } ?: "/${self.orgKey}/"
        val pathChanged = newPath != self.path
        casUpdate(
            id,
            self.orgKey,
            cmd.version,
            OrgFullUpdate(
                name = cmd.name,
                orgType = cmd.orgType,
                parentId = cmd.parentId,
                path = newPath,
                crewTreeKey = cmd.crewTreeKey,
                crewParentId = cmd.crewParentId,
                sortOrder = cmd.sortOrder,
                dispatchCenterActor = cmd.dispatchCenterActor,
                departureHandoverPolicy = cmd.departureHandoverPolicy,
                leaderId = cmd.leaderId,
                crewGroupRosterEnabled = cmd.crewGroupRosterEnabled,
            ),
        )
        if (pathChanged) rewriteSubtreePaths(self, newPath)
        notifier.orgChanged("UPDATED", id, self.orgKey)
        return get(id)
    }

    /** 移动子树（§2.4.6 五步单事务）：禁移入自身/自身子孙；层级矩阵复校；子树 path 批量改写 */
    @Transactional(rollbackFor = [Exception::class])
    fun move(
        id: Long,
        targetParentId: Long?,
        version: Long,
    ): OrgUnitRow {
        val self = get(id)
        val target = targetParentId?.let { requireOrg(it) }
        if (target != null) {
            if (target.id == self.id) {
                throw KortexException(WorkforceErrorCodes.ORG_HIERARCHY_VIOLATION, "不可移动到自身")
            }
            if (target.path.startsWith(self.path)) {
                throw KortexException(WorkforceErrorCodes.ORG_HIERARCHY_VIOLATION, "不可移动到自身子孙节点下")
            }
            validateHierarchy(self.orgType, target, self.crewTreeKey)
        } else {
            validateHierarchy(self.orgType, null, self.crewTreeKey)
        }
        val newPath = target?.let { "${it.path}${self.orgKey}/" } ?: "/${self.orgKey}/"
        casUpdate(id, self.orgKey, version, self.fullUpdateOf(parentId = targetParentId, path = newPath))
        if (newPath != self.path) rewriteSubtreePaths(self, newPath)
        notifier.orgChanged("MOVED", id, self.orgKey)
        return get(id)
    }

    /** 同级排序（orderedIds 全序重排；空清单 42201；全序覆盖无 CAS） */
    @Transactional(rollbackFor = [Exception::class])
    fun sort(orderedIds: List<Long>) {
        requireField(orderedIds.isNotEmpty(), "orderedIds", "同级排序清单不可为空")
        orgRepo.updateSortOrder(orderedIds, currentActor())
        notifier.orgChanged("SORTED")
    }

    /** 停用（§2.4.8⑥）：在册人员（未离职）或启用中子组织任一非零 → 40910 + 双计数 message */
    @Transactional(rollbackFor = [Exception::class])
    fun disable(
        id: Long,
        version: Long,
    ): OrgUnitRow {
        val self = get(id)
        val blocking = blockingItems(id)
        if (blocking.persons.isNotEmpty() || blocking.enabledSubOrgs.isNotEmpty()) {
            throw KortexException(
                WorkforceErrorCodes.ORG_DISABLE_BLOCKED,
                "停用被阻断：在册人员 ${blocking.persons.size} 名、启用中子组织 ${blocking.enabledSubOrgs.size} 个",
            )
        }
        casStatus(id, self.orgKey, version, OrgStatus.DISABLED)
        notifier.orgChanged("DISABLED", id, self.orgKey)
        return get(id)
    }

    @Transactional(rollbackFor = [Exception::class])
    fun enable(
        id: Long,
        version: Long,
    ): OrgUnitRow {
        val self = get(id)
        casStatus(id, self.orgKey, version, OrgStatus.ENABLED)
        notifier.orgChanged("ENABLED", id, self.orgKey)
        return get(id)
    }

    /** 删除（硬删除无逻辑删列）：前置 = 无子组织（含停用）+ 无挂靠人员（主属 ∪ 兼职）；阻断 42201 字段级 */
    @Transactional(rollbackFor = [Exception::class])
    fun delete(id: Long) {
        val self = get(id)
        if (orgRepo.findChildren(id, includeDisabled = true).isNotEmpty()) {
            throw fieldError("id", "存在子组织，不可删除（建议停用）")
        }
        if (personRepo.listByOrg(id).isNotEmpty()) {
            throw fieldError("id", "存在关联人员（主属/兼职），不可删除")
        }
        orgRepo.deleteById(id)
        notifier.orgChanged("DELETED", id, self.orgKey)
    }

    /** 调度中心账号 + 离职转派策略：仅公司级（含根 GROUP 根节点 parentId==null）可配；账号须在职 */
    @Transactional(rollbackFor = [Exception::class])
    fun companyConfig(
        id: Long,
        dispatchCenterActor: String?,
        departureHandoverPolicy: String,
        version: Long,
    ): OrgUnitRow {
        val self = get(id)
        if (self.orgType != OrgType.COMPANY && self.parentId != null) {
            throw fieldError("id", "仅公司级组织（含根）可配置调度中心账号")
        }
        if (dispatchCenterActor != null) requireActivePersonByKey(dispatchCenterActor, "dispatchCenterActor")
        casUpdate(
            id,
            self.orgKey,
            version,
            self.fullUpdateOf(dispatchCenterActor = dispatchCenterActor, departureHandoverPolicy = departureHandoverPolicy),
        )
        notifier.orgChanged("COMPANY_CONFIG", id, self.orgKey)
        return get(id)
    }

    /** 组织负责人：任意 org_type 可配，须在职；null = 清除 */
    @Transactional(rollbackFor = [Exception::class])
    fun leader(
        id: Long,
        leaderId: Long?,
        version: Long,
    ): OrgUnitRow {
        val self = get(id)
        if (leaderId != null) requireActivePerson(leaderId, "leaderId")
        casUpdate(id, self.orgKey, version, self.fullUpdateOf(leaderId = leaderId))
        notifier.orgChanged("LEADER", id, self.orgKey)
        return get(id)
    }

    /** 整组排班开关：仅班组可配 */
    @Transactional(rollbackFor = [Exception::class])
    fun crewConfig(
        id: Long,
        crewGroupRosterEnabled: Boolean,
        version: Long,
    ): OrgUnitRow {
        val self = get(id)
        if (self.orgType != OrgType.CREW) {
            throw fieldError("id", "仅班组可配置整组排班开关")
        }
        casUpdate(id, self.orgKey, version, self.fullUpdateOf(crewGroupRosterEnabled = crewGroupRosterEnabled))
        notifier.orgChanged("CREW_CONFIG", id, self.orgKey)
        return get(id)
    }

    // ------------------------------------------------------------ 校验

    /** 层级矩阵校验（§2.4.8④）+ 班组树头例外：CREW 无行政父且 crew_tree_key 非空时放行 */
    private fun validateHierarchy(
        child: OrgType,
        parent: OrgUnitRow?,
        crewTreeKey: String?,
    ) {
        val matrix = properties.hierarchyMatrix()
        if (matrix.isAllowed(child, parent?.orgType)) return
        if (child == OrgType.CREW && parent == null && !crewTreeKey.isNullOrBlank()) return
        throw KortexException(
            WorkforceErrorCodes.ORG_HIERARCHY_VIOLATION,
            "层级约束不允许：$child 挂载于 ${parent?.orgType ?: "根"}",
        )
    }

    /** 班组树校验（§2.4.8⑤）：CREW 必选启用树；树内上级须同树 CREW 且不成环；非 CREW 携带班组字段拒绝 */
    private fun validateCrewFields(
        orgType: OrgType,
        crewTreeKey: String?,
        crewParentId: Long?,
        selfId: Long?,
    ) {
        if (orgType != OrgType.CREW) {
            if (crewTreeKey != null || crewParentId != null) {
                throw fieldError("crewTreeKey", "非班组节点不可配置班组树字段（D17）")
            }
            return
        }
        if (crewTreeKey.isNullOrBlank()) {
            throw KortexException(WorkforceErrorCodes.ORG_CREW_TREE_REQUIRED, "班组必须归属唯一班组树（缺 tree_key）")
        }
        val tree = crewTreeRepo.findByKey(crewTreeKey)
        if (tree == null || tree.status != OrgStatus.ENABLED) {
            throw KortexException(WorkforceErrorCodes.CREW_TREE_NOT_FOUND, "班组树不存在或已停用：$crewTreeKey")
        }

        if (crewParentId != null) {
            val parent = orgRepo.findById(crewParentId)
            if (parent == null || parent.orgType != OrgType.CREW || parent.crewTreeKey != crewTreeKey) {
                throw KortexException(WorkforceErrorCodes.ORG_CREW_PARENT_MISMATCH, "树内上级须为同树班组：$crewParentId")
            }
            // 成环校验：沿树内父链上溯（深度有限逐级查库，§2.4.8⑤——班组树链不入 path 故逐级上溯带上界）
            var cursor: Long? = crewParentId
            var depth = 0
            while (cursor != null && depth < MAX_CREW_CHAIN_DEPTH) {
                if (cursor == selfId) {
                    throw KortexException(WorkforceErrorCodes.ORG_CREW_PARENT_MISMATCH, "树内上级成环")
                }
                cursor = orgRepo.findById(cursor)?.crewParentId
                depth++
            }
        }
    }

    private fun validatePersonRefs(
        leaderId: Long?,
        dispatchCenterActor: String?,
    ) {
        leaderId?.let { requireActivePerson(it, "leaderId") }
        dispatchCenterActor?.let { requireActivePersonByKey(it, "dispatchCenterActor") }
    }

    private fun requireOrg(id: Long): OrgUnitRow = orgRepo.findById(id) ?: throw notFound()

    private fun requireActivePerson(
        personId: Long,
        field: String,
    ) {
        val person = personRepo.findById(personId)
        when {
            person == null -> throw fieldError(field, "人员不存在：$personId")
            person.status == PersonStatus.RESIGNED -> throw fieldError(field, "人员已离职：${person.username}")
        }
    }

    private fun requireActivePersonByKey(
        username: String,
        field: String,
    ) {
        val person = personRepo.findByUsername(username)
        when {
            person == null -> throw fieldError(field, "人员不存在：$username")
            person.status == PersonStatus.RESIGNED -> throw fieldError(field, "人员已离职：$username")
        }
    }

    /**
     * 子树路径批量改写（§2.4.8①）：findSubtree 前缀匹配取全子树（含停用节点——path 是存储内扫描键非引用）→
     * 映射 = newSelfPath + row.path.removePrefix(self.path) → 同事务批量 UPDATE（version_no 自增）。
     */
    private fun rewriteSubtreePaths(
        self: OrgUnitRow,
        newSelfPath: String,
    ) {
        val subtree = orgRepo.findSubtree(self.path, includeDisabled = true)
        // 单臂改写：remapSubtreePath 对自身行（rowPath == selfPath）前缀全剥恰返回 newSelfPath，
        // 自判分支多余（move 时序中自身行先改写，结果集实际不含 self——双保险语义等价）
        val mapping = HashMap<Long, String>(subtree.size)
        for (row in subtree) {
            mapping[row.id] = remapSubtreePath(self.path, newSelfPath, row.path)
        }
        orgRepo.updatePaths(mapping, currentActor())
    }

    /**
     * CAS 全列更新收敛点（0 行 = 40902）：update 编辑面携带 cmd 全值；move/company-config/leader/
     * crew-config 定向面经 [OrgUnitRow.fullUpdateOf] 以自持列原值回写 + 目标列覆写（可空列清空显式携带）。
     */
    private fun casUpdate(
        id: Long,
        orgKey: String,
        version: Long,
        full: OrgFullUpdate,
    ) {
        val updated =
            orgRepo.update(
                id = id,
                name = full.name,
                orgType = full.orgType,
                parentId = full.parentId,
                path = full.path,
                crewTreeKey = full.crewTreeKey,
                crewParentId = full.crewParentId,
                sortOrder = full.sortOrder,
                dispatchCenterActor = full.dispatchCenterActor,
                departureHandoverPolicy = full.departureHandoverPolicy,
                leaderId = full.leaderId,
                crewGroupRosterEnabled = full.crewGroupRosterEnabled,
                expectedVersion = version,
                actor = currentActor(),
            )
        if (!updated) {
            throw KortexException(ErrorCodes.VERSION_CONFLICT, "组织版本冲突（$orgKey）：$id")
        }
    }

    /** 状态面 CAS（disable/enable；0 行 = 40902） */
    private fun casStatus(
        id: Long,
        orgKey: String,
        version: Long,
        status: OrgStatus,
    ) {
        val updated = orgRepo.updateStatus(id, status, version, currentActor())
        if (!updated) {
            throw KortexException(ErrorCodes.VERSION_CONFLICT, "组织版本冲突（$orgKey）：$id")
        }
    }

    private fun requireField(
        ok: Boolean,
        field: String,
        message: String,
    ) {
        if (!ok) throw fieldError(field, message)
    }

    private fun fieldError(
        field: String,
        message: String,
    ): KortexException = KortexException(ErrorCodes.VALIDATION_FAILED, message, listOf(FieldIssue(field, message)))

    private fun notFound(): KortexException = KortexException(ErrorCodes.NOT_FOUND, "组织不存在")

    private fun currentActor(): String = ActorContext.get()?.username ?: "system"

    companion object {
        private const val MAX_CREW_CHAIN_DEPTH = 64
    }
}

/** 定向配置面全值构造：自持列原值回写 + 具名实参覆写目标列（默认参数 = 原值，null 显式实参 = 清空可空列） */
@Suppress("LongParameterList") // 全列终值 = OrgFullUpdate 字段一一对应（仓签名平铺口径——收对象只加解包层）
private fun OrgUnitRow.fullUpdateOf(
    name: String = this.name,
    orgType: OrgType = this.orgType,
    parentId: Long? = this.parentId,
    path: String = this.path,
    crewTreeKey: String? = this.crewTreeKey,
    crewParentId: Long? = this.crewParentId,
    sortOrder: Int = this.sortOrder,
    dispatchCenterActor: String? = this.dispatchCenterActor,
    departureHandoverPolicy: String = this.departureHandoverPolicy,
    leaderId: Long? = this.leaderId,
    crewGroupRosterEnabled: Boolean = this.crewGroupRosterEnabled,
): OrgFullUpdate =
    OrgFullUpdate(
        name = name,
        orgType = orgType,
        parentId = parentId,
        path = path,
        crewTreeKey = crewTreeKey,
        crewParentId = crewParentId,
        sortOrder = sortOrder,
        dispatchCenterActor = dispatchCenterActor,
        departureHandoverPolicy = departureHandoverPolicy,
        leaderId = leaderId,
        crewGroupRosterEnabled = crewGroupRosterEnabled,
    )

/** 插入后置条件收口（行必在库的断言单点——throw 臂由此直测，各调用点零分支形态；泛型载体免行构造） */
internal fun <T> requireInserted(
    row: T?,
    id: Long,
): T = row ?: error("inserted org missing: $id")
