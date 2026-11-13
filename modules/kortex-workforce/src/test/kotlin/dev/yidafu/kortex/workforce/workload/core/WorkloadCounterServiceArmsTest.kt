package dev.yidafu.kortex.workforce.workload.core

import dev.yidafu.kortex.workforce.api.PersonDelta
import dev.yidafu.kortex.workforce.org.core.WorkforceProperties
import dev.yidafu.kortex.workforce.org.domain.repository.PersonRepository
import dev.yidafu.kortex.workforce.workload.domain.repository.WorkloadRepository
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.TransactionDefinition
import org.springframework.transaction.TransactionStatus

/*
 * 负载计数尽力而为档臂矩阵纯 JVM 直测（算子缝 personLookup/adjustOp 直供——仓储零依赖；
 * requireInserted 先例同款手法）：空增量跳过 / 反查失败 warn 不抛 / 查无此人静默 /
 * 写入失败 warn 不抛 / 正常路径增直达。REQUIRES_NEW 事务真身由 IT 覆盖。
 */
class WorkloadCounterServiceArmsTest {
    private class StubTxManager : PlatformTransactionManager {
        override fun getTransaction(definition: TransactionDefinition?): TransactionStatus =
            org.springframework.transaction.support
                .SimpleTransactionStatus()

        override fun commit(status: TransactionStatus) = Unit

        override fun rollback(status: TransactionStatus) = Unit
    }

    private fun service(): WorkloadCounterService =
        WorkloadCounterService(WorkloadRepository(), PersonRepository(), WorkforceProperties("", 0.5), StubTxManager())

    private fun delta(
        username: String = "alice",
        signed: Int = 1,
    ) = PersonDelta(username, signed, 0, 0, 0)

    @Test
    fun `空增量全零——跳过（反查零触发）`() {
        val svc = service()
        var lookedUp = false
        svc.personLookup = {
            lookedUp = true
            emptyList()
        }
        svc.applyDeltas(listOf(PersonDelta("alice", 0, 0, 0, 0)))
        assertTrue(!lookedUp)
    }

    @Test
    fun `反查失败——warn 不抛（尽力而为档）`() {
        val svc = service()
        var adjusted = 0
        svc.personLookup = { error("db down") }
        svc.adjustOp = { _, _ -> adjusted++ }
        svc.applyDeltas(listOf(delta()))
        assertEquals(0, adjusted)
    }

    @Test
    fun `查无此人——静默跳过（username 键纪律 D23）`() {
        val svc = service()
        var adjusted = 0
        svc.personLookup = { emptyList() }
        svc.adjustOp = { _, _ -> adjusted++ }
        svc.applyDeltas(listOf(delta("ghost")))
        assertEquals(0, adjusted)
    }

    @Test
    fun `写入失败——warn 不抛（每日校准自愈面）`() {
        val svc = service()
        svc.personLookup = {
            listOf(
                dev.yidafu.kortex.workforce.org.domain.table.PersonRow(
                    id = 7,
                    username = "alice",
                    employeeNo = null,
                    name = "甲",
                    status = dev.yidafu.kortex.workforce.org.domain.table.PersonStatus.ACTIVE,
                    superiorId = null,
                    homeRegionKey = null,
                    serviceRegionKeys = null,
                    mobile = null,
                    email = null,
                    extJson = null,
                    versionNo = 0,
                ),
            )
        }
        svc.adjustOp = { _, _ -> error("write conflict") }
        svc.applyDeltas(listOf(delta()))
    }

    @Test
    fun `正常路径——personId 直达且多人逐人`() {
        val svc = service()
        val adjustedIds = mutableListOf<Long>()
        svc.personLookup = {
            listOf(
                dev.yidafu.kortex.workforce.org.domain.table.PersonRow(
                    id = 7,
                    username = "alice",
                    employeeNo = null,
                    name = "甲",
                    status = dev.yidafu.kortex.workforce.org.domain.table.PersonStatus.ACTIVE,
                    superiorId = null,
                    homeRegionKey = null,
                    serviceRegionKeys = null,
                    mobile = null,
                    email = null,
                    extJson = null,
                    versionNo = 0,
                ),
                dev.yidafu.kortex.workforce.org.domain.table.PersonRow(
                    id = 9,
                    username = "bob",
                    employeeNo = null,
                    name = "乙",
                    status = dev.yidafu.kortex.workforce.org.domain.table.PersonStatus.ACTIVE,
                    superiorId = null,
                    homeRegionKey = null,
                    serviceRegionKeys = null,
                    mobile = null,
                    email = null,
                    extJson = null,
                    versionNo = 0,
                ),
            )
        }
        svc.adjustOp = { personId, _ -> adjustedIds.add(personId) }
        svc.applyDeltas(listOf(delta("alice"), delta("bob", signed = 2), delta("ghost")))
        assertEquals(listOf(7L, 9L), adjustedIds)
    }

    @Test
    fun `PersonDelta isEmpty 语义——单件零增量亦跳过`() {
        val d = PersonDelta("x", 0, 0, 0, 0)
        assertTrue(d.isEmpty)
        assertTrue(!delta().isEmpty)
    }
}
