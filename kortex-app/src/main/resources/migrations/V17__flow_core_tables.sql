-- V17: 流程域核心表（切片 D / F1+F2 —— 流程引擎核心设计 §2.6 自有表全集的一期子集）
-- 11 表：定义资产三表 + 执行态四表 + 历史三表 + 转移日志。
-- 不建（§2.6 裁定）：kx_flow_outbox（归一平台 kx_outbox_event）/ kx_flow_approval(+_item)（延期族归
-- 表单域 R4）/ kx_process_migration_* 四表（F7 批）。
--
-- 列集定式核对（与 domain/table/FlowTables.kt 逐列人工对照——Exposed Migrations diff 工具挂账基建批，
-- 本文件手写 SQL 人工审核即权威）：
-- * 时间列一律 timestamptz（D42）；
-- * def / version 两表持审计四件套 + version_no CAS（定义资产可变面——定义挂起 / 元数据改名）；
-- * 执行态四表（execution / activity_inst / task / job）= 引擎内核态表：rev 乐观锁即 CAS 载体
--   （内核 ExecutionRow.rev——§2.6 定式核对「version_no CAS」在执行态四表映射为 rev，同一语义位），
--   不持审计四件套（内核 store 写面无 actor 上下文；表自身时间列承载时点——引擎表即一等公民例外，
--   §2.6「历史三表与转移日志只增不删」同族豁免口径的写侧对称面）；
-- * 快照 / 历史三表 / 转移日志 = INSERT-only，无 CAS 无审计列（§2.6 豁免先例 kx_escalation_execution）；
-- * 行 id：执行态四表主键 = 内核 RowIdSequence 分配（DB 侧序号源 kx_flow_row_seq，跨四表共享——
--   单调全局唯一即表内唯一）；历史三表 / 转移日志 = BIGSERIAL 自增（内核行对象无 id）。
-- * 根执行行 = 实例头（instance head）：def_key / process_version / ir_json 三列仅根执行行非空
--   （§2.6「根执行 = 流程实例标识」承载实例钉版 IR——规则 3 在途钉快照；无独立 kx_flow_instance 表，
--   设计回填注记随落码批）。

-- 序号源（内核 RowIdSequence DB 实现——执行态四表行 id 单源）
CREATE SEQUENCE IF NOT EXISTS kx_flow_row_seq AS BIGINT START WITH 1 INCREMENT BY 1;

-- ---------------------------------------------------------------------------
-- 定义资产三表
-- ---------------------------------------------------------------------------

-- kx_process_def（定义资产——§2.6 列集；键含已删除行不可复用 uk_process_def_key）
CREATE TABLE kx_process_def (
    id            BIGSERIAL PRIMARY KEY,
    process_def_key VARCHAR(128) NOT NULL,
    name          VARCHAR(128) NOT NULL,
    description   VARCHAR(512),
    category_key  VARCHAR(64),
    source        VARCHAR(16)  NOT NULL DEFAULT 'CUSTOM',
    status        VARCHAR(16)  NOT NULL DEFAULT 'EDITING',
    deleted       BOOLEAN      NOT NULL DEFAULT FALSE,
    version_no    BIGINT       NOT NULL DEFAULT 0,
    create_by     VARCHAR(64)  NOT NULL,
    create_time   TIMESTAMPTZ  NOT NULL,
    update_by     VARCHAR(64)  NOT NULL,
    update_time   TIMESTAMPTZ  NOT NULL,
    CONSTRAINT uk_process_def_key UNIQUE (process_def_key)
);
CREATE INDEX idx_process_def_category ON kx_process_def (category_key);
CREATE INDEX idx_process_def_status ON kx_process_def (status);

