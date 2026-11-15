-- V19: 流程定义最小草稿轴（R15-3——流程表单设计核心设计 §5/§11.4：流程图草稿走
--       PUT /process-definitions/{defKey}/draft，节点绑定/分派 kortex:formBinding·kortex:dispatch
--       moddle 扩展的唯一草稿源；发布读通道草稿优先、回落最新已发布版本 bpmn_xml）。
-- 增列：kx_process_def.draft_xml（草稿 BPMN XML 全文，NULL = 无草稿——回落已发布版本）/
--       kx_process_def.draft_version_no（草稿乐观锁 CAS 计数器，NOT NULL DEFAULT 0——首存携带 0，
--       失配 40980 PROC_DRAFT_CONFLICT；行级既有 version_no 为定义态 CAS，两计数器正交不互扰）。
--
-- 列集定式核对（与 kortex-flow domain/table ProcessDefTable 逐列人工对照——Exposed Migrations diff
-- 工具挂账基建批，本文件手写 SQL 人工审核即权威）：
-- * 草稿列非审计面（draft_xml 无审计四件套伴随——草稿 = 可覆盖工作面，审计走 kx_op_log 写路径面；
--   时间列纪律 timestamptz（D42）不受影响——本迁移零时间列）；
-- * draft_version_no NOT NULL DEFAULT 0——存量行零回填成本，CAS 语义从 0 起算与表组草稿同款口径。
-- 回滚：只增列；回滚 = 停用草稿轴（草稿列随表保留无破坏——DROP COLUMN draft_xml, draft_version_no
--   即可，草稿数据不迁移；一期草稿为工作面非审计资产，可直接弃置）。

ALTER TABLE kx_process_def ADD COLUMN draft_xml TEXT;
ALTER TABLE kx_process_def ADD COLUMN draft_version_no BIGINT NOT NULL DEFAULT 0;
