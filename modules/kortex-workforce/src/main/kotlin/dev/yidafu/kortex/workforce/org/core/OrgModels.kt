package dev.yidafu.kortex.workforce.org.core

import dev.yidafu.kortex.workforce.org.domain.table.CrewTreeRow
import dev.yidafu.kortex.workforce.org.domain.table.OrgStatus
import dev.yidafu.kortex.workforce.org.domain.table.OrgType
import dev.yidafu.kortex.workforce.org.domain.table.PersonStatus

/*
 * org 子域命令与视图载体（§2.4.5 文件树 OrgModels/PersonModels/CrewTreeModels 三文件按面收敛：
 * 组织/班组树命令视图在本文件，人员命令视图在 PersonModels.kt；值对象就近，包结构规范 §2.3）。
 */

/** 创建组织命令（wire OrgUnitUpsert → 域内形态；org_key trim 与必填校验在服务层） */
data class CreateOrgCommand(
    val orgKey: String,
    val name: String,
    val orgType: OrgType,
    val parentId: Long?,
    val crewTreeKey: String?,
    val crewParentId: Long?,
    val sortOrder: Int,
    val dispatchCenterActor: String?,
    val departureHandoverPolicy: String,
    val leaderId: Long?,
    val crewGroupRosterEnabled: Boolean,
)

/** 编辑组织命令（org_key 不可改——不含 orgKey 字段；version CAS） */
data class UpdateOrgCommand(
    val name: String,
    val orgType: OrgType,
    val parentId: Long?,
    val crewTreeKey: String?,
    val crewParentId: Long?,
    val sortOrder: Int,
    val dispatchCenterActor: String?,
    val departureHandoverPolicy: String,
    val leaderId: Long?,
    val crewGroupRosterEnabled: Boolean,
    val version: Long,
)

/**
 * 全列更新值载体（update/move/company-config/leader/crew-config 共用 CAS 面）：服务层计算终值
 * （定向配置面 = 自持列原值回写 + 目标列覆写；可空业务列清空语义由显式 null 携带）。
 */
data class OrgFullUpdate(
    val name: String,
    val orgType: OrgType,
    val parentId: Long?,
    val path: String,
    val crewTreeKey: String?,
    val crewParentId: Long?,
    val sortOrder: Int,
    val dispatchCenterActor: String?,
    val departureHandoverPolicy: String,
    val leaderId: Long?,
    val crewGroupRosterEnabled: Boolean,
)

/** 停用/删除前置检查清单（40910 数据面；离职者不入清单、停用子组织不入启用清单） */
data class OrgBlockingItems(
    val persons: List<PersonBrief>,
    val enabledSubOrgs: List<OrgBrief>,
)

data class PersonBrief(
    val personId: Long,
    val username: String,
    val name: String,
    val status: PersonStatus,
)

data class OrgBrief(
    val orgId: Long,
    val orgKey: String,
    val name: String,
    val orgType: OrgType,
)

// ------------------------------------------------------------ 班组树命令/视图

data class CreateCrewTreeCommand(
    val treeKey: String,
    val name: String,
    val description: String?,
)

data class UpdateCrewTreeCommand(
    val name: String,
    val description: String?,
    val version: Long,
)

data class CrewTreeWithCount(
    val tree: CrewTreeRow,
    val crewCount: Long,
)

/** 树内班组视图（orgId 承载主键；行政公司配置字段不出现在班组树视角——§2.5.1 #18） */
data class CrewOrgUnitView(
    val orgId: Long,
    val orgKey: String,
    val name: String,
    val orgType: OrgType,
    val parentId: Long?,
    val path: String,
    val status: OrgStatus,
    val leaderId: Long?,
    val crewTreeKey: String?,
    val crewParentId: Long?,
    val sortOrder: Int,
    val versionNo: Long,
)

/**
 * 子树路径前缀重写纯函数（§2.4.8①，W1 单测位）：行 path 剥旧前缀拼新前缀；
 * 自身行（rowPath == selfPath）返回 newSelfPath。org_key 不可改保证 path 段稳定。
 */
internal fun remapSubtreePath(
    selfPath: String,
    newSelfPath: String,
    rowPath: String,
): String = newSelfPath + rowPath.removePrefix(selfPath)
