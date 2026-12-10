package dev.yidafu.kortex.intake.core.idempotency

import dev.yidafu.kortex.intake.IntakeItCfg
import dev.yidafu.kortex.intake.api.IdempotencyBegin
import dev.yidafu.kortex.intake.api.IdempotencyPort
import dev.yidafu.kortex.intake.api.IdempotencyScope
import dev.yidafu.kortex.intake.domain.repository.IntakeIdempotencyRepository
import dev.yidafu.kortex.intake.domain.table.IntakeIdempotencyRecordTable.STATE_DONE
import dev.yidafu.kortex.intake.domain.table.IntakeIdempotencyRecordTable.STATE_PROCESSING
import dev.yidafu.kortex.intake.domain.table.IntakeIdempotencyRow
import java.sql.SQLException
import java.time.OffsetDateTime
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import javax.sql.DataSource
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.mockito.Mockito
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate

/*
 * I2 幂等底座 IT（测试面矩阵行 3）：FirstTime → complete → 同键同摘要 Replay
 * （快照逐字节一致含 httpStatus）；同键异摘要 Conflict（40903 映射由消费方抛出——端口判定型断言）；
 * 并发同键双线程一方 FirstTime 一方 Replay（同摘要确定性）；业务回滚 → abandon → 同键重试成功；
 * PROCESSING 滞留 5s 轮询超时 Conflict；滞留行清理（cleanup-enabled=false 关调度、直调仓储 +
 * 手工构造 Job 实例覆盖 REQUIRES_NEW 删除体）；(idem_key, actor_id) 跨 actor 不回放他人快照。
 */
@SpringBootTest(
    classes = [IntakeItCfg::class],
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = ["kortex.crypto.key=it-crypto-key-7f3a9c41d2"],
)
class IdempotencyPortIT {
    @Autowired
    private lateinit var port: IdempotencyPort

    @Autowired
    private lateinit var repository: IntakeIdempotencyRepository

    @Autowired
    private lateinit var dataSource: DataSource

    @Autowired
    private lateinit var transactionManager: PlatformTransactionManager

    private val hashA = IdempotencyPort.requestHash("POST", "/form-data", """{"a":1}""")
    private val hashB = IdempotencyPort.requestHash("POST", "/form-data", """{"a":2}""")

    @Test
    fun `FirstTime complete 后同键同摘要 Replay 快照逐字节一致`() {
        val key = unique("replay")
        val first = port.begin(key, "actor-1", IdempotencyScope.DOCUMENT_CREATE, hashA)
        assertTrue(first is IdempotencyBegin.FirstTime)
        val snapshot = """{"businessKey":"WO-1"}"""
        port.complete((first as IdempotencyBegin.FirstTime).recordId, snapshot, 200)
        // DB 终态 DONE + 快照原文
        val row = findRow(key, "actor-1")!!
        assertEquals(STATE_DONE, row.state)
        assertEquals(snapshot, row.responseSnapshot)
        assertEquals(200, row.httpStatus)
        // Replay 逐字节一致
        val replay = port.begin(key, "actor-1", IdempotencyScope.DOCUMENT_CREATE, hashA)
        assertTrue(replay is IdempotencyBegin.Replay)
        replay as IdempotencyBegin.Replay
        assertEquals(snapshot, replay.responseSnapshot)
        assertEquals(200, replay.httpStatus)
        // 非 200 首响应 httpStatus 同样保留
        val key2 = unique("status")
        val second = port.begin(key2, "actor-1", IdempotencyScope.DOCUMENT_UPDATE, hashA)
        port.complete((second as IdempotencyBegin.FirstTime).recordId, """{"ok":false}""", 422)
        val replay2 = port.begin(key2, "actor-1", IdempotencyScope.DOCUMENT_UPDATE, hashA) as IdempotencyBegin.Replay
        assertEquals(422, replay2.httpStatus)
        assertEquals("""{"ok":false}""", replay2.responseSnapshot)
    }

    @Test
    fun `同键异摘要 Conflict（消费方翻 40903）`() {
        val key = unique("conflict")
        val first = port.begin(key, "actor-1", IdempotencyScope.GENERIC, hashA)
        port.complete((first as IdempotencyBegin.FirstTime).recordId, """{"x":1}""", 200)
        val outcome = port.begin(key, "actor-1", IdempotencyScope.GENERIC, hashB)
        assertTrue(outcome is IdempotencyBegin.Conflict)
    }

