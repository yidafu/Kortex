package dev.yidafu.kortex.workforce.org

import dev.yidafu.kortex.common.actor.ActorContext
import dev.yidafu.kortex.common.actor.ActorSnapshot
import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.message.api.KEvent
import dev.yidafu.kortex.message.api.OutboxPublisher
import dev.yidafu.kortex.workforce.api.ActorResolution
import dev.yidafu.kortex.workforce.api.PersonDelta
import dev.yidafu.kortex.workforce.core.ActorResolutionBridge
import dev.yidafu.kortex.workforce.core.OrgMembershipAdapter
import dev.yidafu.kortex.workforce.core.RosterViewStub
import dev.yidafu.kortex.workforce.core.WorkforceApiImpl
import dev.yidafu.kortex.workforce.org.core.CreateCrewTreeCommand
import dev.yidafu.kortex.workforce.org.core.CreateOrgCommand
import dev.yidafu.kortex.workforce.org.core.CreatePersonCommand
import dev.yidafu.kortex.workforce.org.core.CreateRoleCommand
import dev.yidafu.kortex.workforce.org.core.CrewTreeService
import dev.yidafu.kortex.workforce.org.core.OrgService
import dev.yidafu.kortex.workforce.org.core.PersonPageQuery
import dev.yidafu.kortex.workforce.org.core.PersonService
import dev.yidafu.kortex.workforce.org.core.PersonSkillView
import dev.yidafu.kortex.workforce.org.core.PersonStatusChangeCommand
import dev.yidafu.kortex.workforce.org.core.ProxyService
import dev.yidafu.kortex.workforce.org.core.ProxyUpsertCommand
import dev.yidafu.kortex.workforce.org.core.RolePageQuery
import dev.yidafu.kortex.workforce.org.core.RoleService
import dev.yidafu.kortex.workforce.org.core.UpdateCrewTreeCommand
import dev.yidafu.kortex.workforce.org.core.UpdateOrgCommand
import dev.yidafu.kortex.workforce.org.core.UpdatePersonCommand
import dev.yidafu.kortex.workforce.org.core.UpdateRoleCommand
import dev.yidafu.kortex.workforce.org.core.WorkforceDomainEvent
import dev.yidafu.kortex.workforce.org.core.WorkforceEventNotifier
import dev.yidafu.kortex.workforce.org.core.WorkforceEvents
import dev.yidafu.kortex.workforce.org.core.WorkforceProperties
import dev.yidafu.kortex.workforce.org.domain.repository.CrewTreeRepository
import dev.yidafu.kortex.workforce.org.domain.repository.OrgUnitRepository
import dev.yidafu.kortex.workforce.org.domain.repository.PersonRepository
import dev.yidafu.kortex.workforce.org.domain.repository.ProxyRepository
import dev.yidafu.kortex.workforce.org.domain.repository.RoleRepository
import dev.yidafu.kortex.workforce.org.domain.table.OrgStatus
import dev.yidafu.kortex.workforce.org.domain.table.OrgType
import dev.yidafu.kortex.workforce.org.domain.table.PersonOrgRelType
import dev.yidafu.kortex.workforce.org.domain.table.PersonStatus
import dev.yidafu.kortex.workforce.org.domain.table.ServiceRegionKeys
import dev.yidafu.kortex.workforce.workload.core.WorkloadAdjustPort
import dev.yidafu.kortex.workforce.workload.core.WorkloadCounterService
import dev.yidafu.kortex.workforce.workload.core.WorkloadReadService
import dev.yidafu.kortex.workforce.workload.domain.repository.WorkloadDeltas
import dev.yidafu.kortex.workforce.workload.domain.repository.WorkloadRepository
import dev.yidafu.kortex.workforce.workload.domain.repository.WorkloadWeight
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.sql.DataSource
import kotlin.math.roundToInt
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.datetime.Instant
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.postgresql.ds.PGSimpleDataSource
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.SpringBootConfiguration
import org.springframework.boot.autoconfigure.EnableAutoConfiguration
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.context.event.EventListener
import org.springframework.transaction.annotation.EnableTransactionManagement
import org.springframework.transaction.support.TransactionSynchronization
import org.springframework.transaction.support.TransactionSynchronizationManager
import org.springframework.transaction.support.TransactionTemplate
import org.testcontainers.containers.PostgreSQLContainer
import org.testcontainers.junit.jupiter.Testcontainers
import org.testcontainers.utility.DockerImageName

/*
 * W1/W2 全链 IT（真 PG Testcontainers 执行 V10 迁移真身；逐步测试要点）：
 * 组织树移动事务（子树 path 全量改写 / 自身与子孙守卫 42210 / 并发 CAS 40902）、停用清单 40910
 * （离职者不入清单、停用子组织不入启用清单）、班组树校验逐码（42211/40410/42212×2/40911）、
 * 树头例外、层级矩阵覆写生效；人员状态机（不可逆守卫 + 事件 payload 断言）、主属规则
 * （零/双主属/主属班组 42201 + uk_person_org_primary 部分唯一索引真 PG 行为断言 + 双线程调用不崩）、
 * employee_no NULLS DISTINCT、集合替换（技能键重复/level 越界/区域空集置 NULL）、
 * 分页 filter/sort、画像聚合、技能键目录。缓存失效时序随 W4 缓存键族装配（事件先行留缝）。
 */
@Testcontainers
@SpringBootTest(classes = [WorkforceCoreIT.Cfg::class])
class WorkforceCoreIT {
    companion object {
        private val pg = PostgreSQLContainer(DockerImageName.parse("postgres:19-alpine"))

        init {
            pg.start()
        }
    }

    @SpringBootConfiguration(proxyBeanMethods = false)
    @EnableAutoConfiguration
    @EnableTransactionManagement
    @Import(
        OrgService::class,
        CrewTreeService::class,
        PersonService::class,
        RoleService::class,
        ProxyService::class,
        WorkforceProperties::class,
        WorkforceEventNotifier::class,
        WorkforceApiImpl::class,
        OrgMembershipAdapter::class,
        RosterViewStub::class,
        ActorResolutionBridge::class,
        WorkloadCounterService::class,
        WorkloadReadService::class,
        OrgUnitRepository::class,
        CrewTreeRepository::class,
        PersonRepository::class,
        RoleRepository::class,
        ProxyRepository::class,
        WorkloadRepository::class,
    )
    class Cfg {
        @Bean
        fun dataSource(): DataSource =
            PGSimpleDataSource().apply {
                setURL(pg.jdbcUrl)
                user = pg.username
                password = pg.password
            }

        @Bean
        fun recorder(): EventRecorder = EventRecorder()

        /** KEvent 入箱记录桩（WorkforceEventNotifier 出站面断言锚；真实现 = 消息域 kx_outbox_event 行） */
        @Bean
        fun recordingOutbox(): RecordingOutbox = RecordingOutbox()

        @Bean
        fun schemaBoot(ds: DataSource) = SchemaBoot(ds).apply { createAll() }
    }

    /** 事件记录器（afterCommit 事件断言——测试事件记录器）*/
    class EventRecorder {
        val events: MutableList<WorkforceDomainEvent> = Collections.synchronizedList(mutableListOf())

        @EventListener
        fun onEvent(event: WorkforceDomainEvent) {
            events.add(event)
        }
    }

    /** KEvent 入箱记录桩（outbox 升档出站面——发布即记录，事务语义由调用方 @Transactional 承载） */
    class RecordingOutbox : OutboxPublisher {
        val published: MutableList<KEvent> = Collections.synchronizedList(mutableListOf())

        override fun publish(event: KEvent) {
            published.add(event)
        }
    }

    /** 建表 = V10 + V12 迁移真身（五表 + uk_person_org_primary raw 段 + W3 三表 + btree_gist 排他段） */
    class SchemaBoot(
        private val ds: DataSource,
    ) {
        fun createAll() {
            val sql =
                listOf("V10__workforce_core.sql", "V12__workforce_role_proxy.sql")
                    .joinToString("\n") { file ->
                        SchemaBoot::class.java.classLoader
                            .getResource(file)!!
                            .readText()
                    }
            val statements =
                sql
                    .lineSequence()
                    .filterNot { it.trimStart().startsWith("--") }
                    .joinToString("\n")
                    .split(";")
                    .map { it.trim() }
                    .filter { it.isNotEmpty() }
            ds.connection.use { conn ->
                conn.autoCommit = true
                statements.forEach { stmt ->
                    conn.createStatement().use { it.execute(stmt) }
                }
            }
        }
    }

    @Autowired
    private lateinit var orgService: OrgService

    @Autowired
    private lateinit var crewTreeService: CrewTreeService

    @Autowired
    private lateinit var personService: PersonService

    @Autowired
    private lateinit var orgRepo: OrgUnitRepository

    @Autowired
    private lateinit var personRepo: PersonRepository

    @Autowired
    private lateinit var notifier: WorkforceEventNotifier

    @Autowired
    private lateinit var recorder: EventRecorder

    @Autowired
    private lateinit var roleService: RoleService

    @Autowired
    private lateinit var proxyService: ProxyService

    @Autowired
    private lateinit var api: WorkforceApiImpl

    @Autowired
    private lateinit var counter: WorkloadCounterService

    @Autowired
    private lateinit var outbox: RecordingOutbox

    @Autowired
    private lateinit var proxyRepo: ProxyRepository

    @Autowired
    private lateinit var workloadRepo: WorkloadRepository

    @Autowired
    private lateinit var workloadRead: WorkloadReadService

    @Autowired
    private lateinit var membership: OrgMembershipAdapter

    @Autowired
    private lateinit var tx: TransactionTemplate

    @Autowired
    private lateinit var dataSource: DataSource

    // ------------------------------------------------------------ 直读仓助手（仓不发起事务——测试直读经短事务包裹）

    private fun orgRead(id: Long) = tx.execute { orgRepo.findById(id) }

    private fun orgOfKey(key: String) = tx.execute { orgRepo.findByKey(key) }

    private fun personRead(id: Long) = tx.execute { personRepo.findById(id) }

    private fun personOfUsername(username: String) = tx.execute { personRepo.findByUsername(username) }

    private fun relationsOf(personId: Long) = tx.execute { personRepo.listOrgRelations(personId) }

    private fun subtreeOf(path: String) = tx.execute { orgRepo.findSubtree(path, includeDisabled = true) }

    // ------------------------------------------------------------ 建世界助手

    private fun newOrg(
        key: String,
        name: String,
        type: OrgType,
        parentId: Long? = null,
        crewTreeKey: String? = null,
        crewParentId: Long? = null,
    ): Long =
        orgService
            .create(
                CreateOrgCommand(
                    orgKey = key,
                    name = name,
                    orgType = type,
                    parentId = parentId,
                    crewTreeKey = crewTreeKey,
                    crewParentId = crewParentId,
                    sortOrder = 0,
                    dispatchCenterActor = null,
                    departureHandoverPolicy = "PROMPT_MANUAL",
                    leaderId = null,
                    crewGroupRosterEnabled = true,
                ),
            ).id

    private fun newPerson(
        username: String,
        name: String = username,
        employeeNo: String? = null,
    ): Long =
        personService
            .create(
                CreatePersonCommand(
                    username = username,
                    employeeNo = employeeNo,
                    name = name,
                    superiorId = null,
                    homeRegionKey = null,
                    serviceRegionKeys = emptyList(),
                    mobile = null,
                    email = null,
                    extJson = null,
                ),
            ).id

    private fun attach(
        personId: Long,
        orgId: Long,
        relType: PersonOrgRelType = PersonOrgRelType.PRIMARY,
    ) {
        personService.replaceOrgRelations(personId, listOf(orgId to relType))
    }

    private fun errorCode(ex: KortexException): Int = ex.errorCode.code

    // ------------------------------------------------------------ W-ports：组织成员解析端口生产实现

