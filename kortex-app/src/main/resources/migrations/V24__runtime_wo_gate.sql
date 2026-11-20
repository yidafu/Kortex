-- V24 中后置审批闸（表单域核心设计 §4.11.13——todo 11 P0-1 批）：闸位行载体 kx_wo_gate_instance。
-- 三条红线（C-1）：①六态不扩——闸位不是状态，kx_work_order 零改动；②工单不建流程实例——闸位审批
-- = 流程域 BPMN 审批模板实例，流程域零新表零新概念；③不建通用场外审批聚合表——闸位行是工单侧
-- 域内表（kortex-runtime）。
-- 闸位行状态机（与工单状态机解耦）：IN_FLIGHT → APPROVED / REJECTED / WITHDRAWN / ABANDONED；
-- 终态出边为零（不可复活，历史只增）。
-- 不变式 1（同闸位在途唯一）= 部分唯一索引 uk_wo_gate_inflight (business_key, gate)
-- WHERE status='IN_FLIGHT'（uk_flow_join_active 同型——流程域先例）；并发重复发起 23505 → 40929。
-- 引擎键定案（§4.11.13-九补全一）：PRE 闸 approval_instance_id = 工单 businessKey；中后置闸 =
-- {businessKey}::G::{gateId}（gateId = 本表 id，ULID 字符串主键）——合成键互异使
-- uk_flow_business_key「同键一实例」语义保持且多闸位并存合法。
-- 时间列一律 timestamptz（D42）；审计四件套 = AuditColumns。

CREATE TABLE kx_wo_gate_instance (
    id                  VARCHAR(32)  NOT NULL,
    business_key        VARCHAR(64)  NOT NULL,
    gate                VARCHAR(16)  NOT NULL,
    def_key             VARCHAR(128) NOT NULL,
    approval_instance_id VARCHAR(128) NOT NULL,
    submit_doc_version  INTEGER      NOT NULL,
    request_payload     JSONB,
    status              VARCHAR(16)  NOT NULL,
    decided_by          VARCHAR(64),
    decided_at          TIMESTAMPTZ,
    comment             VARCHAR(2000),
    create_by           VARCHAR(64)  NOT NULL,
    create_time         TIMESTAMPTZ  NOT NULL,
    update_by           VARCHAR(64)  NOT NULL,
    update_time         TIMESTAMPTZ  NOT NULL,
    PRIMARY KEY (id)
);

CREATE UNIQUE INDEX uk_wo_gate_inflight ON kx_wo_gate_instance (business_key, gate) WHERE status = 'IN_FLIGHT';
CREATE UNIQUE INDEX uk_wo_gate_approval_instance ON kx_wo_gate_instance (approval_instance_id);
CREATE INDEX idx_wo_gate_business ON kx_wo_gate_instance (business_key, create_time);