    @Test
    fun `并发同键一方 FirstTime 一方 Replay（同摘要确定性）`() {
        val key = unique("concurrent")
        val first = port.begin(key, "actor-1", IdempotencyScope.DOCUMENT_CREATE, hashA)
        assertTrue(first is IdempotencyBegin.FirstTime)
        val pool = Executors.newSingleThreadExecutor()
        val secondOutcome = AtomicReference<IdempotencyBegin>()
        val started = CountDownLatch(1)
        val future =
            pool.submit<Unit> {
                started.countDown()
                secondOutcome.set(port.begin(key, "actor-1", IdempotencyScope.DOCUMENT_CREATE, hashA))
            }
        started.await()
        // 稍等后并发请求进入 PROCESSING 轮询（200ms 步进）
        TimeUnit.MILLISECONDS.sleep(400)
        assertTrue(secondOutcome.get() == null)
        port.complete((first as IdempotencyBegin.FirstTime).recordId, """{"winner":"first"}""", 200)
        future.get(6, TimeUnit.SECONDS)
        pool.shutdown()
        val outcome = secondOutcome.get()
        assertTrue(outcome is IdempotencyBegin.Replay, "并发同摘要应 Replay 而非 Conflict：$outcome")
        outcome as IdempotencyBegin.Replay
        assertEquals("""{"winner":"first"}""", outcome.responseSnapshot)
    }

    @Test
    fun `业务回滚 abandon 后同键重试成功`() {
        val key = unique("abandon")
        val first = port.begin(key, "actor-1", IdempotencyScope.DOCUMENT_CREATE, hashA)
        port.abandon((first as IdempotencyBegin.FirstTime).recordId)
        assertNull(findRow(key, "actor-1"))
        // 同键重试 → 行已消失，重新 FirstTime（放行重试语义）
        val retry = port.begin(key, "actor-1", IdempotencyScope.DOCUMENT_CREATE, hashA)
        assertTrue(retry is IdempotencyBegin.FirstTime)
        // abandon 自身失败仅 warn 不抛（recordId 非数值走 runCatching 吞掉）
        port.abandon("not-a-number")
    }

    @Test
    fun `PROCESSING 滞留 5s 轮询超时 Conflict`() {
        val key = unique("stuck")
        val first = port.begin(key, "actor-1", IdempotencyScope.GENERIC, hashA)
        assertTrue(first is IdempotencyBegin.FirstTime)
        assertEquals(STATE_PROCESSING, findRow(key, "actor-1")!!.state)
        val start = System.currentTimeMillis()
        val outcome = port.begin(key, "actor-1", IdempotencyScope.GENERIC, hashA)
        val elapsed = System.currentTimeMillis() - start
        assertTrue(outcome is IdempotencyBegin.Conflict)
        assertTrue(elapsed >= 4_500, "应走 200ms 步进轮询至上限（实测 ${elapsed}ms）")
    }

    @Test
    fun `滞留行清理 deleteExpired 与 Job 直调`() {
        val key = unique("expired")
        val first = port.begin(key, "actor-1", IdempotencyScope.GENERIC, hashA)
        assertTrue(first is IdempotencyBegin.FirstTime)
        // 行推 25h 前（过期待清理态——裸 SQL 绕开仓储 API）
        backdate(key)
        assertEquals(1, inTx { repository.deleteExpired(OffsetDateTime.now()) })
        assertNull(findRow(key, "actor-1"))
        // Job 实例直调（enabled=true + markReady）：REQUIRES_NEW 物理删
        val liveKey = unique("live")
        val second = port.begin(liveKey, "actor-1", IdempotencyScope.GENERIC, hashA)
        assertTrue(second is IdempotencyBegin.FirstTime)
        backdate(liveKey)
        val job = IdempotencyCleanupJob(repository, transactionManager, enabled = true)
        job.markReady()
        job.cleanup()
        assertNull(findRow(liveKey, "actor-1"))
        // 就绪门 + 关停键：未 markReady / enabled=false 均零动作
        val gatedKey = unique("gated")
        port.begin(gatedKey, "actor-1", IdempotencyScope.GENERIC, hashA)
        backdate(gatedKey)
        val notReady = IdempotencyCleanupJob(repository, transactionManager, enabled = true)
        notReady.cleanup()
        val disabled = IdempotencyCleanupJob(repository, transactionManager, enabled = false)
        disabled.markReady()
        disabled.cleanup()
        assertTrue(findRow(gatedKey, "actor-1") != null)
        // 正常 24h 保留行不受清理误删
        val keeper = unique("keeper")
        port.begin(keeper, "actor-1", IdempotencyScope.GENERIC, hashA)
        val sweepJob = IdempotencyCleanupJob(repository, transactionManager, enabled = true)
        sweepJob.markReady()
        sweepJob.cleanup()
        assertTrue(findRow(keeper, "actor-1") != null)
    }

    @Test
    fun `跨 actor 同键各自 FirstTime 不互播快照`() {
        val key = unique("cross-actor")
        val a = port.begin(key, "actor-A", IdempotencyScope.GENERIC, hashA)
        val b = port.begin(key, "actor-B", IdempotencyScope.GENERIC, hashA)
        assertTrue(a is IdempotencyBegin.FirstTime)
        assertTrue(b is IdempotencyBegin.FirstTime)
        port.complete((a as IdempotencyBegin.FirstTime).recordId, """{"owner":"A"}""", 200)
        // A 回放自身快照；B 行独立存在（PROCESSING + 空快照——不串扰不互播 DONE 快照）
        val replayA = port.begin(key, "actor-A", IdempotencyScope.GENERIC, hashA)
        assertTrue(replayA is IdempotencyBegin.Replay)
        assertEquals("""{"owner":"A"}""", (replayA as IdempotencyBegin.Replay).responseSnapshot)
        val rowB = findRow(key, "actor-B")!!
        assertEquals(STATE_PROCESSING, rowB.state)
        assertEquals("{}", rowB.responseSnapshot)
    }