    @Test
    fun `组织成员端口——池成员池键集部门子树在职上级归属六面落真表`() {
        val g = newOrg("om-g", "集团", OrgType.GROUP)
        val c = newOrg("om-c", "公司", OrgType.COMPANY, g)
        val d = newOrg("om-d", "部门", OrgType.DEPT, c)
        newOrg("om-d2", "子部门", OrgType.DEPT, d)
        val uncle = newOrg("om-u", "无关部门", OrgType.DEPT, c)
        val role = roleService.create(CreateRoleCommand("disp-role", "调度角色", null))

        val boss = newPerson("om-boss", "主管")
        val alice = newPerson("om-alice", "受理员")
        val bob = newPerson("om-bob", "处置员")
        val stranger = newPerson("om-stranger", "路人")
        val gone = newPerson("om-gone", "离职者")
        newPerson("om-nobody", "无组织")
        attach(boss, d)
        attach(alice, d)
        attach(bob, d)
        attach(stranger, uncle)
        attach(gone, d)
        personService.changeStatus(gone, PersonStatusChangeCommand(PersonStatus.RESIGNED, personRead(gone)!!.versionNo))
        personService.replaceOrgRelations(alice, listOf(d to PersonOrgRelType.PRIMARY, c to PersonOrgRelType.CONCURRENT))
        personService.replaceRoles(alice, listOf(role.id))
        personService.replaceSkills(alice, listOf(PersonSkillView("om-electric", 3)))

        // 部门 d 挂 boss 为负责人（子树资格来源）；bob 直属上级先 boss 后离职者
        val current = orgRead(d)!!
        orgService.update(
            d,
            UpdateOrgCommand(
                name = current.name,
                orgType = current.orgType,
                parentId = current.parentId,
                crewTreeKey = current.crewTreeKey,
                crewParentId = current.crewParentId,
                sortOrder = current.sortOrder,
                dispatchCenterActor = current.dispatchCenterActor,
                departureHandoverPolicy = current.departureHandoverPolicy,
                leaderId = boss,
                crewGroupRosterEnabled = current.crewGroupRosterEnabled,
                version = current.versionNo,
            ),
        )
        val bobRow = personRead(bob)!!
        personService.update(
            bob,
            UpdatePersonCommand(
                employeeNo = null,
                name = bobRow.name,
                superiorId = boss,
                homeRegionKey = null,
                serviceRegionKeys = emptyList(),
                mobile = null,
                email = null,
                extJson = null,
                version = bobRow.versionNo,
            ),
        )

        // 在职 / 池成员（裸组织键 + 显式前缀 + 角色 / 技能回落）
        assertTrue(membership.isActive("om-alice"))
        assertFalse(membership.isActive("om-gone"))
        assertFalse(membership.isActive("om-unknown"))
        assertTrue(membership.isPoolMember("om-d", "om-alice"))
        assertTrue(membership.isPoolMember("om-c", "om-alice"))
        assertFalse(membership.isPoolMember("om-d", "om-stranger"))
        assertFalse(membership.isPoolMember("om-d", "om-unknown"))
        assertFalse(membership.isPoolMember("", "om-alice"))
        assertTrue(membership.isPoolMember("ORG:om-d", "om-alice"))
        assertFalse(membership.isPoolMember("ORG:om-missing", "om-alice"))
        assertFalse(membership.isPoolMember("ORG:", "om-alice"))
        assertTrue(membership.isPoolMember("ROLE:disp-role", "om-alice"))
        assertTrue(membership.isPoolMember("disp-role", "om-alice"))
        assertFalse(membership.isPoolMember("ROLE:missing", "om-alice"))
        assertTrue(membership.isPoolMember("SKILL:om-electric", "om-alice"))
        assertTrue(membership.isPoolMember("om-electric", "om-alice"))
        assertFalse(membership.isPoolMember("SKILL:gas", "om-alice"))
        assertFalse(membership.isPoolMember("UNKNOWN:x", "om-alice"))
        assertFalse(membership.isPoolMember("nope", "om-alice"))

        // 池键集 = 组织键（主属 ∪ 兼职）
        assertEquals(setOf("om-d", "om-c"), membership.poolsOf("om-alice").toSet())
        assertTrue(membership.poolsOf("om-nobody").isEmpty())
        assertTrue(membership.poolsOf("om-unknown").isEmpty())

        // 部门子树 = 本人负责组织子树；非主管空集
        assertEquals(setOf("om-d", "om-d2"), membership.deptSubtreeOf("om-boss").toSet())
        assertTrue(membership.deptSubtreeOf("om-alice").isEmpty())
        assertTrue(membership.deptSubtreeOf("om-unknown").isEmpty())

        // 上级解析 + 上级离职过滤
        assertEquals("om-boss", membership.superiorOf("om-bob"))
        assertNull(membership.superiorOf("om-alice"))
        assertNull(membership.superiorOf("om-unknown"))
        val bobAgain = personRead(bob)!!
        personService.update(
            bob,
            UpdatePersonCommand(
                employeeNo = null,
                name = bobAgain.name,
                superiorId = gone,
                homeRegionKey = null,
                serviceRegionKeys = emptyList(),
                mobile = null,
                email = null,
                extJson = null,
                version = bobAgain.versionNo,
            ),
        )
        assertNull(membership.superiorOf("om-bob"))

        // 归属部门（主属优先；无组织 = null）
        assertEquals("om-d", membership.deptOf("om-alice")?.code)
        assertEquals("部门", membership.deptOf("om-alice")?.name)
        assertNull(membership.deptOf("om-nobody"))
        assertNull(membership.deptOf("om-unknown"))

        // 角色非成员 / 停用角色 / 停用组织 → false（白名单判别不留旁路）
        assertFalse(membership.isPoolMember("ROLE:disp-role", "om-bob"))
        assertFalse(membership.isPoolMember("disp-role", "om-bob"))
        roleService.update(role.id, UpdateRoleCommand("调度角色", null, OrgStatus.DISABLED))
        assertFalse(membership.isPoolMember("ROLE:disp-role", "om-alice"))
        assertFalse(membership.isPoolMember("disp-role", "om-alice"))
        val uncleRow = orgRead(uncle)!!
        tx.execute { orgRepo.updateStatus(uncle, OrgStatus.DISABLED, uncleRow.versionNo, "test") }
        assertFalse(membership.isPoolMember("om-u", "om-stranger"))
        assertTrue(membership.poolsOf("om-stranger").isEmpty())
        val dRow = orgRead(d)!!
        tx.execute { orgRepo.updateStatus(d, OrgStatus.DISABLED, dRow.versionNo, "test") }
        assertTrue(membership.deptSubtreeOf("om-boss").isEmpty())

        // 悬空引用：上级 / 主属组织已不存在 → null（不抛错、不造值）
        dataSource.connection.use { conn ->
            conn.createStatement().use { it.execute("UPDATE kx_person SET superior_id = 999999 WHERE username = 'om-bob'") }
            conn.createStatement().use {
                it.execute(
                    "UPDATE kx_person_org SET org_id = 999999 WHERE rel_type = 'PRIMARY' AND person_id = " +
                        "(SELECT id FROM kx_person WHERE username = 'om-alice')",
                )
            }
        }
        assertNull(membership.superiorOf("om-bob"))
        assertNull(membership.deptOf("om-alice"))
    }

    // ------------------------------------------------------------ W1：组织树

    @Test
    fun `组织树移动——三级树移挂子树各层 path 全量改写逐行断言`() {
        val g = newOrg("mv-g", "集团", OrgType.GROUP)
        val c1 = newOrg("mv-c1", "公司一", OrgType.COMPANY, g)
        val c2 = newOrg("mv-c2", "公司二", OrgType.COMPANY, g)
        val d1 = newOrg("mv-d1", "部门一", OrgType.DEPT, c1)
        val x = newOrg("mv-d1-x", "子部门", OrgType.DEPT, d1)
        assertEquals("/mv-g/mv-c1/mv-d1/", orgRead(d1)!!.path)

        val moved = orgService.move(d1, c2, orgRead(d1)!!.versionNo)
        assertEquals(c2, moved.parentId)
        assertEquals("/mv-g/mv-c2/mv-d1/", orgRead(d1)!!.path)
        assertEquals("/mv-g/mv-c2/mv-d1/mv-d1-x/", orgRead(x)!!.path)

        // 子树扫描读面即时反映（前缀扫描新路径；旧前缀空）
        val subtree = subtreeOf("/mv-g/mv-c2/mv-d1/")
        assertEquals(setOf(d1, x), subtree.map { it.id }.toSet())
        assertTrue(subtreeOf("/mv-g/mv-c1/").none { it.id == d1 })

        // 移回根层：CREW 树头例外面之外的普通节点移根层按矩阵校验（DEPT 非根 → 42210）
        val ex =
            assertThrows<KortexException> {
                orgService.move(d1, null, orgRead(d1)!!.versionNo)
            }
        assertEquals(42210, errorCode(ex))
    }

    @Test
    fun `移动与换父守卫——移入自身与自身子孙 42210`() {
        val g = newOrg("sg-g", "集团", OrgType.GROUP)
        val c = newOrg("sg-c", "公司", OrgType.COMPANY, g)
        val d = newOrg("sg-d", "部门", OrgType.DEPT, c)

        val selfEx = assertThrows<KortexException> { orgService.move(d, d, 0) }
        assertEquals(42210, errorCode(selfEx))

        val descEx = assertThrows<KortexException> { orgService.move(g, d, 0) }
        assertEquals(42210, errorCode(descEx))

        // update 换父同式双守卫：父指自身 → 42201 字段级；父指子孙 → 42210
        val parentSelf =
            assertThrows<KortexException> {
                orgService.update(
                    d,
                    UpdateOrgCommand("部门", OrgType.DEPT, d, null, null, 0, null, "PROMPT_MANUAL", null, true, 0),
                )
            }
        assertEquals(42201, errorCode(parentSelf))
        val parentDesc =
            assertThrows<KortexException> {
                orgService.update(
                    g,
                    UpdateOrgCommand("集团", OrgType.GROUP, d, null, null, 0, null, "PROMPT_MANUAL", null, true, 0),
                )
            }
        assertEquals(42210, errorCode(parentDesc))
    }

    @Test
    fun `并发 CAS 两事务竞写同节点一成功一 40902`() {
        val g = newOrg("cc-g", "集团", OrgType.GROUP)
        val c1 = newOrg("cc-c1", "公司一", OrgType.COMPANY, g)
        val c2 = newOrg("cc-c2", "公司二", OrgType.COMPANY, g)
        val d = newOrg("cc-d", "部门", OrgType.DEPT, c1)
        val version = orgRead(d)!!.versionNo

        orgService.move(d, c2, version)
        val conflict =
            assertThrows<KortexException> {
                orgService.move(d, c1, version) // 持旧版本二次写（合法目标——矩阵面放行后撞 CAS）
            }
        assertEquals(40902, errorCode(conflict))
    }

    @Test
    fun `停用清单——混合子树 40910 且清单逐项断言（离职者不入、停用子组织不入启用清单）`() {
        val g = newOrg("bl-g", "集团", OrgType.GROUP)
        val c = newOrg("bl-c", "公司", OrgType.COMPANY, g)
        val d = newOrg("bl-d", "部门", OrgType.DEPT, c)
        val dEnabled = newOrg("bl-d2", "启用子部门", OrgType.DEPT, c)
        val dDisabled = newOrg("bl-d3", "停用子部门", OrgType.DEPT, c)
        orgService.disable(dDisabled, orgRead(dDisabled)!!.versionNo)

        val active = newPerson("bl-active")
        val resigned = newPerson("bl-resigned")
        attach(active, d)
        attach(resigned, d)
        personService.changeStatus(resigned, PersonStatusChangeCommand(PersonStatus.RESIGNED, 0))

        val blocked = assertThrows<KortexException> { orgService.disable(c, 0) }
        assertEquals(40910, errorCode(blocked))
        assertTrue(blocked.message!!.contains("在册人员 1 名、启用中子组织 2 个"))

        val items = orgService.blockingItems(c)
        assertEquals(listOf(active), items.persons.map { it.personId })
        assertEquals(setOf(d, dEnabled), items.enabledSubOrgs.map { it.orgId }.toSet())

        // 清障后停用成功（人员改挂他处 + 子组织停用）
        attach(active, g)
        orgService.disable(d, orgRead(d)!!.versionNo)
        orgService.disable(dEnabled, orgRead(dEnabled)!!.versionNo)
        val after = orgService.disable(c, orgRead(c)!!.versionNo)
        assertEquals(OrgStatus.DISABLED, after.status)
        // 可逆恢复
        val reEnabled = orgService.enable(c, after.versionNo)
        assertEquals(OrgStatus.ENABLED, reEnabled.status)
    }

    @Test
    fun `删除硬校验——子组织与挂靠人员阻断 42201，清障后硬删`() {
        val g = newOrg("dl-g", "集团", OrgType.GROUP)
        val c = newOrg("dl-c", "公司", OrgType.COMPANY, g)
        newOrg("dl-d", "部门", OrgType.DEPT, c)
        val childBlocked = assertThrows<KortexException> { orgService.delete(c) }
        assertEquals(42201, errorCode(childBlocked))

        val g2 = newOrg("dl-g2", "集团二", OrgType.GROUP)
        val c2 = newOrg("dl-c2", "公司二", OrgType.COMPANY, g2)
        val p = newPerson("dl-p")
        attach(p, c2)
        val personBlocked = assertThrows<KortexException> { orgService.delete(c2) }
        assertEquals(42201, errorCode(personBlocked))

        attach(p, g2)
        orgService.delete(c2)
        assertNull(orgRead(c2))
    }

    @Test
    fun `创建校验——org_key 重复与必填 42201、层级矩阵 42210、父不存在 404`() {
        val g = newOrg("cv-g", "集团", OrgType.GROUP)
        newOrg("cv-c", "公司", OrgType.COMPANY, g)

        val dupKey = assertThrows<KortexException> { newOrg("cv-c", "重名", OrgType.COMPANY, g) }
        assertEquals(42201, errorCode(dupKey))

        val blankKey =
            assertThrows<KortexException> {
                orgService.create(
                    CreateOrgCommand("  ", "空键", OrgType.COMPANY, null, null, null, 0, null, "PROMPT_MANUAL", null, true),
                )
            }
        assertEquals(42201, errorCode(blankKey))

        val longKey =
            assertThrows<KortexException> {
                orgService.create(
                    CreateOrgCommand("k".repeat(65), "超长键", OrgType.COMPANY, null, null, null, 0, null, "PROMPT_MANUAL", null, true),
                )
            }
        assertEquals(42201, errorCode(longKey))

        val blankName =
            assertThrows<KortexException> {
                orgService.create(CreateOrgCommand("cv-x", " ", OrgType.COMPANY, null, null, null, 0, null, "PROMPT_MANUAL", null, true))
            }
        assertEquals(42201, errorCode(blankName))

        // 层级矩阵：POSITION 不可挂 COMPANY（默认矩阵 POSITION=DEPT,CREW）
        val hierarchyEx =
            assertThrows<KortexException> {
                newOrg("cv-pos", "岗位", OrgType.POSITION, orgOfKey("cv-c")!!.id)
            }
        assertEquals(42210, errorCode(hierarchyEx))

        val parentMissing = assertThrows<KortexException> { newOrg("cv-y", "孤儿", OrgType.DEPT, 999999L) }
        assertEquals(40401, errorCode(parentMissing))
    }

