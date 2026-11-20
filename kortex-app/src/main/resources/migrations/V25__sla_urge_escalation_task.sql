-- V25: SLA 域 8b 批三表（S3 人工催办 / S4 升级链执行 / S6 TTO 任务时钟——SLA域核心设计
-- §2.3.4/§2.3.6/§2.3.7，列集对齐 + Kortex2 差异注记见该节；V14 注记「随步进后建表纪律」兑现）。
-- 值域：枚举列一律 varchar 无 CHECK（加值免 DDL）；时间列恒 timestamptz（D42）；
-- 通用列定式 = id/tenant_id/审计四件套（§2.3.1；kx_escalation_execution / kx_urge_record 只追加
-- 表不带 version_no——催办频控记录只追加豁免，窗口判定 = 条件 UPDATE 影响行数无乐观锁编辑语义）。

-- ============ kx_urge_record 催办频控行（§2.3.7；原表名 kx_task_urge_record 换轨单据面） ============
-- 频控键 task_id → business_key（催办对象换轨单据，§2.4 换轨行）；task_id 列不迁移（单据面催办无任务粒度）。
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

-- 新接收人 INSERT 天然防并发重复（uk 首列已覆盖按单查询——Kortex2 不另建 idx_task_urge_business）
CREATE UNIQUE INDEX uk_urge_record_business_recipient ON kx_urge_record (business_key, recipient_actor_key);

-- ============ kx_escalation_execution 档位执行记录（§2.3.6；只追加） ============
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

-- 幂等谓词 + 重发窗口查询（latestTerminal）/ 时间锚（latestByObject）；分区/归档后置随量触发（§2 容量注记）
CREATE INDEX idx_escalation_exec_lookup ON kx_escalation_execution (escalation_key, object_key, tier_index, status);
CREATE INDEX idx_escalation_exec_time ON kx_escalation_execution (executed_at);

-- ============ kx_task_deadline 任务时钟行（§2.3.4；TTO 签收时限，口径快照锁定 D26④） ============
-- insertStart 幂等 = 查空 + ON CONFLICT 回读（先查后插在事件并发重放下撞 UQ——集成门禁实证改形）。
-- dwell 快照两列 = §2.3.10「随 S6 建表批增列」（⑤ 节点停留段挂账节点绑定批——列先落位免后置 ALTER）。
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

-- ============ kx_wo_deadline 首响越限标记列（§7-16 提案形态补全——⑤ 段 CAS 落标承载） ============
-- expected_response_at（V16）= 武装位兼预期值；本列 = 越限一次 CAS 落标（重扫 0 行不重发事件）。
ALTER TABLE kx_wo_deadline ADD COLUMN response_breached_at TIMESTAMPTZ;
