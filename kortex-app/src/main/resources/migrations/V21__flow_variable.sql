-- V21: kx_flow_variable 流程实例变量面（D2 写回真实化批——TaskAssignmentPort.setVariables 落点；
-- 分派写回四通道之①流程变量，2026-11-17）
--
-- 背景：TaskAssignmentPort 起步 = NoOp 降级形态（写回仅留痕）。D2 批真实适配器 FlowTaskAssignmentAdapter
-- 绑定 kx_flow_task（§7-8 裁定——任务面唯一表），流程变量通道在流程域此表落位：实例作用域键值对，
-- upsert 覆盖写。消费方 = 分派 OutcomeWriter（键面 dispatch_<role>_assignees）与后续网关条件/
-- 重解析 ruleInputs 的变量回读。
--
-- 值载体 = JSONB（List<String> / 标量 / 嵌套结构通用）；无审计列（内核态面——执行态四表同款
-- 豁免口径，写面无 actor 上下文）。

CREATE TABLE kx_flow_variable (
    instance_id VARCHAR(64)  NOT NULL,
    var_key     VARCHAR(128) NOT NULL,
    var_value   JSONB        NOT NULL,
    updated_at  TIMESTAMPTZ  NOT NULL DEFAULT now(),
    PRIMARY KEY (instance_id, var_key)
);