    @Test
    fun `树懒加载与检索——缺省根层、type 过滤、keyword 定位、同级排序全序重排`() {
        newOrg("tr-g1", "集团一", OrgType.GROUP)
        newOrg("tr-g2", "集团二", OrgType.GROUP)
        newOrg("tr-c", "公司", OrgType.COMPANY, orgOfKey("tr-g1")!!.id)

        val roots = orgService.tree(null, null, null)
        assertTrue(roots.map { it.orgKey }.containsAll(listOf("tr-g1", "tr-g2")))

        val children = orgService.tree(orgOfKey("tr-g1")!!.id, null, null)
        assertEquals(listOf("tr-c"), children.map { it.orgKey })

        val byType = orgService.tree(null, OrgType.COMPANY, null)
        assertTrue(byType.all { it.orgType == OrgType.COMPANY })

        val byKeyword = orgService.tree(null, null, "集团二")
        assertEquals(listOf("tr-g2"), byKeyword.map { it.orgKey })

        // sort 全序重排：根层逆序
        val g1 = orgOfKey("tr-g1")!!.id
        val g2 = orgOfKey("tr-g2")!!.id
        orgService.sort(listOf(g2, g1))
        val sorted = orgService.tree(null, null, null)
        assertTrue(sorted.indexOfFirst { it.id == g2 } < sorted.indexOfFirst { it.id == g1 })

        val emptySort = assertThrows<KortexException> { orgService.sort(emptyList()) }
        assertEquals(42201, errorCode(emptySort))
    }

    @Test
    fun `定向配置——company-config 仅公司级含根、leader 在职校验与清除、crew-config 仅班组`() {
        val g = newOrg("cf-g", "集团", OrgType.GROUP)
        val c = newOrg("cf-c", "公司", OrgType.COMPANY, g)
        val d = newOrg("cf-d", "部门", OrgType.DEPT, c)

        val active = newPerson("cf-active")
        val resigned = newPerson("cf-resigned")
        personService.changeStatus(resigned, PersonStatusChangeCommand(PersonStatus.RESIGNED, 0))

        // 根 GROUP（parentId=null）属「含根」可配；DEPT 拒绝
        val onRoot =
            orgService.companyConfig(
                g,
                "cf-active",
                "TRANSFER_SUPERIOR",
                orgRead(g)!!.versionNo,
            )
        assertEquals("cf-active", onRoot.dispatchCenterActor)
        assertEquals("TRANSFER_SUPERIOR", onRoot.departureHandoverPolicy)

        val onCompany = orgService.companyConfig(c, null, "PROMPT_MANUAL", orgRead(c)!!.versionNo)
        assertNull(onCompany.dispatchCenterActor)

        val deptEx = assertThrows<KortexException> { orgService.companyConfig(d, null, "PROMPT_MANUAL", 0) }
        assertEquals(42201, errorCode(deptEx))

        val resignedActor =
            assertThrows<KortexException> {
                orgService.companyConfig(c, "cf-resigned", "PROMPT_MANUAL", orgRead(c)!!.versionNo)
            }
        assertEquals(42201, errorCode(resignedActor))

        val unknownActor =
            assertThrows<KortexException> {
                orgService.companyConfig(c, "no-such-user", "PROMPT_MANUAL", orgRead(c)!!.versionNo)
            }
        assertEquals(42201, errorCode(unknownActor))

        // leader：设置/在职校验/悬空/清除
        val withLeader = orgService.leader(d, active, orgRead(d)!!.versionNo)
        assertEquals(active, withLeader.leaderId)
        val resignedLeader =
            assertThrows<KortexException> { orgService.leader(d, resigned, orgRead(d)!!.versionNo) }
        assertEquals(42201, errorCode(resignedLeader))
        val missingLeader = assertThrows<KortexException> { orgService.leader(d, 999999L, orgRead(d)!!.versionNo) }
        assertEquals(42201, errorCode(missingLeader))
        val cleared = orgService.leader(d, null, orgRead(d)!!.versionNo)
        assertNull(cleared.leaderId)

        // crew-config：仅班组
        val crewTree = crewTreeService.create(CreateCrewTreeCommand("cf-crew-tree", "树", null))
        val crew = newOrg("cf-crew", "班组", OrgType.CREW, null, crewTreeKey = crewTree.treeKey)
        val offCrew = orgService.crewConfig(crew, false, orgRead(crew)!!.versionNo)
        assertEquals(false, offCrew.crewGroupRosterEnabled)
        val nonCrew = assertThrows<KortexException> { orgService.crewConfig(d, true, 0) }
        assertEquals(42201, errorCode(nonCrew))

        // update 编辑面 org_key 不可改 + CAS
        val conflict =
            assertThrows<KortexException> {
                orgService.update(d, UpdateOrgCommand("部门", OrgType.DEPT, c, null, null, 0, null, "PROMPT_MANUAL", null, true, 0))
            }
        assertEquals(40902, errorCode(conflict))
    }

    // ------------------------------------------------------------ W1：班组树

    @Test
    fun `班组树校验逐码——42211 缺树键、40410 停用树、42212 跨树与成环、树头例外放行`() {
        val g = newOrg("ct-g", "集团", OrgType.GROUP)
        val c = newOrg("ct-c", "公司", OrgType.COMPANY, g)
        crewTreeService.create(CreateCrewTreeCommand("ct-tree-a", "树A", null))
        val treeB = crewTreeService.create(CreateCrewTreeCommand("ct-tree-b", "树B", null))

        // ① CREW 缺 tree_key（合法行政父 COMPANY）→ 42211
        val missingKey = assertThrows<KortexException> { newOrg("ct-crew-1", "班组一", OrgType.CREW, c) }
        assertEquals(42211, errorCode(missingKey))

        // ② 停用树绑定 → 40410（树B 先建一个班组备跨树用例，再停树）
        val crewInB = newOrg("ct-crew-b1", "树B班组", OrgType.CREW, null, "ct-tree-b")
        crewTreeService.changeStatus("ct-tree-b", OrgStatus.DISABLED, treeB.versionNo)
        val disabledTree = assertThrows<KortexException> { newOrg("ct-crew-2", "班组二", OrgType.CREW, null, "ct-tree-b") }
        assertEquals(40410, errorCode(disabledTree))

        // 不存在树同码
        val noTree = assertThrows<KortexException> { newOrg("ct-crew-3", "班组三", OrgType.CREW, null, "no-such-tree") }
        assertEquals(40410, errorCode(noTree))

        // ③ 树头例外：CREW 无行政父 + tree_key 非空 → 放行（不落 42210）
        val head = newOrg("ct-head", "树头班组", OrgType.CREW, null, "ct-tree-a")
        assertNull(orgRead(head)!!.parentId)
        assertEquals("/ct-head/", orgRead(head)!!.path)

        // 缺 tree_key 的 CREW 树头请求仍 42210（层级矩阵不放行，树头拒码三方印证）
        val bareHead = assertThrows<KortexException> { newOrg("ct-bare", "裸树头", OrgType.CREW, null, null) }
        assertEquals(42210, errorCode(bareHead))

        // ④ 跨树 crew_parent → 42212（head 属树A，crewParentId 指树B 班组）
        val ex =
            assertThrows<KortexException> {
                orgService.update(
                    head,
                    UpdateOrgCommand(
                        "树头班组",
                        OrgType.CREW,
                        null,
                        "ct-tree-a",
                        crewInB,
                        0,
                        null,
                        "PROMPT_MANUAL",
                        null,
                        true,
                        orgRead(head)!!.versionNo,
                    ),
                )
            }
        assertEquals(42212, errorCode(ex))

        // ⑤ 树内成环 A→B 后 B→A → 42212
        val crewB = newOrg("ct-crew-b", "班组B", OrgType.CREW, null, "ct-tree-a")
        orgService.update(
            crewB,
            UpdateOrgCommand(
                "班组B",
                OrgType.CREW,
                null,
                "ct-tree-a",
                head,
                0,
                null,
                "PROMPT_MANUAL",
                null,
                true,
                orgRead(crewB)!!.versionNo,
            ),
        )
        val cycle =
            assertThrows<KortexException> {
                orgService.update(
                    head,
                    UpdateOrgCommand(
                        "树头班组",
                        OrgType.CREW,
                        null,
                        "ct-tree-a",
                        crewB,
                        0,
                        null,
                        "PROMPT_MANUAL",
                        null,
                        true,
                        orgRead(head)!!.versionNo,
                    ),
                )
            }
        assertEquals(42212, errorCode(cycle))

        // ⑥ 非 CREW 携带班组字段 → 42201
        val dept = newOrg("ct-dept", "部门", OrgType.DEPT, orgOfKey("ct-c")!!.id)
        val nonCrew =
            assertThrows<KortexException> {
                orgService.update(
                    dept,
                    UpdateOrgCommand(
                        "部门",
                        OrgType.DEPT,
                        orgOfKey("ct-c")!!.id,
                        "ct-tree-a",
                        null,
                        0,
                        null,
                        "PROMPT_MANUAL",
                        null,
                        true,
                        orgRead(dept)!!.versionNo,
                    ),
                )
            }
        assertEquals(42201, errorCode(nonCrew))

        // ⑦ 树内仍有班组删除 → 40911 + 键清单随消息
        val deleteBlocked = assertThrows<KortexException> { crewTreeService.delete("ct-tree-a") }
        assertEquals(40911, errorCode(deleteBlocked))
        assertTrue(deleteBlocked.message!!.contains("ct-head"))
    }

    @Test
    fun `班组树 CRUD——kebab-case 校验、CAS、启停、树内班组层级、删除放行`() {
        val badKey =
            assertThrows<KortexException> {
                crewTreeService.create(CreateCrewTreeCommand("Bad_Key", "非法键", null))
            }
        assertEquals(42201, errorCode(badKey))

        val tree = crewTreeService.create(CreateCrewTreeCommand("ct2-tree", "树", "描述"))

        val dupKey = assertThrows<KortexException> { crewTreeService.create(CreateCrewTreeCommand("ct2-tree", "重复键", null)) }
        assertEquals(42201, errorCode(dupKey))
        val blankName =
            assertThrows<KortexException> {
                crewTreeService.update("ct2-tree", UpdateCrewTreeCommand(" ", null, tree.versionNo))
            }
        assertEquals(42201, errorCode(blankName))

        val updated = crewTreeService.update("ct2-tree", UpdateCrewTreeCommand("树2", "新描述", tree.versionNo))
        assertEquals("树2", updated.name)
        assertEquals(1, updated.versionNo)

        val conflict =
            assertThrows<KortexException> {
                crewTreeService.update("ct2-tree", UpdateCrewTreeCommand("树3", null, tree.versionNo))
            }
        assertEquals(40902, errorCode(conflict))

        // 树内班组层级：head→child；停用树默认视图空集、includeDisabled 含停用班组
        val head = newOrg("ct2-head", "树头", OrgType.CREW, null, "ct2-tree")
        val child = newOrg("ct2-child", "子班组", OrgType.CREW, null, "ct2-tree", head)
        val crews = crewTreeService.listCrews("ct2-tree", includeDisabled = false)
        assertEquals(setOf(head, child), crews.map { it.orgId }.toSet())

        crewTreeService.changeStatus("ct2-tree", OrgStatus.DISABLED, updated.versionNo)
        assertTrue(crewTreeService.listCrews("ct2-tree", includeDisabled = false).isEmpty())
        assertEquals(2, crewTreeService.listCrews("ct2-tree", includeDisabled = true).size)
        // 停用树 = 树内班组退出候选，班组行状态不变
        assertEquals(OrgStatus.ENABLED, orgRead(head)!!.status)

        val missing = assertThrows<KortexException> { crewTreeService.get("no-such") }
        assertEquals(40410, errorCode(missing))

        // 启用回 + 删除前置树内无班组 → 放行
        crewTreeService.changeStatus("ct2-tree", OrgStatus.ENABLED, crewTreeService.get("ct2-tree").versionNo)
        orgService.delete(child)
        orgService.delete(head)
        crewTreeService.delete("ct2-tree")
        assertEquals(40410, errorCode(assertThrows<KortexException> { crewTreeService.get("ct2-tree") }))

        // 清单含 crewCount
        val tree2 = crewTreeService.create(CreateCrewTreeCommand("ct2-tree-x", "树X", null))
        val withCount = crewTreeService.list().first { it.tree.id == tree2.id }
        assertEquals(0L, withCount.crewCount)
    }

    // ------------------------------------------------------------ W2：人员

    @Test
    fun `离职联动——LEAVE 到 RESIGNED 事件 payload 断言 + 不可逆与同态 40901`() {
        val p = newPerson("st-user", "张三")
        val leave = personService.changeStatus(p, PersonStatusChangeCommand(PersonStatus.LEAVE, 0))
        assertEquals(PersonStatus.LEAVE, leave.status)

        // 销假回岗可逆
        val back = personService.changeStatus(p, PersonStatusChangeCommand(PersonStatus.ACTIVE, leave.versionNo))
        assertEquals(PersonStatus.ACTIVE, back.status)

        val resigned = personService.changeStatus(p, PersonStatusChangeCommand(PersonStatus.RESIGNED, back.versionNo))
        assertEquals(PersonStatus.RESIGNED, resigned.status)

        // RESIGNED 终态源三向迁移逐格 40901 + 同态 40901
        listOf(PersonStatus.ACTIVE, PersonStatus.LEAVE, PersonStatus.RESIGNED).forEach { target ->
            val ex =
                assertThrows<KortexException> {
                    personService.changeStatus(p, PersonStatusChangeCommand(target, resigned.versionNo))
                }
            assertEquals(40901, errorCode(ex))
        }

        // 事件 payload {personId, username, status}（afterCommit——事务外调用 recorder 已收）
        val statusEvents = recorder.events.filter { it.eventType == "workforce.person.status.changed" }
        val resignedEvent = statusEvents.last { it.payload["personId"] == p.toString() }
        assertEquals("st-user", resignedEvent.payload["username"])
        assertEquals("RESIGNED", resignedEvent.payload["status"])

        // CAS 冲突面
        val cas =
            assertThrows<KortexException> {
                personService.changeStatus(newPerson("st-cas"), PersonStatusChangeCommand(PersonStatus.LEAVE, 99))
            }
        assertEquals(40902, errorCode(cas))
    }

