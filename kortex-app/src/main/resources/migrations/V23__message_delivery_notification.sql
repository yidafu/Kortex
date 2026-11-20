-- V23: 消息通知域 N3/N4 —— 投递管道 + 站内信 + 管理面留痕五表（消息通知域核心设计 §2.3.1 列集 1:1）
-- 表：kx_outbox_message（待发消息两表状态机第二表）/ kx_msg_dead_letter（死信留痕 UPSERT）
--   / kx_msg_send_log（只追加投递日志）/ kx_notification（站内信——通知中心数据权威）
--   / kx_msg_health_log（渠道探活留痕只追加——N4 health-check 承载体）。
-- 通用纪律（§2.3.1 五条）：运行态四表为系统写入行、无审计四件套（操作人语义由业务列承载
--   actor_snapshot/checked_by/handled_by）；全表无逻辑删除列（留存清理 = 物理删除，§6-2）；
--   乐观锁无（状态机 CAS 靠状态前置 UPDATE，§2.5.4）；时间列恒 timestamptz（D42）；
--   tenant_id varchar(32) 预留位；主键 BIGSERIAL；索引 init 显式命名（§2.3.1 索引列）。
-- 状态机值域权威 = Exposed Table 对象就近 enum（MessageStatus/HandleStatus）——varchar 无 CHECK
--   约束，与 V22 渠道/规则 status 列同口径。

-- ============================== 待发消息（kx_outbox_message，§2.3.1 行 2） ==============================

CREATE TABLE IF NOT EXISTS kx_outbox_message (
    id               BIGSERIAL PRIMARY KEY,
    tenant_id        VARCHAR(32)  NOT NULL DEFAULT 'DEFAULT',
    unique_id        VARCHAR(64)  NOT NULL,
    event_id         VARCHAR(64)  NOT NULL,
    business_key     VARCHAR(64),
    trace_id         VARCHAR(64),
    rule_key         VARCHAR(64)  NOT NULL,
    rule_version     INT          NOT NULL,
    template_key     VARCHAR(64)  NOT NULL,
    template_version INT          NOT NULL,
    channel_key      VARCHAR(64)  NOT NULL,
    recipient_id     VARCHAR(64)  NOT NULL,
    recipient_name   VARCHAR(128),
    recipient_type   VARCHAR(8)   NOT NULL DEFAULT 'TO',
    title            VARCHAR(255) NOT NULL,
    body             TEXT         NOT NULL,
    merge_group_key  VARCHAR(64),
    merged_events    JSONB,
    status           VARCHAR(16)  NOT NULL DEFAULT 'PENDING',
    sending_since    TIMESTAMPTZ,
    retry_count      INT          NOT NULL DEFAULT 0,
    max_retry        INT          NOT NULL DEFAULT 5,
    next_attempt_at  TIMESTAMPTZ,
    last_error       VARCHAR(512),
    sent_at          TIMESTAMPTZ,
    manual_resent    BOOLEAN      NOT NULL DEFAULT FALSE,
    create_time      TIMESTAMPTZ  NOT NULL,
    update_time      TIMESTAMPTZ  NOT NULL
);

CREATE UNIQUE INDEX IF NOT EXISTS uk_outbox_message_unique ON kx_outbox_message (unique_id);
CREATE INDEX IF NOT EXISTS idx_outbox_message_status_next ON kx_outbox_message (status, next_attempt_at);
CREATE INDEX IF NOT EXISTS idx_outbox_message_event ON kx_outbox_message (event_id);
CREATE INDEX IF NOT EXISTS idx_outbox_message_business ON kx_outbox_message (business_key);
CREATE INDEX IF NOT EXISTS idx_outbox_message_recipient ON kx_outbox_message (recipient_id, status);
CREATE INDEX IF NOT EXISTS idx_outbox_message_merge_group ON kx_outbox_message (merge_group_key);

-- ============================== 死信留痕（kx_msg_dead_letter，§2.3.1——一消息一行再死亡 UPSERT） ==============================

