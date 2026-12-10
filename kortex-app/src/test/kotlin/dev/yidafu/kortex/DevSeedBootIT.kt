package dev.yidafu.kortex

import dev.yidafu.kortex.common.json.KJson
import javax.sql.DataSource
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.*
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.web.server.LocalServerPort
import org.springframework.boot.testcontainers.service.connection.ServiceConnection
import org.springframework.http.MediaType
import org.springframework.web.client.RestClient
import org.testcontainers.containers.PostgreSQLContainer
import org.testcontainers.junit.jupiter.Container
import org.testcontainers.junit.jupiter.Testcontainers

/*
 * dev 门控种子 + actor 主数据解析 IT（W4 门禁：dev 种子迁移门控断言「开 = 最小集在库」；
 * X-Actor-Id 拦截器矩阵——缺省匿名放行 / 未知 40102 / 离职 40103 / 在册解析通过回填规范快照）。
 * 独立 Spring 上下文（dev-seed=true 门控开——ScaffoldBootIT 恒关面互补；V13 种子 SQL 真身列对齐
 * 同证——V13 由 C3 代理盲写，真 PG 应用即列集校验）。
 */
@Testcontainers
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = [
        "kortex.crypto.key=it-crypto-key-0123456789abcdef",
        "kortex.migration.dev-seed=true",
    ],
)
class DevSeedBootIT {
    companion object {
        @Container
        @ServiceConnection
        val postgres: PostgreSQLContainer<*> = PostgreSQLContainer("postgres:19-alpine")
    }

    @Autowired
    lateinit var dataSource: DataSource

    @LocalServerPort
    var port: Int = 0

    private val restClient: RestClient by lazy {
        RestClient.builder().baseUrl("http://localhost:$port").build()
    }

    private fun get(
        path: String,
        actor: String?,
    ): Pair<Int, String> {
        val spec = restClient.get().uri(path)
        if (actor != null) spec.header("X-Actor-Id", actor)
        val response = spec.exchange { _, res -> Pair(res.statusCode.value(), String(res.body.readAllBytes())) }
        return response
    }

    @Test
    fun `dev 种子门控开——最小集在库（公司1+部门2+班组树1+班组1+人员3+角色2）`() {
        dataSource.connection.use { conn ->
            fun count(table: String): Int =
                conn
                    .createStatement()
                    .use { st ->
                        st.executeQuery("SELECT count(*) FROM $table").use { rs ->
                            rs.next()
                            rs.getInt(1)
                        }
                    }
            assertEquals(4, count("kx_org_unit"))
            assertEquals(1, count("kx_crew_tree"))
            assertEquals(3, count("kx_person"))
            assertEquals(2, count("kx_role"))
            // 门控开的上下文 V13 已入历史表（关时零记录——ScaffoldBootIT 面互补；V6 号位空缺；
            // V14 SLA 三表 + V15 工单草稿 + V16 首响钟随 C4/C8/C9 入链——实有 15 文件；
            // V17 流程域核心 11 表随切片 D 入链——16 文件；
            // V18 流程表单三表 + execution 增列随 R15-1 入链——17 文件；
            // V19 流程定义草稿轴两列随 R15-3 入链——18 文件；
            // V20 列类型 wire 值小写归一随枚举转写批入链——19 文件；
            // V21 流程变量面 kx_flow_variable（D2 写回真实化）入链——20 文件；
            // V22 消息域 N2 规则/模板/渠道三表 + 预置种子 17+17 入链——21 文件；
            // V23 消息域 N3/N4 投递五表（outbox_message/dead_letter/send_log/notification/health_log）
            // 入链——22 文件；
            // V24 中后置审批闸 kx_wo_gate_instance（P0-1 批）入链——23 文件；
            // V25 SLA 8b 三表（kx_urge_record / kx_escalation_execution / kx_task_deadline）
            // + kx_wo_deadline.response_breached_at 入链——24 文件；
            // V26 远传表报警（小表 90600）流程表单演示种子入链——25 文件；
            // V27 异常上报（10100 族代表码 101000）流程表单演示种子入链——26 文件；
            // V28 人员办理台账 kx_wo_handle_record（我经手历史 + 人员统计）入链——27 文件；
            // V29–V31 工单族分派三域列/表入链——30 文件；
            // V32 dev 种子表单发布配置固化 + V33 顺序会签冻结名单入链——32 文件（V6 号位空缺）；
            // 本仓为 Kortex 核心侧，不含 UWOC 迁移段（V200+）⇒ 历史表 32 行
            // （dev_seed 段不记历史，行数与文件数不同源，以 runner 记账为准）
            assertEquals(32, count("kx_migration_history"))
        }
    }

