package dev.yidafu.kortex.flow.domain.table

import dev.yidafu.kortex.common.db.AuditColumns
import dev.yidafu.kortex.common.json.JsonElementCarrier
import dev.yidafu.kortex.common.json.KJson
import dev.yidafu.kortex.flow.api.NodeRuleRef
import dev.yidafu.kortex.flow.core.definition.ir.ProcessIr
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.core.dao.id.LongIdTable
import org.jetbrains.exposed.v1.javatime.timestampWithTimeZone
import org.jetbrains.exposed.v1.json.jsonb

/*
 * 流程域自有表全集（切片 D / F1+F2——流程引擎核心设计 §2.6 列集的一期 11 表落位；
 * R15-1 批增 2 表——kx_node_binding / kx_flow_form_release〔流程表单设计核心设计 §13.1，
 * V18__flow_form_release.sql 同批〕；R15-3 批 kx_process_def 增草稿两列——draft_xml/draft_version_no，
 * V19__process_draft.sql）。
 * 与 V17/V18/V19 迁移 SQL 逐列人工对照一致（Exposed Migrations diff 工具挂账基建批，
 * 手写 SQL 人工审核即权威——规则 7 Table 对象 = schema 唯一权威源，迁移 SQL 为其投影）。
 *
 * 定式差异（SQL 头注同源注记）：
 * - def / version 持审计四件套 + version_no CAS；执行态四表 = 引擎内核态表（rev 乐观锁即 CAS 载体，
 *   不持审计列——内核 store 写面无 actor 上下文）；快照 / 历史三表 / 转移日志 = INSERT-only 豁免；
 * - R15 两表同为 INSERT-only 发布态（§9.1 不可变——改 = 新 release），无 CAS 无审计列；
 * - 执行态四表行 id = 内核 RowIdSequence 分配（DB 序号源 kx_flow_row_seq）；其余表 BIGSERIAL。
 */

private val stringListCodec =
    Pair(
        { value: List<String> -> KJson.default.encodeToString(ListSerializer(String.serializer()), value) },
        { raw: String -> KJson.default.decodeFromString(ListSerializer(String.serializer()), raw) },
    )

/** kx_process_def 定义资产（键不可复用 uk_process_def_key——含已删除行） */
object ProcessDefTable : LongIdTable("kx_process_def"), AuditColumns {
    val processDefKey = varchar("process_def_key", 128)
    val name = varchar("name", 128)
    val description = varchar("description", 512).nullable()
    val categoryKey = varchar("category_key", 64).nullable()
    val assetSource = varchar("source", 16).default("CUSTOM")
    val status = varchar("status", 16).default("EDITING")
    val deleted = bool("deleted").default(false)
    val versionNo = long("version_no").default(0)

    /** 草稿 BPMN XML 全文（R15-3 V19——NULL = 无草稿，读通道回落最新已发布版本 bpmn_xml） */
    val draftXml = text("draft_xml").nullable()

    /** 草稿乐观锁 CAS 计数器（R15-3 V19——首存携 0 失配 40980；与定义态 version_no 正交不互扰） */
    val draftVersionNo = long("draft_version_no").default(0)
    override val createBy = varchar("create_by", 64)
    override val createTime = timestampWithTimeZone("create_time")
    override val updateBy = varchar("update_by", 64)
    override val updateTime = timestampWithTimeZone("update_time")

    init {
        uniqueIndex(customIndexName = "uk_process_def_key", processDefKey)
        index(customIndexName = "idx_process_def_category", isUnique = false, categoryKey)
        index(customIndexName = "idx_process_def_status", isUnique = false, status)
    }
}

/** kx_process_version 版本资产（发布后不可变；BPMN XML 原文 + IR + 扩展 + layout） */
object ProcessVersionTable : LongIdTable("kx_process_version"), AuditColumns {
    val processDefKey = varchar("process_def_key", 128)
    val version = integer("version")
    val bpmnXml = text("bpmn_xml")
    val extJson = jsonb("ext_json", JsonElementCarrier::serialize, JsonElementCarrier::deserialize).nullable()
    val flowConfigJson = jsonb("flow_config_json", JsonElementCarrier::serialize, JsonElementCarrier::deserialize).nullable()
    val layoutJson = jsonb("layout_json", JsonElementCarrier::serialize, JsonElementCarrier::deserialize).nullable()
    val irJson = jsonb("ir_json", JsonElementCarrier::serialize, JsonElementCarrier::deserialize)
    val irSchemaVersion = integer("ir_schema_version").default(ProcessIr.CURRENT_VERSION)
    val irHash = varchar("ir_hash", 64)
    val compilerVersion = varchar("compiler_version", 32)
    val publishedAt = timestampWithTimeZone("published_at").nullable()
    val versionNo = long("version_no").default(0)
    override val createBy = varchar("create_by", 64)
    override val createTime = timestampWithTimeZone("create_time")
    override val updateBy = varchar("update_by", 64)
    override val updateTime = timestampWithTimeZone("update_time")

