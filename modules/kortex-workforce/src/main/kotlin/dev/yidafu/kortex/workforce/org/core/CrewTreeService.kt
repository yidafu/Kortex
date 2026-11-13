package dev.yidafu.kortex.workforce.org.core

import dev.yidafu.kortex.common.actor.ActorContext
import dev.yidafu.kortex.common.api.ErrorCodes
import dev.yidafu.kortex.common.api.FieldIssue
import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.workforce.org.domain.repository.CrewTreeRepository
import dev.yidafu.kortex.workforce.org.domain.repository.OrgUnitRepository
import dev.yidafu.kortex.workforce.org.domain.table.CrewTreeRow
import dev.yidafu.kortex.workforce.org.domain.table.OrgStatus
import dev.yidafu.kortex.workforce.org.domain.table.OrgUnitRow
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

/*
 * 班组树应用服务（原仓 CrewTreeService 行为对齐）：树 CRUD 与启停；tree_key kebab-case 创建后不可改；
 * 停用 = 整树班组退出分派候选（班组行状态不变，可逆恢复）；删除前置 = 树内无班组（40911 + take(10) 清单）。
 * 变更发布 ORG_CHANGED（CREW_TREE_* 动作族）。
 */

@Service
class CrewTreeService(
    private val crewTreeRepo: CrewTreeRepository,
    private val orgRepo: OrgUnitRepository,
    private val notifier: WorkforceEventNotifier,
) {
    @Transactional(readOnly = true, rollbackFor = [Exception::class])
    fun list(): List<CrewTreeWithCount> =
        crewTreeRepo.listAll().map { tree ->
            CrewTreeWithCount(tree, orgRepo.findCrewsByTree(tree.treeKey, includeDisabled = true).size.toLong())
        }

    @Transactional(readOnly = true, rollbackFor = [Exception::class])
    fun get(treeKey: String): CrewTreeRow = requireTree(treeKey)

    /** 树内班组层级（含 crew_parent_id 树内父子；默认仅启用树 + 启用班组） */
    @Transactional(readOnly = true, rollbackFor = [Exception::class])
    fun listCrews(
        treeKey: String,
        includeDisabled: Boolean,
    ): List<CrewOrgUnitView> {
        val tree = crewTreeRepo.findByKey(treeKey) ?: throw notFound()
        if (!includeDisabled && tree.status != OrgStatus.ENABLED) return emptyList()
        return orgRepo.findCrewsByTree(treeKey, includeDisabled).map { it.toCrewView() }
    }

    @Transactional(rollbackFor = [Exception::class])
    fun create(cmd: CreateCrewTreeCommand): CrewTreeRow {
        val treeKey = cmd.treeKey.trim()
        requireField(treeKey.isNotEmpty() && treeKey.length <= 64, "treeKey", "tree_key 必填且 ≤64")
        requireField(TREE_KEY_PATTERN.matches(treeKey), "treeKey", "tree_key 须为 kebab-case（S2 键规范）")
        requireField(cmd.name.isNotBlank(), "name", "树名称不可为空")
        if (crewTreeRepo.findByKey(treeKey) != null) {
            throw fieldError("treeKey", "tree_key 已存在：$treeKey")
        }
        crewTreeRepo.insert(treeKey, cmd.name.trim(), cmd.description, currentActor())
        notifier.orgChanged("CREW_TREE_CREATED", orgKey = treeKey)
        return requireTree(treeKey)
    }

    @Transactional(rollbackFor = [Exception::class])
    fun update(
        treeKey: String,
        cmd: UpdateCrewTreeCommand,
    ): CrewTreeRow {
        val tree = requireTree(treeKey)
        requireField(cmd.name.isNotBlank(), "name", "树名称不可为空")
        val updated = crewTreeRepo.update(tree.id, cmd.name.trim(), cmd.description, cmd.version, currentActor())
        if (!updated) throw versionConflict(treeKey)
        notifier.orgChanged("CREW_TREE_UPDATED", orgKey = treeKey)
        return requireTree(treeKey)
    }

    /** 停用/启用（⇄ 可逆）：停用 = 整树班组退出分派候选，班组行状态不变 */
    @Transactional(rollbackFor = [Exception::class])
    fun changeStatus(
        treeKey: String,
        status: OrgStatus,
        version: Long,
    ): CrewTreeRow {
        val tree = requireTree(treeKey)
        val updated = crewTreeRepo.updateStatus(tree.id, status, version, currentActor())
        if (!updated) throw versionConflict(treeKey)
        notifier.orgChanged("CREW_TREE_$status", orgKey = treeKey)
        return requireTree(treeKey)
    }

    /** 删除前置校验：树内无班组（否则 40911 + 班组键清单 take(10) 随消息） */
    @Transactional(rollbackFor = [Exception::class])
    fun delete(treeKey: String) {
        val tree = requireTree(treeKey)
        val crews = orgRepo.findCrewsByTree(treeKey, includeDisabled = true)
        if (crews.isNotEmpty()) {
            val keys = crews.take(10).joinToString(",") { it.orgKey }
            throw KortexException(
                WorkforceErrorCodes.CREW_TREE_DELETE_BLOCKED,
                "树内仍存在 ${crews.size} 个班组（${if (crews.size > 10) "$keys…" else keys}），请先迁移或停用班组",
            )
        }
        crewTreeRepo.deleteById(tree.id)
        notifier.orgChanged("CREW_TREE_DELETED", orgKey = treeKey)
    }

    private fun OrgUnitRow.toCrewView(): CrewOrgUnitView =
        CrewOrgUnitView(
            orgId = id,
            orgKey = orgKey,
            name = name,
            orgType = orgType,
            parentId = parentId,
            path = path,
            status = status,
            leaderId = leaderId,
            crewTreeKey = crewTreeKey,
            crewParentId = crewParentId,
            sortOrder = sortOrder,
            versionNo = versionNo,
        )

    private fun requireTree(treeKey: String): CrewTreeRow = crewTreeRepo.findByKey(treeKey) ?: throw notFound()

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

    private fun notFound(): KortexException = KortexException(WorkforceErrorCodes.CREW_TREE_NOT_FOUND, "班组树不存在或已停用")

    private fun versionConflict(treeKey: String): KortexException = KortexException(ErrorCodes.VERSION_CONFLICT, "班组树版本冲突：$treeKey")

    private fun currentActor(): String = ActorContext.get()?.username ?: "system"

    companion object {
        private val TREE_KEY_PATTERN = Regex("^[a-z0-9]+(-[a-z0-9]+)*$")
    }
}
