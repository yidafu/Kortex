package dev.yidafu.kortex.design.modeling.form.core.flowform

import dev.yidafu.kortex.common.api.KortexException
import dev.yidafu.kortex.design.modeling.form.domain.table.FormTableGroupRow
import dev.yidafu.kortex.design.modeling.form.domain.table.TableGroupRole
import java.time.OffsetDateTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/*
 * 一表一次发布期锁定器单测（R15-2 D——裁定②四类全独占 CAS 逐臂）：
 * 空 表组跳过 / 锁定成功 / 幂等重锁同 form / 读侧他族占用 42249 / CAS 0 行并发抢先 42249 / 悬空 40423。
 */

private val NOW: OffsetDateTime = OffsetDateTime.parse("2026-11-14T00:00:00Z")

private class FakeStore(
    private val tables: List<String>,
) : TableGroupDraftStore {
    override fun listByFormKey(formKey: String): List<FormTableGroupRow> =
        tables.mapIndexed { i, name ->
            FormTableGroupRow(
                id = i.toLong() + 1,
                formKey = formKey,
                tableName = name,
                role = if (i == 0) TableGroupRole.MAIN else TableGroupRole.SUB,
                parentTableName = null,
                joinColumn = null,
                displayName = name,
                sortNo = i,
                versionNo = 1,
                createBy = "t",
                createTime = NOW,
                updateBy = "t",
                updateTime = NOW,
            )
        }

    override fun bumpVersion(
        formKey: String,
        expected: Long,
    ): Boolean = true

    override fun deleteByFormKey(formKey: String) = Unit

    override fun insert(
        formKey: String,
        tableName: String,
        role: TableGroupRole,
        parentTableName: String?,
        joinColumn: String?,
        displayName: String?,
        sortNo: Int,
        versionNo: Long,
        actor: String,
        now: OffsetDateTime,
    ) = Unit
}

/** 注册中心 owner 锁端口 fake（owners 内存态 + claim 可编程竞态） */
private class FakeRegistryPort(
    initial: Map<String, String?> = emptyMap(),
    var claimSucceeds: Boolean = true,
) : TableGroupOwnerRegistryPort {
    val owners = initial.toMutableMap()
    val claimed = mutableListOf<String>()

    override fun ownersOf(tableNames: Collection<String>): Map<String, String?> =
        tableNames.associateWith { owners[it] }.filterKeys { it in owners.keys }

    override fun claimIfAbsent(
        tableName: String,
        formKey: String,
        actor: String,
        now: OffsetDateTime,
    ): Boolean {
        if (!claimSucceeds) return false
        if (owners.containsKey(tableName) && owners[tableName] != null) return false
        owners[tableName] = formKey
        claimed += tableName
        return true
    }
}

class TableGroupOwnerLockerTest {
    private fun locker(
        tables: List<String>,
        port: FakeRegistryPort,
    ): TableGroupOwnerLocker = TableGroupOwnerLocker(FakeStore(tables), port)

    @Test
    fun `锁定成功——owner 空表全部 CAS 写入本 form`() {
        val port = FakeRegistryPort(mapOf("wo_a" to null, "wo_b" to null))
        locker(listOf("wo_a", "wo_b"), port).lockOwners("ff_x", "actor", NOW)
        assertEquals(listOf("wo_a", "wo_b"), port.claimed)
        assertEquals("ff_x", port.owners["wo_a"])
        assertEquals("ff_x", port.owners["wo_b"])
    }

    @Test
    fun `空表组跳过——独立表单（无草稿行）零锁定零投影`() {
        val port = FakeRegistryPort()
        locker(emptyList(), port).lockOwners("ff_x", "actor", NOW)
        assertTrue(port.claimed.isEmpty())
    }

    @Test
    fun `幂等重锁——同 form 已持锁跳过不重复 claim`() {
        val port = FakeRegistryPort(mapOf("wo_a" to "ff_x"))
        locker(listOf("wo_a"), port).lockOwners("ff_x", "actor", NOW)
        assertTrue(port.claimed.isEmpty()) // 已持锁 = 直接跳过
    }

    @Test
    fun `读侧他族占用——42249（裁定②四类全独占）`() {
        val port = FakeRegistryPort(mapOf("wo_a" to null, "wo_b" to "ff_other"))
        val ex = assertFailsWith<KortexException> { locker(listOf("wo_a", "wo_b"), port).lockOwners("ff_x", "actor", NOW) }
        assertEquals(42249, ex.errorCode.code)
        assertTrue(ex.message!!.contains("四类全独占"))
        assertTrue(ex.message!!.contains("wo_b"))
        // 竞得失败聚合：wo_a 已 claim 但整体抛错回滚（事务面由调用方承载）
        assertEquals(listOf("wo_a"), port.claimed)
    }

    @Test
    fun `CAS 0 行并发抢先——42249（读后写窗口他族抢先臂）`() {
        val port = FakeRegistryPort(mapOf("wo_a" to null), claimSucceeds = false)
        val ex = assertFailsWith<KortexException> { locker(listOf("wo_a"), port).lockOwners("ff_x", "actor", NOW) }
        assertEquals(42249, ex.errorCode.code)
    }

    @Test
    fun `悬空引用——注册中心查无 40423`() {
        val port = FakeRegistryPort(mapOf("wo_present" to null))
        val ex = assertFailsWith<KortexException> { locker(listOf("wo_ghost"), port).lockOwners("ff_x", "actor", NOW) }
        assertEquals(40423, ex.errorCode.code)
    }
}