    @Test
    fun `主属规则——零主属、双主属、主属班组 42201、组织不存在 42201、主属唯一索引承载（直插探针臂）+ 并发调用不崩`() {
        val g = newOrg("pr-g", "集团", OrgType.GROUP)
        val c = newOrg("pr-c", "公司", OrgType.COMPANY, g)
        val d1 = newOrg("pr-d1", "部门一", OrgType.DEPT, c)
        val d2 = newOrg("pr-d2", "部门二", OrgType.DEPT, c)
        crewTreeService.create(CreateCrewTreeCommand("pr-tree", "树", null))
        val crew = newOrg("pr-crew", "班组", OrgType.CREW, null, "pr-tree")
        val p = newPerson("pr-user")

        val emptyRel = assertThrows<KortexException> { personService.replaceOrgRelations(p, emptyList()) }
        assertEquals(42201, errorCode(emptyRel))

        val doublePrimary =
            assertThrows<KortexException> {
                personService.replaceOrgRelations(p, listOf(d1 to PersonOrgRelType.PRIMARY, d2 to PersonOrgRelType.PRIMARY))
            }
        assertEquals(42201, errorCode(doublePrimary))

        val crewPrimary =
            assertThrows<KortexException> {
                personService.replaceOrgRelations(p, listOf(crew to PersonOrgRelType.PRIMARY))
            }
        assertEquals(42201, errorCode(crewPrimary))

        val orgMissing =
            assertThrows<KortexException> {
                personService.replaceOrgRelations(p, listOf(999999L to PersonOrgRelType.PRIMARY))
            }
        assertEquals(42201, errorCode(orgMissing))

        // 合法：主属部门 + 兼职班组（调动语义 = 整组替换，无 PERSON_STATUS_CHANGED）
        personService.replaceOrgRelations(p, listOf(d1 to PersonOrgRelType.PRIMARY, crew to PersonOrgRelType.CONCURRENT))
        val detail = personService.get(p)
        assertEquals(d1, detail.orgRelations.first { it.relType == PersonOrgRelType.PRIMARY }.orgId)
        assertEquals(listOf(crew), detail.orgRelations.filter { it.relType == PersonOrgRelType.CONCURRENT }.map { it.orgId })

        // 双线程整组替换：无 start 屏障 + 线程内 runCatching 吞异常——串行交错同样得单主属，故本臂只证明
        // 「并发调用不崩 + 整组替换终态单主属」；主属唯一性的钉索引证据在下面直插探针臂（uk_person_org_primary）。
        // 真并发窗口（两事务同时过应用层校验）需 start 屏障并跑 IT 校准定窗——挂账，现无屏障故不作并发声称。
        val racer = newPerson("pr-racer")
        val threads =
            (1..2).map { idx ->
                Thread {
                    runCatching {
                        personService.replaceOrgRelations(
                            racer,
                            listOf((if (idx == 1) d1 else d2) to PersonOrgRelType.PRIMARY),
                        )
                    }
                }
            }
        threads.forEach { it.start() }
        threads.forEach { it.join() }
        val primaries = relationsOf(racer).filter { it.relType == PersonOrgRelType.PRIMARY }
        assertEquals(1, primaries.size)

        // 主属唯一性主断言位：部分唯一索引直插双主属 → 违反（索引真身在库断言；异常经事务模板包裹——沿因果链取根因。
        // 双主属探针须指向「另一组织」：指既有 (racer, org) 行会先撞复合唯一 uk_person_org，报错名不稳定）
        val d1Id = orgOfKey("pr-d1")!!.id
        val d2Id = orgOfKey("pr-d2")!!.id
        val primaryOrg = primaries.first().orgId
        val otherOrg = if (primaryOrg == d1Id) d2Id else d1Id
        val dup =
            assertThrows<RuntimeException> {
                tx.executeWithoutResult { personRepo.insertOrgRelation(racer, otherOrg, PersonOrgRelType.PRIMARY, "it") }
            }
        val rootCause = generateSequence(dup as Throwable) { it.cause }.last()
        assertTrue(rootCause.message!!.contains("uk_person_org_primary"))
        // 兼职可多个（部分索引只圈 PRIMARY；复合唯一 (person_id, org_id) 在——兼职挂不同组织）
        val gId = orgOfKey("pr-g")!!.id
        val cId = orgOfKey("pr-c")!!.id
        tx.executeWithoutResult {
            personRepo.insertOrgRelation(racer, gId, PersonOrgRelType.CONCURRENT, "it")
            personRepo.insertOrgRelation(racer, cId, PersonOrgRelType.CONCURRENT, "it")
        }
        assertEquals(2, relationsOf(racer).count { it.relType == PersonOrgRelType.CONCURRENT })
    }

    @Test
    fun `employee_no NULLS DISTINCT——多 NULL 共存、同值非空冲突 42201、排除自身查重放行`() {
        newPerson("en-a", "甲", employeeNo = null)
        newPerson("en-b", "乙", employeeNo = null)

        newPerson("en-c", "丙", employeeNo = "E-001")
        val dup =
            assertThrows<KortexException> { newPerson("en-d", "丁", employeeNo = "E-001") }
        assertEquals(42201, errorCode(dup))

        // 编辑自身保留原工号（排除自身查重）
        val cId = personOfUsername("en-c")!!.id
        val row = personRead(cId)!!
        val updated =
            personService.update(
                cId,
                UpdatePersonCommand("E-001", "丙二", null, null, emptyList(), null, null, null, row.versionNo),
            )
        assertEquals("丙二", updated.name)
    }

    @Test
    fun `人员创建与编辑校验——username 唯一必填、superior 自身与不存在、CAS`() {
        newPerson("pe-a")
        val dupUser = assertThrows<KortexException> { newPerson("pe-a") }
        assertEquals(42201, errorCode(dupUser))

        val blankUser =
            assertThrows<KortexException> {
                personService.create(CreatePersonCommand(" ", null, "空登录名", null, null, emptyList(), null, null, null))
            }
        assertEquals(42201, errorCode(blankUser))

        val blankName =
            assertThrows<KortexException> {
                personService.create(CreatePersonCommand("pe-b", null, " ", null, null, emptyList(), null, null, null))
            }
        assertEquals(42201, errorCode(blankName))

        val b = newPerson("pe-b")
        val self =
            assertThrows<KortexException> {
                personService.update(
                    b,
                    UpdatePersonCommand(null, "自指", b, null, emptyList(), null, null, null, personRead(b)!!.versionNo),
                )
            }
        assertEquals(42201, errorCode(self))

        val missingSuperior =
            assertThrows<KortexException> {
                personService.update(
                    b,
                    UpdatePersonCommand(null, "悬空上级", 999999L, null, emptyList(), null, null, null, personRead(b)!!.versionNo),
                )
            }
        assertEquals(40401, errorCode(missingSuperior))

        val conflict =
            assertThrows<KortexException> {
                personService.update(b, UpdatePersonCommand(null, "旧版本", null, null, emptyList(), null, null, null, 99))
            }
        assertEquals(40902, errorCode(conflict))

        val missingPerson = assertThrows<KortexException> { personService.get(999999L) }
        assertEquals(40401, errorCode(missingPerson))
    }

    @Test
    fun `集合替换——技能键重复与 level 越界 42201、区域空集置 NULL 回读、extJson 透传`() {
        val p = newPerson("sk-a")

        val dupSkill =
            assertThrows<KortexException> {
                personService.replaceSkills(p, listOf(PersonSkillView("electric", 3), PersonSkillView("electric", 4)))
            }
        assertEquals(42201, errorCode(dupSkill))

        val levelHigh = assertThrows<KortexException> { personService.replaceSkills(p, listOf(PersonSkillView("electric", 6))) }
        assertEquals(42201, errorCode(levelHigh))
        val levelLow = assertThrows<KortexException> { personService.replaceSkills(p, listOf(PersonSkillView("electric", 0))) }
        assertEquals(42201, errorCode(levelLow))
        val blankKey = assertThrows<KortexException> { personService.replaceSkills(p, listOf(PersonSkillView(" ", 3))) }
        assertEquals(42201, errorCode(blankKey))

        personService.replaceSkills(p, listOf(PersonSkillView("electric", 3), PersonSkillView("plumbing", 5)))
        assertEquals(2, personService.get(p).skills.size)

        // 技能键目录：在册键去重 + 持有人数 + 字典序
        val p2 = newPerson("sk-b")
        personService.replaceSkills(p2, listOf(PersonSkillView("electric", 1)))
        val catalog = personService.listSkillKeys()
        assertTrue(catalog.map { it.skillKey } == catalog.map { it.skillKey }.sorted())
        assertEquals(2L, catalog.first { it.skillKey == "electric" }.personCount)

        // 区域替换：置值 → 置空集（列置 NULL）回读
        val version = personRead(p)!!.versionNo
        personService.replaceServiceRegions(p, listOf("r-1", "r-2"), version)
        assertEquals(listOf("r-1", "r-2"), personRead(p)!!.serviceRegionKeys!!.values)
        val regionConflict =
            assertThrows<KortexException> {
                personService.replaceServiceRegions(p, listOf("r-3"), version)
            }
        assertEquals(40902, errorCode(regionConflict))
        personService.replaceServiceRegions(p, emptyList(), personRead(p)!!.versionNo)
        assertNull(personRead(p)!!.serviceRegionKeys)

        // extJson 自由载荷透传（创建/编辑）
        val withExt =
            personService
                .create(
                    CreatePersonCommand(
                        "sk-c",
                        null,
                        "王五",
                        null,
                        null,
                        emptyList(),
                        null,
                        null,
                        buildJsonObject { put("k", "v") },
                    ),
                ).extJson
        assertNotNull(withExt)
        assertTrue(withExt.toString().contains("\"k\""))

        // 区域键空白/重复载体拒绝（ServiceRegionKeys init 契约）
        assertThrows<IllegalArgumentException> {
            ServiceRegionKeys(listOf("a", "a"))
        }
        assertThrows<IllegalArgumentException> {
            ServiceRegionKeys(listOf(" "))
        }
    }

    @Test
    fun `分页与画像——filter 白名单、orgId eq 主属兼职命中、批量画像聚合、技能装配`() {
        val g = newOrg("pg-g", "集团", OrgType.GROUP)
        val c = newOrg("pg-c", "公司", OrgType.COMPANY, g)
        val d1 = newOrg("pg-d1", "部门一", OrgType.DEPT, c)
        val d2 = newOrg("pg-d2", "部门二", OrgType.DEPT, c)
        crewTreeService.create(CreateCrewTreeCommand("pg-tree", "树", null))
        val crew = newOrg("pg-crew", "班组", OrgType.CREW, null, "pg-tree")

        val a = newPerson("pg-a", "张三")
        val b = newPerson("pg-b", "李四")
        val resigned = newPerson("pg-c-user", "王五")
        personService.replaceOrgRelations(a, listOf(d1 to PersonOrgRelType.PRIMARY, crew to PersonOrgRelType.CONCURRENT))
        personService.replaceOrgRelations(b, listOf(d2 to PersonOrgRelType.PRIMARY))
        personService.replaceOrgRelations(resigned, listOf(d1 to PersonOrgRelType.PRIMARY))
        personService.changeStatus(resigned, PersonStatusChangeCommand(PersonStatus.RESIGNED, 0))
        personService.replaceSkills(a, listOf(PersonSkillView("electric", 4)))

        // orgId eq：主属（b→d2）∪ 兼职（a→crew）任一命中
        val byCrew = personService.page(PersonPageQuery.parse(1, 50, null, "orgId:eq:$crew"))
        assertEquals(listOf("pg-a"), byCrew.first.map { it.username })
        val byD1 = personService.page(PersonPageQuery.parse(1, 50, null, "orgId:eq:$d1"))
        assertEquals(setOf("pg-a", "pg-c-user"), byD1.first.map { it.username }.toSet())

        // status eq + name contains + 组合
        val active = personService.page(PersonPageQuery.parse(1, 50, null, "status:eq:ACTIVE;name:contains:张"))
        assertEquals(listOf("pg-a"), active.first.map { it.username })

        // sort 白名单（跨用例共享库——取全量页断言三人相对顺序，C 序 collation 与码点序一致：张 < 李 < 王）
        val allNames = personService.page(PersonPageQuery.parse(1, 200, "name,asc", null)).first.map { it.name }
        assertTrue(allNames.indexOf("张三") < allNames.indexOf("李四"))
        assertTrue(allNames.indexOf("李四") < allNames.indexOf("王五"))

        // 批量画像：组织/技能一次聚合；不存在者不出现
        val profiles = personService.profiles(listOf(a, b, 999999L))
        assertEquals(2, profiles.size)
        val pa = profiles.first { it.personId == a }
        assertEquals(d1, pa.primaryOrgId)
        assertEquals(listOf(crew), pa.concurrentOrgIds)
        assertEquals(listOf(PersonSkillView("electric", 4)), pa.skills)
        assertTrue(personService.profiles(emptyList()).isEmpty())

        // 姓名批查（leaderName 装配面）
        val names = personService.namesByIds(listOf(a, b))
        assertEquals(mapOf(a to "张三", b to "李四"), names)
    }