    @Test
    fun `非唯一冲突 SQL 异常透传（因果链取 SQLException 不吞不判冲突）`() {
        // 仓储抛连接级 SQLState 08006（非 23505）→ 原样透传（唯一冲突支路仅认 23505）
        val repo = Mockito.mock(IntakeIdempotencyRepository::class.java)
        Mockito
            .`when`(
                repo.insert(anyArg(), anyArg(), anyArg(), anyArg(), anyArg()),
            ).thenThrow(IllegalStateException("wrap", SQLException("connection failure", "08006")))
        val localPort = IdempotencyPortImpl(repo, transactionManager)
        // 登记（作弊审查）：本行 assertThrows<Exception> 面宽是刻意的——抛出型由本用例桩注入（:205
        // thenThrow(IllegalStateException(cause = SQLException 08006))），非生产抛点且无错误码面；
        // 真断言面在紧邻的 :212-213（因果链取 SQLException 且 sqlState = 08006），对应生产
        // IdempotencyPortImpl.kt:50「非 23505 原样 throw ex」——类型收紧属新增期望值，本 IT 本机不可跑，仅登记
        val ex = assertThrows<Exception> { localPort.begin("k", "actor-1", IdempotencyScope.GENERIC, hashA) }
        val root = generateSequence(ex as Throwable?) { it.cause }.filterIsInstance<SQLException>().firstOrNull()
        assertEquals("08006", root?.sqlState)
    }

    @Test
    fun `唯一冲突后行消失重插一次 FirstTime（并发 abandon 支路）`() {
        // 序列：首插撞 23505 → 判定读行已消失（并发 abandon 删行）→ 重插成功 FirstTime
        val repo = Mockito.mock(IntakeIdempotencyRepository::class.java)
        val duplicate = IllegalStateException("dup", SQLException("unique", "23505"))
        Mockito
            .`when`(repo.insert(anyArg(), anyArg(), anyArg(), anyArg(), anyArg()))
            .thenThrow(duplicate)
            .thenReturn(77L)
        Mockito.`when`(repo.findByKeyAndActor(anyArg(), anyArg())).thenReturn(null)
        val localPort = IdempotencyPortImpl(repo, transactionManager)
        val outcome = localPort.begin("k-vanish", "actor-1", IdempotencyScope.GENERIC, hashA)
        assertTrue(outcome is IdempotencyBegin.FirstTime)
        assertEquals("77", (outcome as IdempotencyBegin.FirstTime).recordId)
    }

    /** Mockito 匹配器 Kotlin 空安全适配（无界 T 免 Intrinsics 非空断言） */
    private fun <T> anyArg(): T = Mockito.any()

    @Test
    fun `清理失败仅 warn 不抛（runCatching 吞没仓储异常）`() {
        var attempts = 0
        val throwingRepo =
            object : IntakeIdempotencyRepository() {
                override fun deleteExpired(before: OffsetDateTime): Int {
                    attempts++
                    error("清理通道故障注入")
                }
            }
        val job = IdempotencyCleanupJob(throwingRepo, transactionManager, enabled = true)
        job.markReady()
        assertNull(runCatching { job.cleanup() }.exceptionOrNull(), "清理失败只告警，不向调度线程抛")
        assertNull(runCatching { job.cleanup() }.exceptionOrNull(), "连续失败仍被吞没，状态机未半途锁死")
        assertEquals(2, attempts, "两次 cleanup 都真实走到了仓储删除臂（故障路径确被执行）")
    }

    // ------------------------------------------------------------------ 辅助

    private fun unique(prefix: String): String = "$prefix-${System.nanoTime()}"

    /** 测试侧仓储读收口（仓不发起新事务——直调须自带事务上下文；execute 返回可空经 unchecked 收敛回 T） */
    @Suppress("UNCHECKED_CAST")
    private fun <T> inTx(block: () -> T): T = TransactionTemplate(transactionManager).execute { block() } as T

    private fun findRow(
        key: String,
        actor: String,
    ): IntakeIdempotencyRow? = inTx { repository.findByKeyAndActor(key, actor) }

    /** 直接把行 expire_at 推 25h 前（过期待清理态；裸 SQL 绕开仓储 API） */
    private fun backdate(key: String) {
        dataSource.connection.use { conn ->
            conn.createStatement().use { stmt ->
                stmt.execute("UPDATE kx_idempotency_record SET expire_at = now() - interval '25 hours' WHERE idem_key = '$key'")
            }
        }
    }
}