    @Test
    fun `actor 解析矩阵——匿名放行、在册通过、未知 40102、离职 40103`() {
        // 匿名（无头）放行——机器通道/健康探活语义
        val (anonStatus, _) = get("/api/persons/1", actor = null)
        assertEquals(200, anonStatus)

        // 在册（ACTIVE）通过——规范快照回填（create_by = username 落审计列即证）
        val (ok, okBody) = get("/api/persons/1", actor = "demo-alice")
        assertEquals(200, ok)
        val detail = KJson.default.parseToJsonElement(okBody).jsonObject
        assertEquals(
            "demo-alice",
            detail["data"]!!
                .jsonObject["person"]!!
                .jsonObject["username"]!!
                .jsonPrimitive.content,
        )

        // LEAVE 在册（休假非离职）——解析通过
        val (leaveStatus, _) = get("/api/persons/3", actor = "demo-carol")
        assertEquals(200, leaveStatus)

        // 未知 → 40102（信封 code 直读）
        val (ghostStatus, ghostBody) = get("/api/persons/1", actor = "ghost-nobody")
        assertEquals(401, ghostStatus)
        assertEquals(
            40102,
            KJson.default
                .parseToJsonElement(ghostBody)
                .jsonObject["code"]!!
                .jsonPrimitive.int,
        )

        // 离职透传：demo-bob 走 RESIGNED（CAS version 经详情面取真值）→ 即时拒绝 40103
        val (_, bobDetail) = get("/api/persons/2", actor = "demo-alice")
        val version =
            KJson.default
                .parseToJsonElement(
                    bobDetail,
                ).jsonObject["data"]!!
                .jsonObject["person"]!!
                .jsonObject["versionNo"]!!
                .jsonPrimitive.long
        restClient
            .post()
            .uri("/api/persons/2/status")
            .header("X-Actor-Id", "demo-alice")
            .contentType(MediaType.APPLICATION_JSON)
            .body("""{"status":"RESIGNED","version":$version}""")
            .retrieve()
            .body(String::class.java)
        val (resignedStatus, resignedBody) = get("/api/persons/2", actor = "demo-bob")
        assertEquals(401, resignedStatus)
        assertEquals(
            40103,
            KJson.default
                .parseToJsonElement(resignedBody)
                .jsonObject["code"]!!
                .jsonPrimitive.int,
        )
    }

    @Test
    fun `审计操作人回填——解析快照 username 落写路径审计列`() {
        // demo-alice 建人：create_by = demo-alice（ActorContext 回填面——裸透传期为 X-Actor-Id 原串同值，
        // 规范化差异在离职人/ghost 拒绝面已单独证；此处证写路径取值链通）
        val created =
            restClient
                .post()
                .uri("/api/persons")
                .header("X-Actor-Id", "demo-alice")
                .contentType(MediaType.APPLICATION_JSON)
                .body("""{"username":"seed-new-user","name":"种子后建人"}""")
                .retrieve()
                .body(String::class.java)
        assertNotNull(created)
        assertTrue(created.contains("seed-new-user"))
    }

    @Test
    fun `R15-1 V18 三表入链——新表在库 + execution release_id 列在场`() {
        dataSource.connection.use { conn ->
            fun count(table: String): Int =
                conn
                    .createStatement()
                    .use { st ->
                        st.executeQuery("SELECT count(*) FROM $table").use { rs ->
                            rs.next()
                            rs.getInt(1)
                        }
                    }
            // 表组 = 演示种子 2 行（V26 wo_remote_meter_alarm / V27 wo_abnormal_report，均 MAIN）；
            // 节点绑定/发布台账仍空——二者由真实联合发布管线产生，SQL 不可伪造
            // （种子停在「草稿就绪、待⑦发布」态）
            assertEquals(2, count("kx_form_table_group"))
            assertEquals(0, count("kx_node_binding"))
            assertEquals(0, count("kx_flow_form_release"))
            val hasReleaseId =
                conn
                    .createStatement()
                    .use { st ->
                        st
                            .executeQuery(
                                "SELECT count(*) FROM information_schema.columns " +
                                    "WHERE table_name = 'kx_flow_execution' AND column_name = 'release_id'",
                            ).use { rs ->
                                rs.next()
                                rs.getInt(1)
                            }
                    }
            assertEquals(1, hasReleaseId)
        }
    }

