package dev.yidafu.kortex.workforce.org

import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.workforce.org.core.CreateCrewTreeCommand
import dev.yidafu.kortex.workforce.org.core.CreateOrgCommand
import dev.yidafu.kortex.workforce.org.core.CreatePersonCommand
import dev.yidafu.kortex.workforce.org.core.CrewTreeService
import dev.yidafu.kortex.workforce.org.core.OrgService
import dev.yidafu.kortex.workforce.org.core.PersonPageQuery
import dev.yidafu.kortex.workforce.org.core.PersonService
import dev.yidafu.kortex.workforce.org.core.PersonSkillView
import dev.yidafu.kortex.workforce.org.core.PersonStatusChangeCommand
import dev.yidafu.kortex.workforce.org.core.UpdateCrewTreeCommand
import dev.yidafu.kortex.workforce.org.core.UpdateOrgCommand
import dev.yidafu.kortex.workforce.org.core.UpdatePersonCommand
import dev.yidafu.kortex.workforce.org.core.WorkforceDomainEvent
import dev.yidafu.kortex.workforce.org.core.WorkforceEventNotifier
import dev.yidafu.kortex.workforce.org.core.WorkforceEvents
import dev.yidafu.kortex.workforce.org.core.WorkforceProperties
import dev.yidafu.kortex.workforce.org.domain.repository.OrgUnitRepository
import dev.yidafu.kortex.workforce.org.domain.repository.PersonRepository
import dev.yidafu.kortex.workforce.org.domain.table.OrgStatus
import dev.yidafu.kortex.workforce.org.domain.table.OrgType
import dev.yidafu.kortex.workforce.org.domain.table.PersonOrgRelType
import dev.yidafu.kortex.workforce.org.domain.table.PersonStatus
import java.util.Collections
import javax.sql.DataSource
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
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
import org.springframework.transaction.annotation.EnableTransactionManagement
import org.testcontainers.containers.PostgreSQLContainer
import org.testcontainers.junit.jupiter.Testcontainers
import org.testcontainers.utility.DockerImageName

/*
 * W1/W2 全链 IT（真 PG Testcontainers 执行 V10 迁移真身；§5.1 逐步测试要点）：
 * 组织树移动事务（子树 path 全量改写 / 自身与子孙守卫 42210 / 并发 CAS 40902）、停用清单 40910
 * （离职者不入清单、停用子组织不入启用清单）、班组树校验逐码（42211/40410/42212×2/40911）、
 * 树头例外、层级矩阵覆写生效；人员状态机（不可逆守卫 + 事件 payload 断言）、主属规则
 * （零/双主属/主属班组 42201 + uk_person_org_primary 部分唯一索引真 PG 行为断言 + 并发恰一主属）、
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
        WorkforceProperties::class,
        WorkforceEventNotifier::class,
        OrgUnitRepository::class,
        dev.yidafu.kortex.workforce.org.domain.repository.CrewTreeRepository::class,
        PersonRepository::class,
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

        @Bean
        fun schemaBoot(ds: DataSource) = SchemaBoot(ds).apply { createAll() }
    }

    /** 事件记录器（afterCommit 事件断言——测试事件记录器，§5.1 W2） */
    class EventRecorder {
        val events: MutableList<WorkforceDomainEvent> = Collections.synchronizedList(mutableListOf())

        @org.springframework.context.event.EventListener
        fun onEvent(event: WorkforceDomainEvent) {
            events.add(event)
        }
    }

    /** 建表 = V10 迁移真身（五表 + uk_person_org_primary 部分唯一索引 raw 段） */
    class SchemaBoot(
        private val ds: DataSource,
    ) {
        fun createAll() {
            val sql =
                SchemaBoot::class.java.classLoader
                    .getResource("V10__workforce_core.sql")!!
                    .readText()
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
    private lateinit var tx: org.springframework.transaction.support.TransactionTemplate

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

        // 缺 tree_key 的 CREW 树头请求仍 42210（层级矩阵不放行，§2.4.8② 树头拒码三方印证）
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
    fun `主属规则——零主属、双主属、主属班组 42201、组织不存在 42201、并发恰一主属`() {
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

        // 并发双主属事务恰一成功（uk_person_org_primary 部分唯一索引真 PG 行为断言——W2 必检位）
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

        // 部分唯一索引直插双主属 → 违反（索引真身在库断言；异常经事务模板包裹——沿因果链取根因。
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
            dev.yidafu.kortex.workforce.org.domain.table
                .ServiceRegionKeys(listOf("a", "a"))
        }
        assertThrows<IllegalArgumentException> {
            dev.yidafu.kortex.workforce.org.domain.table
                .ServiceRegionKeys(listOf(" "))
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

    @Test
    fun `事件通知器——无事务面直接发布（else 分支）与词表常量`() {
        val before = recorder.events.size
        notifier.orgChanged("CREW_TREE_TEST", orgKey = "k")
        assertEquals(before + 1, recorder.events.size)
        assertEquals("workforce.org.changed", recorder.events.last().eventType)
        assertEquals("CREW_TREE_TEST", recorder.events.last().payload["action"])

        notifier.personEdited(1L, "u")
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

    @Test
    fun `操作人上下文装配——三服务 currentActor 双臂`() {
        try {
            dev.yidafu.kortex.common.actor.ActorContext.set(
                dev.yidafu.kortex.common.actor
                    .ActorSnapshot(username = "it-actor"),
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
            dev.yidafu.kortex.common.actor.ActorContext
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
}