    // 断言面 = 事务正常提交后 recorder 收到事件（计数 +1、eventType、payload）+ WorkforceEvents 词表常量清单。
    // 未覆盖挂账：回滚事务不发射（afterCommit 的否定面）零断言——本用例只跑提交臂，补该臂需新增回滚用例并跑 IT 校准。
    @Test
    fun `事件通知器——提交后 Spring 事件计数加一与词表常量（回滚不发射面未覆盖）`() {
        val before = recorder.events.size
        tx.executeWithoutResult { notifier.orgChanged("CREW_TREE_TEST", orgKey = "k") }
        assertEquals(before + 1, recorder.events.size)
        assertEquals("workforce.org.changed", recorder.events.last().eventType)
        assertEquals("CREW_TREE_TEST", recorder.events.last().payload["action"])

        tx.executeWithoutResult { notifier.personEdited(1L, "u") }
        assertEquals("workforce.person.edited", recorder.events.last().eventType)
        assertEquals(
            listOf("workforce.org.changed", "workforce.person.status.changed", "workforce.person.edited", "workforce.role.changed"),
            listOf(
                WorkforceEvents.ORG_CHANGED,
                WorkforceEvents.PERSON_STATUS_CHANGED,
                WorkforceEvents.PERSON_EDITED,
                WorkforceEvents.ROLE_CHANGED,
            ),
        )
    }

    // ------------------------------------------------------------ 覆盖补面（kover 追逐批——各服务/arm 就位断言）

    // 断言面 = 设 ActorContext 后三服务创建路径的读取路径回读自写业务键（orgKey / treeKey / username），
    // 只证明带操作人上下文的创建链路可落可读。未覆盖挂账：① create_by 归因面——三服务均未回读审计列
    // （仅「角色 CRUD 边角」用例直读 kx_role.create_by 有一处归因断言）；② ActorContext 缺省回落 "system"
    // 臂零断言。补这两面需新增读库断言（真表审计列）并跑 IT 校准。
    @Test
    fun `操作人上下文装配——三服务读取路径回读业务键（create_by 归因面未覆盖）`() {
        try {
            ActorContext.set(
                ActorSnapshot(username = "it-actor"),
            )
            val g =
                orgService
                    .create(
                        CreateOrgCommand("ac-g", "集团", OrgType.GROUP, null, null, null, 0, null, "PROMPT_MANUAL", null, true),
                    ).id
            assertEquals("ac-g", orgRead(g)!!.orgKey)
            crewTreeService.create(CreateCrewTreeCommand("ac-tree", "树", null))
            assertEquals("ac-tree", crewTreeService.get("ac-tree").treeKey)
            val p =
                personService
                    .create(
                        CreatePersonCommand("ac-user", null, "赵六", null, null, emptyList(), null, null, null),
                    ).id
            assertEquals("ac-user", personRead(p)!!.username)
        } finally {
            ActorContext
                .clear()
        }
    }

    @Test
    fun `读面与空白 keyword——get 404、空串 keyword 走直亲层`() {
        val missing = assertThrows<KortexException> { orgService.get(999999L) }
        assertEquals(40401, errorCode(missing))

        newOrg("kw-g", "集团", OrgType.GROUP)
        newOrg("kw-c", "公司", OrgType.COMPANY, orgOfKey("kw-g")!!.id)
        // keyword 空串（非 null）= 未携带 → 直亲层懒加载面
        val children = orgService.tree(orgOfKey("kw-g")!!.id, null, "")
        assertEquals(listOf("kw-c"), children.map { it.orgKey })
    }

    @Test
    fun `创建携带负责人与调度中心账号——validatePersonRefs 双臂就位`() {
        val g = newOrg("vr-g", "集团", OrgType.GROUP)
        val c = newOrg("vr-c", "公司", OrgType.COMPANY, g)
        val leader = newPerson("vr-leader")
        val crewTree = crewTreeService.create(CreateCrewTreeCommand("vr-tree", "树", null))

        // create 面携带 leaderId + dispatchCenterActor（在职校验放行）
        val withRefs =
            orgService.create(
                CreateOrgCommand(
                    "vr-dept",
                    "部门",
                    OrgType.DEPT,
                    c,
                    null,
                    null,
                    0,
                    "vr-leader",
                    "PROMPT_MANUAL",
                    leader,
                    true,
                ),
            )
        assertEquals(leader, withRefs.leaderId)
        assertEquals("vr-leader", withRefs.dispatchCenterActor)

        // update 面同样携带（自持引用换人）
        val leader2 = newPerson("vr-leader2")
        val updated =
            orgService.update(
                withRefs.id,
                UpdateOrgCommand(
                    "部门",
                    OrgType.DEPT,
                    c,
                    null,
                    null,
                    0,
                    "vr-leader2",
                    "PROMPT_MANUAL",
                    leader2,
                    true,
                    withRefs.versionNo,
                ),
            )
        assertEquals(leader2, updated.leaderId)

        // create 面携带非法引用（leader 离职 / 账号不存在）——validatePersonRefs 拒绝臂
        val resigned = newPerson("vr-resigned")
        personService.changeStatus(resigned, PersonStatusChangeCommand(PersonStatus.RESIGNED, 0))
        val resignedLeader =
            assertThrows<KortexException> {
                orgService.create(
                    CreateOrgCommand(
                        "vr-dept2",
                        "部门二",
                        OrgType.DEPT,
                        c,
                        null,
                        null,
                        0,
                        null,
                        "PROMPT_MANUAL",
                        resigned,
                        true,
                    ),
                )
            }
        assertEquals(42201, errorCode(resignedLeader))
        val missingAccount =
            assertThrows<KortexException> {
                orgService.create(
                    CreateOrgCommand(
                        "vr-dept3",
                        "部门三",
                        OrgType.DEPT,
                        c,
                        null,
                        null,
                        0,
                        "no-such-account",
                        "PROMPT_MANUAL",
                        null,
                        true,
                    ),
                )
            }
        assertEquals(42201, errorCode(missingAccount))

        // CREW 创建面（树键就位 + 树头例外复用）
        val crew =
            orgService.create(
                CreateOrgCommand(
                    "vr-crew",
                    "班组",
                    OrgType.CREW,
                    c,
                    crewTree.treeKey,
                    null,
                    0,
                    null,
                    "PROMPT_MANUAL",
                    null,
                    true,
                ),
            )
        assertEquals("vr-tree", crew.crewTreeKey)
    }

    @Test
    fun `update 换父与 move 同父——path 改写臂与免改写臂`() {
        val g = newOrg("up-g", "集团", OrgType.GROUP)
        val c1 = newOrg("up-c1", "公司一", OrgType.COMPANY, g)
        val c2 = newOrg("up-c2", "公司二", OrgType.COMPANY, g)
        val d = newOrg("up-d", "部门", OrgType.DEPT, c1)
        val x = newOrg("up-x", "子部门", OrgType.DEPT, d)

        // update 换父 → path 同事务改写（update 面的 rewrite 臂）
        orgService.update(
            d,
            UpdateOrgCommand("部门", OrgType.DEPT, c2, null, null, 0, null, "PROMPT_MANUAL", null, true, orgRead(d)!!.versionNo),
        )
        assertEquals("/up-g/up-c2/up-d/", orgRead(d)!!.path)
        assertEquals("/up-g/up-c2/up-d/up-x/", orgRead(x)!!.path)

        // move 目标 = 现父（newPath == self.path → 免改写臂）
        val sameParent = orgService.move(d, c2, orgRead(d)!!.versionNo)
        assertEquals("/up-g/up-c2/up-d/", sameParent.path)
    }

    @Test
    fun `停用阻断纯子组织面与停用 CAS 冲突`() {
        val g = newOrg("db-g", "集团", OrgType.GROUP)
        val c = newOrg("db-c", "公司", OrgType.COMPANY, g)
        newOrg("db-d", "部门", OrgType.DEPT, c)

        // 在册人员 0、启用子组织 1 → 仍 40910（persons 空臂）
        val blocked = assertThrows<KortexException> { orgService.disable(c, 0) }
        assertEquals(40910, errorCode(blocked))
        assertTrue(blocked.message!!.contains("在册人员 0 名、启用中子组织 1 个"))

        // 清障后垫一版再持陈旧版本停用 → casStatus 0 行 → 40902
        orgService.disable(orgOfKey("db-d")!!.id, orgRead(orgOfKey("db-d")!!.id)!!.versionNo)
        orgService.update(
            c,
            UpdateOrgCommand("公司", OrgType.COMPANY, g, null, null, 0, null, "PROMPT_MANUAL", null, true, orgRead(c)!!.versionNo),
        )
        val stale = assertThrows<KortexException> { orgService.disable(c, 0) }
        assertEquals(40902, errorCode(stale))
        orgService.disable(c, orgRead(c)!!.versionNo)
    }

    @Test
    fun `班组字段边臂——空串树键 42211、悬空与非 CREW 树内上级 42212、DEPT 仅携 crewParentId 42201`() {
        val g = newOrg("cb-g", "集团", OrgType.GROUP)
        val c = newOrg("cb-c", "公司", OrgType.COMPANY, g)
        val d = newOrg("cb-d", "部门", OrgType.DEPT, c)
        crewTreeService.create(CreateCrewTreeCommand("cb-tree", "树", null))

        // 树头例外空白键臂：crewTreeKey = ""（非 null 的 blank）→ 层级矩阵不放行 → 42210
        val blankHead = assertThrows<KortexException> { newOrg("cb-head", "裸树头", OrgType.CREW, null, "") }
        assertEquals(42210, errorCode(blankHead))

        // CREW 树键为空白串（isNullOrBlank 的 blank 臂）→ 42211
        val blankKey = assertThrows<KortexException> { newOrg("cb-crew", "班组", OrgType.CREW, c, " ") }
        assertEquals(42211, errorCode(blankKey))

        // 树内上级悬空（parent == null 臂）→ 42212
        val danglingParent = assertThrows<KortexException> { newOrg("cb-crew2", "班组二", OrgType.CREW, c, "cb-tree", 999999L) }
        assertEquals(42212, errorCode(danglingParent))

        // 树内上级指向 DEPT（orgType != CREW 臂）→ 42212
        val deptParent = assertThrows<KortexException> { newOrg("cb-crew3", "班组三", OrgType.CREW, c, "cb-tree", d) }
        assertEquals(42212, errorCode(deptParent))

        // 非 CREW 仅携带 crewParentId（|| 右臂）→ 42201
        val crewParentOnly =
            assertThrows<KortexException> {
                orgService.update(
                    d,
                    UpdateOrgCommand(
                        "部门",
                        OrgType.DEPT,
                        c,
                        null,
                        d,
                        0,
                        null,
                        "PROMPT_MANUAL",
                        null,
                        true,
                        orgRead(d)!!.versionNo,
                    ),
                )
            }
        assertEquals(42201, errorCode(crewParentOnly))
    }

    @Test
    fun `树内上级链超 64 层——深度上限退出臂（无环放行）`() {
        crewTreeService.create(CreateCrewTreeCommand("deep-tree", "深链树", null))
        var prev: Long? = null
        repeat(70) { i ->
            prev =
                orgService
                    .create(
                        CreateOrgCommand("deep-$i", "班组$i", OrgType.CREW, null, "deep-tree", prev, 0, null, "PROMPT_MANUAL", null, true),
                    ).id
        }
        // 悬挂节点挂到链尾：上溯 70 级 > MAX_CREW_CHAIN_DEPTH → 深度上限退出（未命中自身）→ 放行
        val attached =
            orgService.create(
                CreateOrgCommand("deep-leaf", "叶子", OrgType.CREW, null, "deep-tree", prev, 0, null, "PROMPT_MANUAL", null, true),
            )
        assertEquals(prev, attached.crewParentId)
    }

    @Test
    fun `班组树创建边臂与清单和状态 404 面`() {
        val emptyKey = assertThrows<KortexException> { crewTreeService.create(CreateCrewTreeCommand("", "空键", null)) }
        assertEquals(42201, errorCode(emptyKey))

        val longKey = assertThrows<KortexException> { crewTreeService.create(CreateCrewTreeCommand("k".repeat(65), "超长键", null)) }
        assertEquals(42201, errorCode(longKey))

        val blankTreeName = assertThrows<KortexException> { crewTreeService.create(CreateCrewTreeCommand("ck-tree", " ", null)) }
        assertEquals(42201, errorCode(blankTreeName))

        val missingList = assertThrows<KortexException> { crewTreeService.listCrews("no-such-tree", includeDisabled = false) }
        assertEquals(40410, errorCode(missingList))

        val tree = crewTreeService.create(CreateCrewTreeCommand("ck-tree2", "树", null))
        val staleStatus =
            assertThrows<KortexException> { crewTreeService.changeStatus("ck-tree2", OrgStatus.DISABLED, tree.versionNo + 99) }
        assertEquals(40902, errorCode(staleStatus))
    }

    @Test
    fun `删除树内 11 班组——take(10) 省略号臂`() {
        crewTreeService.create(CreateCrewTreeCommand("many-tree", "多班组树", null))
        repeat(11) { i -> newOrg("many-$i", "班组$i", OrgType.CREW, null, "many-tree") }
        val blocked = assertThrows<KortexException> { crewTreeService.delete("many-tree") }
        assertEquals(40911, errorCode(blocked))
        assertTrue(blocked.message!!.contains("…"))
        assertTrue(blocked.message!!.contains("many-9"))
        assertFalse(blocked.message!!.contains("many-10"))
    }

    @Test
    fun `人员创建编辑边臂——空白工号、在编上级、区域置值`() {
        val superior = newPerson("ed-superior")
        val created =
            personService.create(
                CreatePersonCommand("ed-a", " ", "甲", superior, "home-r", listOf("r-1"), null, null, null),
            )
        assertEquals("", created.employeeNo)
        assertEquals(superior, created.superiorId)
        assertEquals(listOf("r-1"), personRead(created.id)!!.serviceRegionKeys!!.values)

        val updated =
            personService.update(
                created.id,
                UpdatePersonCommand(" ", "甲二", superior, "home-r", listOf("r-1"), null, null, null, created.versionNo),
            )
        assertEquals("", updated.employeeNo)
        assertEquals("甲二", updated.name)
    }