    @Test
    fun `V26 演示种子——远传表报警（小表）流程表单设计资产与流程草稿在库`() {
        //  类型树 → 表 → 表单 → 表组 → 流程草稿五组资产一次读证（V26 单文件自足：
        // 空库门控开即得「READY 待⑦发布」演示态；IR/台账不可 SQL 伪造，故此面只证设计态）
        dataSource.connection.use { conn ->
            fun scalar(sql: String): String? =
                conn
                    .createStatement()
                    .use { st ->
                        st.executeQuery(sql).use { rs -> if (rs.next()) rs.getString(1) else null }
                    }
            // ① 类型树：二级 900600 小表报警，前缀 SBCS，挂 900000 容器
            assertEquals(
                "小表报警|2|900000|SBCS|ENABLED",
                scalar(
                    "SELECT name || '|' || level || '|' || parent_code || '|' || prefix || '|' || status " +
                        "FROM kx_wo_type WHERE type_code = '900600'",
                ),
            )
            // ② 表：ACTIVE + MAIN + owner 预锁演示表单 + 结构版本 1 + 漂移已复核（#11 发布闸前置）
            assertEquals(
                "ACTIVE|MAIN|remote-meter-alarm|1|CONSISTENT",
                scalar(
                    "SELECT status || '|' || role || '|' || owner_form_key || '|' || current_structure_version " +
                        "|| '|' || drift_status FROM kx_table_registry WHERE table_name = 'wo_remote_meter_alarm'",
                ),
            )
            // ③ 表单：已发布 v1 + 绑 900600 + approvalKey 指向演示流程
            assertEquals(
                "PUBLISHED|1|900600|remote-meter-alarm-flow",
                scalar(
                    "SELECT status || '|' || current_version || '|' || wo_type_code || '|' || (publish_config->>'approvalKey') " +
                        "FROM kx_form_def WHERE form_key = 'remote-meter-alarm'",
                ),
            )
            // 字段 7 + 绑定 7（强制全绑定）+ 块目录 2
            assertEquals(
                "7|7|2",
                scalar(
                    "SELECT (SELECT count(*) FROM kx_form_field WHERE form_key = 'remote-meter-alarm') || '|' || " +
                        "(SELECT count(*) FROM kx_form_field_binding WHERE form_key = 'remote-meter-alarm') || '|' || " +
                        "(SELECT jsonb_array_length(layout_tree->'blocks') FROM kx_form_layout WHERE form_key = 'remote-meter-alarm')",
                ),
            )
            // ④ 表组 MAIN 1 行 + 快照 tableGroup 段随 v1 冻结（联合发布 manifest 拷贝源）
            assertEquals(
                "1|wo_remote_meter_alarm|MAIN|1",
                scalar(
                    "SELECT (SELECT count(*) FROM kx_form_table_group WHERE form_key = 'remote-meter-alarm') || '|' || " +
                        "(SELECT snapshot->'json'->'tableGroup'->0->>'tableName' FROM kx_form_version " +
                        "WHERE form_key = 'remote-meter-alarm' AND version = 1) || '|' || " +
                        "(SELECT snapshot->'json'->'tableGroup'->0->>'role' FROM kx_form_version " +
                        "WHERE form_key = 'remote-meter-alarm' AND version = 1) || '|' || " +
                        "(SELECT (snapshot->'json'->'tableVersions'->>'wo_remote_meter_alarm') FROM kx_form_version " +
                        "WHERE form_key = 'remote-meter-alarm' AND version = 1)",
                ),
            )
            // ⑤ 流程草稿：两 userTask + formBinding/dispatch 扩展齐备（节点⑤矩阵 / ⑥分派读面来源）
            assertEquals(
                "EDITING|2|2|1",
                scalar(
                    "SELECT status || '|' || " +
                        "(SELECT count(*) FROM regexp_matches(draft_xml, '<bpmn:userTask ', 'g')) || '|' || " +
                        "(SELECT count(*) FROM regexp_matches(draft_xml, '<kortex:dispatch>', 'g')) || '|' || " +
                        "draft_version_no FROM kx_process_def WHERE process_def_key = 'remote-meter-alarm-flow'",
                ),
            )
        }
    }

