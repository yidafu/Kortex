package dev.yidafu.kortex.workforce.org.core

import dev.yidafu.kortex.workforce.org.domain.table.OrgType
import java.util.UUID
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Value
import org.springframework.context.ApplicationEventPublisher
import org.springframework.stereotype.Component
import org.springframework.transaction.support.TransactionSynchronization
import org.springframework.transaction.support.TransactionSynchronizationManager

/*
 * workforce 域支撑三件（人员组织域核心设计 §2.2/§2.7；W1/W2 面 = 层级矩阵 + 事件通知 + 配置键）：
 * - HierarchyMatrix：层级约束矩阵（默认常量 + parse 覆写形态；纯函数直测面 §5.1 W1 单测位）；
 * - WorkforceProperties：kortex.workforce.* 配置单点（M12 依赖解除 §6-4——@Value 挂点缺省同值）；
 * - WorkforceEventNotifier：org.changed / person.status.changed / person.edited 事件发布
 *   （默认档 = Spring 事件 afterCommit 尽力而为；outbox 升档随消息域统一底座 §2.4-3）。
 * 缓存失效族（DomainCache 五键族）随 W4 装配（infra/WorkforceCaches）——W1/W2 事件先行留缝。
 */

/** 层级约束矩阵（§2.4.1）：child → 允许的 parent org_type 集；roots = 可作根节点的类型 */
data class HierarchyMatrix(
    val rootTypes: Set<OrgType>,
    val allowedParents: Map<OrgType, Set<OrgType>>,
) {
    fun isAllowed(
        child: OrgType,
        parent: OrgType?,
    ): Boolean =
        when (parent) {
            null -> child in rootTypes
            else -> allowedParents[child]?.contains(parent) == true
        }

    companion object {
        /** 默认矩阵（§2.4.1）：集团/公司可作根；岗位挂部门/班组；班组挂公司/部门 */
        const val DEFAULT: String =
            "roots=GROUP,COMPANY;GROUP=GROUP;COMPANY=GROUP,COMPANY;DEPT=COMPANY,DEPT;CREW=COMPANY,DEPT;POSITION=DEPT,CREW"

        /** `roots=…;TYPE=parent,…` 逐段解析（kortex.workforce.hierarchy-matrix 覆写形态，§2.7）；非法段 fail-fast */
        fun parse(raw: String): HierarchyMatrix {
            val roots = mutableSetOf<OrgType>()
            val parents = mutableMapOf<OrgType, MutableSet<OrgType>>()
            for (entry in raw.split(';')) {
                // split 产物首元素恒非缺（无索引越界面）——substringBefore/After 收口安全调用链的死臂
                val key = entry.substringBefore('=').trim()
                val values = entry.substringAfter('=', "").trim()
                if (key == "roots") {
                    roots += values.split(',').filter { it.isNotBlank() }.map { OrgType.valueOf(it.trim()) }
                } else if (key.isNotBlank()) {
                    parents[OrgType.valueOf(key)] =
                        values
                            .split(',')
                            .filter { it.isNotBlank() }
                            .map { OrgType.valueOf(it.trim()) }
                            .toMutableSet()
                }
            }
            return HierarchyMatrix(roots, parents)
        }
    }
}

/** workforce 域配置单点（§2.7；@Value 挂点 = @ConfigurationProperties 动态档的 W1 最小面，缺省同值） */
@Component
class WorkforceProperties(
    @Value("\${kortex.workforce.hierarchy-matrix:}") private val hierarchyMatrixRaw: String,
) {
    fun hierarchyMatrix(): HierarchyMatrix = HierarchyMatrix.parse(hierarchyMatrixRaw.ifBlank { HierarchyMatrix.DEFAULT })
}

/** workforce 域事件词表（词表只增不改；roster 族随排班域承接不入，§2.4-5 注记） */
object WorkforceEvents {
    const val ORG_CHANGED = "workforce.org.changed"
    const val PERSON_STATUS_CHANGED = "workforce.person.status.changed"
    const val PERSON_EDITED = "workforce.person.edited"
    const val ROLE_CHANGED = "workforce.role.changed"
}

/** 域内发布事件载体（Spring 事件承载；payload = 事件词表 §2.4-5 载荷幂等锚字段） */
data class WorkforceDomainEvent(
    val eventId: String,
    val eventType: String,
    val payload: Map<String, String>,
)

/**
 * 事件通知器（原仓 WorkforceChangeNotifier 同位裁剪）：事件 afterCommit 发布（事务内注册同步器，
 * 无事务面直接发布——测试/非事务调用路径）；缓存族失效随 W4 接入（失效同步于写事务的主动侧）。
 */
@Component
class WorkforceEventNotifier(
    private val publisher: ApplicationEventPublisher,
) {
    private val log = LoggerFactory.getLogger(WorkforceEventNotifier::class.java)

    fun orgChanged(
        action: String,
        orgId: Long? = null,
        orgKey: String? = null,
    ) = publish(
        WorkforceEvents.ORG_CHANGED,
        buildMap {
            put("action", action)
            orgId?.let { put("orgId", it.toString()) }
            orgKey?.let { put("orgKey", it) }
        },
    )

    fun personStatusChanged(
        personId: Long,
        username: String,
        status: String,
    ) = publish(WorkforceEvents.PERSON_STATUS_CHANGED, mapOf("personId" to personId.toString(), "username" to username, "status" to status))

    fun personEdited(
        personId: Long,
        username: String,
    ) = publish(WorkforceEvents.PERSON_EDITED, mapOf("personId" to personId.toString(), "username" to username))

    private fun publish(
        eventType: String,
        payload: Map<String, String>,
    ) {
        val event =
            WorkforceDomainEvent(
                eventId = UUID.randomUUID().toString(),
                eventType = eventType,
                payload = payload,
            )
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(
                object : TransactionSynchronization {
                    override fun afterCommit() {
                        publisher.publishEvent(event)
                    }
                },
            )
        } else {
            publisher.publishEvent(event)
        }
        log.debug("workforce event published: {} payload={}", eventType, payload)
    }
}