    @Test
    fun `批量画像无关系面——firstOrNull 空臂与 orEmpty 双臂`() {
        val p = newPerson("np-a")
        val profiles = personService.profiles(listOf(p))
        assertEquals(1, profiles.size)
        assertNull(profiles.first().primaryOrgId)
        assertTrue(profiles.first().concurrentOrgIds.isEmpty())
        assertTrue(profiles.first().skills.isEmpty())
        assertTrue(profiles.first().serviceRegionKeys.isEmpty())
    }

    @Test
    fun `批量画像有值面——区域键装配与兼职先序列`() {
        val g = newOrg("pv-g", "集团", OrgType.GROUP)
        val c = newOrg("pv-c", "公司", OrgType.COMPANY, g)
        val d = newOrg("pv-d", "部门", OrgType.DEPT, c)
        val withRegions =
            personService
                .create(
                    CreatePersonCommand("pv-a", null, "钱七", null, "home-r", listOf("r-9"), null, null, null),
                ).id
        // 兼职先于主属的挂靠序（replaceOrgRelations 保序插入）——profiles firstOrNull 跳过兼职命中主属
        personService.replaceOrgRelations(withRegions, listOf(c to PersonOrgRelType.CONCURRENT, d to PersonOrgRelType.PRIMARY))
        val profile = personService.profiles(listOf(withRegions)).first()
        assertEquals(d, profile.primaryOrgId)
        assertEquals(listOf(c), profile.concurrentOrgIds)
        assertEquals(listOf("r-9"), profile.serviceRegionKeys)
    }

    @Test
    fun `人员创建编辑长度与排重边臂——65 字符 username、编辑空名、编辑工号排重与非空工号`() {
        val longUser =
            assertThrows<KortexException> {
                personService.create(CreatePersonCommand("u".repeat(65), null, "超长", null, null, emptyList(), null, null, null))
            }
        assertEquals(42201, errorCode(longUser))

        val a = newPerson("lv-a")
        val blankName =
            assertThrows<KortexException> {
                personService.update(
                    a,
                    UpdatePersonCommand(null, " ", null, null, emptyList(), null, null, null, personRead(a)!!.versionNo),
                )
            }
        assertEquals(42201, errorCode(blankName))

        // 编辑工号排重（excludeId 生效前先撞他人工号）
        newPerson("lv-b", "乙", employeeNo = "LV-001")
        val dupNo =
            assertThrows<KortexException> {
                personService.update(
                    a,
                    UpdatePersonCommand("LV-001", "甲", null, null, emptyList(), null, null, null, personRead(a)!!.versionNo),
                )
            }
        assertEquals(42201, errorCode(dupNo))

        // 编辑携带非空新工号放行
        val renamed =
            personService.update(
                a,
                UpdatePersonCommand("LV-002", "甲二", null, null, emptyList(), null, null, null, personRead(a)!!.versionNo),
            )
        assertEquals("LV-002", renamed.employeeNo)
    }

    @Test
    fun `组织编辑空名与 GROUP 子节点移根层成功`() {
        val g = newOrg("rg-g", "集团", OrgType.GROUP)
        val sub = newOrg("rg-sub", "子集团", OrgType.GROUP, g)

        val blankOrgName =
            assertThrows<KortexException> {
                orgService.update(
                    sub,
                    UpdateOrgCommand(" ", OrgType.GROUP, g, null, null, 0, null, "PROMPT_MANUAL", null, true, orgRead(sub)!!.versionNo),
                )
            }
        assertEquals(42201, errorCode(blankOrgName))

        // GROUP 可作根 → 移根层成功（else 臂放行 + 根层前缀拼接臂）
        val moved = orgService.move(sub, null, orgRead(sub)!!.versionNo)
        assertEquals("/rg-sub/", moved.path)
        assertNull(moved.parentId)
    }

    @Test
    fun `CREW 挂 GROUP 携树键——矩阵拒绝短路臂 42210`() {
        val g = newOrg("cg-g", "集团", OrgType.GROUP)
        crewTreeService.create(CreateCrewTreeCommand("cg-tree", "树", null))
        val crewUnderGroup =
            assertThrows<KortexException> { newOrg("cg-crew", "班组", OrgType.CREW, g, "cg-tree") }
        assertEquals(42210, errorCode(crewUnderGroup))
    }

    @Test
    fun `树内上级悬空引用——中途行被删后上溯按链末处理`() {
        crewTreeService.create(CreateCrewTreeCommand("or-tree", "树", null))
        val head = newOrg("or-head", "头", OrgType.CREW, null, "or-tree")
        val child = newOrg("or-child", "子", OrgType.CREW, null, "or-tree", head)
        // 删除链中段（crew_parent 引用不在行政 delete 前置面——悬空后上溯读为链末）
        orgService.delete(head)
        val sibling = newOrg("or-sibling", "同级", OrgType.CREW, null, "or-tree")
        val attached =
            orgService.update(
                sibling,
                UpdateOrgCommand(
                    "同级",
                    OrgType.CREW,
                    null,
                    "or-tree",
                    child,
                    0,
                    null,
                    "PROMPT_MANUAL",
                    null,
                    true,
                    orgRead(sibling)!!.versionNo,
                ),
            )
        assertEquals(child, attached.crewParentId)
    }

    // ------------------------------------------------------------ W3：角色

    @Test
    fun `角色 CRUD——roleKey 重复 42201、create 恒 ENABLED、update 有值才变更 status 可逆`() {
        val created = roleService.create(CreateRoleCommand("r-crud", "调度岗", "调度受理"))
        assertEquals(OrgStatus.ENABLED, created.status)

        val dup = assertThrows<KortexException> { roleService.create(CreateRoleCommand("r-crud", "重复键", null)) }
        assertEquals(42201, errorCode(dup))

        // update 无 status → 不变更；name/description 更新生效（非空 description safe-call 直通臂）
        val renamed = roleService.update(created.id, UpdateRoleCommand("调度岗二", "调度受理二", null))
        assertEquals("调度岗二", renamed.name)
        assertEquals("调度受理二", renamed.description)
        assertEquals(OrgStatus.ENABLED, renamed.status)

        // 停用可逆
        val disabled = roleService.update(created.id, UpdateRoleCommand("调度岗二", null, OrgStatus.DISABLED))
        assertEquals(OrgStatus.DISABLED, disabled.status)
        val enabled = roleService.update(created.id, UpdateRoleCommand("调度岗二", null, OrgStatus.ENABLED))
        assertEquals(OrgStatus.ENABLED, enabled.status)

        // 404
        assertEquals(40401, errorCode(assertThrows { roleService.get(999_999) }))
        // 引用反查恒空集
        assertTrue(roleService.references(created.id).references.isEmpty())
    }

    @Test
    fun `角色变更双面事件——KEvent 入箱与 afterCommit Spring 双面`() {
        outbox.published.clear()
        recorder.events.clear()
        val created = roleService.create(CreateRoleCommand("r-evt", "事件岗", null))
        val outEvent = outbox.published.last { it.eventType == "workforce.role.changed" }
        assertEquals("CREATED", (outEvent.payload!!["action"] as JsonPrimitive).content)
        assertEquals("r-evt", (outEvent.payload!!["roleKey"] as JsonPrimitive).content)
        assertEquals("r-evt", outEvent.scope.businessKey)
        val springEvent = recorder.events.last { it.eventType == "workforce.role.changed" }
        assertEquals("CREATED", springEvent.payload["action"])
        assertTrue(created.id > 0)
    }

    @Test
    fun `角色分页——filter 与 sort DSL 生效`() {
        roleService.create(CreateRoleCommand("r-pg-a", "分页甲岗", null))
        roleService.create(CreateRoleCommand("r-pg-b", "分页乙岗", null))
        val page = roleService.page(RolePageQuery.parse(1, 10, "name,desc", "name:contains:分页"))
        assertTrue(page.first.size >= 2)
        assertTrue(page.second >= 2)
        val byStatus = roleService.page(RolePageQuery.parse(1, 10, null, "status:eq:ENABLED"))
        assertTrue(byStatus.first.all { it.status == OrgStatus.ENABLED })
    }

    @Test
    fun `角色分页 DSL 边角——空段、缺方向、缺操作符、缺值逐臂`() {
        val blank = RolePageQuery.parse(1, 20, " ", " ") // 空白 sort/filter → 双空
        assertEquals(0, blank.sorts.size)
        assertEquals(0, blank.filters.size)
        // 一次调用混两非法段（空 sort field + 空 filter field）→ 双 issue 同抛（两文案都在 = 双 issue 可证）
        val blankField = assertThrows<KortexException> { RolePageQuery.parse(1, 20, ",asc", ":eq:v") }
        assertEquals(42201, errorCode(blankField))
        val blankFieldIssues = blankField.issues.orEmpty().joinToString { it.message }
        assertTrue(blankFieldIssues.contains("不可排序字段"), "实际：$blankFieldIssues")
        assertTrue(blankFieldIssues.contains("不可过滤字段"), "实际：$blankFieldIssues")
        val noDirection = RolePageQuery.parse(1, 20, "name", null)
        assertEquals(listOf("name" to true), noDirection.sorts) // 缺方向段回落 asc
        val missingOpAndValue = assertThrows<KortexException> { RolePageQuery.parse(1, 20, null, "name") } // 缺操作符与值段
        assertEquals(42201, errorCode(missingOpAndValue))
        val missingValue = assertThrows<KortexException> { RolePageQuery.parse(1, 20, null, "name:eq") } // 有操作符缺值段
        assertEquals(42201, errorCode(missingValue))
        val emptyValue = assertThrows<KortexException> { RolePageQuery.parse(1, 20, null, "status:eq:") } // 缺值
        assertEquals(42201, errorCode(emptyValue))
        val badDirection = assertThrows<KortexException> { RolePageQuery.parse(1, 20, "name,up", null) } // 非法方向
        assertEquals(42201, errorCode(badDirection))
        val badOperator = assertThrows<KortexException> { RolePageQuery.parse(1, 20, null, "status:between:a,b") } // 非法算子
        assertEquals(42201, errorCode(badOperator))
    }

    @Test
    fun `角色 CRUD 边角——空键空名超长描述 42201、同值 status 不重发、ActorContext 传播`() {
        val blankKey = assertThrows<KortexException> { roleService.create(CreateRoleCommand("", "名", null)) }
        assertEquals(42201, errorCode(blankKey))
        val blankName = assertThrows<KortexException> { roleService.create(CreateRoleCommand("r-edge", "  ", null)) }
        assertEquals(42201, errorCode(blankName))
        val longDesc = assertThrows<KortexException> { roleService.create(CreateRoleCommand("r-edge2", "名", "d".repeat(513))) }
        assertEquals(42201, errorCode(longDesc))
        val role = roleService.create(CreateRoleCommand("r-edge-ok", "边角岗", null))
        val updateBlankName = assertThrows<KortexException> { roleService.update(role.id, UpdateRoleCommand("  ", null, null)) }
        assertEquals(42201, errorCode(updateBlankName))

        // 同值 status：DISABLED→DISABLED 不走变更支路（重发面差异化——事件 action=UPDATED 而非 STATUS_*）
        roleService.update(role.id, UpdateRoleCommand("边角岗", null, OrgStatus.ENABLED))
        val same = roleService.update(role.id, UpdateRoleCommand("边角岗", null, OrgStatus.ENABLED))
        assertEquals(OrgStatus.ENABLED, same.status)

        // get 成功臂（CRUD 读面非异常路径）
        assertEquals("边角岗", roleService.get(role.id).name)

        val overLongKey =
            assertThrows<KortexException> { roleService.create(CreateRoleCommand("k".repeat(65), "名", null)) } // roleKey 超 64
        assertEquals(42201, errorCode(overLongKey))
        val overLongName =
            assertThrows<KortexException> { roleService.create(CreateRoleCommand("r-edge3", "n".repeat(129), null)) } // name 超 128
        assertEquals(42201, errorCode(overLongName))
        val updateLongName =
            assertThrows<KortexException> { roleService.update(role.id, UpdateRoleCommand("n".repeat(129), null, null)) } // update 长名
        assertEquals(42201, errorCode(updateLongName))

        // ActorContext 非空臂：create/update_by = 快照 username（解析过滤器回填面同源）
        ActorContext.set(
            ActorSnapshot(username = "edge-actor"),
        )
        val created = roleService.create(CreateRoleCommand("r-edge-actor", "传播岗", null))
        roleService.update(role.id, UpdateRoleCommand("传播岗二", null, null))
        proxyService.create(
            newPerson("px-edge-owner"),
            ProxyUpsertCommand(newPerson("px-edge-proxy"), OffsetDateTime.now(ZoneOffset.UTC), null, null),
        )
        ActorContext
            .clear()
        assertTrue(
            dataSource.connection.use { conn ->
                conn
                    .createStatement()
                    .use { st ->
                        st.executeQuery("SELECT create_by FROM kx_role WHERE id = ${created.id}").use { rs ->
                            rs.next()
                            rs.getString(1) == "edge-actor"
                        }
                    }
            },
        )
        assertEquals(40401, errorCode(assertThrows { roleService.get(999_999) }))
    }

    @Test
    fun `代理 404 面——列表被代理人不存在、更新行不存在`() {
        assertEquals(40401, errorCode(assertThrows { proxyService.listByPerson(999_999) }))
        assertEquals(
            40401,
            errorCode(
                assertThrows {
                    proxyService.update(
                        999_999,
                        ProxyUpsertCommand(newPerson("px-404-p"), OffsetDateTime.now(ZoneOffset.UTC), null, null),
                    )
                },
            ),
        )
    }

