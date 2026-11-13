-- V14: SLA 域 S1/S2 三表（策略资产 / 升级链资产 / 单据时钟投影——SLA域核心设计 §2.3.2/§2.3.3/§2.3.5，
-- 列集对齐 + Kortex2 差异注记见该节）。
-- 随步进后建表纪律：kx_task_deadline 随 S6（无任务面不起表）/ kx_escalation_execution 随 S4 /
-- kx_urge_record 随 S3——本迁移只建 C4 落码面。
-- 值域：枚举列一律 varchar 无 CHECK（加值免 DDL）；时间列恒 timestamptz（D42）；
-- 通用列定式 = id/tenant_id/审计四件套/version_no（§2.3.1；kx_wo_deadline.version_no 在场但不走版本 CAS——
-- 扫描落标全走状态谓词 CAS）。

-- ============ kx_sla_policy 策略资产（§2.3.3） ============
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

-- ============ kx_escalation_policy 升级链资产（§2.3.5） ============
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

-- ============ kx_wo_deadline 单据时钟投影行（§2.3.2；单行复活制） ============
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
    version_no       BIGINT       NOT NULL DEFAULT 0,
    tenant_id        VARCHAR(32)  NOT NULL DEFAULT 'DEFAULT',
    create_by        VARCHAR(64)  NOT NULL,
    create_time      TIMESTAMPTZ  NOT NULL,
    update_by        VARCHAR(64)  NOT NULL,
    update_time      TIMESTAMPTZ  NOT NULL
);

-- 六索引对齐 §2.3.2 索引段（idx_wo_deadline_sla_scan 尾列 next_due_at = DURATION 反解预滤承载）
CREATE UNIQUE INDEX uk_wo_deadline_business ON kx_wo_deadline (business_key);
CREATE INDEX idx_wo_deadline_scan ON kx_wo_deadline (status, doc_status, deadline_at);
CREATE INDEX idx_wo_deadline_doc_overdue ON kx_wo_deadline (doc_status, overdue_at);
CREATE INDEX idx_wo_deadline_conclusion_update ON kx_wo_deadline (conclusion, update_time);
CREATE INDEX idx_wo_deadline_urged_at ON kx_wo_deadline (urged_at);
CREATE INDEX idx_wo_deadline_sla_scan ON kx_wo_deadline (status, sla_key, escalated_at, next_due_at);
