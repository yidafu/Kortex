-- dev 演示种子段（号段 V900+：恒在平台域与 UWOC 段全部 DDL 之后应用）。
-- 文件名描述段 dev_seed_ 起头 = 门控位：kortex.migration.dev-seed 缺省 false 时 MigrationRunner 整体跳过
-- 〔不应用、不记历史表〕，IT / 生产不载；开闸（env KORTEX_MIGRATION_DEVSEED=true）时随正常序应用。
-- 幂等纪律：全部 INSERT ... ON CONFLICT DO NOTHING / CREATE TABLE IF NOT EXISTS + setval 对齐 identity 序列，
-- 重复应用零报错零重复，与手工搭过的同键演示数据共存（已存在行原样保留，不覆盖）。

-- 人员组织演示种子（W4 落位口径，原 V13）。
-- 种子内容（最小集）：根公司 1（org_key = kortex2-demo-company）+ 部门 2 + 班组树 1 + 班组 1 +
-- 人员 3（覆盖 ACTIVE / LEAVE 态）+ 角色 2。
-- ⚠ 演示人员 demo-alice（onDuty）等行是流程审批种子（FlowApprovalSeed）与 E2E 待办链的取人来源，
--   删本文件即断那条链。

-- 根公司（COMPANY 可作根——层级矩阵口径）
INSERT INTO kx_org_unit (id, org_key, name, org_type, parent_id, path, sort_order, status, create_by, create_time, update_by, update_time)
VALUES (1, 'kortex2-demo-company', '演示集团总公司', 'COMPANY', NULL, '/kortex2-demo-company/', 0, 'ENABLED', 'seed', now(), 'seed', now());

-- 部门 2
INSERT INTO kx_org_unit (id, org_key, name, org_type, parent_id, path, sort_order, status, create_by, create_time, update_by, update_time)
VALUES (2, 'demo-dispatch-dept', '调度受理部', 'DEPT', 1, '/kortex2-demo-company/demo-dispatch-dept/', 1, 'ENABLED', 'seed', now(), 'seed', now());
INSERT INTO kx_org_unit (id, org_key, name, org_type, parent_id, path, sort_order, status, create_by, create_time, update_by, update_time)
VALUES (3, 'demo-field-dept', '现场处置部', 'DEPT', 1, '/kortex2-demo-company/demo-field-dept/', 2, 'ENABLED', 'seed', now(), 'seed', now());

-- 班组树 1 + 班组 1（树头例外形态：CREW 无行政父 + crew_tree_key 非空）
INSERT INTO kx_crew_tree (id, tree_key, name, description, status, version_no, deleted, create_by, create_time, update_by, update_time)
VALUES (1, 'demo-night-shift-tree', '夜班值守班组树', 'dev 演示班组树', 'ENABLED', 0, FALSE, 'seed', now(), 'seed', now());
INSERT INTO kx_org_unit (id, org_key, name, org_type, parent_id, path, crew_tree_key, sort_order, status, create_by, create_time, update_by, update_time)
VALUES (4, 'demo-night-crew', '夜班一组', 'CREW', NULL, '/demo-night-crew/', 'demo-night-shift-tree', 3, 'ENABLED', 'seed', now(), 'seed', now());

-- 人员 3（ACTIVE ×2 + LEAVE ×1——LEAVE 覆盖代理/安全网演示态）
INSERT INTO kx_person (id, username, employee_no, name, status, version_no, create_by, create_time, update_by, update_time)
VALUES (1, 'demo-alice', 'D-0001', '演示·调度员甲', 'ACTIVE', 0, 'seed', now(), 'seed', now());
INSERT INTO kx_person (id, username, employee_no, name, status, version_no, create_by, create_time, update_by, update_time)
VALUES (2, 'demo-bob', 'D-0002', '演示·处置人乙', 'ACTIVE', 0, 'seed', now(), 'seed', now());
INSERT INTO kx_person (id, username, employee_no, name, status, version_no, create_by, create_time, update_by, update_time)
VALUES (3, 'demo-carol', 'D-0003', '演示·休假人丙', 'LEAVE', 0, 'seed', now(), 'seed', now());

-- 角色 2
INSERT INTO kx_role (id, role_key, name, description, status, deleted, create_by, create_time, update_by, update_time)
VALUES (1, 'demo-dispatcher', '演示·调度岗', 'dev 种子角色：调度受理', 'ENABLED', FALSE, 'seed', now(), 'seed', now());
INSERT INTO kx_role (id, role_key, name, description, status, deleted, create_by, create_time, update_by, update_time)
VALUES (2, 'demo-handler', '演示·处置岗', 'dev 种子角色：现场处置', 'ENABLED', FALSE, 'seed', now(), 'seed', now());

-- identity 序列对齐（显式 id 插入不推进序列——setval 防后继自增行撞种 id）
SELECT setval(pg_get_serial_sequence('kx_org_unit', 'id'), (SELECT max(id) FROM kx_org_unit));
SELECT setval(pg_get_serial_sequence('kx_crew_tree', 'id'), (SELECT max(id) FROM kx_crew_tree));
SELECT setval(pg_get_serial_sequence('kx_person', 'id'), (SELECT max(id) FROM kx_person));
SELECT setval(pg_get_serial_sequence('kx_role', 'id'), (SELECT max(id) FROM kx_role));