    @Test
    fun `代理更新排他竞态——前置过闸但撞未提交新行 23P01 同文案 42201`() {
        val owner = newPerson("px-u-race-owner")
        val proxy = newPerson("px-u-race-proxy")
        val utc = ZoneOffset.UTC

        fun at(day: Int) = OffsetDateTime.of(2027, 2, day, 0, 0, 0, 0, utc)
        proxyService.create(owner, ProxyUpsertCommand(proxy, at(1), at(10), null))
        val row = proxyService.listByPerson(owner).single()

        // A 事务：插入未提交新行 [15,25)（B 的前置校验不可见）
        val barrier = CountDownLatch(1)
        val writer =
            Thread {
                tx.executeWithoutResult {
                    TransactionSynchronizationManager
                        .registerSynchronization(
                            object : TransactionSynchronization {
                                override fun beforeCommit(readOnly: Boolean) {
                                    barrier.countDown()
                                    Thread.sleep(400)
                                }
                            },
                        )
                    proxyRepo.insert(owner, proxy, at(15), at(25), null, "race-b")
                }
            }
        writer.start()
        barrier.await()
        // B：更新既有行到 [12,18)——对已提交面无重叠，撞 A 未提交区间 → 23P01 → 42201（含文案锚）
        val loser =
            assertThrows<KortexException> {
                proxyService.update(row.id, ProxyUpsertCommand(proxy, at(12), at(18), null))
            }
        assertTrue(errorCode(loser) == 42201)
        assertTrue(loser.message!!.contains("排他约束拦截"))
        writer.join()
    }

    @Test
    fun `端口供给读面全集——getOrg 族、成员三查询、角色圈人与反查缺位臂`() {
        val company = newOrg("sp-co", "供给公司", OrgType.COMPANY)
        val dept = newOrg("sp-dept", "供给部门", OrgType.DEPT, company)
        val role = roleService.create(CreateRoleCommand("sp-role", "供给岗", null))
        val hit = newPerson("sp-hit")
        personService.replaceOrgRelations(hit, listOf(dept to PersonOrgRelType.PRIMARY))
        personService.replaceRoles(hit, listOf(role.id))
        val gone = newPerson("sp-gone")
        personService.replaceOrgRelations(gone, listOf(dept to PersonOrgRelType.PRIMARY))
        personService.replaceRoles(gone, listOf(role.id))
        personService.changeStatus(
            gone,
            PersonStatusChangeCommand(PersonStatus.RESIGNED, personRead(gone)!!.versionNo),
        )

        // getOrg / getOrgByKey / 缺臂
        assertEquals("sp-co", api.getOrg(company)?.orgKey)
        assertEquals(null, api.getOrg(999_999))
        assertEquals("sp-dept", api.getOrgByKey("sp-dept")?.orgKey)
        assertEquals(null, api.getOrgByKey("ghost-key"))

        // listChildren（启用/含停用两态）
        assertEquals(listOf(dept), api.listChildren(company).map { it.orgId })
        assertEquals(listOf(dept), api.listChildren(company, includeDisabled = true).map { it.orgId })

        // listSubtree（含自身；缺根 → 空集）
        assertEquals(setOf(company, dept), api.listSubtree("sp-co").map { it.orgId }.toSet())
        assertTrue(api.listSubtree("ghost-subtree").isEmpty())

        // 成员三查询：PRIMARY/CONCURRENT 在列、RESIGNED 排除、批版去重
        assertTrue(api.listOrgMembers(company).none { it.personId == gone })
        assertTrue(api.listOrgMembersByOrgIds(listOf(company, dept)).none { it.personId == gone })
        assertEquals(listOf(hit), api.listOrgMembersByOrgIds(listOf(dept, dept)).map { it.personId }.sorted()) // RESIGNED 排除 + 关系批查去重面
        // 公司直挂面为空：listOrgMembers = 仓侧 listByOrg 的单 orgId 等值直挂查询（无 path 子树展开），
        // 本用例只把 hit/gone 挂到 dept（间接挂靠），company 零直挂关系行 → 空集而非「不含 gone」
        assertTrue(api.listOrgMembers(company).isEmpty())
        assertTrue(api.listCrewMembers(company).isEmpty()) // 公司无 CONCURRENT 面
        assertTrue(api.listCrewMembers(dept).isEmpty()) // dept 主属关系被 CONCURRENT 谓词过滤（FALSE 臂真跑）
        // 画像技能映射臂（PersonSkillView 构造——此前面孔 person 均无技能）
        personService.replaceSkills(
            hit,
            listOf(
                PersonSkillView("sp-skill", 3),
            ),
        )
        assertTrue(
            api
                .batchProfile(listOf(hit))
                .single()
                .skills
                .any { it.skillKey == "sp-skill" },
        )
        assertEquals(
            3,
            api
                .byUsername("sp-hit")
                ?.skills
                ?.single()
                ?.level,
        )

        // 树头断链臂：CREW 树头 parentId null 非 COMPANY → resolveCompany null
        crewTreeService.create(CreateCrewTreeCommand("sp-tree", "供给树", null))
        val crewHead = newOrg("sp-crew-head", "供给树头", OrgType.CREW, null, "sp-tree")
        assertEquals(null, api.resolveCompany(crewHead))

        // listByCrewTree：ghost 树空集臂 + includeDisabled=true 直通臂
        crewTreeService.create(CreateCrewTreeCommand("sp-tree2", "供给树二", null))
        newOrg("sp-crew-head2", "树头二", OrgType.CREW, null, "sp-tree2")
        assertTrue(api.listByCrewTree("ghost-tree").isEmpty())
        assertEquals(1, api.listByCrewTree("sp-tree2", includeDisabled = true).size)

        // findActiveProxy 无代理臂 + 代理人行悬空臂（raw 删行——快照面无 FK，合法 IT 手法）
        assertEquals(null, api.findActiveProxy(hit, Instant.fromEpochMilliseconds(System.currentTimeMillis())))
        val danglingProxy = newPerson("sp-dangle")
        proxyService.create(
            hit,
            ProxyUpsertCommand(danglingProxy, OffsetDateTime.now(ZoneOffset.UTC).plusSeconds(3600), null, null),
        )
        dataSource.connection.use { conn ->
            conn.createStatement().use { it.execute("DELETE FROM kx_person WHERE id = $danglingProxy") }
        }
        assertEquals(null, api.findActiveProxy(hit, Instant.fromEpochMilliseconds(System.currentTimeMillis() + 7200_000)))

        // 空集批版臂
        assertTrue(api.listOrgMembersByOrgIds(emptyList()).isEmpty())
        assertEquals(listOf(hit), api.listOrgMembers(dept).map { it.personId }) // 非空集 map 直通臂

        // listByRoleKey：命中（RESIGNED 排除）/ 角色停用排除 / 角色不存在空集
        assertEquals(listOf(hit), api.listByRoleKey("sp-role").map { it.personId })
        roleService.update(role.id, UpdateRoleCommand("供给岗", null, OrgStatus.DISABLED))
        assertTrue(api.listByRoleKey("sp-role").isEmpty())
        assertTrue(api.listByRoleKey("ghost-role").isEmpty())

        // byUsername 命中/缺臂
        assertEquals(hit, api.byUsername("sp-hit")?.personId)
        assertEquals(null, api.byUsername("ghost-un"))

        // batchByUsername：存在留、RESIGNED 排、未知不出现
        val batch = api.batchByUsername(listOf("sp-hit", "sp-gone", "ghost-un"))
        assertEquals(listOf("sp-hit"), batch.map { it.username })
    }

    @Test
    fun `双标识快照悬空主属臂——主属组织行被删 orgKey null`() {
        val person = newPerson("sp-orphan-org")
        val org = newOrg("sp-orphan-co", "悬空公司", OrgType.COMPANY)
        attach(person, org)
        dataSource.connection.use { conn ->
            conn.createStatement().use { it.execute("DELETE FROM kx_org_unit WHERE id = $org") }
        }
        assertEquals(null, (api.resolve("sp-orphan-org") as ActorResolution.ResolvedActor).snapshot.orgId)
    }

    @Test
    fun `双标识 id 回落臂与快照缺组织臂——非数字 username 者 id 直解、无挂靠 orgKey null`() {
        // CONCURRENT-only 人（主属缺位——画像/解析谓词 FALSE 臂）
        crewTreeService.create(CreateCrewTreeCommand("id-tree", "id树", null))
        val co = newOrg("id-co", "id公司", OrgType.COMPANY)
        val crew = newOrg("id-crew", "id班组", OrgType.CREW, co, "id-tree")
        val concurrentOnly = newPerson("sp-concurrent")
        personService.replaceOrgRelations(concurrentOnly, listOf(crew to PersonOrgRelType.CONCURRENT, co to PersonOrgRelType.PRIMARY))
        // 主属在位（PRIMARY 谓词 TRUE）——快照回填 orgKey = co 键
        assertEquals(
            "id-co",
            (api.resolve("sp-concurrent") as ActorResolution.ResolvedActor).snapshot.orgId,
        )

        val loner = newPerson("sp-loner") // 无组织挂靠
        val numericOnly = "987654321"
        val fallback = newPerson(numericOnly, "纯数字名外者") // 占用 numericOnly username 干扰面
        assertEquals(
            fallback,
            (api.resolve(numericOnly) as ActorResolution.ResolvedActor).snapshot.personId!!.toLong(),
        )
        // loner 的真实 id 直解（username 面未命中——loner.id 数字串无 username 占用）→ id 回落命中
        val byId = api.resolve(loner.toString()) as ActorResolution.ResolvedActor
        assertEquals("sp-loner", byId.snapshot.username)
        assertEquals(null, byId.snapshot.orgId) // 无主属 → orgKey null
    }

    @Test
    fun `角色分配替换——存在性 42201、整组替换幂等、画像三面回填同序`() {
        val r1 = roleService.create(CreateRoleCommand("r-as-a", "分配甲", null))
        val r2 = roleService.create(CreateRoleCommand("r-as-b", "分配乙", null))
        val personId = newPerson("r-as-user")

        personService.replaceRoles(personId, listOf(r1.id, r2.id, r1.id))
        val detail = personService.get(personId)
        assertEquals(setOf(r1.id, r2.id), detail.roleIds.toSet())
        val profile = personService.profiles(listOf(personId)).single()
        assertEquals(listOf(r1.id, r2.id), profile.roleIds)
        assertEquals(listOf("r-as-a", "r-as-b"), profile.roleKeys)
        assertEquals(listOf("分配甲", "分配乙"), profile.roleNames)

        // 缺角色 42201（FieldIssue roleIds；混合既有+缺失——差集真算面）
        val missing = assertThrows<KortexException> { personService.replaceRoles(personId, listOf(r1.id, 999_999)) }
        assertEquals(42201, errorCode(missing))
        // 全缺失臂（PersonService.kt:277-279 唯一抛出点 → fieldError(VALIDATION_FAILED=42201, roleIds)）：
        // 原为裸 assertThrows 不校验码，同调用上一行已示范码断言——补齐后「缺失集合非空即拒」两臂同口径
        val allMissing = assertThrows<KortexException> { personService.replaceRoles(personId, listOf(999_999)) }
        assertEquals(42201, errorCode(allMissing))
        assertEquals(listOf("roleIds"), allMissing.issues.orEmpty().map { it.field })

        // 整组替换清空
        personService.replaceRoles(personId, emptyList())
        assertTrue(personService.get(personId).roleIds.isEmpty())
    }

    // ------------------------------------------------------------ W3：代理

    @Test
    fun `代理区间——相接不冲突、重叠 42201、代理人非在职 42201、起止倒序 42201`() {
        val owner = newPerson("px-owner")
        val proxyA = newPerson("px-a")
        val proxyB = newPerson("px-b")
        val utc = ZoneOffset.UTC

        fun at(day: Int) = OffsetDateTime.of(2026, 11, day, 0, 0, 0, 0, utc)

        proxyService.create(owner, ProxyUpsertCommand(proxyA, at(1), at(10), null))
        // '[)' 相接：前段 end == 后段 start 不冲突（同 person 两段相邻——服务层与排他约束 '[)' 同口径）
        proxyService.create(owner, ProxyUpsertCommand(proxyB, at(10), at(20), null))

        // 重叠前置
        val overlap = assertThrows<KortexException> { proxyService.create(owner, ProxyUpsertCommand(proxyA, at(5), at(15), null)) }
        assertEquals(42201, errorCode(overlap))
        // 代理人非在职（LEAVE 不合格）
        val leaver =
            personService.changeStatus(
                proxyB,
                PersonStatusChangeCommand(PersonStatus.LEAVE, personRead(proxyB)!!.versionNo),
            )
        assertEquals("LEAVE", leaver.status.name)
        val inactive = assertThrows<KortexException> { proxyService.create(owner, ProxyUpsertCommand(proxyB, at(21), at(25), null)) }
        assertEquals(42201, errorCode(inactive))
        // 起止倒序
        val reversed = assertThrows<KortexException> { proxyService.create(owner, ProxyUpsertCommand(proxyA, at(30), at(25), null)) }
        assertEquals(42201, errorCode(reversed))
        // 404（被代理人不存在）
        assertEquals(40401, errorCode(assertThrows { proxyService.create(999_999, ProxyUpsertCommand(proxyA, at(1), at(2), null)) }))
        // 列表面
        assertEquals(2, proxyService.listByPerson(owner).size)
        // 更新（排除自身后重叠校验 + 整行覆盖）
        val row = proxyService.listByPerson(owner).first()
        val updated = proxyService.update(row.id, ProxyUpsertCommand(proxyA, at(2), at(9), "调整"))
        assertEquals("调整", updated.reason)
    }

