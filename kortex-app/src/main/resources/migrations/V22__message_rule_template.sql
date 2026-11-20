-- V22: 消息通知域 N2 —— 规则/模板/渠道三表 + 预置种子（消息通知域核心设计 §2.3.1 列集 1:1）
-- 表：kx_msg_rule / kx_msg_template / kx_msg_channel（渠道表随本批落建——C-36 渲染失败回退链
--     渠道 default_template_key 承载体 + in-site 种子接线；渠道管理端点面仍随 N4，本批只落数据面）。
-- 种子：§7-13 裁定 17 规则 + 17 模板全量一次落齐（事件源缺位 = 零触发休眠，任务面批到位自然激活）；
--   催办/超时族（deadline.urge / overdue / tto.breach / ttr.breach / escalation.fired / task.urged）
--   缺省 MERGE 300（§6-11 用户裁定，偏离原仓 IMMEDIATE）；预置规则两族为生产平台资产（非演示数据）
--   ——随迁移链必载（§6-6/§8 门控 = 业务键幂等，非 dev_seed 段）。
-- 种子纪律（§1.2-11 / 原仓 §4.7 前科）：业务唯一键幂等 ON CONFLICT DO NOTHING；不写 id
--   （id 撞主键启动失败前科）；recipient_rules jsonb 形状 = RecipientRuleDef 序列化口径
--   （kotlinx wire：type 小写蛇形判别 + roleKey/orgKey/users/script 驼峰属性）。
--   规则/模板正文占位只取 §2.4.2 载荷键字典 + 事件元数据实有键（未知键宽松渲染保留原样）；
--   nodeKey/defName/urgeCount/rejectRound 等无 K2 取数源键一律剔除（R1 去流程化）。

-- ============================== 表结构 ==============================

CREATE TABLE IF NOT EXISTS kx_msg_channel (
    id                   BIGSERIAL PRIMARY KEY,
    tenant_id            VARCHAR(32)  NOT NULL DEFAULT 'DEFAULT',
    channel_key          VARCHAR(64)  NOT NULL,
    source               VARCHAR(64)  NOT NULL DEFAULT 'CORE',
    name                 VARCHAR(128) NOT NULL,
    default_template_key VARCHAR(64),
    config_schema        JSONB,
    config_ciphertext    TEXT,
    rate_limit_per_min   INT          NOT NULL DEFAULT 0,
    retry_max            INT          NOT NULL DEFAULT 5,
    send_timeout_sec     INT          NOT NULL DEFAULT 60,
    status               VARCHAR(16)  NOT NULL DEFAULT 'ENABLED',
    health_status        VARCHAR(16)  NOT NULL DEFAULT 'UNKNOWN',
    last_health_at       TIMESTAMPTZ,
    version_no           BIGINT       NOT NULL DEFAULT 0,
    create_by            VARCHAR(64)  NOT NULL,
    create_time          TIMESTAMPTZ  NOT NULL,
    update_by            VARCHAR(64)  NOT NULL,
    update_time          TIMESTAMPTZ  NOT NULL
);

CREATE UNIQUE INDEX IF NOT EXISTS uk_msg_channel_key ON kx_msg_channel (channel_key);

CREATE TABLE IF NOT EXISTS kx_msg_template (
    id          BIGSERIAL PRIMARY KEY,
    tenant_id   VARCHAR(32)  NOT NULL DEFAULT 'DEFAULT',
    template_key VARCHAR(64) NOT NULL,
    version     INT          NOT NULL,
    channel_key VARCHAR(64)  NOT NULL,
    title       VARCHAR(255) NOT NULL,
    body        TEXT         NOT NULL,
    status      VARCHAR(16)  NOT NULL DEFAULT 'DRAFT',
    create_by   VARCHAR(64)  NOT NULL,
    create_time TIMESTAMPTZ  NOT NULL,
    update_by   VARCHAR(64)  NOT NULL,
    update_time TIMESTAMPTZ  NOT NULL
);

CREATE UNIQUE INDEX IF NOT EXISTS uk_msg_template_key_version ON kx_msg_template (template_key, version);

CREATE TABLE IF NOT EXISTS kx_msg_rule (
    id                      BIGSERIAL PRIMARY KEY,
    tenant_id               VARCHAR(32)  NOT NULL DEFAULT 'DEFAULT',
    rule_key                VARCHAR(64)  NOT NULL,
    name                    VARCHAR(128) NOT NULL,
    status                  VARCHAR(16)  NOT NULL DEFAULT 'DISABLED',
    event_type              VARCHAR(64)  NOT NULL,
    scope_form_key          VARCHAR(64),
    condition_script        TEXT,
    channel_key             VARCHAR(64)  NOT NULL,
    template_key            VARCHAR(64)  NOT NULL,
    locked_template_version INT,
    recipient_rules         JSONB        NOT NULL,
    cc_rules                JSONB,
    send_mode               VARCHAR(16)  NOT NULL DEFAULT 'IMMEDIATE',
    merge_window_sec        INT,
    version                 INT          NOT NULL DEFAULT 0,
    version_no              BIGINT       NOT NULL DEFAULT 0,
    create_by               VARCHAR(64)  NOT NULL,
    create_time             TIMESTAMPTZ  NOT NULL,
    update_by               VARCHAR(64)  NOT NULL,
    update_time             TIMESTAMPTZ  NOT NULL
);