    init {
        uniqueIndex(customIndexName = "uk_process_version", processDefKey, version)
    }
}

/** kx_process_publish_snapshot 发布快照（INSERT-only 不可变；三元锁定 + ir_hash 完整性锚） */
object ProcessPublishSnapshotTable : Table("kx_process_publish_snapshot") {
    val id = long("id").autoIncrement()
    val processDefKey = varchar("process_def_key", 128)
    val processVersion = integer("process_version")
    val snapshotJson = jsonb("snapshot_json", JsonElementCarrier::serialize, JsonElementCarrier::deserialize).nullable()
    val referencesJson = jsonb("references_json", JsonElementCarrier::serialize, JsonElementCarrier::deserialize).nullable()
    val nodeConfigsJson = jsonb("node_configs_json", JsonElementCarrier::serialize, JsonElementCarrier::deserialize).nullable()
    val irHash = varchar("ir_hash", 64).nullable()
    val createdAt = timestampWithTimeZone("created_at")

    override val primaryKey = PrimaryKey(id)

    init {
        uniqueIndex(customIndexName = "uk_process_publish_snapshot", processDefKey, processVersion)
    }
}

/** kx_flow_execution 执行树 / token 载体（根执行行 = 实例头：business_key UQ + 实例头三列） */
object FlowExecutionTable : Table("kx_flow_execution") {
    val id = long("id")
    val instanceId = varchar("instance_id", 64)
    val parentExecutionId = long("parent_execution_id").nullable()
    val businessKey = varchar("business_key", 64).nullable()
    val activityId = varchar("activity_id", 128).nullable()
    val scope = varchar("scope", 16)
    val state = varchar("state", 16)
    val isActive = bool("is_active")
    val startedAt = timestampWithTimeZone("started_at")
    val endedAt = timestampWithTimeZone("ended_at").nullable()
    val rev = long("rev").default(0)
    val startedBy = varchar("started_by", 64).nullable()
    val defKey = varchar("def_key", 128).nullable()
    val processVersion = integer("process_version").nullable()

    /** 在途钉版（R15 §9.2——发起时写联合发布快照 ID；存量实例 null 兼容，回落既有语义） */
    val releaseId = varchar("release_id", 64).nullable()
    val irJson = jsonb("ir_json", JsonElementCarrier::serialize, JsonElementCarrier::deserialize).nullable()

    override val primaryKey = PrimaryKey(id)

    init {
        uniqueIndex(customIndexName = "uk_flow_business_key", businessKey)
        index(customIndexName = "idx_flow_execution_instance", isUnique = false, instanceId)
        index(customIndexName = "idx_flow_execution_parent", isUnique = false, parentExecutionId)
        index(customIndexName = "idx_flow_execution_state", isUnique = false, state)
    }
}

/** kx_flow_activity_inst 活动实例（join 与 MI 的串行化点；rev CAS） */
object FlowActivityInstTable : Table("kx_flow_activity_inst") {
    val id = long("id")
    val instanceId = varchar("instance_id", 64)
    val executionId = long("execution_id")
    val activityId = varchar("activity_id", 128)
    val parentInstId = long("parent_inst_id").nullable()
    val miRole = varchar("mi_role", 8).nullable()
    val miIndex = integer("mi_index").nullable()
    val state = varchar("state", 32)
    val forkBase = integer("fork_base").nullable()
    val arrivedCount = integer("arrived_count").default(0)
    val miTotal = integer("mi_total").default(0)
    val miActive = integer("mi_active").default(0)
    val miCompleted = integer("mi_completed").default(0)
    val miReject = integer("mi_reject").default(0)
    val miRemainingAssignees = jsonb("mi_remaining_assignees", stringListCodec.first, stringListCodec.second).nullable()
    val enteredAt = timestampWithTimeZone("entered_at")
    val completedAt = timestampWithTimeZone("completed_at").nullable()
    val rev = long("rev").default(0)

