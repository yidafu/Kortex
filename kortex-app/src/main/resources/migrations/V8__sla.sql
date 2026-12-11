-- SLA 域合并迁移：S1/S2 三表（策略资产 / 升级链资产 / 单据时钟投影）+ 8b 批三表（S3 人工催办 /
-- S4 升级链执行 / S6 TTO 任务时钟）。合并来源 = 原 V14 + 原 V16 + 原 V25；折进 kx_wo_deadline 的两列：
--   · expected_response_at（原 V16）= 首响钟武装位兼预期响应时刻投影列（arm 落值 / disarm 清位 /
--     INVALID 复活清位；TTO 目标由 SLA 域按绑定策略自算，执行器不计算策略；⑤ 段首响越限扫描谓词 =
--     expected_response_at IS NOT NULL，本列即武装标记）；
--   · response_breached_at（原 V25 尾段）= 首响越限一次 CAS 落标（重扫 0 行不重发事件）。
-- 通用列定式 = id / tenant_id / 审计四件套 / version_no；枚举列一律 varchar 无 CHECK（加值免 DDL）；
-- 时间列恒 timestamptz（D42）；kx_wo_deadline.version_no 在场但不走版本 CAS（扫描落标全走状态谓词 CAS）；
-- kx_urge_record / kx_escalation_execution 只追加表不带 version_no（催办频控只追加豁免，
-- 窗口判定 = 条件 UPDATE 影响行数，无乐观锁编辑语义）。

-- ============ kx_sla_policy 策略资产 ============
CREATE TABLE kx_sla_policy (
    id                BIGSERIAL PRIMARY KEY,
    sla_key           VARCHAR(64)  NOT NULL,
    name              VARCHAR(128) NOT NULL,
    enabled           INT          NOT NULL DEFAULT 1,
    tto_config        JSONB        NOT NULL,
    ttr_config        JSONB        NOT NULL,
    calendar_key      VARCHAR(64),
    pause_config      JSONB        NOT NULL,
    tto_breach_action VARCHAR(32)  NOT NULL DEFAULT 'REMIND',
    escalation_key    VARCHAR(64),
    description       VARCHAR(512),
    version_no        BIGINT       NOT NULL DEFAULT 0,
    tenant_id         VARCHAR(32)  NOT NULL DEFAULT 'DEFAULT',
    create_by         VARCHAR(64)  NOT NULL,
    create_time       TIMESTAMPTZ  NOT NULL,
    update_by         VARCHAR(64)  NOT NULL,
    update_time       TIMESTAMPTZ  NOT NULL
);

CREATE UNIQUE INDEX uk_sla_policy_key ON kx_sla_policy (sla_key);

-- ============ kx_escalation_policy 升级链资产 ============
CREATE TABLE kx_escalation_policy (
    id                      BIGSERIAL PRIMARY KEY,
    escalation_key          VARCHAR(64)  NOT NULL,
    name                    VARCHAR(128) NOT NULL,
    enabled                 INT          NOT NULL DEFAULT 1,
    tiers_json              JSONB        NOT NULL,
    min_gap_minutes         INT,
    repeat_interval_minutes INT,
    description             VARCHAR(512),
    version_no              BIGINT       NOT NULL DEFAULT 0,
    tenant_id               VARCHAR(32)  NOT NULL DEFAULT 'DEFAULT',
    create_by               VARCHAR(64)  NOT NULL,
    create_time             TIMESTAMPTZ  NOT NULL,
    update_by               VARCHAR(64)  NOT NULL,
    update_time             TIMESTAMPTZ  NOT NULL
);

CREATE UNIQUE INDEX uk_escalation_policy_key ON kx_escalation_policy (escalation_key);

-- ============ kx_wo_deadline 单据时钟投影行（单行复活制） ============
CREATE TABLE kx_wo_deadline (
    id               BIGSERIAL PRIMARY KEY,
    business_key     VARCHAR(64)  NOT NULL,
    deadline_at      TIMESTAMPTZ,
    doc_status       VARCHAR(16)  NOT NULL DEFAULT 'PENDING_DISPATCH',
    suspended        INT          NOT NULL DEFAULT 0,
    urge_deadline_at TIMESTAMPTZ,
    urged_at         TIMESTAMPTZ,
    overdue_at       TIMESTAMPTZ,
    conclusion       VARCHAR(16),
    status           VARCHAR(16)  NOT NULL DEFAULT 'ACTIVE',
    sla_key          VARCHAR(64),
    escalated_at     TIMESTAMPTZ,
    next_due_at      TIMESTAMPTZ,
    expected_response_at TIMESTAMPTZ,
    response_breached_at TIMESTAMPTZ,
    version_no       BIGINT       NOT NULL DEFAULT 0,
    tenant_id        VARCHAR(32)  NOT NULL DEFAULT 'DEFAULT',
    create_by        VARCHAR(64)  NOT NULL,
    create_time      TIMESTAMPTZ  NOT NULL,
    update_by        VARCHAR(64)  NOT NULL,
    update_time      TIMESTAMPTZ  NOT NULL
);

-- 六索引对齐扫描谓词口径（idx_wo_deadline_sla_scan 尾列 next_due_at = DURATION 反解预滤承载）
CREATE UNIQUE INDEX uk_wo_deadline_business ON kx_wo_deadline (business_key);
CREATE INDEX idx_wo_deadline_scan ON kx_wo_deadline (status, doc_status, deadline_at);
CREATE INDEX idx_wo_deadline_doc_overdue ON kx_wo_deadline (doc_status, overdue_at);
CREATE INDEX idx_wo_deadline_conclusion_update ON kx_wo_deadline (conclusion, update_time);
CREATE INDEX idx_wo_deadline_urged_at ON kx_wo_deadline (urged_at);
CREATE INDEX idx_wo_deadline_sla_scan ON kx_wo_deadline (status, sla_key, escalated_at, next_due_at);