CREATE UNIQUE INDEX IF NOT EXISTS uk_msg_rule_key ON kx_msg_rule (rule_key);
CREATE INDEX IF NOT EXISTS idx_msg_rule_status_event ON kx_msg_rule (status, event_type);

-- ============================== 预置种子（渠道 + 17 模板 + 17 规则） ==============================

-- 渠道：in-site 站内信（唯一 core 内置渠道 D12；C-36 默认模板接线 tpl-fallback）
INSERT INTO kx_msg_channel
    (tenant_id, channel_key, source, name, default_template_key, rate_limit_per_min, retry_max,
     send_timeout_sec, status, health_status, version_no, create_by, create_time, update_by, update_time)
VALUES
    ('DEFAULT', 'in-site', 'CORE', '站内信', 'tpl-fallback', 0, 5, 60, 'ENABLED', 'OK', 1,
     'seed', now(), 'seed', now())
ON CONFLICT (channel_key) DO NOTHING;

-- 模板 17 条（PUBLISHED v1；渠道差异化各建各的——现役全 in-site）
INSERT INTO kx_msg_template
    (tenant_id, template_key, version, channel_key, title, body, status, create_by, create_time, update_by, update_time)
VALUES
    ('DEFAULT', 'tpl-fallback', 1, 'in-site',
     '流程通知：{{eventType}}',
     '您的单据 {{businessKey}} 有一条流程通知（事件 {{eventType}}），请登录平台查看详情。',
     'PUBLISHED', 'seed', now(), 'seed', now()),
    ('DEFAULT', 'tpl-task-assigned', 1, 'in-site',
     '待办指派：{{taskName}}',
     '您有一条新的待办任务「{{taskName}}」（单号 {{businessKey}}），请及时处理。',
     'PUBLISHED', 'seed', now(), 'seed', now()),
    ('DEFAULT', 'tpl-wo-deadline-urge', 1, 'in-site',
     '截止催办：{{title}}',
     '工单 {{businessKey}}（{{title}}）即将到达截止时间（{{deadlineAt}}），请尽快处理。',
     'PUBLISHED', 'seed', now(), 'seed', now()),
    ('DEFAULT', 'tpl-wo-overdue', 1, 'in-site',
     '工单超期：{{title}}',
     '工单 {{businessKey}}（{{title}}）已超过截止时间，请立即处理或提交延期申请。',
     'PUBLISHED', 'seed', now(), 'seed', now()),
    ('DEFAULT', 'tpl-extension-pending', 1, 'in-site',
     '延期申请待审批：{{title}}',
     '工单 {{businessKey}}（{{title}}）有一条延期申请待您审批。',
     'PUBLISHED', 'seed', now(), 'seed', now()),
    ('DEFAULT', 'tpl-extension-result', 1, 'in-site',
     '延期审批结果：{{title}}',
     '您提交的工单 {{businessKey}}（{{title}}）延期申请已有审批结论，请查看详情。',
     'PUBLISHED', 'seed', now(), 'seed', now()),
    ('DEFAULT', 'tpl-tto-breach', 1, 'in-site',
     '签收超时：{{businessKey}}',
     '单据 {{businessKey}} 已超过签收时限，请尽快签收处理。',
     'PUBLISHED', 'seed', now(), 'seed', now()),
    ('DEFAULT', 'tpl-ttr-breach', 1, 'in-site',
     '解决超时：{{title}}',
     '工单 {{businessKey}}（{{title}}）已超过解决时限（TTR 越限），请立即处理。',
     'PUBLISHED', 'seed', now(), 'seed', now()),
    ('DEFAULT', 'tpl-escalation-fired', 1, 'in-site',
     '升级提醒',
     '工单 {{businessKey}} 触发升级链档位（第 {{tierIndex}} 档，动作 {{action}}），请及时处置。',
     'PUBLISHED', 'seed', now(), 'seed', now()),
    ('DEFAULT', 'tpl-task-flow-entered', 1, 'in-site',
     '流程流转：{{taskName}}',
     '您的单据 {{businessKey}} 已流转到节点「{{taskName}}」，正在等待处理。',
     'PUBLISHED', 'seed', now(), 'seed', now()),
    ('DEFAULT', 'tpl-task-claimed', 1, 'in-site',
     '已签收：{{taskName}}',
     '单号 {{businessKey}} 的「{{taskName}}」已由 {{assignee}} 签收处理。',
     'PUBLISHED', 'seed', now(), 'seed', now()),
    ('DEFAULT', 'tpl-task-completed', 1, 'in-site',
     '节点已办结：{{taskName}}',
     '单号 {{businessKey}} 的「{{taskName}}」已由 {{assignee}} 办理完成，流程继续流转。',
     'PUBLISHED', 'seed', now(), 'seed', now()),
    ('DEFAULT', 'tpl-document-created', 1, 'in-site',
     '申请已受理：{{title}}',
     '您提交的「{{title}}」（单号 {{businessKey}}）已受理，可在「我的单据」跟踪进展。',
     'PUBLISHED', 'seed', now(), 'seed', now()),
    ('DEFAULT', 'tpl-document-concluded', 1, 'in-site',
     '单据已办结',
     '您的「{{title}}」（单号 {{businessKey}}）已全部办结。',
     'PUBLISHED', 'seed', now(), 'seed', now()),
    ('DEFAULT', 'tpl-task-urged', 1, 'in-site',
     '催办提醒：{{taskName}}',
     '单号 {{businessKey}} 的任务「{{taskName}}」已被催办，请尽快处理。',
     'PUBLISHED', 'seed', now(), 'seed', now()),
    ('DEFAULT', 'tpl-dispatch-assigned', 1, 'in-site',
     '任务分派',
     '单号 {{businessKey}} 的新任务已分派给您，请及时处理。',
     'PUBLISHED', 'seed', now(), 'seed', now()),
    ('DEFAULT', 'tpl-dispatch-cc', 1, 'in-site',
     '抄送知会',
     '单号 {{businessKey}} 有一条分派抄送知会，请知悉。',
     'PUBLISHED', 'seed', now(), 'seed', now())
