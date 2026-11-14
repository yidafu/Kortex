package dev.yidafu.kortex.flow.it

import dev.yidafu.kortex.flow.domain.repository.FlowFormReleaseRepository
import dev.yidafu.kortex.flow.domain.table.FlowExecutionTable
import dev.yidafu.kortex.flow.domain.table.FlowFormReleaseTable
import dev.yidafu.kortex.flow.domain.table.NodeBindingTable
import java.time.OffsetDateTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.transaction

/*
 * R15-1 V18 表 IT（真 PG——kx_flow_form_release 台账 latest 语义 / kx_node_binding 行 /
 * kx_flow_execution.release_id 增列读写；写面正式落位随 R15-3/4 批，本批仅仓储读投影 +
 * 列集真库应用证明）。IT 容器共享 FlowPgInfra（V17+V18 迁移真身应用）。
 */

class FlowFormReleaseIT {
    private val repo = FlowFormReleaseRepository()

    private fun insertRelease(
        formKey: String,
        releaseVersion: Int,
    ) {
        FlowFormReleaseTable.insert {
            it[FlowFormReleaseTable.releaseId] = "rel-$formKey-$releaseVersion"
            it[FlowFormReleaseTable.formKey] = formKey
            it[FlowFormReleaseTable.processDefKey] = "proc-$formKey"
            it[FlowFormReleaseTable.releaseVersion] = releaseVersion
            it[formVersion] = 1
            it[processVersion] = 1
            it[tableVersions] = buildJsonObject { put("wo_main", 1) }
            it[tableGroup] = buildJsonObject { put("tables", 0) }
            it[blocks] = buildJsonObject { }
            it[nodeBindings] = buildJsonObject { }
            it[dispatchRefs] = buildJsonObject { }
            it[irHash] = "hash-$releaseVersion"
            it[manifestHash] = "manifest-$releaseVersion"
            it[publishedBy] = "it-actor"
            it[publishedAt] = OffsetDateTime.parse("2026-11-14T00:00:00Z")
        }
    }

    @Test
    fun `release 台账 latest = max(release_version)——乱序插入取最大、空表单 null、幂等重入`() {
        FlowPgInfra.db()
        transaction {
            FlowFormReleaseTable.deleteWhere { formKey eq "ff_it_rel" }
            insertRelease("ff_it_rel", 1)
            insertRelease("ff_it_rel", 3)
            insertRelease("ff_it_rel", 2)
        }
        transaction { assertEquals(3, repo.latestReleaseVersion("ff_it_rel")) }
        transaction { assertNull(repo.latestReleaseVersion("ff_it_missing")) }
        // 重入（同键清后重插——INSERT-only 台账写面 R15-4 的幂等回放前置面）
        transaction {
            FlowFormReleaseTable.deleteWhere { formKey eq "ff_it_rel" }
            insertRelease("ff_it_rel", 1)
        }
        transaction { assertEquals(1, repo.latestReleaseVersion("ff_it_rel")) }
        transaction {
            FlowFormReleaseTable.deleteWhere { formKey eq "ff_it_rel" }
        }
    }

    @Test
    fun `node_binding 行读写 + execution release_id 增列在场`() {
        FlowPgInfra.db()
        transaction {
            NodeBindingTable.deleteWhere { nodeKey eq "task_it_r15" }
            NodeBindingTable.insert {
                it[processDefKey] = "proc-it-r15"
                it[processVersion] = 1
                it[nodeKey] = "task_it_r15"
                it[formKey] = "ff_it_rel"
                it[formVersion] = 1
                it[blocks] = buildJsonObject { put("blockKey", "basic") }
                it[createdAt] = OffsetDateTime.parse("2026-11-14T00:00:00Z")
            }
            val row =
                NodeBindingTable
                    .selectAll()
                    .where { NodeBindingTable.nodeKey eq "task_it_r15" }
                    .single()
            assertEquals("ff_it_rel", row[NodeBindingTable.formKey])
            NodeBindingTable.deleteWhere { nodeKey eq "task_it_r15" }

            // execution 增列：V18 ALTER 后读写回证（实例头行 id = kx_flow_row_seq 序号源）
            val execId = SeqRowIds.next()
            FlowExecutionTable.insert {
                it[id] = execId
                it[instanceId] = "inst-it-r15"
                it[FlowExecutionTable.businessKey] = "bk-it-r15"
                it[scope] = "PROCESS"
                it[state] = "RUNNING"
                it[isActive] = true
                it[startedAt] = OffsetDateTime.parse("2026-11-14T00:00:00Z")
                it[FlowExecutionTable.releaseId] = "rel-ff_it_rel-1"
            }
            val execRow =
                FlowExecutionTable
                    .selectAll()
                    .where { FlowExecutionTable.instanceId eq "inst-it-r15" }
                    .single()
            assertEquals("rel-ff_it_rel-1", execRow[FlowExecutionTable.releaseId])
            FlowExecutionTable.deleteWhere { instanceId eq "inst-it-r15" }
        }
    }
}