-- kx_process_version（版本资产，发布后不可变——BPMN XML 原文 + IR + 扩展 + layout）
CREATE TABLE kx_process_version (
    id                BIGSERIAL PRIMARY KEY,
    process_def_key   VARCHAR(128) NOT NULL,
    version           INT          NOT NULL,
    bpmn_xml          TEXT         NOT NULL,
    ext_json          JSONB,
    flow_config_json  JSONB,
    layout_json       JSONB,
    ir_json           JSONB,
    ir_schema_version INT          NOT NULL DEFAULT 1,
    ir_hash           VARCHAR(64),
    compiler_version  VARCHAR(32),
    published_at      TIMESTAMPTZ,
    version_no        BIGINT       NOT NULL DEFAULT 0,
    create_by         VARCHAR(64)  NOT NULL,
    create_time       TIMESTAMPTZ  NOT NULL,
    update_by         VARCHAR(64)  NOT NULL,
    update_time       TIMESTAMPTZ  NOT NULL,
    CONSTRAINT uk_process_version UNIQUE (process_def_key, version)
);

-- kx_process_publish_snapshot（发布快照——INSERT-only 不可变；三元锁定 + ir_hash 完整性锚）
CREATE TABLE kx_process_publish_snapshot (
    id              BIGSERIAL PRIMARY KEY,
    process_def_key VARCHAR(128) NOT NULL,
    process_version INT          NOT NULL,
    snapshot_json   JSONB,
    references_json JSONB,
    node_configs_json JSONB,
    ir_hash         VARCHAR(64),
    created_at      TIMESTAMPTZ  NOT NULL,
    CONSTRAINT uk_process_publish_snapshot UNIQUE (process_def_key, process_version)
);

-- ---------------------------------------------------------------------------
-- 执行态四表（引擎内核态——rev 乐观锁；行 id = kx_flow_row_seq）
-- ---------------------------------------------------------------------------

-- kx_flow_execution（执行树 / token 载体；根执行行持 business_key UQ + 实例头三列）
CREATE TABLE kx_flow_execution (
    id                  BIGINT PRIMARY KEY,
    instance_id         VARCHAR(64) NOT NULL,
    parent_execution_id BIGINT,
    business_key        VARCHAR(64),
    activity_id         VARCHAR(128),
    scope               VARCHAR(16) NOT NULL DEFAULT 'PROCESS',
    state               VARCHAR(16) NOT NULL DEFAULT 'RUNNING',
    is_active           BOOLEAN     NOT NULL DEFAULT TRUE,
    started_at          TIMESTAMPTZ NOT NULL,
    ended_at            TIMESTAMPTZ,
    rev                 BIGINT      NOT NULL DEFAULT 0,
    started_by          VARCHAR(64),
    def_key             VARCHAR(128),
    process_version     INT,
    ir_json             JSONB,
    CONSTRAINT uk_flow_business_key UNIQUE (business_key)
);
CREATE INDEX idx_flow_execution_instance ON kx_flow_execution (instance_id);
CREATE INDEX idx_flow_execution_parent ON kx_flow_execution (parent_execution_id);
CREATE INDEX idx_flow_execution_state ON kx_flow_execution (state);

-- kx_flow_activity_inst（活动实例——join 与 MI 的串行化点）
CREATE TABLE kx_flow_activity_inst (
    id            BIGINT PRIMARY KEY,
    instance_id   VARCHAR(64) NOT NULL,
    execution_id  BIGINT      NOT NULL,
    activity_id   VARCHAR(128) NOT NULL,
    parent_inst_id BIGINT,
    mi_role       VARCHAR(8),
    mi_index      INT,
    state         VARCHAR(32) NOT NULL DEFAULT 'ACTIVE',
    fork_base     INT,
    arrived_count INT         NOT NULL DEFAULT 0,
    mi_total      INT         NOT NULL DEFAULT 0,
    mi_active     INT         NOT NULL DEFAULT 0,
    mi_completed  INT         NOT NULL DEFAULT 0,
    mi_reject     INT         NOT NULL DEFAULT 0,
    entered_at    TIMESTAMPTZ NOT NULL,
    completed_at  TIMESTAMPTZ,
    rev           BIGINT      NOT NULL DEFAULT 0
);
CREATE INDEX idx_flow_act_inst_instance ON kx_flow_activity_inst (instance_id);
CREATE INDEX idx_flow_act_inst_execution ON kx_flow_activity_inst (execution_id);
CREATE INDEX idx_flow_act_inst_state ON kx_flow_activity_inst (state);
CREATE INDEX idx_flow_act_inst_parent ON kx_flow_activity_inst (parent_inst_id);
-- join 记账活跃行部分唯一索引（§2.6 注——Exposed DSL 超表达面人工补段；并发首达双插即冲突重试收敛 §2.5.8①）
CREATE UNIQUE INDEX uk_flow_join_active
    ON kx_flow_activity_inst (instance_id, activity_id)
    WHERE fork_base IS NOT NULL AND state IN ('READY', 'ACTIVE');