-- ---------------------------------------------------------------------------
-- S3 催办频控 / S4 升级链执行 / S6 TTO 任务时钟三表（8b 批——「随步进后建表纪律」兑现）。
-- ---------------------------------------------------------------------------
-- ============ kx_urge_record 催办频控行（原表名 kx_task_urge_record 换轨单据面） ============
-- 频控键 task_id → business_key（催办对象换轨单据）；task_id 列不迁移（单据面催办无任务粒度）。
CREATE TABLE kx_urge_record (
    id                  BIGSERIAL PRIMARY KEY,
    business_key        VARCHAR(64) NOT NULL,
    recipient_actor_key VARCHAR(64) NOT NULL,
    last_urge_time      TIMESTAMPTZ NOT NULL,
    urge_count          INT         NOT NULL DEFAULT 0,
    tenant_id           VARCHAR(32) NOT NULL DEFAULT 'DEFAULT',
    create_by           VARCHAR(64) NOT NULL,
    create_time         TIMESTAMPTZ NOT NULL,
    update_by           VARCHAR(64) NOT NULL,
    update_time         TIMESTAMPTZ NOT NULL
);

-- 新接收人 INSERT 天然防并发重复（uk 首列已覆盖按单查询——本仓不另建 idx_task_urge_business）
CREATE UNIQUE INDEX uk_urge_record_business_recipient ON kx_urge_record (business_key, recipient_actor_key);

-- ============ kx_escalation_execution 档位执行记录（只追加） ============
-- object_type 收窄 DOC/TASK 为原仓即有值域（任务面缺位期仅 DOC 落值；TTO 直接动作行 objectType=TASK 随 S6）。
CREATE TABLE kx_escalation_execution (
    id               BIGSERIAL PRIMARY KEY,
    escalation_key   VARCHAR(64)  NOT NULL,
    object_type      VARCHAR(16)  NOT NULL,
    object_key       VARCHAR(128) NOT NULL,
    business_key     VARCHAR(64),
    tier_index       INT          NOT NULL,
    trigger_type     VARCHAR(32)  NOT NULL,
    action           VARCHAR(64)  NOT NULL,
    targets_json     JSONB,
    status           VARCHAR(16)  NOT NULL,
    detail           VARCHAR(512),
    executed_at      TIMESTAMPTZ  NOT NULL,
    tenant_id        VARCHAR(32)  NOT NULL DEFAULT 'DEFAULT',
    create_by        VARCHAR(64)  NOT NULL,
    create_time      TIMESTAMPTZ  NOT NULL,
    update_by        VARCHAR(64)  NOT NULL,
    update_time      TIMESTAMPTZ  NOT NULL
);

-- 幂等谓词 + 重发窗口查询（latestTerminal）/ 时间锚（latestByObject）；分区/归档后置随量触发（容量注记）
CREATE INDEX idx_escalation_exec_lookup ON kx_escalation_execution (escalation_key, object_key, tier_index, status);
CREATE INDEX idx_escalation_exec_time ON kx_escalation_execution (executed_at);

-- ============ kx_task_deadline 任务时钟行（TTO 签收时限，口径快照锁定 D26④） ============
-- insertStart 幂等 = 查空 + ON CONFLICT 回读（先查后插在事件并发重放下撞 UQ——集成门禁实证改形）。
-- dwell 快照两列 = 「随 S6 建表批增列」兑现（⑤ 节点停留段挂账节点绑定批——列先落位免后置 ALTER）。
CREATE TABLE kx_task_deadline (
    id                 BIGSERIAL PRIMARY KEY,
    task_id            VARCHAR(64)  NOT NULL,
    instance_id        VARCHAR(64)  NOT NULL,
    business_key       VARCHAR(64)  NOT NULL,
    node_key           VARCHAR(64),
    sla_key            VARCHAR(64)  NOT NULL,
    started_at         TIMESTAMPTZ  NOT NULL,
    signed_at          TIMESTAMPTZ,
    stopped_at         TIMESTAMPTZ,
    conclusion         VARCHAR(16),
    escalated_at       TIMESTAMPTZ,
    tto_type           VARCHAR(16)  NOT NULL DEFAULT 'DURATION',
    tto_value          VARCHAR(64)  NOT NULL,
    remind_count       INT          NOT NULL DEFAULT 0,
    last_remind_at     TIMESTAMPTZ,
    paused_at          TIMESTAMPTZ,
    paused_total_ms    BIGINT       NOT NULL DEFAULT 0,
    status             VARCHAR(16)  NOT NULL DEFAULT 'RUNNING',
    dwell_threshold_ms BIGINT,
    dwell_breached_at  TIMESTAMPTZ,
    version_no         BIGINT       NOT NULL DEFAULT 0,
    tenant_id          VARCHAR(32)  NOT NULL DEFAULT 'DEFAULT',
    create_by          VARCHAR(64)  NOT NULL,
    create_time        TIMESTAMPTZ  NOT NULL,
    update_by          VARCHAR(64)  NOT NULL,
    update_time        TIMESTAMPTZ  NOT NULL
);

CREATE UNIQUE INDEX uk_task_deadline_task ON kx_task_deadline (task_id);
CREATE INDEX idx_task_deadline_scan ON kx_task_deadline (status, escalated_at);
CREATE INDEX idx_task_deadline_business ON kx_task_deadline (business_key);
CREATE INDEX idx_task_deadline_started ON kx_task_deadline (started_at);