    override val primaryKey = PrimaryKey(id)

    init {
        index(customIndexName = "idx_flow_act_inst_instance", isUnique = false, instanceId)
        index(customIndexName = "idx_flow_act_inst_execution", isUnique = false, executionId)
        index(customIndexName = "idx_flow_act_inst_state", isUnique = false, state)
        index(customIndexName = "idx_flow_act_inst_parent", isUnique = false, parentInstId)
    }
}

/** kx_flow_task 任务（R12-c seed_json 列；完成幂等部分唯一索引 V17 人工补段） */
object FlowTaskTable : Table("kx_flow_task") {
    val id = long("id")
    val instanceId = varchar("instance_id", 64)
    val activityInstId = long("activity_inst_id")
    val businessKey = varchar("business_key", 64)
    val nodeKey = varchar("node_key", 128)
    val nodeName = varchar("node_name", 128).nullable()
    val assignee = varchar("assignee", 64).nullable()
    val candidateUsers = jsonb("candidate_users", stringListCodec.first, stringListCodec.second)
    val candidateGroups = jsonb("candidate_groups", stringListCodec.first, stringListCodec.second)
    val state = varchar("state", 32)
    val vote = varchar("vote", 8).nullable()
    val comment = varchar("comment", 2000).nullable()
    val miInstId = long("mi_inst_id").nullable()
    val claimAt = timestampWithTimeZone("claim_at").nullable()
    val completeAt = timestampWithTimeZone("complete_at").nullable()
    val idempotencyKey = varchar("idempotency_key", 64).nullable()
    val seedJson = jsonb("seed_json", JsonElementCarrier::serialize, JsonElementCarrier::deserialize).nullable()
    val rev = long("rev").default(0)

    // DB 侧 default now() 盖戳（V17）——内核行对象零时间源纪律，INSERT 不带列即由库缺省填充
    val createdAt = timestampWithTimeZone("created_at").nullable()

    override val primaryKey = PrimaryKey(id)

    init {
        index(customIndexName = "idx_flow_task_instance", isUnique = false, instanceId)
        index(customIndexName = "idx_flow_task_activity_inst", isUnique = false, activityInstId)
        index(customIndexName = "idx_flow_task_business_key", isUnique = false, businessKey)
        index(customIndexName = "idx_flow_task_assignee_state", isUnique = false, assignee, state)
        index(customIndexName = "idx_flow_task_mi_inst", isUnique = false, miInstId)
        index(customIndexName = "idx_flow_task_node", isUnique = false, nodeKey)
    }
}

/** kx_flow_job 作业（FL4；锁面由调度器直写——lock_expires_at 不入内核行对象） */
object FlowJobTable : Table("kx_flow_job") {
    val id = long("id")
    val jobType = varchar("job_type", 16)
    val instanceId = varchar("instance_id", 64)
    val businessKey = varchar("business_key", 64)
    val activityInstId = long("activity_inst_id").nullable()
    val nodeKey = varchar("node_key", 128)
    val attachedToKey = varchar("attached_to_key", 128)
    val taskId = long("task_id").nullable()
    val dueAt = timestampWithTimeZone("due_at")
    val cancelActivity = bool("cancel_activity")
    val payload = jsonb("payload", JsonElementCarrier::serialize, JsonElementCarrier::deserialize).nullable()
    val state = varchar("state", 16)
    val lockOwner = varchar("lock_owner", 64).nullable()
    val lockExpiresAt = timestampWithTimeZone("lock_expires_at").nullable()
    val retryCount = integer("retry_count").default(0)
    val createdAt = timestampWithTimeZone("created_at").nullable()
    val doneAt = timestampWithTimeZone("done_at").nullable()
    val rev = long("rev").default(0)

    override val primaryKey = PrimaryKey(id)

    init {
        index(customIndexName = "idx_flow_job_instance", isUnique = false, instanceId)
        index(customIndexName = "idx_flow_job_business_key", isUnique = false, businessKey)
    }
}