-- kx_flow_task（任务——含 R12-c seed_json 列）
CREATE TABLE kx_flow_task (
    id               BIGINT PRIMARY KEY,
    instance_id      VARCHAR(64) NOT NULL,
    activity_inst_id BIGINT      NOT NULL,
    business_key     VARCHAR(64) NOT NULL,
    node_key         VARCHAR(128) NOT NULL,
    node_name        VARCHAR(128),
    assignee         VARCHAR(64),
    candidate_users  JSONB,
    candidate_groups JSONB,
    state            VARCHAR(32) NOT NULL DEFAULT 'CREATED',
    vote             VARCHAR(8),
    comment          VARCHAR(2000),
    mi_inst_id       BIGINT,
    claim_at         TIMESTAMPTZ,
    complete_at      TIMESTAMPTZ,
    idempotency_key  VARCHAR(64),
    seed_json        JSONB,
    rev              BIGINT      NOT NULL DEFAULT 0,
    created_at       TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX idx_flow_task_instance ON kx_flow_task (instance_id);
CREATE INDEX idx_flow_task_activity_inst ON kx_flow_task (activity_inst_id);
CREATE INDEX idx_flow_task_business_key ON kx_flow_task (business_key);
CREATE INDEX idx_flow_task_assignee_state ON kx_flow_task (assignee, state);
CREATE INDEX idx_flow_task_mi_inst ON kx_flow_task (mi_inst_id);
-- 完成幂等部分唯一索引（§2.6 列集注——Exposed DSL 超表达面人工补段，SLA 域先例）
CREATE UNIQUE INDEX uk_flow_task_idempotency
    ON kx_flow_task (idempotency_key)
    WHERE idempotency_key IS NOT NULL;
-- 待办查询 GIN 下推（§2.6 candidate GIN 各一）
CREATE INDEX idx_flow_task_candidate_users_gin ON kx_flow_task USING gin (candidate_users);
CREATE INDEX idx_flow_task_candidate_groups_gin ON kx_flow_task USING gin (candidate_groups);

-- kx_flow_job（作业——FL4 DB 持久化；锁主 / 锁期 / 认领归调度器）
CREATE TABLE kx_flow_job (
    id               BIGINT PRIMARY KEY,
    job_type         VARCHAR(16) NOT NULL,
    instance_id      VARCHAR(64) NOT NULL,
    business_key     VARCHAR(64) NOT NULL,
    activity_inst_id BIGINT,
    node_key         VARCHAR(128) NOT NULL,
    attached_to_key  VARCHAR(128) NOT NULL,
    task_id          BIGINT,
    due_at           TIMESTAMPTZ NOT NULL,
    cancel_activity  BOOLEAN     NOT NULL DEFAULT FALSE,
    payload          JSONB,
    state            VARCHAR(16) NOT NULL DEFAULT 'READY',
    lock_owner       VARCHAR(64),
    lock_expires_at  TIMESTAMPTZ,
    retry_count      INT         NOT NULL DEFAULT 0,
    created_at       TIMESTAMPTZ,
    done_at          TIMESTAMPTZ,
    rev              BIGINT      NOT NULL DEFAULT 0
);
CREATE INDEX idx_flow_job_instance ON kx_flow_job (instance_id);
CREATE INDEX idx_flow_job_business_key ON kx_flow_job (business_key);
CREATE INDEX idx_flow_task_node ON kx_flow_task (node_key);
-- 到期认领扫描谓词部分索引（§2.6 idx(state, due_at) WHERE state IN ('READY','LOCKED')——人工补段）
CREATE INDEX idx_flow_job_due_claim
    ON kx_flow_job (state, due_at)
    WHERE state IN ('READY', 'LOCKED');
-- 锁过期回收扫描谓词部分索引（§2.6 idx(lock_expires_at) WHERE state = 'LOCKED'）
CREATE INDEX idx_flow_job_lock_reclaim
    ON kx_flow_job (lock_expires_at)
    WHERE state = 'LOCKED';

-- ---------------------------------------------------------------------------
-- 历史三表 + 转移日志（FL5 同步写；INSERT-only 无 CAS 无审计列——豁免先例 kx_escalation_execution）
-- ---------------------------------------------------------------------------

-- kx_flow_hi_activity（活动历史——瞬态节点 entered = completed 同刻，§2.5.6）
CREATE TABLE kx_flow_hi_activity (
    id               BIGSERIAL PRIMARY KEY,
    instance_id      VARCHAR(64) NOT NULL,
    business_key     VARCHAR(64) NOT NULL,
    activity_id      VARCHAR(128) NOT NULL,
    execution_id     BIGINT      NOT NULL,
    final_state      VARCHAR(32),
    mi_index         INT,
    entered_at       TIMESTAMPTZ NOT NULL,
    completed_at     TIMESTAMPTZ NOT NULL
);
CREATE INDEX idx_flow_hi_act_instance ON kx_flow_hi_activity (instance_id);
CREATE INDEX idx_flow_hi_act_business ON kx_flow_hi_activity (business_key);

-- kx_flow_hi_task（任务历史——vote / comment / finish_type）
CREATE TABLE kx_flow_hi_task (
    id           BIGSERIAL PRIMARY KEY,
    instance_id  VARCHAR(64) NOT NULL,
    business_key VARCHAR(64) NOT NULL,
    task_id      BIGINT      NOT NULL,
    node_key     VARCHAR(128) NOT NULL,
    assignee     VARCHAR(64),
    candidate_users JSONB,
    vote         VARCHAR(8),
    comment      VARCHAR(2000),
    claim_at     TIMESTAMPTZ,
    complete_at  TIMESTAMPTZ,
    finish_type  VARCHAR(32) NOT NULL DEFAULT 'COMPLETE'
);
CREATE INDEX idx_flow_hi_task_instance ON kx_flow_hi_task (instance_id);
CREATE INDEX idx_flow_hi_task_business ON kx_flow_hi_task (business_key);
CREATE INDEX idx_flow_hi_task_assignee ON kx_flow_hi_task (assignee);

-- kx_flow_hi_job（作业历史——重试轨迹 outcomes）
CREATE TABLE kx_flow_hi_job (
    id          BIGSERIAL PRIMARY KEY,
    instance_id VARCHAR(64) NOT NULL,
    business_key VARCHAR(64) NOT NULL,
    job_id      BIGINT      NOT NULL,
    node_key    VARCHAR(128) NOT NULL,
    outcome     VARCHAR(32) NOT NULL,
    attempts    INT         NOT NULL DEFAULT 1,
    outcomes    JSONB,
    executed_at TIMESTAMPTZ NOT NULL,
    final_state VARCHAR(16) NOT NULL DEFAULT 'DONE'
);
CREATE INDEX idx_flow_hi_job_instance ON kx_flow_hi_job (instance_id);

-- kx_flow_transition_log（业务审计权威——append-only；trigger 全集 §2.6）
CREATE TABLE kx_flow_transition_log (
    id           BIGSERIAL PRIMARY KEY,
    instance_id  VARCHAR(64) NOT NULL,
    business_key VARCHAR(64) NOT NULL,
    trigger      VARCHAR(32) NOT NULL,
    from_ref     VARCHAR(256),
    to_ref       VARCHAR(256),
    detail       JSONB,
    trace_id     VARCHAR(64),
    at           TIMESTAMPTZ NOT NULL
);
CREATE INDEX idx_flow_log_instance ON kx_flow_transition_log (instance_id);
CREATE INDEX idx_flow_log_business ON kx_flow_transition_log (business_key);