ON CONFLICT (template_key, version) DO NOTHING;

-- 规则 17 条（ENABLED + 锁定 v1 = 已发布态直接落——事件源缺位期零触发休眠；
-- 催办/超时族六条 MERGE 300 风暴抑制，其余 IMMEDIATE）
INSERT INTO kx_msg_rule
    (tenant_id, rule_key, name, status, event_type, scope_form_key, condition_script, channel_key,
     template_key, locked_template_version, recipient_rules, cc_rules, send_mode, merge_window_sec,
     version, version_no, create_by, create_time, update_by, update_time)
VALUES
    -- SLA 族四条
    ('DEFAULT', 'default-wo-deadline-urge', '工单截止催办（预置）', 'ENABLED', 'workorder.deadline.urge',
     NULL, NULL, 'in-site', 'tpl-wo-deadline-urge', 1,
     '[{"type":"initiator"},{"type":"task_assignee"}]'::jsonb, NULL, 'MERGE', 300, 1, 1, 'seed', now(), 'seed', now()),
    ('DEFAULT', 'default-wo-overdue', '工单超期提醒（预置）', 'ENABLED', 'workorder.overdue',
     NULL, NULL, 'in-site', 'tpl-wo-overdue', 1,
     '[{"type":"initiator"},{"type":"dispatch_result","roleKey":"handler"}]'::jsonb, NULL, 'MERGE', 300, 1, 1, 'seed', now(), 'seed', now()),
    ('DEFAULT', 'default-extension-pending', '延期申请待审批（预置）', 'ENABLED', 'extension.request.pending',
     NULL, NULL, 'in-site', 'tpl-extension-pending', 1,
     '[{"type":"dispatch_result","roleKey":"approver"}]'::jsonb, NULL, 'IMMEDIATE', NULL, 1, 1, 'seed', now(), 'seed', now()),
    ('DEFAULT', 'default-extension-result', '延期审批结果（预置）', 'ENABLED', 'extension.request.result',
     NULL, NULL, 'in-site', 'tpl-extension-result', 1,
     '[{"type":"initiator"}]'::jsonb, NULL, 'IMMEDIATE', NULL, 1, 1, 'seed', now(), 'seed', now()),
    -- SLA 越限/升级族三条
    ('DEFAULT', 'default-tto-breach', '签收超时提醒（预置）', 'ENABLED', 'sla.tto.breach',
     NULL, NULL, 'in-site', 'tpl-tto-breach', 1,
     '[{"type":"task_candidates"}]'::jsonb, NULL, 'MERGE', 300, 1, 1, 'seed', now(), 'seed', now()),
    ('DEFAULT', 'default-ttr-breach', '解决超时提醒（预置）', 'ENABLED', 'sla.ttr.breach',
     NULL, NULL, 'in-site', 'tpl-ttr-breach', 1,
     '[{"type":"initiator"},{"type":"dispatch_result","roleKey":"handler"}]'::jsonb, NULL, 'MERGE', 300, 1, 1, 'seed', now(), 'seed', now()),
    ('DEFAULT', 'default-escalation-fired', '升级链档位触发（预置）', 'ENABLED', 'escalation.tier.fired',
     NULL, NULL, 'in-site', 'tpl-escalation-fired', 1,
     '[{"type":"task_candidates"}]'::jsonb, NULL, 'MERGE', 300, 1, 1, 'seed', now(), 'seed', now()),
    -- 节点生命周期族 + 演示（task.*/task.urged 事件源随任务面批到位激活）
    ('DEFAULT', 'demo-task-assigned', '待办指派通知（演示）', 'ENABLED', 'task.created',
     NULL, NULL, 'in-site', 'tpl-task-assigned', 1,
     '[{"type":"task_assignee"},{"type":"task_candidates"}]'::jsonb, NULL, 'IMMEDIATE', NULL, 1, 1, 'seed', now(), 'seed', now()),
    ('DEFAULT', 'default-node-task-created-initiator', '节点流转通知发起人（预置）', 'ENABLED', 'task.created',
     NULL, NULL, 'in-site', 'tpl-task-flow-entered', 1,
     '[{"type":"initiator"}]'::jsonb, NULL, 'IMMEDIATE', NULL, 1, 1, 'seed', now(), 'seed', now()),
    ('DEFAULT', 'default-node-dispatch-assigned', '节点分派通知处理人（预置）', 'ENABLED', 'dispatch.completed',
     NULL, NULL, 'in-site', 'tpl-dispatch-assigned', 1,
     '[{"type":"dispatch_result","roleKey":"handler"}]'::jsonb, NULL, 'IMMEDIATE', NULL, 1, 1, 'seed', now(), 'seed', now()),
    ('DEFAULT', 'default-node-task-claimed', '节点签收通知发起人（预置）', 'ENABLED', 'task.claimed',
     NULL, NULL, 'in-site', 'tpl-task-claimed', 1,
     '[{"type":"initiator"}]'::jsonb, NULL, 'IMMEDIATE', NULL, 1, 1, 'seed', now(), 'seed', now()),
    ('DEFAULT', 'default-node-task-completed', '节点办结通知发起人（预置）', 'ENABLED', 'task.completed',
     NULL, NULL, 'in-site', 'tpl-task-completed', 1,
     '[{"type":"initiator"}]'::jsonb, NULL, 'IMMEDIATE', NULL, 1, 1, 'seed', now(), 'seed', now()),
    ('DEFAULT', 'default-document-created', '发起受理确认（预置）', 'ENABLED', 'document.created',
     NULL, NULL, 'in-site', 'tpl-document-created', 1,
     '[{"type":"initiator"}]'::jsonb, NULL, 'IMMEDIATE', NULL, 1, 1, 'seed', now(), 'seed', now()),
    ('DEFAULT', 'default-document-concluded', '办结通知发起人（预置）', 'ENABLED', 'document.concluded',
     NULL, NULL, 'in-site', 'tpl-document-concluded', 1,
     '[{"type":"initiator"}]'::jsonb, NULL, 'IMMEDIATE', NULL, 1, 1, 'seed', now(), 'seed', now()),
    ('DEFAULT', 'default-node-task-urged', '催办通知处理人（预置）', 'ENABLED', 'task.urged',
     NULL, NULL, 'in-site', 'tpl-task-urged', 1,
     '[{"type":"task_assignee"},{"type":"task_candidates"}]'::jsonb, NULL, 'MERGE', 300, 1, 1, 'seed', now(), 'seed', now()),
    -- 转派 / 抄送（§11-10 起步即闭合——dispatch.reassigned/cc 规则面接入）
    ('DEFAULT', 'default-dispatch-reassigned', '转派通知处理人（预置）', 'ENABLED', 'dispatch.reassigned',
     NULL, NULL, 'in-site', 'tpl-dispatch-assigned', 1,
     '[{"type":"task_assignee"}]'::jsonb, NULL, 'IMMEDIATE', NULL, 1, 1, 'seed', now(), 'seed', now()),
    ('DEFAULT', 'default-dispatch-cc', '分派抄送知会（预置）', 'ENABLED', 'dispatch.cc',
     NULL, NULL, 'in-site', 'tpl-dispatch-cc', 1,
     '[{"type":"dispatch_result","roleKey":"cc"}]'::jsonb, NULL, 'IMMEDIATE', NULL, 1, 1, 'seed', now(), 'seed', now())
ON CONFLICT (rule_key) DO NOTHING;