    @Test
    fun `代理排他约束并发——双事务重叠插入恰一成功 + 败方 23P01 收 42201`() {
        val owner = newPerson("px-race-owner")
        val proxy = newPerson("px-race-proxy")
        val utc = ZoneOffset.UTC

        fun at(day: Int) = OffsetDateTime.of(2026, 12, day, 0, 0, 0, 0, utc)
        val barrier = CountDownLatch(1)

        // A 事务：直插仓（未提交）→ 放行 B 前置校验（READ COMMITTED 读不见未提交行）→ 挂 400ms 再提交
        val commitDelayMs = 400L
        val writer =
            Thread {
                tx.executeWithoutResult {
                    TransactionSynchronizationManager
                        .registerSynchronization(
                            object : TransactionSynchronization {
                                override fun beforeCommit(readOnly: Boolean) {
                                    barrier.countDown()
                                    Thread.sleep(commitDelayMs) // 挂住提交，让 B 的插入先撞上未提交区间
                                }
                            },
                        )
                    proxyRepo.insert(owner, proxy, at(1), at(10), null, "race-a")
                }
            }
        writer.start()
        barrier.await()
        val loser =
            assertThrows<KortexException> {
                proxyService.create(owner, ProxyUpsertCommand(proxy, at(5), at(15), null))
            }
        assertEquals(42201, errorCode(loser))
        writer.join()
        // 恰一行（A 的行），B 败方未落行
        assertEquals(1, proxyService.listByPerson(owner).size)
    }

    // ------------------------------------------------------------ W3：负载

    @Test
    fun `负载原子自增累计精确 + in_flight 派生重算 + 负增量钳 0 + 首签落行（单语句原子非并发窗口）`() {
        val personId = newPerson("wl-inc")
        val shortTx = tx

        // 首签单线程落行（并发首签 UQ 兜底由仓 upsert 语义承载——本测先备行再并发）
        counter.applyDeltas(
            listOf(
                PersonDelta("wl-inc", 1, 0, 0, 0),
            ),
        )

        // N 线程 × M 次原子自增（signed +1）——不称「并发精确计数」：生产 adjust 的四计数自增是单语句
        // GREATEST(0, 列 + 增量) UPDATE（WorkloadRepository.NonNegInc），PG 对同一行的并发 UPDATE 由行锁
        // 串行化 → 计数精确性由单语句原子性恒成立；本段多线程只是把同一写重复执行 N×M 次，不构造
        // 读-改-写竞态窗口（真读改写面在 recomputeInFlight 派生列，其时序竞态由每日校准自愈，不由此断言承载）。
        val threads = 6
        val perThread = 10
        val pool =
            Executors
                .newFixedThreadPool(threads)
        val done = CountDownLatch(threads)
        repeat(threads) {
            pool.submit {
                repeat(perThread) {
                    shortTx.executeWithoutResult {
                        workloadRepo.adjust(
                            personId,
                            WorkloadDeltas(1, 0, 0, 0),
                            WorkloadWeight(0.5),
                            "it",
                            OffsetDateTime.now(ZoneOffset.UTC),
                        )
                    }
                }
                done.countDown()
            }
        }
        assertTrue(done.await(30, TimeUnit.SECONDS))
        pool.shutdown()

        val snaps = workloadRead.snapshots(listOf(personId))
        val row = snaps.getValue(personId)
        assertEquals(1 + threads * perThread, row.signedCount)
        // in_flight 派生重算（weight 0.5：candidate 0 → in_flight = signed）
        assertEquals(row.signedCount, row.inFlightCount)
        // 负增量钳 0（乱序吸收面）——构造负增量把 signed 拉到负值再断言钳位
        val bigNeg =
            WorkloadDeltas(-(row.signedCount + 100), 0, 0, 0)
        shortTx.executeWithoutResult {
            workloadRepo.adjust(
                personId,
                bigNeg,
                WorkloadWeight(0.5),
                "it",
                OffsetDateTime.now(ZoneOffset.UTC),
            )
        }
        assertEquals(0, workloadRead.snapshots(listOf(personId)).getValue(personId).signedCount)

        // in_flight = signed + ROUND(candidate × weight)：candidate 3 × 0.5 = 1.5 → ROUND = 2
        shortTx.executeWithoutResult {
            workloadRepo.adjust(
                personId,
                WorkloadDeltas(3, 3, 0, 0),
                WorkloadWeight(0.5),
                "it",
                OffsetDateTime.now(ZoneOffset.UTC),
            )
        }
        val after = workloadRead.snapshots(listOf(personId)).getValue(personId)
        assertEquals(3 + (3 * 0.5).roundToInt(), after.inFlightCount)
    }

    @Test
    fun `WorkloadCounterApi 尽力而为——空增量跳过、未知 username 静默、写入失败 warn 不抛、无快照不出现`() {
        val real = newPerson("wl-real")
        outbox.published.clear()

        // 写入失败臂：故障端口经构造器注入（旧实现改写 internal var 后门，生产对象在测试里可被任意改写）。
        // 非故障分支委托给走默认端口的实例，保留 REQUIRES_NEW 真事务写入路径。
        val boom = newPerson("wl-boom")

        // TransactionTemplate#transactionManager 在 Kotlin 侧是可空平台类型；IT 上下文里必有真事务管理器。
        val txManager = requireNotNull(tx.transactionManager)
        val realCounter =
            WorkloadCounterService(
                workloadRepo,
                personRepo,
                WorkforceProperties("", 0.5),
                txManager,
            )
        val failingCounter =
            WorkloadCounterService(
                workloadRepo,
                personRepo,
                WorkforceProperties("", 0.5),
                txManager,
                adjustPort =
                    WorkloadAdjustPort { personId, delta ->
                        if (personId == boom) error("boom") else realCounter.applyDeltas(listOf(delta))
                    },
            )
        failingCounter.applyDeltas(
            listOf(
                PersonDelta("wl-boom", 1, 0, 0, 0),
                PersonDelta("wl-real", 2, 4, 0, 0),
                PersonDelta("wl-ghost", 1, 0, 0, 0),
                PersonDelta("wl-zero", 0, 0, 0, 0),
            ),
        )

        val snaps = workloadRead.snapshots(listOf(real, boom))
        // boom 失败无快照（warn 自愈面）；ghost/zero 无快照不出现——不落假 0（D31）
        assertEquals(null, snaps[boom])
        val ghostPerson = newPerson("wl-ghost") // 计数后补建（计数时查无此人静默跳过——人存在而无快照行）
        assertEquals(null, snaps[ghostPerson])
        val realRow = snaps.getValue(real)
        assertEquals(2, realRow.signedCount)
        assertEquals(2 + (4 * 0.5).roundToInt(), realRow.inFlightCount)
    }

    // ------------------------------------------------------------ W4：端口供给面

    @Test
    fun `双标识解析——username 优先、纯数字防错人、NotFound、Resigned、快照回填 orgKey`() {
        val company = newOrg("ar-co", "解析公司", OrgType.COMPANY)
        val dept = newOrg("ar-dept", "解析部门", OrgType.DEPT, company)
        val alice = newPerson("ar-alice", "甲")
        attach(alice, dept)
        // 纯数字 username 命中他人 id 同值场景：alice 的 id 做成 bob 的 username（id 优先即错人——U2-6）
        val bob = newPerson(alice.toString(), "乙")
        attach(bob, dept)

        // username 优先
        val byName = api.resolve("ar-alice") as ActorResolution.ResolvedActor
        assertEquals("ar-alice", byName.snapshot.username)
        assertEquals("ar-dept", byName.snapshot.orgId)

        // 纯数字 username：恰有一人 username = alice.id（alice 自身 id 数字串被 bob 占名）→ username 面命中 bob
        val numeric = api.resolve(alice.toString()) as ActorResolution.ResolvedActor
        assertEquals(bob, numeric.snapshot.personId!!.toLong())

        // person_id 回落：非任何 username 的纯数字串 → NotFound
        val ghostId = newPerson("ar-ghost", "丙")
        assertEquals(ActorResolution.NotFound, api.resolve((999_999).toString()))

        // Resigned → 40103 语义面 + 非数字未知 username（miss → toLongOrNull null → NotFound 直落臂）
        personService.changeStatus(
            ghostId,
            PersonStatusChangeCommand(PersonStatus.RESIGNED, personRead(ghostId)!!.versionNo),
        )
        assertEquals(ActorResolution.Resigned, api.resolve("ar-ghost"))
        assertEquals(ActorResolution.NotFound, api.resolve("ghost-non-numeric"))
    }

    @Test
    fun `端口供给面——listByCrewTree 停用树空集、成员三查询 RESIGNED 排除、findActiveProxy 边界、searchByName`() {
        crewTreeService.create(CreateCrewTreeCommand("w4-tree", "W4 树", null))
        val company = newOrg("w4-co", "W4 公司", OrgType.COMPANY)
        val dept = newOrg("w4-dept", "W4 部门", OrgType.DEPT, company)
        val crew = newOrg("w4-crew", "W4 班组", OrgType.CREW, company, "w4-tree")
        // 班组兼职面：主属挂部门（唯一主属规则）+ CONCURRENT 兼职入班组
        val member = newPerson("w4-member")
        personService.replaceOrgRelations(member, listOf(dept to PersonOrgRelType.PRIMARY, crew to PersonOrgRelType.CONCURRENT))
        val leaver = newPerson("w4-leaver")
        personService.replaceOrgRelations(leaver, listOf(dept to PersonOrgRelType.PRIMARY, crew to PersonOrgRelType.CONCURRENT))
        personService.changeStatus(
            leaver,
            PersonStatusChangeCommand(PersonStatus.RESIGNED, personRead(leaver)!!.versionNo),
        )

        // 成员面：CONCURRENT 在列、RESIGNED 排除
        val members = api.listCrewMembers(crew)
        assertEquals(listOf(member), members.map { it.personId })
        assertTrue(api.listOrgMembers(company).none { it.personId == leaver })

        // 停用树 = 整树退出候选（空集）；启用恢复
        crewTreeService.changeStatus("w4-tree", OrgStatus.DISABLED, 0)
        assertTrue(api.listByCrewTree("w4-tree").isEmpty())
        crewTreeService.changeStatus("w4-tree", OrgStatus.ENABLED, 1)
        assertEquals(listOf(crew), api.listByCrewTree("w4-tree").map { it.orgId })

        // resolveCompany 上溯
        assertEquals(company, api.resolveCompany(crew)?.orgId)

        // findActiveProxy 边界（'[)'）：在职代理人区间命中 / end 开边界 / 代理人离任 → null 不二次替换
        val utc = ZoneOffset.UTC
        val at = { day: Int -> OffsetDateTime.of(2027, 1, day, 0, 0, 0, 0, utc) }
        val instantOf = { t: OffsetDateTime -> Instant.fromEpochMilliseconds(t.toInstant().toEpochMilli()) }
        val helper = newPerson("w4-helper")
        personService.replaceOrgRelations(helper, listOf(dept to PersonOrgRelType.PRIMARY))
        proxyService.create(member, ProxyUpsertCommand(helper, at(1), at(10), null))
        assertEquals(helper, api.findActiveProxy(member, instantOf(at(5)))?.personId)
        assertEquals(null, api.findActiveProxy(member, instantOf(at(10)))) // end 开
        personService.changeStatus(
            helper,
            PersonStatusChangeCommand(PersonStatus.RESIGNED, personRead(helper)!!.versionNo),
        )
        assertEquals(null, api.findActiveProxy(member, instantOf(at(5))))

        // searchByName：RESIGNED 排除 + 分页（LIKE 大小写敏感——小写键面）
        val search = api.searchByName("w4-member", 1, 10)
        assertTrue(search.items.none { it.username == "w4-leaver" })
        assertTrue(search.items.any { it.username == "w4-member" })
        assertTrue(search.total >= 1)
    }

    @Test
    fun `批量画像 moment 附负载——onDuty 缺位 null、无快照 null、in_flight 直出`() {
        val personId = newPerson("w4-prof")
        counter.applyDeltas(
            listOf(
                PersonDelta("w4-prof", 5, 2, 0, 0),
            ),
        )
        val moment = Instant.fromEpochMilliseconds(System.currentTimeMillis())
        val profiles = api.batchProfile(listOf(personId), moment)
        val profile = profiles.single()
        assertEquals(null, profile.onDuty)
        val workload = profile.workload!!
        assertEquals(5, workload.signedCount)
        assertEquals(5 + 1, workload.inFlightCount)
        // 无 moment 恒 null
        val plain = api.batchProfile(listOf(personId)).single()
        assertEquals(null, plain.workload)
        assertEquals(null, plain.onDuty)
    }

    @Test
    fun `resolveCompany 断链与越界——缺行 null、断链 null、64 层上界`() {
        // COMPANY 命中臂：dept → company 上溯首个 COMPANY 即返
        val company = newOrg("rc-co", "链公司", OrgType.COMPANY)
        val dept = newOrg("rc-dept", "链部门", OrgType.DEPT, company)
        assertEquals(company, api.resolveCompany(dept)?.orgId)

        // 缺行臂：自体不存在 → null
        assertEquals(null, api.resolveCompany(999_999))

        // 断链臂：parent_id 指向不存在行（raw SQL 构造悬空——无 FK，合法 IT 手法）→ 链中段 null
        dataSource.connection.use { conn ->
            conn
                .createStatement()
                .use { it.execute("UPDATE kx_org_unit SET parent_id = 999999 WHERE id = $dept") }
        }
        assertEquals(null, api.resolveCompany(dept))

        // 64 层上界臂：68 层 DEPT 链最深节点越界 → null（短键控 path 总长 ≤512；键前缀避让 W1 成环测 deep-* 族）
        var parent: Long = newOrg("rz", "深根", OrgType.COMPANY)
        val ids = mutableListOf(parent)
        repeat(68) { i ->
            parent = newOrg("d$i", "深$i", OrgType.DEPT, parent)
            ids.add(parent)
        }
        assertEquals(null, api.resolveCompany(ids.last()))
    }
}