/** kx_flow_hi_activity 活动历史（瞬态节点 entered = completed 同刻，§2.5.6；INSERT-only） */
object FlowHiActivityTable : Table("kx_flow_hi_activity") {
    val id = long("id").autoIncrement()
    val instanceId = varchar("instance_id", 64)
    val businessKey = varchar("business_key", 64)
    val activityId = varchar("activity_id", 128)
    val executionId = long("execution_id")
    val finalState = varchar("final_state", 32).nullable()
    val miIndex = integer("mi_index").nullable()
    val enteredAt = timestampWithTimeZone("entered_at")
    val completedAt = timestampWithTimeZone("completed_at")

    override val primaryKey = PrimaryKey(id)

    init {
        index(customIndexName = "idx_flow_hi_act_instance", isUnique = false, instanceId)
        index(customIndexName = "idx_flow_hi_act_business", isUnique = false, businessKey)
    }
}

/** kx_flow_hi_task 任务历史（vote / comment / finish_type；INSERT-only） */
object FlowHiTaskTable : Table("kx_flow_hi_task") {
    val id = long("id").autoIncrement()
    val instanceId = varchar("instance_id", 64)
    val businessKey = varchar("business_key", 64)
    val taskId = long("task_id")
    val nodeKey = varchar("node_key", 128)
    val assignee = varchar("assignee", 64).nullable()
    val candidateUsers = jsonb("candidate_users", stringListCodec.first, stringListCodec.second).nullable()
    val vote = varchar("vote", 8).nullable()
    val comment = varchar("comment", 2000).nullable()
    val claimAt = timestampWithTimeZone("claim_at").nullable()
    val completeAt = timestampWithTimeZone("complete_at")
    val finishType = varchar("finish_type", 32).default("COMPLETE")

    override val primaryKey = PrimaryKey(id)

    init {
        index(customIndexName = "idx_flow_hi_task_instance", isUnique = false, instanceId)
        index(customIndexName = "idx_flow_hi_task_business", isUnique = false, businessKey)
        index(customIndexName = "idx_flow_hi_task_assignee", isUnique = false, assignee)
    }
}

/** kx_flow_hi_job 作业历史（重试轨迹 outcomes；INSERT-only） */
object FlowHiJobTable : Table("kx_flow_hi_job") {
    val id = long("id").autoIncrement()
    val instanceId = varchar("instance_id", 64)
    val businessKey = varchar("business_key", 64)
    val jobId = long("job_id")
    val nodeKey = varchar("node_key", 128)
    val outcome = varchar("outcome", 32)
    val attempts = integer("attempts").default(1)
    val outcomes = jsonb("outcomes", JsonElementCarrier::serialize, JsonElementCarrier::deserialize).nullable()
    val executedAt = timestampWithTimeZone("executed_at")
    val finalState = varchar("final_state", 16).default("DONE")

    override val primaryKey = PrimaryKey(id)

    init {
        index(customIndexName = "idx_flow_hi_job_instance", isUnique = false, instanceId)
    }
}

/** kx_flow_transition_log 业务审计权威（append-only；trigger 全集 §2.6） */
object FlowTransitionLogTable : Table("kx_flow_transition_log") {
    val id = long("id").autoIncrement()
    val instanceId = varchar("instance_id", 64)
    val businessKey = varchar("business_key", 64)
    val trigger = varchar("trigger", 32)
    val fromRef = varchar("from_ref", 256).nullable()
    val toRef = varchar("to_ref", 256).nullable()
    val detail = jsonb("detail", JsonElementCarrier::serialize, JsonElementCarrier::deserialize).nullable()
    val traceId = varchar("trace_id", 64).nullable()
    val at = timestampWithTimeZone("at")

    override val primaryKey = PrimaryKey(id)

    init {
        index(customIndexName = "idx_flow_log_instance", isUnique = false, instanceId)
        index(customIndexName = "idx_flow_log_business", isUnique = false, businessKey)
    }
}

/** kx_node_binding 节点×块绑定（R15 §6.3 发布态——kortex:formBinding 草稿 XML 的落库投影；发布后不可变） */
object NodeBindingTable : Table("kx_node_binding") {
    val id = long("id").autoIncrement()
    val processDefKey = varchar("process_def_key", 64)
    val processVersion = integer("process_version")
    val nodeKey = varchar("node_key", 64)
    val formKey = varchar("form_key", 64)
    val formVersion = integer("form_version")