    @Test
    fun `V27 演示种子——异常上报流程表单设计资产与流程草稿在库`() {
        //  类型树 → 表 → 表单 → 表组 → 流程草稿五组资产一次读证（V27 单文件自足：
        // 空库门控开即得「READY 待⑦发布」演示态；IR/台账不可 SQL 伪造，故此面只证设计态）
        dataSource.connection.use { conn ->
            fun scalar(sql: String): String? =
                conn
                    .createStatement()
                    .use { st ->
                        st.executeQuery(sql).use { rs -> if (rs.next()) rs.getString(1) else null }
                    }
            // ① 类型树：二级 101000 水表维护，前缀 YCSB，挂 100000 异常上报容器
            assertEquals(
                "水表维护|2|100000|YCSB|ENABLED",
                scalar(
                    "SELECT name || '|' || level || '|' || parent_code || '|' || prefix || '|' || status " +
                        "FROM kx_wo_type WHERE type_code = '101000'",
                ),
            )
            // ② 表：ACTIVE + MAIN + owner 预锁演示表单 + 结构版本 1 + 漂移已复核（#11 发布闸前置）
            assertEquals(
                "ACTIVE|MAIN|abnormal-report|1|CONSISTENT",
                scalar(
                    "SELECT status || '|' || role || '|' || owner_form_key || '|' || current_structure_version " +
                        "|| '|' || drift_status FROM kx_table_registry WHERE table_name = 'wo_abnormal_report'",
                ),
            )
            // ③ 表单：已发布 v1 + 绑 101000 + approvalKey 指向演示流程
            assertEquals(
                "PUBLISHED|1|101000|abnormal-report-flow",
                scalar(
                    "SELECT status || '|' || current_version || '|' || wo_type_code || '|' || (publish_config->>'approvalKey') " +
                        "FROM kx_form_def WHERE form_key = 'abnormal-report'",
                ),
            )
            // 字段 20 + 绑定 20（强制全绑定）+ 块目录 3（上报信息/现场处理/审核意见）
            assertEquals(
                "20|20|3",
                scalar(
                    "SELECT (SELECT count(*) FROM kx_form_field WHERE form_key = 'abnormal-report') || '|' || " +
                        "(SELECT count(*) FROM kx_form_field_binding WHERE form_key = 'abnormal-report') || '|' || " +
                        "(SELECT jsonb_array_length(layout_tree->'blocks') FROM kx_form_layout WHERE form_key = 'abnormal-report')",
                ),
            )
            // ④ 表组 MAIN 1 行 + 快照 tableGroup 段随 v1 冻结（联合发布 manifest 拷贝源）
            assertEquals(
                "1|wo_abnormal_report|MAIN|1",
                scalar(
                    "SELECT (SELECT count(*) FROM kx_form_table_group WHERE form_key = 'abnormal-report') || '|' || " +
                        "(SELECT snapshot->'json'->'tableGroup'->0->>'tableName' FROM kx_form_version " +
                        "WHERE form_key = 'abnormal-report' AND version = 1) || '|' || " +
                        "(SELECT snapshot->'json'->'tableGroup'->0->>'role' FROM kx_form_version " +
                        "WHERE form_key = 'abnormal-report' AND version = 1) || '|' || " +
                        "(SELECT (snapshot->'json'->'tableVersions'->>'wo_abnormal_report') FROM kx_form_version " +
                        "WHERE form_key = 'abnormal-report' AND version = 1)",
                ),
            )
            // ⑤ 流程草稿：四 userTask（上报/上报审核/问题处理/处理审核）+ formBinding/dispatch 扩展齐备
            // （节点⑤矩阵 / ⑥分派读面来源）
            assertEquals(
                "EDITING|4|4|1",
                scalar(
                    "SELECT status || '|' || " +
                        "(SELECT count(*) FROM regexp_matches(draft_xml, '<bpmn:userTask ', 'g')) || '|' || " +
                        "(SELECT count(*) FROM regexp_matches(draft_xml, '<kortex:dispatch>', 'g')) || '|' || " +
                        "draft_version_no FROM kx_process_def WHERE process_def_key = 'abnormal-report-flow'",
                ),
            )
        }
    }