CREATE TABLE IF NOT EXISTS kx_msg_dead_letter (
    id            BIGSERIAL PRIMARY KEY,
    tenant_id     VARCHAR(32)  NOT NULL DEFAULT 'DEFAULT',
    message_id    BIGINT       NOT NULL,
    unique_id     VARCHAR(64)  NOT NULL,
    event_id      VARCHAR(64)  NOT NULL,
    business_key  VARCHAR(64),
    rule_key      VARCHAR(64)  NOT NULL,
    channel_key   VARCHAR(64)  NOT NULL,
    recipient_id  VARCHAR(64)  NOT NULL,
    title         VARCHAR(255) NOT NULL,
    fail_reason   VARCHAR(512) NOT NULL,
    retry_count   INT          NOT NULL,
    dead_at       TIMESTAMPTZ  NOT NULL,
    handle_status VARCHAR(16)  NOT NULL DEFAULT 'UNHANDLED',
    handled_by    VARCHAR(64),
    handle_note   VARCHAR(255),
    handle_time   TIMESTAMPTZ,
    create_time   TIMESTAMPTZ  NOT NULL
);

CREATE UNIQUE INDEX IF NOT EXISTS uk_msg_dead_letter_message ON kx_msg_dead_letter (message_id);
CREATE INDEX IF NOT EXISTS idx_msg_dead_letter_status_dead ON kx_msg_dead_letter (handle_status, dead_at);

-- ============================== 发送日志（kx_msg_send_log，只追加——每次生效尝试一条） ==============================

CREATE TABLE IF NOT EXISTS kx_msg_send_log (
    id            BIGSERIAL PRIMARY KEY,
    tenant_id     VARCHAR(32)  NOT NULL DEFAULT 'DEFAULT',
    unique_id     VARCHAR(64)  NOT NULL,
    message_id    BIGINT       NOT NULL,
    event_id      VARCHAR(64)  NOT NULL,
    business_key  VARCHAR(64),
    trace_id      VARCHAR(64),
    rule_key      VARCHAR(64)  NOT NULL,
    template_key  VARCHAR(64)  NOT NULL,
    channel_key   VARCHAR(64)  NOT NULL,
    recipient_id  VARCHAR(64)  NOT NULL,
    attempt_no    INT          NOT NULL,
    result        VARCHAR(16)  NOT NULL,
    error_code    VARCHAR(64),
    error_message VARCHAR(512),
    sent_at       TIMESTAMPTZ  NOT NULL,
    create_time   TIMESTAMPTZ  NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_msg_send_log_unique ON kx_msg_send_log (unique_id);
CREATE INDEX IF NOT EXISTS idx_msg_send_log_business ON kx_msg_send_log (business_key);
CREATE INDEX IF NOT EXISTS idx_msg_send_log_channel_sent ON kx_msg_send_log (channel_key, sent_at);

-- ============================== 站内信（kx_notification，通知中心数据权威——写面唯一入口 = 投递管道） ==============================

CREATE TABLE IF NOT EXISTS kx_notification (
    id            BIGSERIAL PRIMARY KEY,
    tenant_id     VARCHAR(32)  NOT NULL DEFAULT 'DEFAULT',
    recipient_id  VARCHAR(64)  NOT NULL,
    title         VARCHAR(255) NOT NULL,
    content       TEXT         NOT NULL,
    event_type    VARCHAR(64)  NOT NULL,
    business_key  VARCHAR(64),
    target_type   VARCHAR(16)  NOT NULL DEFAULT 'DETAIL',
    task_id       VARCHAR(64),
    source_link   VARCHAR(512),
    idempotent_id VARCHAR(64)  NOT NULL,
    read_status   VARCHAR(16)  NOT NULL DEFAULT 'UNREAD',
    read_at       TIMESTAMPTZ,
    create_time   TIMESTAMPTZ  NOT NULL
);

CREATE UNIQUE INDEX IF NOT EXISTS uk_notification_idempotent ON kx_notification (idempotent_id);
CREATE INDEX IF NOT EXISTS idx_notification_recipient_read ON kx_notification (recipient_id, read_status, create_time);

-- ============================== 渠道健康留痕（kx_msg_health_log，只追加——N4 health-check 同事务留痕） ==============================

CREATE TABLE IF NOT EXISTS kx_msg_health_log (
    id          BIGSERIAL PRIMARY KEY,
    tenant_id   VARCHAR(32)  NOT NULL DEFAULT 'DEFAULT',
    channel_key VARCHAR(64)  NOT NULL,
    healthy     BOOLEAN      NOT NULL,
    detail      VARCHAR(512),
    checked_by  VARCHAR(64),
    checked_at  TIMESTAMPTZ  NOT NULL,
    create_time TIMESTAMPTZ  NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_msg_health_log_channel ON kx_msg_health_log (channel_key, checked_at);