    /** 块集合 × 模式（`[{blockKey, mode}]`——R15-f 块集合单粒度；JSONB 自由载体随 moddle 词表演进） */
    val blocks = jsonb("blocks", JsonElementCarrier::serialize, JsonElementCarrier::deserialize)
    val createdAt = timestampWithTimeZone("created_at")

    override val primaryKey = PrimaryKey(id)

    init {
        uniqueIndex(customIndexName = "uk_node_binding", processDefKey, processVersion, nodeKey)
    }
}

/**
 * kx_flow_form_release 联合发布快照台账（R15 §8.3 INSERT-only 不可变；release_version =
 * 发布序号非版本轴，latest = max(release_version)，无 SUPERSEDED 状态更新）。
 * 快照内容 = 指针（form_version/process_version 追溯）+ manifest（含可空工单分派规则引用——运行时不受
 * 资产后续演进影响）；与 kx_process_publish_snapshot 同事务双写不冲突（§8.3 各自独立语义）。
 */
object FlowFormReleaseTable : Table("kx_flow_form_release") {
    val releaseId = varchar("release_id", 64)
    val formKey = varchar("form_key", 64)
    val processDefKey = varchar("process_def_key", 64)
    val releaseVersion = integer("release_version")
    val formVersion = integer("form_version")
    val processVersion = integer("process_version")
    val tableVersions = jsonb("table_versions", JsonElementCarrier::serialize, JsonElementCarrier::deserialize)
    val tableGroup = jsonb("table_group", JsonElementCarrier::serialize, JsonElementCarrier::deserialize)
    val blocks = jsonb("blocks", JsonElementCarrier::serialize, JsonElementCarrier::deserialize)
    val nodeBindings = jsonb("node_bindings", JsonElementCarrier::serialize, JsonElementCarrier::deserialize)
    val dispatchRefs = jsonb("dispatch_refs", JsonElementCarrier::serialize, JsonElementCarrier::deserialize)
    val woDispatchRef = jsonb<NodeRuleRef>("wo_dispatch_ref", KJson.default).nullable()
    val irHash = varchar("ir_hash", 64)
    val manifestHash = varchar("manifest_hash", 64)

    /** 幂等键（同键回放首结果；NULLS DISTINCT 放行多空行——无键发布合法形态） */
    val idempotencyKey = varchar("idempotency_key", 128).nullable()
    val publishedBy = varchar("published_by", 64)
    val publishedAt = timestampWithTimeZone("published_at")

    override val primaryKey = PrimaryKey(releaseId)

    init {
        uniqueIndex(customIndexName = "uk_flow_form_release_version", formKey, releaseVersion)
        uniqueIndex(customIndexName = "uk_flow_form_release_idem", idempotencyKey)
        // release_version DESC 降序仅 V18 SQL 侧表达（Exposed DSL 无降序索引登记）——读侧 orderBy DESC
        // 消费，本索引登记为同列升序（仅扫描优化面，语义一致）
        index(customIndexName = "idx_flow_form_release_form", isUnique = false, formKey, releaseVersion)
    }
}

/**
 * kx_flow_variable 流程实例变量面（D2 写回真实化批——TaskAssignmentPort.setVariables 落点，
 * 分派写回四通道之①流程变量）：实例作用域键值对，upsert 覆盖写（同键重写 = 分派重解析语义）。
 * 值 = JSONB（标量 / List<String>〔dispatch_<role>_assignees〕/ 嵌套结构通用载体）。
 */
object FlowVariableTable : Table("kx_flow_variable") {
    val instanceId = varchar("instance_id", 64)
    val varKey = varchar("var_key", 128)
    val varValue = jsonb("var_value", JsonElementCarrier::serialize, JsonElementCarrier::deserialize)
    val updatedAt = timestampWithTimeZone("updated_at")

    override val primaryKey = PrimaryKey(instanceId, varKey)
}

/** 全部流程域表清单（迁移记账 / 巡检共用） */
val flowTables: List<Table> =
    listOf(
        ProcessDefTable,
        ProcessVersionTable,
        ProcessPublishSnapshotTable,
        FlowExecutionTable,
        FlowActivityInstTable,
        FlowTaskTable,
        FlowVariableTable,
        FlowJobTable,
        FlowHiActivityTable,
        FlowHiTaskTable,
        FlowHiJobTable,
        FlowTransitionLogTable,
        NodeBindingTable,
        FlowFormReleaseTable,
    )