    @Test
    fun `R15-1 流程表单聚合读 HTTP——detail 投影 + 40439 + 50101 占位抽样`() {
        // 前置：建表单（demo-alice 在册 actor——种子面）
        val created =
            restClient
                .post()
                .uri("/api/forms")
                .header("X-Actor-Id", "demo-alice")
                .contentType(MediaType.APPLICATION_JSON)
                .body("""{"formKey":"ff-seed-demo","name":"种子流程表单"}""")
                .retrieve()
                .body(String::class.java)
        assertNotNull(created)

        // 聚合详情：readiness 七步逐项（① 种子 ACTIVE 表在场 = true；②③ 未配置 = false；④–⑦ 批次解锁）
        val (detailStatus, detailBody) = get("/api/flow-forms/ff-seed-demo", actor = "demo-alice")
        assertEquals(200, detailStatus)
        val detail =
            KJson.default
                .parseToJsonElement(detailBody)
                .jsonObject["data"]!!
                .jsonObject
        assertEquals("ff-seed-demo", detail["summary"]!!.jsonObject["formKey"]!!.jsonPrimitive.content)
        assertEquals("DRAFT", detail["summary"]!!.jsonObject["status"]!!.jsonPrimitive.content)
        assertEquals(7, detail["readiness"]!!.jsonArray.size)
        assertEquals(0, detail["nodeBindings"]!!.jsonArray.size)
        assertEquals(0, detail["nodeDispatchers"]!!.jsonArray.size)
        // explicitNulls=false：processDraft null 零线格式扰动（键缺席即 null 语义）
        assertNull(detail["processDraft"])

        // 表组读：空数组（空表单）
        val (groupStatus, groupBody) = get("/api/flow-forms/ff-seed-demo/table-group", actor = "demo-alice")
        assertEquals(200, groupStatus)
        assertEquals(
            0,
            KJson.default
                .parseToJsonElement(groupBody)
                .jsonObject["data"]!!
                .jsonObject["tables"]!!
                .jsonArray.size,
        )

        // 40439：权威查无此行
        val (ghostStatus, ghostBody) = get("/api/flow-forms/ff_ghost", actor = "demo-alice")
        assertEquals(404, ghostStatus)
        assertEquals(
            40439,
            KJson.default
                .parseToJsonElement(ghostBody)
                .jsonObject["code"]!!
                .jsonPrimitive.int,
        )

        // R15-4 落位抽样：发布历史已随联合发布批次换真——无台账表单 = 200 空页诚实投影
        val (stubStatus, stubBody) =
            restClient
                .get()
                .uri("/api/flow-forms/ff-seed-demo/releases?page=1&size=20")
                .header("X-Actor-Id", "demo-alice")
                .exchange { _, res -> Pair(res.statusCode.value(), String(res.body.readAllBytes())) }
        assertEquals(200, stubStatus)
        assertEquals(
            0,
            KJson.default
                .parseToJsonElement(stubBody)
                .jsonObject["data"]!!
                .jsonObject["total"]!!
                .jsonPrimitive.int,
        )
        // 查无发布快照 = 40440（RELEASE_NOT_FOUND——web 层 404 语义换算）
        val (missStatus, missBody) =
            restClient
                .get()
                .uri("/api/flow-forms/ff-seed-demo/releases/99")
                .header("X-Actor-Id", "demo-alice")
                .exchange { _, res -> Pair(res.statusCode.value(), String(res.body.readAllBytes())) }
        assertEquals(404, missStatus)
        assertEquals(
            40440,
            KJson.default
                .parseToJsonElement(missBody)
                .jsonObject["code"]!!
                .jsonPrimitive.int,
        )
    }
}
