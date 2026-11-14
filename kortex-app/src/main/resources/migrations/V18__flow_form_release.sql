-- V18: 流程表单 R15 三表 + 执行实例 release 钉版列（流程表单设计核心设计 §13——R15-1 批单迁移）
-- 三表：kx_form_table_group（design 子域表组草稿）/ kx_node_binding（flow 子域节点×块绑定发布态）/
--       kx_flow_form_release（flow 子域联合发布快照台账 §8.3 16 列）。
-- 增列：kx_flow_execution.release_id（§9.2 在途钉版——存量 null 兼容，无 release 实例回落既有语义）。
--
-- 列集定式核对（与 domain/table 两模块 Table 对象逐列人工对照——Exposed Migrations diff 工具挂账基建批，
-- 本文件手写 SQL 人工审核即权威）：
-- * 时间列一律 timestamptz（D42）；
-- * kx_form_table_group = 可变草稿面：version_no CAS + 审计四件套（form 子域载体定式）；
-- * kx_node_binding / kx_flow_form_release = 发布态 INSERT-only（§9.1 不可变——改 = 新 release），
--   无 CAS 无审计列；节点绑定唯一键 upsert 幂等语义由唯一约束承载（§8.2）；
-- * idx_flow_form_release_form 的 release_version DESC 降序仅 SQL 侧表达（Exposed DSL 无降序索引
--   登记），Table 对象同名列升序登记——读侧 orderBy DESC 消费，索引仅扫描优化面。
-- 回滚（§13.3）：只增表/列；回滚 = 停用新链路 + 清空三表（发布台账保留审计优先，实际不回滚发布行）。

-- ---------------------------------------------------------------------------
-- design 子域：表组草稿（R15 §3.4 载体；角色封闭集 MAIN/SUB/MANAGED/ASSOC）
-- ---------------------------------------------------------------------------

CREATE TABLE kx_form_table_group (
    id                BIGSERIAL PRIMARY KEY,
    form_key          VARCHAR(64)  NOT NULL,
    table_name        VARCHAR(64)  NOT NULL,
    role              VARCHAR(16)  NOT NULL,
    parent_table_name VARCHAR(64),
    join_column       VARCHAR(64),
    display_name      VARCHAR(128),
    sort_no           INT          NOT NULL DEFAULT 0,
    version_no        BIGINT       NOT NULL DEFAULT 0,
    create_by         VARCHAR(64)  NOT NULL,
    create_time       TIMESTAMPTZ  NOT NULL,
    update_by         VARCHAR(64)  NOT NULL,
    update_time       TIMESTAMPTZ  NOT NULL,
    CONSTRAINT uk_form_table_group UNIQUE (form_key, table_name)
);
CREATE INDEX idx_form_table_group_form ON kx_form_table_group (form_key);
CREATE INDEX idx_form_table_group_table ON kx_form_table_group (table_name);

-- ---------------------------------------------------------------------------
-- flow 子域：节点×块绑定（R15 §6.3 发布态——kortex:formBinding 的 kx_node_binding 载体正式启用）
-- ---------------------------------------------------------------------------

CREATE TABLE kx_node_binding (
    id              BIGSERIAL PRIMARY KEY,
    process_def_key VARCHAR(64) NOT NULL,
    process_version INT         NOT NULL,
    node_key        VARCHAR(64) NOT NULL,
    form_key        VARCHAR(64) NOT NULL,
    form_version    INT         NOT NULL,
    blocks          JSONB       NOT NULL,
    created_at      TIMESTAMPTZ NOT NULL,
    CONSTRAINT uk_node_binding UNIQUE (process_def_key, process_version, node_key)
);

-- ---------------------------------------------------------------------------
-- flow 子域：联合发布快照台账（R15 §8.3——INSERT-only；release_version = 发布序号非版本轴）
-- ---------------------------------------------------------------------------

CREATE TABLE kx_flow_form_release (
    release_id       VARCHAR(64)  PRIMARY KEY,
    form_key         VARCHAR(64)  NOT NULL,
    process_def_key  VARCHAR(64)  NOT NULL,
    release_version  INT          NOT NULL,
    form_version     INT          NOT NULL,
    process_version  INT          NOT NULL,
    table_versions   JSONB        NOT NULL,
    table_group      JSONB        NOT NULL,
    blocks           JSONB        NOT NULL,
    node_bindings    JSONB        NOT NULL,
    dispatch_refs    JSONB        NOT NULL,
    ir_hash          VARCHAR(64)  NOT NULL,
    manifest_hash    VARCHAR(64)  NOT NULL,
    idempotency_key  VARCHAR(128),
    published_by     VARCHAR(64)  NOT NULL,
    published_at     TIMESTAMPTZ  NOT NULL,
    CONSTRAINT uk_flow_form_release_version UNIQUE (form_key, release_version),
    CONSTRAINT uk_flow_form_release_idem UNIQUE (idempotency_key)
);
CREATE INDEX idx_flow_form_release_form ON kx_flow_form_release (form_key, release_version DESC);

-- ---------------------------------------------------------------------------
-- 既有表增列：执行实例钉版（R15 §9.2——发起时写 release_id，在途任务按其解析快照）
-- ---------------------------------------------------------------------------

ALTER TABLE kx_flow_execution ADD COLUMN release_id VARCHAR(64);
