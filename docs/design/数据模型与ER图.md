# Kortex2 数据模型与 ER 图

> 生成口径：本文以 `kortex-app/src/main/resources/migrations/` 合并链（本检出 Kortex 段 V1–V10 + dev 种子段 V900/V901，共 12 个脚本）的物理 DDL 为唯一事实源（73 张平台自有表 = `kx_*`）；**执行器 = Liquibase**（`db.changelog-master.yaml` 逐条 `sqlFile` 登记、changelog 内零 DDL，历史表 `kx_database_changelog`）。上游同步包另有 UWOC 段 V200–V202 / V206，**本检出未引入**（§6.7 保留为扩展口径）。与 `modules/**/domain/table/*Tables.kt` 的 Exposed 映射双源一致；运行业务表（动态表）以表建模器快照为准。
> 读法：§1–§5 = 模型层（域划分、ER 图、关系字典、链路契约）；§6 = 物理数据字典（逐表逐列，可当查询手册）；§7–§9 = 迁移演进、未落表面与维护方式。
> 本文档不替代各域《核心设计》——表级裁定理由以域文档与迁移脚本注释为准，这里只做数据面横切汇总。

## 1. 模型总览

### 1.1 两类数据表

Kortex2 的持久化面由两类表构成，治理方式完全不同：

| 类别                     | 数量           | 产生方式                                     | 结构权威                                                     | 典型表                                        |
| ------------------------ | -------------- | -------------------------------------------- | ------------------------------------------------------------ | --------------------------------------------- |
| **平台自有表**           | 73             | 迁移脚本静态建表（本检出 V1–V10）            | Kotlin Exposed `Table` 对象（迁移 SQL 为人工审核产物）       | `kx_work_order`、`kx_flow_task`、`kx_person`  |
| **运行业务表**（动态表） | 按表单发布增长 | 表建模器审核通过后由 DDL 网关 `CREATE TABLE` | `kx_table_registry.structure_def` + `kx_schema_version` 快照 | `wo_remote_meter_alarm`、`wo_abnormal_report` |

动态表不进迁移链，结构演进走「表结构先行」白名单变更（`CREATE_TABLE` / `ADD_COLUMN` / `CREATE_INDEX` / `ALTER_COL_TYPE`，只增不删）；每一版结构在 `kx_schema_version` 留不可变快照，表单发布时锁定的「表结构版本集」即引用这些快照。动态表以 `business_key` 与工单主表 1:1 关联，系统列（`id` / `business_key` / 审计四件套）由块生成器跳过、不生成表单字段行。

### 1.2 数据域与表量

| 数据域                 | 所属模块                      | 表数 | 表                                                                                                                                                                                                                                                                                              |
| ---------------------- | ----------------------------- | ---- | ----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| 表单设计域             | `kortex-design`               | 15   | 表结构 6（`kx_table_registry` / `kx_schema_plan` / `kx_schema_change` / `kx_schema_version` / `kx_ddl_change_log` / `kx_form_field_binding`）+ 表单 6（`kx_form_def` / `kx_form_field` / `kx_form_layout` / `kx_form_version` / `kx_form_widget` / `kx_form_table_group`）+ 字典 2 + 工单类型 1 |
| 工单运行态域           | `kortex-runtime`              | 8    | `kx_work_order` / `kx_wo_transition` / `kx_wo_handle_record` / `kx_wo_pool` / `kx_wo_extension` / `kx_form_data_version` / `kx_wo_draft` / `kx_wo_gate_instance`                                                                                                                                |
| 流程域                 | `kortex-flow`                 | 14   | 定义 3 + 执行态 5（含 `kx_flow_variable`）+ 历史 4 + 发布 2                                                                                                                                                                                                                                     |
| 分派域                 | `kortex-dispatch`             | 7    | 规则 / 决策 / 轮询 / 分派器状态 / 区域列表 / 地理区域 / 区域组织映射                                                                                                                                                                                                                            |
| SLA 域                 | `kortex-sla`                  | 6    | 策略 / 升级链 / 工单时钟 / 催办 / 升级执行 / 任务时钟                                                                                                                                                                                                                                           |
| 人员组织域             | `kortex-workforce`            | 9    | 组织 / 班组 / 人员 / 挂靠 / 技能 / 角色 / 人员角色 / 代理 / 负载                                                                                                                                                                                                                                |
| 消息通知域             | `kortex-message`              | 9    | 事件发件箱 / 渠道 / 模板 / 规则 / 待发消息 / 死信 / 发送日志 / 站内信 / 渠道探活                                                                                                                                                                                                                |
| 平台横切 · 接入 · 审计 | `common` / `intake` / `audit` | 5    | 表单数据变更 / 幂等记录 / 接入凭证 / 操作日志 / 操作明细                                                                                                                                                                                                                                        |

合计 **73 张平台自有表**。统计报表域与排班值班域已立项但当前零落表（见 §8）。

### 1.3 核心实体

不追求罗列全部 73 张表，先抓住贯穿全系统的 17 个实体。其余表都是这些实体的从属、日志或配置扩展。

| 实体         | 物理表                 | 角色                                                  | 关键标识                                |
| ------------ | ---------------------- | ----------------------------------------------------- | --------------------------------------- |
| 表单定义     | `kx_form_def`          | 表单聚合根                                            | `form_key`                              |
| 表单发布版本 | `kx_form_version`      | 发布快照（不可变），锁定字段 + 布局 + 表结构版本集    | `form_key + version`                    |
| 表注册中心   | `kx_table_registry`    | 物理表目录与当前结构版本                              | `table_name`                            |
| 表结构版本   | `kx_schema_version`    | 已执行结构快照（不可变）                              | `table_name + version`                  |
| 工单         | `kx_work_order`        | 单据聚合根，六态状态机                                | `business_key`                          |
| 工单迁移日志 | `kx_wo_transition`     | 状态迁移的只追加审计权威                              | `business_key + seq`                    |
| 人员办理台账 | `kx_wo_handle_record`  | 人 + 动作 + 工单的只追加台账（我经手历史 / 人员统计） | `event_id`；`actor_key + occurred_at`   |
| 表单数据版本 | `kx_form_data_version` | docVersion 级数据树快照                               | `business_key + doc_version`            |
| 流程定义     | `kx_process_def`       | 流程聚合根（含草稿轴）                                | `process_def_key`                       |
| 流程版本     | `kx_process_version`   | BPMN XML + 编译 IR（发布后不可变）                    | `process_def_key + version`             |
| 流程执行     | `kx_flow_execution`    | 执行树 / token，根行即实例头                          | `instance_id`；根行 `business_key` 唯一 |
| 流程任务     | `kx_flow_task`         | 人工任务（审批/办理）                                 | `id`（行号序列）                        |
| 联合发布快照 | `kx_flow_form_release` | 表单 × 流程 × 表组 × 节点绑定的联合定版               | `release_id`                            |
| 分派决策     | `kx_dispatch_decision` | 只追加决策日志（命中链、候选、最终人）                | `id`；`business_key`                    |
| 工单时钟     | `kx_wo_deadline`       | SLA 投影（截止/首响/催办/越限/结论）                  | `business_key`（1:1）                   |
| 任务时钟     | `kx_task_deadline`     | TTO 签收时限与停留段                                  | `task_id`（1:1）                        |
| 人员         | `kx_person`            | 组织人员主数据（actor 权威）                          | `username`                              |

### 1.4 建模约定

全仓表结构遵守同一套列定式（源自 `AGENTS.md`「表组合 / Repository + 事务」与各域 §2.3.1 通用列条款）：

| 面         | 约定                                                                           | 落点 / 说明                                                                                                                                 |
| ---------- | ------------------------------------------------------------------------------ | ------------------------------------------------------------------------------------------------------------------------------------------- |
| 主键       | `BIGINT GENERATED BY DEFAULT AS IDENTITY` 或 `BIGSERIAL`；少数用业务字符串主键 | `kx_flow_form_release.release_id`、`kx_wo_gate_instance.id`（ULID）；`kx_op_log` / `kx_op_detail` 用 `(id, create_time)` 复合主键做分区预留 |
| 业务键     | 对外一律字符串业务键，代理主键不外露                                           | `business_key`、`form_key`、`process_def_key`、`instance_id`、`rule_key`                                                                    |
| 审计四件套 | `create_by` / `create_time` / `update_by` / `update_time`，混合 `AuditColumns` | 只追加表与执行态内核表豁免（无更新语义）                                                                                                    |
| 租户       | `tenant_id VARCHAR(32) NOT NULL DEFAULT 'DEFAULT'`，预留不建隔离查询           | 运行规模假设裁定：单库单租户                                                                                                                |
| 乐观锁     | 可变配置表用 `version_no`（读后写 CAS，`expected + 1`）                        | 执行态内核表用 `rev`（同一语义位）                                                                                                          |
| 时间       | 一律 `timestamptz` + `OffsetDateTime`（D42，naive TIMESTAMP 实测差 8h）        | 无 `timestamp` / `date` 列                                                                                                                  |
| 枚举       | `varchar` 无 `CHECK`，加值免 DDL；值域权威 = 就近 Kotlin enum                  | 状态列尤其如此                                                                                                                              |
| 可变结构   | `JSONB` 承载快照 / 步骤 / 载荷 / 规则 / 候选集                                 | `structure_def`、`steps_json`、`snapshot`、`recipient_rules`                                                                                |
| 物理外键   | **零 `FOREIGN KEY`**：关系由应用层保证，ER 图关系全部是逻辑关系                | 见下方说明                                                                                                                                  |
| 删除       | 配置资产用 `deleted` 逻辑删；日志/历史/快照只追加不删                          | `kx_form_def.deleted`、`kx_role.deleted`                                                                                                    |
| 索引       | 显式命名（`uk_` / `idx_` / `uq_`）；部分唯一索引承载业务不变式                 | `uk_wo_extension_pending`、`uk_wo_gate_inflight`、`uk_person_org_primary`                                                                   |

**为什么没有物理外键**：① 动态表在运行期创建，无法进静态迁移与 FK 依赖图；② 域模块之间禁止编译期依赖，跨域引用只能是契约化业务键；③ 迁移链「只增不删」且禁止级联，FK 的 `ON DELETE` 语义与审计/历史只追加冲突；④ 高并发命令面（工单状态机、流程内核）需要避免跨表锁放大。代价是引用完整性由服务层与测试保证——ER 图中的每条边都应在 §4 关系字典里能查到归属与约束方式。

## 2. 全局 ER 图

只画跨域主干：配置面（表单/流程定版）→ 运行面（工单/流程/分派/SLA）→ 旁路（事件/审计）。9 个实体覆盖三条主线，域内细节见 §3，完整表集见 §6。

```mermaid
erDiagram
    kx_form_version ||--o{ kx_work_order : "发起快照"
    kx_flow_form_release ||--o{ kx_flow_execution : "release_id 钉版"
    kx_flow_form_release |o--o{ kx_work_order : "dispatch_release_id 钉版"
    kx_flow_form_release |o--o{ kx_work_order : "flow_release_id 钉版（闸位共读）"
    kx_work_order ||--|| kx_wo_deadline : "SLA 投影"
    kx_work_order ||--o{ kx_wo_transition : "状态迁移"
    kx_work_order ||--o{ kx_flow_execution : "审批实例"
    kx_flow_execution ||--o{ kx_flow_task : "任务"
    kx_work_order ||--o{ kx_dispatch_decision : "分派决策"
    kx_work_order ||--o{ kx_outbox_event : "领域事件"

    kx_form_version {
        bigint id PK
        varchar form_key
        int version
        jsonb snapshot
    }
    kx_flow_form_release {
        varchar release_id PK
        varchar form_key
        varchar process_def_key
        int release_version
        jsonb table_versions
        varchar ir_hash
    }
    kx_work_order {
        bigint id PK
        varchar business_key UK
        varchar form_key
        int form_version
        varchar status
    }
    kx_wo_transition {
        bigint id PK
        varchar business_key
        bigint seq
        varchar to_status
        varchar event_id
    }
    kx_wo_deadline {
        bigint id PK
        varchar business_key UK
        timestamptz deadline_at
        varchar conclusion
    }
    kx_flow_execution {
        bigint id PK
        varchar instance_id
        varchar business_key
        varchar release_id
        varchar state
    }
    kx_flow_task {
        bigint id PK
        varchar instance_id
        varchar business_key
        varchar node_key
        varchar state
    }
    kx_dispatch_decision {
        bigint id PK
        varchar business_key
        varchar primary_rule_key
        jsonb final_assignees_json
    }
    kx_outbox_event {
        bigint id PK
        varchar event_id UK
        varchar event_type
        varchar business_key
        varchar status
    }
```

三条主线的读法：

1. **配置定版线**：`kx_form_def` → `kx_form_field` / `kx_form_layout` → `kx_form_version` →（与流程版本一起）`kx_flow_form_release` + `kx_node_binding`。发布后快照不可变，运行态只按 `form_key + form_version` / `release_id` 引用。
2. **单据运行线**：`kx_work_order.business_key` 是全系统单据主键，向下串起 `kx_wo_transition`、`kx_wo_handle_record`、`kx_form_data_version`、`kx_wo_deadline`、`kx_dispatch_decision`、`kx_flow_execution`、`kx_outbox_event`、`kx_op_log` 与动态表行。
3. **流程执行线**：`instance_id` 是流程实例内唯一键，`kx_flow_execution`（树）→ `kx_flow_activity_inst`（活动）→ `kx_flow_task`（任务）→ `kx_flow_job`（作业），历史三表与转移日志按 `instance_id` 只追加。

## 3. 分域 ER 图

> 图例：`||--o{` = 1:N，`||--||` = 1:1，`}o--||` = N:1，`|o--o{` = 0..1:N。**所有关系线均为逻辑关系**（库内无 `FOREIGN KEY`），实现约束见 §4。
> 为控制图宽、保证可读性，每个域按「主体 / 附属」或「资产 / 运行」拆成 1–2 张图；图中只保留关键列，完整列集见 §6 数据字典。

### 3.1 表单设计域 · 表结构建模

表结构子域把「建模定义」与「已执行结构」分置：`kx_table_registry.structure_def` 是可编辑定义，`kx_schema_version.structure_snapshot` 是执行后的不可变快照；所有变更先成 `kx_schema_plan`（状态机）+ `kx_schema_change`（白名单变更集与回滚 SQL）。`kx_ddl_change_log` 是独立台账（成功失败都落行），不参与关系图。

```mermaid
erDiagram
    kx_table_registry ||--o{ kx_schema_plan : "变更方案"
    kx_schema_plan ||--o{ kx_schema_change : "变更明细"
    kx_table_registry ||--o{ kx_schema_version : "结构版本"
    kx_table_registry ||--o{ kx_form_field_binding : "列绑定"
    kx_form_def ||--o{ kx_form_field_binding : "字段绑定"
    kx_form_field_binding }o--|| kx_form_field : "表单字段"

    kx_table_registry {
        bigint id PK
        varchar table_name UK
        varchar status
        varchar role
        int current_structure_version
        varchar owner_form_key
        jsonb structure_def
    }
    kx_schema_plan {
        bigint id PK
        varchar plan_no UK
        varchar table_name
        varchar status
        int target_version
        int change_count
    }
    kx_schema_change {
        bigint id PK
        bigint plan_id
        int execute_order
        varchar change_type
        text ddl_text
        text rollback_sql
    }
    kx_schema_version {
        bigint id PK
        varchar table_name
        int version
        varchar plan_no
        jsonb structure_snapshot
    }
    kx_form_field_binding {
        bigint id PK
        varchar form_key
        varchar field_key
        varchar table_name
        varchar column_name
    }
```

关系要点：`kx_form_field_binding` 是「表单字段 ↔ 物理列」的唯一绑定面（`form_key + field_key` 唯一），发布校验会拦截未绑定字段。声明行哨兵 = 主表 `field_key=''` / subtable 容器 `column_name=''`（设计器选表落库，不参与发布快照与运行态列绑定）。

### 3.2 表单设计域 · 表单定义与发布

`kx_form_def` 是聚合根；字段、布局、版本都挂 `form_key`。`wo_type_code` 在 `kx_form_def` 上唯一（一个工单类型至多绑定一张表单，NULL 可多行）。发布版本 `kx_form_version.snapshot` 冻结字段 + 布局 + 绑定 + 表结构版本集。

**（a）定义、字段与版本**

```mermaid
erDiagram
    kx_wo_type ||--o| kx_form_def : "类型绑定"
    kx_form_def ||--o{ kx_form_field : "字段"
    kx_form_def ||--|| kx_form_layout : "布局"
    kx_form_def ||--o{ kx_form_version : "版本"
    kx_form_field }o--o| kx_dict_type : "引用字典"

    kx_form_def {
        bigint id PK
        varchar form_key UK
        varchar name
        varchar wo_type_code
        varchar status
        int current_version
        boolean fields_finalized
        boolean deleted
    }
    kx_form_field {
        bigint id PK
        varchar form_key
        varchar field_key
        varchar parent_field_key
        varchar label
        varchar data_type
        varchar widget
        varchar dict_key
        varchar semantic_role
        boolean deprecated
    }
    kx_form_layout {
        bigint id PK
        varchar form_key UK
        jsonb layout_tree
    }
    kx_form_version {
        bigint id PK
        varchar form_key
        int version
        jsonb snapshot
        jsonb dict_keys
        jsonb deprecated_keys
    }
    kx_wo_type {
        bigint id PK
        varchar type_code UK
        varchar name
        int level
        varchar parent_code
        varchar prefix UK
    }
```

**（b）表组与草稿**

```mermaid
erDiagram
    kx_form_def ||--o{ kx_form_table_group : "表组"
    kx_form_table_group }o--|| kx_table_registry : "物理表"
    kx_form_def ||--o{ kx_wo_draft : "草稿"

    kx_form_table_group {
        bigint id PK
        varchar form_key
        varchar table_name
        varchar role
        varchar parent_table_name
        varchar join_column
        int sort_no
    }
    kx_table_registry {
        bigint id PK
        varchar table_name UK
        int current_structure_version
        jsonb structure_def
    }
    kx_wo_draft {
        bigint id PK
        varchar draft_id UK
        varchar form_key
        int schema_version
        jsonb payload
        boolean deleted
    }
```

关系要点：`kx_form_field.field_key` 是表单内三段路径（上限 196），唯一索引包含废弃行——键永不复用；`kx_form_table_group.role` 是封闭集 `MAIN / SUB / MANAGED / ASSOC`，`form_key + table_name` 唯一（一表单族一表组，跨 `form_key` 禁共表）。

### 3.3 表单设计域 · 字典与工单类型

字典 `FLAT / TREE` 两形态；`parent_code` 用哨兵空串而非 NULL（规避 PG `NULLS DISTINCT` 语义分支）。工单类型是 `AABBCC` 三级路径码，`parent_code` 同级同名校验、`prefix` 业务号前缀唯一。

```mermaid
erDiagram
    kx_dict_type ||--o{ kx_dict_item : "字典项"
    kx_dict_item ||--o{ kx_dict_item : "父项（TREE）"
    kx_wo_type ||--o{ kx_wo_type : "子类型"

    kx_dict_type {
        bigint id PK
        varchar dict_key UK
        varchar name
        varchar structure
        varchar status
    }
    kx_dict_item {
        bigint id PK
        varchar dict_key
        varchar item_code
        varchar label
        varchar parent_code
        int sort_no
        varchar status
        jsonb ext_json
    }
    kx_wo_type {
        bigint id PK
        varchar type_code UK
        varchar name
        int level
        varchar parent_code
        varchar prefix UK
        varchar status
        varchar source
    }
```

### 3.4 工单运行态域

工单是六态状态机（`PENDING_APPROVAL / PENDING_DISPATCH / PENDING_ACCEPT / PROCESSING / CLOSED / CANCELLED`），不建流程实例；审批走「流程域实例 + 闸位行」的旁路。管控列（`status` / 时刻列）只经状态命令沉淀，表单数据不可写。图中拆成「主体引用」与「附属记录」两图。

**（a）工单主体与引用**

```mermaid
erDiagram
    kx_wo_type ||--o{ kx_work_order : "类型"
    kx_form_version ||--o{ kx_work_order : "表单快照"
    kx_wo_pool ||--o{ kx_work_order : "工单池"
    kx_work_order }o--|| kx_person : "发起/处理"
    kx_work_order }o--|| kx_org_unit : "部门"

    kx_work_order {
        bigint id PK
        varchar business_key UK
        varchar form_key
        int form_version
        varchar wo_type_code
        varchar dept_code
        varchar status
        varchar started_by
        varchar handler_actor
        varchar pool_key
        int doc_version
    }
    kx_wo_pool {
        bigint id PK
        varchar pool_key UK
        varchar name
        varchar scope_type
        jsonb scope_keys
        varchar strategy
    }
    kx_person {
        bigint id PK
        varchar username UK
        varchar name
        varchar status
    }
    kx_org_unit {
        bigint id PK
        varchar org_key UK
        varchar name
        varchar org_type
        varchar path
        varchar status
    }
```

**（b）迁移、办理台账、数据版本、延期与闸位**

```mermaid
erDiagram
    kx_work_order ||--o{ kx_wo_transition : "迁移日志"
    kx_work_order ||--o{ kx_wo_handle_record : "人员办理台账"
    kx_work_order ||--o{ kx_wo_extension : "延期"
    kx_work_order ||--o{ kx_form_data_version : "表单数据版本"
    kx_work_order ||--o{ kx_wo_gate_instance : "审批闸"
    kx_wo_gate_instance }o--|| kx_flow_execution : "engineKey"

    kx_wo_transition {
        bigint id PK
        varchar business_key
        bigint seq
        varchar from_status
        varchar to_status
        varchar action
        varchar actor_key
        varchar event_id
    }
    kx_wo_handle_record {
        bigint id PK
        varchar business_key
        varchar actor_key
        varchar action
        varchar event_id UK
        timestamptz occurred_at
    }
    kx_wo_extension {
        bigint id PK
        varchar business_key
        varchar applicant
        timestamptz requested_deadline_at
        varchar status
        varchar approver_actor
    }
    kx_form_data_version {
        bigint id PK
        varchar business_key
        int doc_version
        jsonb payload
    }
    kx_wo_gate_instance {
        varchar id PK
        varchar business_key
        varchar gate
        varchar approval_instance_id UK
        int submit_doc_version
        varchar status
    }
```

关系要点：`kx_wo_transition` 是业务审计权威（`business_key + seq` 唯一，`event_id` 唯一即幂等层）；`kx_wo_handle_record` 是人员维度只追加台账（与迁移日志同事务双写、`event_id` 同锚，`actor_key + occurred_at` 支撑「我经手」历史与人员统计，不替代迁移日志的状态审计权威）；`kx_wo_extension` 用部分唯一索引保证「每单至多一条 PENDING」；`kx_wo_gate_instance.approval_instance_id` 就是流程引擎键（PRE 闸 = `business_key`，中后置闸 = `G::{gateId}`），因此它关联到 `kx_flow_execution.business_key` 而非 `instance_id`。

### 3.5 流程域 · 定义与发布

定义资产三表：`kx_process_def`（含草稿轴 `draft_xml` / `draft_version_no`）→ `kx_process_version`（BPMN XML + 编译 IR + `ir_hash`）→ `kx_process_publish_snapshot`（三元锁定 + 引用清单）。联合发布额外落 `kx_flow_form_release` 与 `kx_node_binding`；`kx_flow_form_release.table_group` 是表组快照（JSONB），不是对 `kx_form_table_group` 的外键。

```mermaid
erDiagram
    kx_process_def ||--o{ kx_process_version : "版本"
    kx_process_version ||--|| kx_process_publish_snapshot : "发布快照"
    kx_process_version ||--o{ kx_node_binding : "节点绑定"
    kx_form_version ||--o{ kx_node_binding : "表单版本"
    kx_form_def ||--o{ kx_flow_form_release : "表单"
    kx_process_def ||--o{ kx_flow_form_release : "流程"

    kx_process_def {
        bigint id PK
        varchar process_def_key UK
        varchar name
        varchar category_key
        varchar status
        boolean deleted
        text draft_xml
        bigint draft_version_no
    }
    kx_process_version {
        bigint id PK
        varchar process_def_key
        int version
        text bpmn_xml
        jsonb ir_json
        varchar ir_hash
        varchar compiler_version
        timestamptz published_at
    }
    kx_process_publish_snapshot {
        bigint id PK
        varchar process_def_key
        int process_version
        jsonb snapshot_json
        jsonb references_json
        varchar ir_hash
    }
    kx_node_binding {
        bigint id PK
        varchar process_def_key
        int process_version
        varchar node_key
        varchar form_key
        int form_version
        jsonb blocks
    }
    kx_flow_form_release {
        varchar release_id PK
        varchar form_key
        varchar process_def_key
        int release_version
        jsonb table_versions
        jsonb node_bindings
        varchar manifest_hash
    }
```

关系要点：`kx_node_binding` 的 `process_def_key + process_version + node_key` 唯一（一节点一绑定，upsert 幂等）；`kx_flow_form_release` 用 `release_id` 做业务主键、`form_key + release_version` 唯一、`idempotency_key` 唯一，发布行 INSERT-only。

### 3.6 流程域 · 执行态与历史

执行态四表是引擎内核态：`rev` 乐观锁、无审计四件套、行 id 由 `kx_flow_row_seq` 跨表分配。根执行行 = 实例头（`def_key` / `process_version` / `ir_json` / `release_id` 仅根行非空），`business_key` 在根行唯一。历史三表 + 转移日志只追加。图拆成「执行树」与「历史日志」两图。

**（a）执行树、任务与作业**

```mermaid
erDiagram
    kx_flow_execution ||--o{ kx_flow_execution : "父子执行"
    kx_flow_execution ||--o{ kx_flow_activity_inst : "活动实例"
    kx_flow_activity_inst ||--o{ kx_flow_activity_inst : "父子活动"
    kx_flow_activity_inst ||--o{ kx_flow_task : "任务"
    kx_flow_execution ||--o{ kx_flow_task : "实例任务"
    kx_flow_activity_inst ||--o{ kx_flow_job : "作业"
    kx_flow_task ||--o{ kx_flow_job : "作业"
    kx_flow_execution ||--o{ kx_flow_variable : "实例变量"

    kx_flow_execution {
        bigint id PK
        varchar instance_id
        bigint parent_execution_id
        varchar business_key UK
        varchar scope
        varchar state
        bigint rev
        varchar release_id
    }
    kx_flow_activity_inst {
        bigint id PK
        varchar instance_id
        bigint execution_id
        varchar activity_id
        bigint parent_inst_id
        varchar state
        bigint rev
    }
    kx_flow_task {
        bigint id PK
        varchar instance_id
        bigint activity_inst_id
        varchar business_key
        varchar node_key
        varchar assignee
        jsonb candidate_users
        varchar state
        bigint rev
    }
    kx_flow_job {
        bigint id PK
        varchar job_type
        varchar instance_id
        bigint activity_inst_id
        bigint task_id
        timestamptz due_at
        varchar state
        bigint rev
    }
    kx_flow_variable {
        varchar instance_id PK
        varchar var_key PK
        jsonb var_value
    }
```

**（b）历史与转移日志**

```mermaid
erDiagram
    kx_flow_execution ||--o{ kx_flow_hi_activity : "活动历史"
    kx_flow_execution ||--o{ kx_flow_hi_task : "任务历史"
    kx_flow_execution ||--o{ kx_flow_hi_job : "作业历史"
    kx_flow_execution ||--o{ kx_flow_transition_log : "转移日志"

    kx_flow_hi_activity {
        bigint id PK
        varchar instance_id
        varchar business_key
        varchar activity_id
        bigint execution_id
        varchar final_state
    }
    kx_flow_hi_task {
        bigint id PK
        varchar instance_id
        varchar business_key
        bigint task_id
        varchar node_key
        varchar assignee
        varchar vote
        varchar finish_type
    }
    kx_flow_hi_job {
        bigint id PK
        varchar instance_id
        varchar business_key
        bigint job_id
        varchar node_key
        varchar outcome
    }
    kx_flow_transition_log {
        bigint id PK
        varchar instance_id
        varchar business_key
        varchar trigger
        varchar from_ref
        varchar to_ref
    }
```

关系要点：`kx_flow_task.instance_id` 与 `activity_inst_id` 是双索引（既有实例读面也有活动读面）；`uk_flow_join_active` / `uk_flow_task_idempotency` 两个部分唯一索引承载并发收敛；历史表冗余 `business_key` 是为按单据查历史，不回连工单表。

### 3.7 分派域

规则资产（一行一版本）→ 决策日志（只追加，钉 `primary_rule_key + version`）→ 区域/组织解析。`target_key` 多态（组织 / 班组 / 角色），不建目标表。

**（a）规则与决策链**

```mermaid
erDiagram
    kx_dispatch_rule ||--o{ kx_dispatch_decision : "命中规则"
    kx_work_order ||--o{ kx_dispatch_decision : "单据"
    kx_flow_execution ||--o{ kx_dispatch_decision : "流程实例"
    kx_flow_task ||--o{ kx_dispatch_decision : "任务"
    kx_dispatch_decision ||--o{ kx_dispatch_decision : "父子决策"

    kx_dispatch_rule {
        bigint id PK
        varchar rule_key
        int version
        varchar name
        varchar status
        boolean decision_visible
        jsonb steps_json
        jsonb condition_json
    }
    kx_dispatch_decision {
        bigint id PK
        varchar trace_id
        varchar process_instance_id
        varchar node_key
        varchar task_id
        varchar business_key
        varchar dispatch_role
        varchar primary_rule_key
        int primary_rule_version
        jsonb final_assignees_json
        varchar fallback_reason
    }
```

**（b）区域与组织映射**

```mermaid
erDiagram
    kx_region_list ||--o{ kx_geo_region : "区域集"
    kx_geo_region ||--o{ kx_geo_region : "父子区域"
    kx_geo_region ||--o{ kx_region_org_mapping : "组织映射"
    kx_org_unit ||--o{ kx_region_org_mapping : "映射目标"

    kx_region_list {
        bigint id PK
        varchar list_key UK
        varchar name
        varchar list_type
        jsonb allowed_region_types_json
        varchar status
    }
    kx_geo_region {
        bigint id PK
        varchar region_key UK
        varchar list_key
        varchar region_type
        varchar level
        varchar admin_code
        varchar parent_key
        jsonb geojson
        int priority
    }
    kx_region_org_mapping {
        bigint id PK
        varchar region_key
        varchar target_type
        varchar target_key
        int mapping_priority
    }
```

关系要点：`kx_dispatch_decision.process_instance_id` 关联 `kx_flow_execution.instance_id`；`task_id` 是 `varchar(64)`（流程任务 id 的字符串形态），跨类型 join 需显式 cast；`kx_dispatch_rule.geo_list_keys_json` 是 JSONB 数组，与 `kx_region_list.list_key` 的逻辑关系不落列。`kx_dispatch_rr_counter`（轮询计数）与 `kx_dispatch_dispatcher_state`（类型级启停）是独立状态表，不参与关系图。

### 3.8 SLA 域

策略资产（TTO / TTR / 暂停 / 升级链）与两类时钟投影行（工单时钟 `kx_wo_deadline` 1:1 工单、任务时钟 `kx_task_deadline` 1:1 任务）。`conclusion` 是按时/超时权威词表；扫描器按状态谓词 CAS 落标。

**（a）策略与工单时钟**

```mermaid
erDiagram
    kx_escalation_policy ||--o{ kx_sla_policy : "被策略引用"
    kx_sla_policy ||--o{ kx_wo_deadline : "工单时钟"
    kx_work_order ||--|| kx_wo_deadline : "1:1 投影"
    kx_work_order ||--o{ kx_urge_record : "催办频控"

    kx_sla_policy {
        bigint id PK
        varchar sla_key UK
        varchar name
        int enabled
        jsonb tto_config
        jsonb ttr_config
        jsonb pause_config
        varchar escalation_key
    }
    kx_escalation_policy {
        bigint id PK
        varchar escalation_key UK
        varchar name
        int enabled
        jsonb tiers_json
        int min_gap_minutes
    }
    kx_wo_deadline {
        bigint id PK
        varchar business_key UK
        timestamptz deadline_at
        varchar doc_status
        timestamptz expected_response_at
        varchar conclusion
        varchar sla_key
        timestamptz response_breached_at
    }
    kx_urge_record {
        bigint id PK
        varchar business_key
        varchar recipient_actor_key
        timestamptz last_urge_time
        int urge_count
    }
```

**（b）任务时钟与升级执行**

```mermaid
erDiagram
    kx_sla_policy ||--o{ kx_task_deadline : "任务时钟"
    kx_escalation_policy ||--o{ kx_escalation_execution : "档位执行"
    kx_flow_task ||--|| kx_task_deadline : "1:1 投影"
    kx_work_order ||--o{ kx_escalation_execution : "升级记录"

    kx_task_deadline {
        bigint id PK
        varchar task_id UK
        varchar instance_id
        varchar business_key
        varchar node_key
        varchar sla_key
        varchar conclusion
        varchar tto_type
        varchar status
        bigint dwell_threshold_ms
    }
    kx_escalation_execution {
        bigint id PK
        varchar escalation_key
        varchar object_type
        varchar object_key
        varchar business_key
        int tier_index
        varchar action
        varchar status
        timestamptz executed_at
    }
```

关系要点：`kx_wo_deadline` 是单行复活制（`business_key` 唯一，重开复用同键）；`kx_task_deadline.task_id` 唯一但类型是 `varchar(64)`；`kx_escalation_execution` 只追加，`object_type` 取 `DOC / TASK`。

### 3.9 人员组织域

行政树（`parent_id` + 物化 `path`）与班组树（`crew_tree_key` + `crew_parent_id`）双轨；人员以 `username` 为全平台 actor 键。人员-组织、人员-角色是多对多；主属由部分唯一索引兜底。

**（a）组织与人员挂靠**

```mermaid
erDiagram
    kx_crew_tree ||--o{ kx_org_unit : "班组树"
    kx_org_unit ||--o{ kx_org_unit : "行政父子"
    kx_org_unit ||--o{ kx_person_org : "组织挂靠"
    kx_person ||--o{ kx_person_org : "组织关系"
    kx_person ||--o{ kx_org_unit : "负责人"

    kx_org_unit {
        bigint id PK
        varchar org_key UK
        varchar name
        varchar org_type
        bigint parent_id
        varchar path
        varchar crew_tree_key
        bigint crew_parent_id
        bigint leader_id
    }
    kx_crew_tree {
        bigint id PK
        varchar tree_key UK
        varchar name
        varchar status
        boolean deleted
    }
    kx_person {
        bigint id PK
        varchar username UK
        varchar employee_no UK
        varchar name
        varchar status
        bigint superior_id
        varchar home_region_key
    }
    kx_person_org {
        bigint id PK
        bigint person_id
        bigint org_id
        varchar rel_type
    }
```

**（b）角色、代理与负载**

```mermaid
erDiagram
    kx_person ||--o{ kx_person_skill : "技能"
    kx_person ||--o{ kx_person_role : "角色"
    kx_role ||--o{ kx_person_role : "角色成员"
    kx_person ||--o{ kx_proxy_config : "代理关系"
    kx_person ||--|| kx_workload_snapshot : "负载快照"

    kx_person_skill {
        bigint id PK
        bigint person_id
        varchar skill_key
        int level
    }
    kx_role {
        bigint id PK
        varchar role_key UK
        varchar name
        varchar status
        boolean deleted
    }
    kx_person_role {
        bigint id PK
        bigint person_id
        bigint role_id
    }
    kx_proxy_config {
        bigint id PK
        bigint person_id
        bigint proxy_person_id
        timestamptz start_at
        timestamptz end_at
    }
    kx_workload_snapshot {
        bigint id PK
        bigint person_id UK
        int in_flight_count
        int signed_count
        int candidate_count
        int delegated_count
        timestamptz last_updated
    }
```

关系要点：`kx_proxy_config` 有 `btree_gist` 排他约束 `ex_proxy_config_person_period`（同一被代理人时段不重叠）；`kx_workload_snapshot` 一行一人、原子自增无 CAS；`kx_person_org` 的 `rel_type='PRIMARY'` 部分唯一索引保证主属唯一。

### 3.10 消息通知域

事件先入 `kx_outbox_event`（全仓单 outbox），匹配规则后生成 `kx_outbox_message`（待发消息），投递管道写 `kx_msg_send_log` / `kx_notification`，失败进 `kx_msg_dead_letter`。规则钉模板版本与渠道。

```mermaid
erDiagram
    kx_msg_channel ||--o{ kx_msg_template : "模板"
    kx_msg_channel ||--o{ kx_msg_rule : "渠道"
    kx_msg_template ||--o{ kx_msg_rule : "模板"
    kx_msg_rule ||--o{ kx_outbox_message : "匹配消息"
    kx_outbox_event ||--o{ kx_outbox_message : "事件"
    kx_outbox_message ||--o| kx_msg_dead_letter : "死信"
    kx_outbox_message ||--o{ kx_msg_send_log : "发送日志"
    kx_msg_channel ||--o{ kx_msg_health_log : "探活"
    kx_work_order ||--o{ kx_notification : "站内信"

    kx_outbox_event {
        bigint id PK
        varchar event_id UK
        varchar event_type
        varchar business_key
        varchar task_id
        varchar status
        int match_retry_count
    }
    kx_msg_channel {
        bigint id PK
        varchar channel_key UK
        varchar source
        varchar name
        varchar status
        varchar health_status
    }
    kx_msg_template {
        bigint id PK
        varchar template_key
        int version
        varchar channel_key
        varchar title
        varchar status
    }
    kx_msg_rule {
        bigint id PK
        varchar rule_key UK
        varchar event_type
        varchar channel_key
        varchar template_key
        int locked_template_version
        jsonb recipient_rules
        varchar send_mode
    }
    kx_outbox_message {
        bigint id PK
        varchar unique_id UK
        varchar event_id
        varchar rule_key
        varchar template_key
        varchar channel_key
        varchar recipient_id
        varchar status
    }
    kx_msg_dead_letter {
        bigint id PK
        bigint message_id UK
        varchar fail_reason
        int retry_count
        varchar handle_status
    }
    kx_msg_send_log {
        bigint id PK
        varchar unique_id
        bigint message_id
        varchar channel_key
        int attempt_no
        varchar result
    }
    kx_notification {
        bigint id PK
        varchar recipient_id
        varchar business_key
        varchar idempotent_id UK
        varchar read_status
    }
    kx_msg_health_log {
        bigint id PK
        varchar channel_key
        boolean healthy
        varchar checked_by
        timestamptz checked_at
    }
```

关系要点：`kx_outbox_message.unique_id` 是投递幂等键（`event_id + rule_key + recipient` 的稳定摘要）；`kx_msg_dead_letter.message_id` 唯一（一消息一行，重复死亡 UPSERT）；运行态四表无审计四件套、无逻辑删除。

### 3.11 平台横切 · 接入 · 审计

`kx_op_log` + `kx_op_detail` 是操作审计双表（复合主键 `id, create_time` 做分区预留）；`kx_form_data_change` 是动态表列级前后值的审计壳；`kx_idempotency_record` 承接接入/命令幂等；`kx_intake_credential` 是机器通道凭证。

```mermaid
erDiagram
    kx_op_log ||--o{ kx_op_detail : "操作明细"
    kx_op_log ||--o{ kx_form_data_change : "数据变更"
    kx_work_order ||--o{ kx_op_log : "业务审计"
    kx_intake_credential ||--o{ kx_work_order : "source_system"
    kx_outbox_event }o--|| kx_work_order : "业务键"

    kx_op_log {
        bigint id PK
        varchar trace_id
        varchar log_type
        varchar op_type
        varchar op_result
        varchar actor_key
        varchar business_key
        timestamptz create_time
    }
    kx_op_detail {
        bigint id PK
        bigint op_log_id
        varchar field_path
        varchar value_type
        varchar change_type
        boolean masked
    }
    kx_form_data_change {
        bigint id PK
        bigint op_log_id
        varchar business_key
        varchar table_name
        varchar row_key
        varchar column_name
        varchar change_type
    }
    kx_idempotency_record {
        bigint id PK
        varchar idem_key
        varchar scope
        varchar request_hash
        varchar state
        varchar actor_id
        timestamptz expire_at
    }
    kx_intake_credential {
        bigint id PK
        varchar app_key UK
        varchar secret_enc
        varchar status
        varchar system_key
        varchar channel
    }
```

关系要点：`kx_op_log` 的主键是 `(id, create_time)`，`kx_op_detail.op_log_id` / `kx_form_data_change.op_log_id` 只引用 `id`（identity 全局递增，实践中唯一）；`kx_intake_credential.system_key` 被工单 `source_system` 引用，属于软关联。

## 4. 关系字典

> 全部为**逻辑关系**（库内零 FK），下表给出基数、关联列与约束归属。「约束方式」列：`应用层` = 服务层校验 / 状态谓词；`部分唯一索引` = DB 硬约束兜底；`软关联` = JSONB 或非唯一列，仅语义关联。

### 4.1 表单设计域

| 起点                    | 终点                    | 基数   | 关联列                              | 约束方式                                                  |
| ----------------------- | ----------------------- | ------ | ----------------------------------- | --------------------------------------------------------- |
| `kx_form_def`           | `kx_form_field`         | 1:N    | `form_key`                          | 应用层（`uk_form_field` 防重）                            |
| `kx_form_def`           | `kx_form_layout`        | 1:1    | `form_key`                          | 唯一索引 `uk_form_layout_key`                             |
| `kx_form_def`           | `kx_form_version`       | 1:N    | `form_key`                          | 唯一索引 `uk_form_version(form_key, version)`             |
| `kx_form_def`           | `kx_form_table_group`   | 1:N    | `form_key`                          | 唯一索引 `uk_form_table_group(form_key, table_name)`      |
| `kx_form_def`           | `kx_form_field_binding` | 1:N    | `form_key`                          | 唯一索引 `uk_field_binding(form_key, field_key)`          |
| `kx_form_field_binding` | `kx_form_field`         | N:1    | `form_key + field_key`              | 应用层（发布校验拦截未绑定）                              |
| `kx_form_field_binding` | `kx_table_registry`     | N:1    | `table_name`                        | 应用层（索引 `idx_field_binding_table`）                  |
| `kx_form_table_group`   | `kx_table_registry`     | N:1    | `table_name`                        | 应用层（一表单族一表组）                                  |
| `kx_table_registry`     | `kx_schema_plan`        | 1:N    | `table_name`                        | 应用层（索引 `idx_schema_plan_table`）                    |
| `kx_schema_plan`        | `kx_schema_change`      | 1:N    | `plan_id`                           | 唯一索引 `uk_schema_change_order(plan_id, execute_order)` |
| `kx_table_registry`     | `kx_schema_version`     | 1:N    | `table_name`                        | 唯一索引 `uk_schema_version(table_name, version)`         |
| `kx_table_registry`     | `kx_form_def`           | N:0..1 | `owner_form_key`                    | 软关联（平台表为空）                                      |
| `kx_form_field`         | `kx_dict_type`          | N:0..1 | `dict_key`                          | 软关联（应用层校验）                                      |
| `kx_dict_type`          | `kx_dict_item`          | 1:N    | `dict_key`                          | 唯一索引 `uk_dict_item(dict_key, item_code)`              |
| `kx_dict_item`          | `kx_dict_item`          | 1:N    | `parent_code`                       | 应用层（TREE 形态，同字典内父子）                         |
| `kx_wo_type`            | `kx_wo_type`            | 1:N    | `parent_code`                       | 应用层（三级树，根为哨兵空串）                            |
| `kx_form_def`           | `kx_wo_type`            | N:0..1 | `wo_type_code`                      | 唯一索引 `uk_form_wo_type_code`（NULLS DISTINCT）         |
| `kx_node_binding`       | `kx_process_version`    | N:1    | `process_def_key + process_version` | 唯一索引 `uk_node_binding`（含 `node_key`）               |
| `kx_node_binding`       | `kx_form_version`       | N:1    | `form_key + form_version`           | 应用层（发布校验）                                        |
| `kx_flow_form_release`  | `kx_form_def`           | N:1    | `form_key`                          | 应用层（索引 `idx_flow_form_release_form`）               |
| `kx_flow_form_release`  | `kx_process_def`        | N:1    | `process_def_key`                   | 应用层                                                    |

### 4.2 工单运行态域

| 起点                  | 终点                   | 基数   | 关联列                                  | 约束方式                                                                |
| --------------------- | ---------------------- | ------ | --------------------------------------- | ----------------------------------------------------------------------- |
| `kx_work_order`       | `kx_form_version`      | N:1    | `form_key + form_version`               | 应用层（发起时钉版，快照读）                                            |
| `kx_work_order`       | `kx_wo_type`           | N:1    | `wo_type_code`                          | 应用层（六位路径码）                                                    |
| `kx_work_order`       | `kx_wo_pool`           | N:0..1 | `pool_key`                              | 软关联（池删除不回溯改写工单）                                          |
| `kx_work_order`       | `kx_wo_transition`     | 1:N    | `business_key`                          | 唯一索引 `uk_wo_transition_seq` + `uk_wo_transition_event`              |
| `kx_work_order`       | `kx_wo_handle_record`  | 1:N    | `business_key`                          | 唯一索引 `uk_wo_handle_event`（与迁移日志同事务双写 + `event_id` 同锚） |
| `kx_work_order`       | `kx_wo_extension`      | 1:N    | `business_key`                          | 部分唯一索引 `uq_wo_extension_pending`（PENDING 至多一条）              |
| `kx_work_order`       | `kx_form_data_version` | 1:N    | `business_key`                          | 唯一索引 `uk_form_data_version(business_key, doc_version)`              |
| `kx_work_order`       | `kx_wo_gate_instance`  | 1:N    | `business_key`                          | 部分唯一索引 `uk_wo_gate_inflight`（同闸在途唯一）                      |
| `kx_wo_gate_instance` | `kx_flow_execution`    | N:1    | `approval_instance_id → business_key`   | 应用层（引擎键即流程 business_key）                                     |
| `kx_work_order`       | `kx_person`            | N:1    | `started_by / handler_actor → username` | 软关联（actor 可为 `sys:*` 机器主体）                                   |
| `kx_work_order`       | `kx_org_unit`          | N:1    | `dept_code → org_key`                   | 软关联（部门名快照同列）                                                |
| `kx_form_def`         | `kx_wo_draft`          | 1:N    | `form_key`                              | 应用层（草稿仅发起人可见）                                              |
| 动态表 `wo_*`         | `kx_work_order`        | 1:1    | `business_key`                          | 应用层（一单一行，写接管事务内）                                        |

### 4.3 流程域

| 起点                    | 终点                          | 基数   | 关联列                              | 约束方式                                        |
| ----------------------- | ----------------------------- | ------ | ----------------------------------- | ----------------------------------------------- |
| `kx_process_def`        | `kx_process_version`          | 1:N    | `process_def_key`                   | 唯一索引 `uk_process_version(def_key, version)` |
| `kx_process_version`    | `kx_process_publish_snapshot` | 1:1    | `process_def_key + process_version` | 唯一索引 `uk_process_publish_snapshot`          |
| `kx_flow_execution`     | `kx_process_version`          | N:1    | `def_key + process_version`         | 应用层（根行钉版；`ir_json` 快照）              |
| `kx_flow_execution`     | `kx_flow_form_release`        | N:0..1 | `release_id`                        | 应用层（无 release 的存量实例回落既有语义）     |
| `kx_flow_execution`     | `kx_work_order`               | N:1    | `business_key`                      | 唯一索引 `uk_flow_business_key`（根行唯一）     |
| `kx_flow_execution`     | `kx_flow_execution`           | 1:N    | `parent_execution_id → id`          | 应用层（执行树）                                |
| `kx_flow_execution`     | `kx_flow_activity_inst`       | 1:N    | `execution_id`                      | 应用层（索引 `idx_flow_act_inst_execution`）    |
| `kx_flow_activity_inst` | `kx_flow_activity_inst`       | 1:N    | `parent_inst_id → id`               | 应用层（fork/join 嵌套）                        |
| `kx_flow_activity_inst` | `kx_flow_task`                | 1:N    | `activity_inst_id`                  | 应用层（索引）                                  |
| `kx_flow_execution`     | `kx_flow_task`                | 1:N    | `instance_id`                       | 应用层（索引）                                  |
| `kx_flow_activity_inst` | `kx_flow_job`                 | 1:N    | `activity_inst_id`                  | 应用层                                          |
| `kx_flow_task`          | `kx_flow_job`                 | 1:N    | `task_id`                           | 应用层（定时器挂任务）                          |
| `kx_flow_execution`     | `kx_flow_variable`            | 1:N    | `instance_id`                       | 复合主键 `(instance_id, var_key)`               |
| `kx_flow_execution`     | `kx_flow_hi_activity`         | 1:N    | `instance_id`                       | 只追加（历史冗余 business_key）                 |
| `kx_flow_execution`     | `kx_flow_hi_task`             | 1:N    | `instance_id`                       | 只追加                                          |
| `kx_flow_execution`     | `kx_flow_hi_job`              | 1:N    | `instance_id`                       | 只追加                                          |
| `kx_flow_execution`     | `kx_flow_transition_log`      | 1:N    | `instance_id`                       | 只追加（业务审计权威）                          |

### 4.4 分派域

| 起点                    | 终点                                       | 基数   | 关联列                                                         | 约束方式                                                                 |
| ----------------------- | ------------------------------------------ | ------ | -------------------------------------------------------------- | ------------------------------------------------------------------------ |
| `kx_dispatch_rule`      | `kx_dispatch_decision`                     | 1:N    | `rule_key + version → primary_rule_key + primary_rule_version` | 应用层（钉版；候选链在 JSONB）                                           |
| `kx_work_order`         | `kx_dispatch_decision`                     | 1:N    | `business_key`                                                 | 应用层（索引 `idx_dispatch_decision_business`）                          |
| `kx_flow_execution`     | `kx_dispatch_decision`                     | 1:N    | `process_instance_id → instance_id`                            | 应用层（索引）                                                           |
| `kx_flow_task`          | `kx_dispatch_decision`                     | 1:N    | `task_id → id`（varchar cast）                                 | 软关联（跨类型，需显式转换）                                             |
| `kx_dispatch_decision`  | `kx_dispatch_decision`                     | 1:N    | `parent_decision_id → id`                                      | 应用层（父子决策：组合规则拆分）                                         |
| `kx_geo_region`         | `kx_dispatch_decision`                     | 1:0..N | `matched_region_key → region_key`                              | 软关联（快照可回放）                                                     |
| `kx_region_list`        | `kx_geo_region`                            | 1:N    | `list_key`                                                     | 应用层（索引 `(list_key, status)`）                                      |
| `kx_geo_region`         | `kx_geo_region`                            | 1:N    | `parent_key → region_key`                                      | 应用层（层级树限同列表）                                                 |
| `kx_geo_region`         | `kx_region_org_mapping`                    | 1:N    | `region_key`                                                   | 唯一索引 `uk_region_mapping_target(region_key, target_type, target_key)` |
| `kx_region_org_mapping` | `kx_org_unit` / `kx_crew_tree` / `kx_role` | N:1    | `target_type + target_key`                                     | 多态软关联（按 `target_type` 解释）                                      |

### 4.5 SLA 域

| 起点                   | 终点                      | 基数 | 关联列               | 约束方式                                         |
| ---------------------- | ------------------------- | ---- | -------------------- | ------------------------------------------------ |
| `kx_work_order`        | `kx_wo_deadline`          | 1:1  | `business_key`       | 唯一索引 `uk_wo_deadline_business`（单行复活制） |
| `kx_sla_policy`        | `kx_wo_deadline`          | 1:N  | `sla_key`            | 软关联（策略改名不影响历史行）                   |
| `kx_sla_policy`        | `kx_task_deadline`        | 1:N  | `sla_key`            | 软关联                                           |
| `kx_escalation_policy` | `kx_sla_policy`           | 1:N  | `escalation_key`     | 软关联（策略引用升级链资产）                     |
| `kx_escalation_policy` | `kx_escalation_execution` | 1:N  | `escalation_key`     | 应用层（索引 `idx_escalation_exec_lookup`）      |
| `kx_work_order`        | `kx_urge_record`          | 1:N  | `business_key`       | 唯一索引 `uk_urge_record_business_recipient`     |
| `kx_work_order`        | `kx_escalation_execution` | 1:N  | `business_key`       | 应用层（DOC 面）                                 |
| `kx_flow_task`         | `kx_task_deadline`        | 1:1  | `task_id`（varchar） | 唯一索引 `uk_task_deadline_task`                 |
| `kx_flow_execution`    | `kx_task_deadline`        | 1:N  | `instance_id`        | 应用层（索引）                                   |

### 4.6 人员组织域

| 起点            | 终点                   | 基数   | 关联列                                             | 约束方式                                         |
| --------------- | ---------------------- | ------ | -------------------------------------------------- | ------------------------------------------------ |
| `kx_org_unit`   | `kx_org_unit`          | 1:N    | `parent_id → id`                                   | 应用层（行政树）                                 |
| `kx_crew_tree`  | `kx_org_unit`          | 1:N    | `crew_tree_key → tree_key`                         | 应用层（班组树双轨）                             |
| `kx_org_unit`   | `kx_org_unit`          | 1:N    | `crew_parent_id → id`                              | 应用层（班组树父子）                             |
| `kx_person`     | `kx_org_unit`          | 1:0..N | `leader_id`                                        | 软关联（负责人）                                 |
| `kx_person`     | `kx_person`            | 1:N    | `superior_id → id`                                 | 应用层（汇报线）                                 |
| `kx_person`     | `kx_person_org`        | 1:N    | `person_id`                                        | 唯一索引 `uk_person_org(person_id, org_id)`      |
| `kx_org_unit`   | `kx_person_org`        | 1:N    | `org_id`                                           | 索引 `idx_person_org_org`                        |
| `kx_person_org` | —                      | 1:0..1 | `rel_type='PRIMARY'`                               | 部分唯一索引 `uk_person_org_primary`             |
| `kx_person`     | `kx_person_skill`      | 1:N    | `person_id`                                        | 唯一索引 `uk_person_skill(person_id, skill_key)` |
| `kx_person`     | `kx_person_role`       | 1:N    | `person_id`                                        | 唯一索引 `uk_person_role(person_id, role_id)`    |
| `kx_role`       | `kx_person_role`       | 1:N    | `role_id`                                          | 索引 `idx_person_role_role`                      |
| `kx_person`     | `kx_proxy_config`      | 1:N    | `person_id`（被代理）/ `proxy_person_id`（代理人） | 排他约束 `ex_proxy_config_person_period`         |
| `kx_person`     | `kx_workload_snapshot` | 1:1    | `person_id`                                        | 唯一索引 `uk_workload_person`                    |
| `kx_person`     | `kx_geo_region`        | N:0..N | `home_region_key` / `service_region_keys`          | 软关联（JSONB 数组）                             |

### 4.7 消息通知域

| 起点                | 终点                 | 基数   | 关联列                                        | 约束方式                                         |
| ------------------- | -------------------- | ------ | --------------------------------------------- | ------------------------------------------------ |
| `kx_msg_channel`    | `kx_msg_template`    | 1:N    | `channel_key`                                 | 应用层（模板键 × 版本唯一）                      |
| `kx_msg_channel`    | `kx_msg_rule`        | 1:N    | `channel_key`                                 | 应用层                                           |
| `kx_msg_template`   | `kx_msg_rule`        | 1:N    | `template_key`（+ `locked_template_version`） | 应用层（锁版本，未锁取最新 PUBLISHED）           |
| `kx_msg_rule`       | `kx_outbox_message`  | 1:N    | `rule_key + rule_version`                     | 应用层（规则版本快照）                           |
| `kx_outbox_event`   | `kx_outbox_message`  | 1:N    | `event_id`                                    | 应用层（索引）                                   |
| `kx_outbox_message` | `kx_msg_dead_letter` | 1:0..1 | `message_id → id`                             | 唯一索引 `uk_msg_dead_letter_message`            |
| `kx_outbox_message` | `kx_msg_send_log`    | 1:N    | `message_id → id`                             | 只追加（索引 `idx_msg_send_log_unique`）         |
| `kx_msg_channel`    | `kx_msg_health_log`  | 1:N    | `channel_key`                                 | 只追加（索引）                                   |
| `kx_work_order`     | `kx_notification`    | 1:N    | `business_key`                                | 唯一索引 `uk_notification_idempotent`（幂等 ID） |

### 4.8 平台 · 接入 · 审计

| 起点                   | 终点                  | 基数   | 关联列                       | 约束方式                               |
| ---------------------- | --------------------- | ------ | ---------------------------- | -------------------------------------- |
| `kx_op_log`            | `kx_op_detail`        | 1:N    | `op_log_id → id`             | 应用层（复合主键 `(id, create_time)`） |
| `kx_op_log`            | `kx_form_data_change` | 1:N    | `op_log_id → id`             | 应用层（审计壳同事务）                 |
| `kx_work_order`        | `kx_op_log`           | 1:N    | `business_key`               | 索引 `idx_op_log_business`             |
| `kx_work_order`        | `kx_outbox_event`     | 1:N    | `business_key`               | 索引 `idx_outbox_event_business`       |
| `kx_intake_credential` | `kx_work_order`       | 1:N    | `system_key → source_system` | 软关联（机器主体 `sys:*`）             |
| `kx_outbox_event`      | —                     | 1:0..1 | `event_id`                   | 唯一索引 `uk_outbox_event_id`          |

## 5. 关键链路的数据契约

### 5.1 配置定版（发布）

1. 表结构先行：`kx_schema_plan`（`PENDING_REVIEW → APPROVED → EXECUTED`）→ `kx_schema_change` 按 `execute_order` 执行白名单 DDL → `kx_schema_version` 留快照 → `kx_table_registry.current_structure_version` 前进。
2. 表单定版：`kx_form_def.current_version` 指向 `kx_form_version`；发布快照 `snapshot` 内锁定字段 + 布局 + `form_field_binding` + `tableVersions`。
3. 联合发布（R15）：`kx_flow_form_release` 一次写入「表单版本 + 流程版本 + 表结构版本集 + 表组 + 块 + 节点绑定 + 分派引用」，`manifest_hash` / `ir_hash` 做完整性锚；`kx_node_binding` 是按节点渲染的绑定态。
4. 运行态只认 `form_key + form_version` 与 `release_id`；在途实例不回读新版本。

### 5.2 建单（写接管）

1. 生成 `business_key` 并插入 `kx_work_order`（`status=PENDING_APPROVAL`，六态之一），同事务写 `kx_wo_transition.seq=0`。
2. 按 `kx_form_field_binding` 把表单数据写入动态表 `wo_*`（一表单族一表组），`business_key` 为行关联键；列级前后值进 `kx_form_data_change`。
3. 提交时点写 `kx_form_data_version(business_key, doc_version, payload)` 冻结数据树。
4. 事件入 `kx_outbox_event`（`PENDING_MATCH`），事务内不直发消息。

### 5.3 审批与流程

1. `kx_flow_execution` 根行落 `business_key`（唯一）、`def_key + process_version`、`ir_json`、`release_id`；子执行行承载 token 树。
2. `kx_flow_activity_inst` 串行化 fork/join 与多实例；`kx_flow_task` 是人工任务，`candidate_users/groups` 供待办 GIN 查询。
3. `kx_flow_job` 承载定时器/异步作业，`lock_owner + lock_expires_at` 由调度器认领；历史三表与 `kx_flow_transition_log` 只追加。
4. 工单侧闸位 `kx_wo_gate_instance` 以 `approval_instance_id`（= 流程 `business_key`）对账，`submit_doc_version` 锁定审批所见数据版本。

### 5.4 分派

1. 触发点（`task.created` / 手工 / 转派）进入六阶段管道，命中规则 `kx_dispatch_rule`（`rule_key + version`）。
2. `kx_dispatch_decision` 只追加：输入快照、命中链、候选、过滤轨迹、最终人、耗时与降级原因；`primary_rule_key + version` 钉死规则版本。
3. 写回通道：流程变量 `kx_flow_variable`（`instance_id + var_key`）、任务 `assignee`、工单 `handler_actor`、抄送 `kx_notification`。
4. `kx_dispatch_rr_counter` 用独立短事务做轮询自增；`kx_dispatch_dispatcher_state` 做类型级启停。

### 5.5 SLA

1. 建单/派单时 `kx_wo_deadline` 投影行（`business_key` 唯一），`sla_key` 指向策略；TTO 首响用 `expected_response_at` 作武装位。
2. 任务签收时 `kx_task_deadline`（`task_id` 唯一）开始 TTO 计时，`tto_type` 支持 `DURATION` / 绝对时刻。
3. 扫描器按 `(status, doc_status, deadline_at)` 等索引取到期行，用状态谓词 CAS 落 `overdue_at` / `escalated_at` / `conclusion`，不重发事件。
4. 催办 `kx_urge_record`（`business_key + recipient` 唯一）做频控；升级链 `kx_escalation_execution` 记录档位执行，幂等键 `(escalation_key, object_key, tier_index, status)`。

### 5.6 通知与审计

1. 业务事务只写 `kx_outbox_event`；匹配任务把事件展开为 `kx_outbox_message`（按规则 × 接收人），`unique_id` 幂等。
2. 投递成功写 `kx_msg_send_log` + `kx_notification`（站内信），失败重试后进 `kx_msg_dead_letter`。
3. 操作面写 `kx_op_log` + `kx_op_detail`；动态表列级变化写 `kx_form_data_change`。三张表均只追加（`kortex_app` 角色仅 `SELECT/INSERT`）。

## 6. 物理数据字典

> 由迁移 DDL 机械生成：列名 / 类型 / 可空 / 默认 / 键位与索引均取自合并链迁移 DDL（Kortex 段 V1–V10；执行器 = Liquibase，登记见 `db.changelog-master.yaml`）。`键` 列中 `PK` = 主键，`UQ` = 单列唯一，`FK→` = 本文定义逻辑外键（库内无约束），`IDX` = 单列普通索引。多列索引统一列在每张表的「键与索引」条目。

### 6.1 平台横切与接入

平台横切表不承载业务实体，只承载幂等、审计壳与接入凭证；关系上的 `business_key` 指向工单。

共 3 张表。

#### `kx_form_data_change`

用途：表单数据变更（动态表列级前后值审计壳；主记录切换记 `__main_row__`）。

- 主键：`id`
- 键与索引：
  - `idx_form_data_change_bk`（`business_key`, `create_time`）
- `op_log_id = 0` 表示未关联操作日志（默认值哨兵）；列级 diff 与 `kx_op_detail` 同构。

| 列               | 类型           | 空  | 默认        | 键                            |
| ---------------- | -------------- | --- | ----------- | ----------------------------- |
| `id`             | `BIGINT`       | 否  | identity    | PK                            |
| `tenant_id`      | `VARCHAR(32)`  | 否  | `'DEFAULT'` | —                             |
| `op_log_id`      | `BIGINT`       | 否  | `0`         | FK→kx_op_log.id               |
| `business_key`   | `VARCHAR(64)`  | 否  | —           | FK→kx_work_order.business_key |
| `table_name`     | `VARCHAR(128)` | 否  | —           | —                             |
| `row_key`        | `VARCHAR(64)`  | 否  | —           | —                             |
| `parent_row_key` | `VARCHAR(64)`  | 是  | —           | —                             |
| `column_name`    | `VARCHAR(64)`  | 否  | —           | —                             |
| `field_path`     | `VARCHAR(256)` | 是  | —           | —                             |
| `field_label`    | `VARCHAR(128)` | 是  | —           | —                             |
| `change_type`    | `VARCHAR(24)`  | 否  | —           | —                             |
| `before_value`   | `TEXT`         | 是  | —           | —                             |
| `after_value`    | `TEXT`         | 是  | —           | —                             |
| `masked`         | `BOOLEAN`      | 否  | `FALSE`     | —                             |
| `create_time`    | `TIMESTAMPTZ`  | 否  | —           | —                             |

#### `kx_idempotency_record`

用途：幂等键记录（保留 24h；`idem_key × actor` 唯一，PROCESSING 超时语义）。

- 主键：`id`
- 键与索引：
  - `uq_idem_key_actor`（`idem_key`, `actor_id`，唯一）
  - `idx_idem_expire_at`（`expire_at`）

| 列                  | 类型           | 空  | 默认        | 键  |
| ------------------- | -------------- | --- | ----------- | --- |
| `id`                | `BIGINT`       | 否  | identity    | PK  |
| `tenant_id`         | `VARCHAR(32)`  | 否  | `'DEFAULT'` | —   |
| `idem_key`          | `VARCHAR(128)` | 否  | —           | —   |
| `scope`             | `VARCHAR(32)`  | 否  | —           | —   |
| `request_hash`      | `VARCHAR(64)`  | 否  | —           | —   |
| `response_snapshot` | `JSONB`        | 是  | —           | —   |
| `http_status`       | `INTEGER`      | 否  | `200`       | —   |
| `state`             | `VARCHAR(16)`  | 否  | —           | —   |
| `actor_id`          | `VARCHAR(64)`  | 否  | —           | —   |
| `expire_at`         | `TIMESTAMPTZ`  | 否  | —           | IDX |
| `version_no`        | `BIGINT`       | 否  | `0`         | —   |
| `create_by`         | `VARCHAR(64)`  | 否  | —           | —   |
| `create_time`       | `TIMESTAMPTZ`  | 否  | —           | —   |
| `update_by`         | `VARCHAR(64)`  | 否  | —           | —   |
| `update_time`       | `TIMESTAMPTZ`  | 否  | —           | —   |

#### `kx_intake_credential`

用途：接入凭证（`app_key` 唯一；secret 存 AES-GCM 密文，供 HMAC 验签）。

- 主键：`id`
- 键与索引：
  - `uk_open_credential_key`（`app_key`，唯一）

| 列                     | 类型           | 空  | 默认        | 键  |
| ---------------------- | -------------- | --- | ----------- | --- |
| `id`                   | `BIGINT`       | 否  | identity    | PK  |
| `tenant_id`            | `VARCHAR(32)`  | 否  | `'DEFAULT'` | —   |
| `app_name`             | `VARCHAR(128)` | 否  | —           | —   |
| `app_key`              | `VARCHAR(64)`  | 否  | —           | UQ  |
| `secret_enc`           | `VARCHAR(256)` | 否  | —           | —   |
| `status`               | `VARCHAR(16)`  | 否  | `'ACTIVE'`  | —   |
| `system_key`           | `VARCHAR(64)`  | 否  | —           | —   |
| `display_name`         | `VARCHAR(128)` | 否  | —           | —   |
| `channel`              | `VARCHAR(16)`  | 否  | —           | —   |
| `payload_mapping`      | `JSONB`        | 是  | —           | —   |
| `pull_config`          | `JSONB`        | 是  | —           | —   |
| `dedup_window_seconds` | `INTEGER`      | 是  | —           | —   |
| `remark`               | `VARCHAR(512)` | 是  | —           | —   |
| `version_no`           | `BIGINT`       | 否  | `0`         | —   |
| `create_by`            | `VARCHAR(64)`  | 否  | —           | —   |
| `create_time`          | `TIMESTAMPTZ`  | 否  | —           | —   |
| `update_by`            | `VARCHAR(64)`  | 否  | —           | —   |
| `update_time`          | `TIMESTAMPTZ`  | 否  | —           | —   |

### 6.2 表单设计域

表结构建模 + 表单定义 + 字典/类型的完整配置面；发布后以快照为运行态唯一读源。

共 15 张表。

#### `kx_table_registry`

用途：表注册中心（可编辑建模定义 `structure_def` 与已执行结构版本分置）。

- 主键：`id`
- 键与索引：
  - `uk_table_registry_name`（`table_name`，唯一）
  - `idx_table_registry_status`（`status`）
- `structure_def` 是可编辑建模定义；已执行结构在 `kx_schema_version` 留不可变快照。
- `owner_form_key` 指向表单族；`platform=true` 的表不参与业务改名/删除。

| 列                          | 类型           | 空  | 默认            | 键                      |
| --------------------------- | -------------- | --- | --------------- | ----------------------- |
| `id`                        | `BIGINT`       | 否  | identity        | PK                      |
| `table_name`                | `VARCHAR(63)`  | 否  | —               | UQ                      |
| `display_name`              | `VARCHAR(128)` | 是  | —               | —                       |
| `status`                    | `VARCHAR(16)`  | 否  | —               | IDX                     |
| `role`                      | `VARCHAR(16)`  | 否  | —               | —                       |
| `platform`                  | `BOOLEAN`      | 否  | `FALSE`         | —                       |
| `current_structure_version` | `INTEGER`      | 否  | `0`             | —                       |
| `owner_form_key`            | `VARCHAR(64)`  | 是  | —               | FK→kx_form_def.form_key |
| `structure_def`             | `JSONB`        | 否  | —               | —                       |
| `drift_status`              | `VARCHAR(16)`  | 否  | `'NOT_CHECKED'` | —                       |
| `drift_report`              | `JSONB`        | 是  | —               | —                       |
| `version_no`                | `BIGINT`       | 否  | `0`             | —                       |
| `create_by`                 | `VARCHAR(64)`  | 否  | —               | —                       |
| `create_time`               | `TIMESTAMPTZ`  | 否  | —               | —                       |
| `update_by`                 | `VARCHAR(64)`  | 否  | —               | —                       |
| `update_time`               | `TIMESTAMPTZ`  | 否  | —               | —                       |

#### `kx_schema_plan`

用途：表结构变更方案（状态机宿主；`plan_no` 唯一）。

- 主键：`id`
- 键与索引：
  - `uk_schema_plan_no`（`plan_no`，唯一）
  - `idx_schema_plan_table`（`table_name`, `status`）

| 列               | 类型           | 空  | 默认     | 键                              |
| ---------------- | -------------- | --- | -------- | ------------------------------- |
| `id`             | `BIGINT`       | 否  | identity | PK                              |
| `plan_no`        | `VARCHAR(24)`  | 否  | —        | UQ                              |
| `table_name`     | `VARCHAR(63)`  | 否  | —        | FK→kx_table_registry.table_name |
| `status`         | `VARCHAR(24)`  | 否  | —        | —                               |
| `target_version` | `INTEGER`      | 是  | —        | —                               |
| `checksum`       | `VARCHAR(64)`  | 否  | —        | —                               |
| `change_count`   | `INTEGER`      | 否  | `0`      | —                               |
| `approved_by`    | `VARCHAR(64)`  | 是  | —        | —                               |
| `approved_at`    | `TIMESTAMPTZ`  | 是  | —        | —                               |
| `reject_reason`  | `VARCHAR(512)` | 是  | —        | —                               |
| `impact_report`  | `JSONB`        | 是  | —        | —                               |
| `version_no`     | `BIGINT`       | 否  | `0`      | —                               |
| `create_by`      | `VARCHAR(64)`  | 否  | —        | —                               |
| `create_time`    | `TIMESTAMPTZ`  | 否  | —        | —                               |
| `update_by`      | `VARCHAR(64)`  | 否  | —        | —                               |
| `update_time`    | `TIMESTAMPTZ`  | 否  | —        | —                               |

#### `kx_schema_change`

用途：变更明细（结构化白名单变更集 + DDL 快照 + 回滚 SQL）

- 主键：`id`
- 键与索引：
  - `uk_schema_change_order`（`plan_id`, `execute_order`，唯一）
  - `idx_schema_change_plan`（`plan_id`）
- 白名单变更集；`ddl_text` 与 `rollback_sql` 成对归档，`(plan_id, execute_order)` 唯一。

| 列               | 类型          | 空  | 默认        | 键                         |
| ---------------- | ------------- | --- | ----------- | -------------------------- |
| `id`             | `BIGINT`      | 否  | identity    | PK                         |
| `plan_id`        | `BIGINT`      | 否  | —           | FK→kx_schema_plan.id · IDX |
| `execute_order`  | `INTEGER`     | 否  | —           | —                          |
| `change_type`    | `VARCHAR(24)` | 否  | —           | —                          |
| `change_spec`    | `JSONB`       | 否  | —           | —                          |
| `ddl_text`       | `TEXT`        | 否  | —           | —                          |
| `rollback_sql`   | `TEXT`        | 否  | —           | —                          |
| `checksum`       | `VARCHAR(64)` | 否  | —           | —                          |
| `execute_status` | `VARCHAR(16)` | 否  | `'PENDING'` | —                          |
| `create_by`      | `VARCHAR(64)` | 否  | —           | —                          |
| `create_time`    | `TIMESTAMPTZ` | 否  | —           | —                          |
| `update_by`      | `VARCHAR(64)` | 否  | —           | —                          |
| `update_time`    | `TIMESTAMPTZ` | 否  | —           | —                          |

#### `kx_schema_version`

用途：结构版本快照（发布后不可变）

- 主键：`id`
- 键与索引：
  - `uk_schema_version`（`table_name`, `version`，唯一）

| 列                   | 类型          | 空  | 默认     | 键                              |
| -------------------- | ------------- | --- | -------- | ------------------------------- |
| `id`                 | `BIGINT`      | 否  | identity | PK                              |
| `table_name`         | `VARCHAR(63)` | 否  | —        | FK→kx_table_registry.table_name |
| `version`            | `INTEGER`     | 否  | —        | —                               |
| `plan_no`            | `VARCHAR(24)` | 否  | —        | —                               |
| `structure_snapshot` | `JSONB`       | 否  | —        | —                               |
| `create_time`        | `TIMESTAMPTZ` | 否  | —        | —                               |

#### `kx_ddl_change_log`

用途：DDL 台账（只追加：应用层仅 INSERT——成功失败均落行）

- 主键：`id`
- 键与索引：
  - `idx_ddl_log_table_time`（`table_name`, `create_time`）

| 列            | 类型          | 空  | 默认     | 键  |
| ------------- | ------------- | --- | -------- | --- |
| `id`          | `BIGINT`      | 否  | identity | PK  |
| `plan_no`     | `VARCHAR(24)` | 是  | —        | —   |
| `table_name`  | `VARCHAR(63)` | 否  | —        | —   |
| `operation`   | `VARCHAR(24)` | 否  | —        | —   |
| `ddl_text`    | `TEXT`        | 否  | —        | —   |
| `checksum`    | `VARCHAR(64)` | 是  | —        | —   |
| `operator`    | `VARCHAR(64)` | 否  | —        | —   |
| `approved_by` | `VARCHAR(64)` | 是  | —        | —   |
| `result`      | `VARCHAR(16)` | 否  | —        | —   |
| `duration_ms` | `BIGINT`      | 是  | —        | —   |
| `create_time` | `TIMESTAMPTZ` | 否  | —        | —   |

#### `kx_form_field_binding`

用途：表单字段↔物理列绑定（`form_key + field_key` 唯一；发布校验拦截未绑定字段）；设计器主表/容器声明行以空串哨兵落同一表（主表 `field_key=''`、容器 `column_name=''`，不占列绑定语义）。

- 主键：`id`
- 键与索引：
  - `uk_field_binding`（`form_key`, `field_key`，唯一）
  - `idx_field_binding_table`（`table_name`）

| 列            | 类型          | 空  | 默认     | 键                                    |
| ------------- | ------------- | --- | -------- | ------------------------------------- |
| `id`          | `BIGINT`      | 否  | identity | PK                                    |
| `form_key`    | `VARCHAR(64)` | 否  | —        | FK→kx_form_def.form_key               |
| `field_key`   | `VARCHAR(64)` | 否  | —        | —                                     |
| `table_name`  | `VARCHAR(63)` | 否  | —        | FK→kx_table_registry.table_name · IDX |
| `column_name` | `VARCHAR(63)` | 否  | —        | —                                     |
| `create_by`   | `VARCHAR(64)` | 否  | —        | —                                     |
| `create_time` | `TIMESTAMPTZ` | 否  | —        | —                                     |
| `update_by`   | `VARCHAR(64)` | 否  | —        | —                                     |
| `update_time` | `TIMESTAMPTZ` | 否  | —        | —                                     |

声明行口径：主表声明 `field_key=''` 且 `column_name=''`（`uk_field_binding` 天然至多一行）；subtable 容器声明 `field_key=<容器字段键>` 且 `column_name=''`。发布快照/导出/运行态表组装载只认 `column_name != ''` 的叶子列绑定；DDL 影响面 `fieldCount` 不计声明行。

#### `kx_form_def`

用途：表单定义主表（聚合根；`wo_type_code` 唯一 = 一个工单类型至多绑定一张表单）。

- 主键：`id`
- 键与索引：
  - `uk_form_key`（`form_key`，唯一）
  - `uk_form_wo_type_code`（`wo_type_code`，唯一）
  - `idx_form_def_category`（`category`）
  - `idx_form_def_status`（`status`）
  - `idx_form_def_source`（`source`）

| 列                 | 类型           | 空  | 默认       | 键                                |
| ------------------ | -------------- | --- | ---------- | --------------------------------- |
| `id`               | `BIGINT`       | 否  | identity   | PK                                |
| `form_key`         | `VARCHAR(64)`  | 否  | —          | UQ                                |
| `name`             | `VARCHAR(128)` | 否  | —          | —                                 |
| `category`         | `VARCHAR(64)`  | 是  | —          | IDX                               |
| `description`      | `VARCHAR(512)` | 是  | —          | —                                 |
| `wo_type_code`     | `VARCHAR(6)`   | 是  | —          | UQ · FK→kx_wo_type.type_code      |
| `status`           | `VARCHAR(16)`  | 否  | `'DRAFT'`  | IDX                               |
| `current_version`  | `INTEGER`      | 否  | `0`        | —                                 |
| `fields_finalized` | `BOOLEAN`      | 否  | `FALSE`    | —                                 |
| `deleted`          | `BOOLEAN`      | 否  | `FALSE`    | —                                 |
| `source`           | `VARCHAR(16)`  | 否  | `'CUSTOM'` | IDX                               |
| `version_no`       | `BIGINT`       | 否  | `0`        | —                                 |
| `create_by`        | `VARCHAR(64)`  | 否  | —          | —                                 |
| `create_time`      | `TIMESTAMPTZ`  | 否  | —          | —                                 |
| `update_by`        | `VARCHAR(64)`  | 否  | —          | —                                 |
| `update_time`      | `TIMESTAMPTZ`  | 否  | —          | —                                 |
| `publish_config`   | `JSONB`        | 是  | —          | —                                 |
| `wo_dispatch_spec` | `JSONB`        | 是  | —          | 工单分派草稿（步骤⑥，按表单 CAS） |

#### `kx_form_field`

用途：表单字段行（`form_key + field_key` 唯一，含废弃行——字段键永不复用）。

- 主键：`id`
- 键与索引：
  - `uk_form_field`（`form_key`, `field_key`，唯一）
  - `idx_form_field_parent`（`form_key`, `parent_field_key`）
  - `idx_form_field_datatype`（`form_key`, `data_type`）
  - `idx_form_field_dict`（`dict_key`）
  - `idx_form_field_sensitivity`（`sensitivity_level`）
- `field_key` 为三段路径（上限 196 字符），唯一索引包含废弃行——字段键永不复用。
- `dict_key` 软引用字典；`semantic_role` 承载语义角色（发起人/部门/坐标等）。

| 列                  | 类型           | 空  | 默认     | 键                             |
| ------------------- | -------------- | --- | -------- | ------------------------------ |
| `id`                | `BIGINT`       | 否  | identity | PK                             |
| `form_key`          | `VARCHAR(64)`  | 否  | —        | FK→kx_form_def.form_key        |
| `field_key`         | `VARCHAR(196)` | 否  | —        | —                              |
| `parent_field_key`  | `VARCHAR(64)`  | 是  | —        | —                              |
| `label`             | `VARCHAR(128)` | 否  | —        | —                              |
| `data_type`         | `VARCHAR(32)`  | 否  | —        | —                              |
| `widget`            | `VARCHAR(64)`  | 否  | —        | —                              |
| `required_flag`     | `BOOLEAN`      | 否  | `FALSE`  | —                              |
| `readonly_flag`     | `BOOLEAN`      | 否  | `FALSE`  | —                              |
| `hidden_flag`       | `BOOLEAN`      | 否  | `FALSE`  | —                              |
| `dict_key`          | `VARCHAR(64)`  | 是  | —        | FK→kx_dict_type.dict_key · IDX |
| `dict_leaf_only`    | `BOOLEAN`      | 否  | `TRUE`   | —                              |
| `semantic_role`     | `VARCHAR(16)`  | 是  | —        | —                              |
| `sensitivity_level` | `VARCHAR(8)`   | 否  | `'NONE'` | IDX                            |
| `sort_no`           | `INTEGER`      | 否  | `0`      | —                              |
| `group_name`        | `VARCHAR(64)`  | 是  | —        | —                              |
| `deprecated`        | `BOOLEAN`      | 否  | `FALSE`  | —                              |
| `ext_json`          | `JSONB`        | 是  | —        | —                              |
| `version_no`        | `BIGINT`       | 否  | `0`      | —                              |
| `create_by`         | `VARCHAR(64)`  | 否  | —        | —                              |
| `create_time`       | `TIMESTAMPTZ`  | 否  | —        | —                              |
| `update_by`         | `VARCHAR(64)`  | 否  | —        | —                              |
| `update_time`       | `TIMESTAMPTZ`  | 否  | —        | —                              |

#### `kx_form_layout`

用途：布局树草稿现态（一表单一行）

- 主键：`id`
- 键与索引：
  - `uk_form_layout_key`（`form_key`，唯一）

| 列            | 类型          | 空  | 默认     | 键                           |
| ------------- | ------------- | --- | -------- | ---------------------------- |
| `id`          | `BIGINT`      | 否  | identity | PK                           |
| `form_key`    | `VARCHAR(64)` | 否  | —        | UQ · FK→kx_form_def.form_key |
| `layout_tree` | `JSONB`       | 否  | —        | —                            |
| `version_no`  | `BIGINT`      | 否  | `0`      | —                            |
| `create_by`   | `VARCHAR(64)` | 否  | —        | —                            |
| `create_time` | `TIMESTAMPTZ` | 否  | —        | —                            |
| `update_by`   | `VARCHAR(64)` | 否  | —        | —                            |
| `update_time` | `TIMESTAMPTZ` | 否  | —        | —                            |

#### `kx_form_version`

用途：表单发布快照（不可变；二元锁定 = bindings + tableVersions）。

- 主键：`id`
- 键与索引：
  - `uk_form_version`（`form_key`, `version`，唯一）
  - `idx_form_version_key`（`form_key`）
- 发布后不可变；`snapshot` 内二元锁定 = `bindings`（字段↔列）+ `tableVersions`（表结构版本集）。
- `dict_keys` / `deprecated_keys` 记录发布时引用的字典与废止字段键。

| 列                | 类型          | 空  | 默认     | 键                            |
| ----------------- | ------------- | --- | -------- | ----------------------------- |
| `id`              | `BIGINT`      | 否  | identity | PK                            |
| `form_key`        | `VARCHAR(64)` | 否  | —        | FK→kx_form_def.form_key · IDX |
| `version`         | `INTEGER`     | 否  | —        | —                             |
| `snapshot`        | `JSONB`       | 否  | —        | —                             |
| `dict_keys`       | `JSONB`       | 是  | —        | —                             |
| `deprecated_keys` | `JSONB`       | 是  | —        | —                             |
| `version_no`      | `BIGINT`      | 否  | `0`      | —                             |
| `create_by`       | `VARCHAR(64)` | 否  | —        | —                             |
| `create_time`     | `TIMESTAMPTZ` | 否  | —        | —                             |
| `update_by`       | `VARCHAR(64)` | 否  | —        | —                             |
| `update_time`     | `TIMESTAMPTZ` | 否  | —        | —                             |

#### `kx_form_widget`

用途：组件类型注册表（D20 权威源；默认组件按 dataType × 字典形态全表唯一）。

- 主键：`id`
- 键与索引：
  - `uk_form_widget_key`（`widget_key`，唯一）
  - `idx_form_widget_source`（`source`）
  - `idx_form_widget_status`（`status`）
  - 20 个 `uk_form_widget_default_<dataType>` 部分唯一索引（`default_for` 包含对应 dataType 时生效；完整清单见 V1 迁移）
- D20 权威源；`source` ∈ `BUILTIN` / `CUSTOM` / `PLUGIN`，`data_types` 为封闭集（20 值）。

| 列               | 类型           | 空  | 默认        | 键  |
| ---------------- | -------------- | --- | ----------- | --- |
| `id`             | `BIGINT`       | 否  | identity    | PK  |
| `widget_key`     | `VARCHAR(64)`  | 否  | —           | UQ  |
| `name`           | `VARCHAR(128)` | 否  | —           | —   |
| `description`    | `VARCHAR(512)` | 是  | —           | —   |
| `icon`           | `VARCHAR(64)`  | 是  | —           | —   |
| `category`       | `VARCHAR(32)`  | 是  | —           | —   |
| `sort_no`        | `INTEGER`      | 否  | `0`         | —   |
| `data_types`     | `JSONB`        | 否  | —           | —   |
| `default_for`    | `JSONB`        | 是  | —           | —   |
| `dict_structure` | `VARCHAR(8)`   | 是  | —           | —   |
| `config_schema`  | `JSONB`        | 是  | —           | —   |
| `renderer`       | `VARCHAR(64)`  | 是  | —           | —   |
| `source`         | `VARCHAR(16)`  | 否  | —           | IDX |
| `plugin_id`      | `VARCHAR(64)`  | 是  | —           | —   |
| `status`         | `VARCHAR(16)`  | 否  | `'ENABLED'` | IDX |
| `version_no`     | `BIGINT`       | 否  | `0`         | —   |
| `create_by`      | `VARCHAR(64)`  | 否  | —           | —   |
| `create_time`    | `TIMESTAMPTZ`  | 否  | —           | —   |
| `update_by`      | `VARCHAR(64)`  | 否  | —           | —   |
| `update_time`    | `TIMESTAMPTZ`  | 否  | —           | —   |

#### `kx_wo_type`

用途：工单类型三级树（`AABBCC` 路径码；`parent_code` 哨兵空串）。

- 主键：`id`
- 键与索引：
  - `uk_wo_type_code`（`type_code`，唯一）
  - `uk_wo_type_prefix`（`prefix`，唯一）
  - `uk_wo_type_parent_name`（`parent_code`, `name`，唯一）
  - `idx_wo_type_parent`（`parent_code`）
  - `idx_wo_type_source`（`source`）

| 列            | 类型          | 空  | 默认        | 键                            |
| ------------- | ------------- | --- | ----------- | ----------------------------- |
| `id`          | `BIGINT`      | 否  | identity    | PK                            |
| `type_code`   | `VARCHAR(6)`  | 否  | —           | UQ                            |
| `name`        | `VARCHAR(64)` | 否  | —           | —                             |
| `level`       | `INTEGER`     | 否  | —           | —                             |
| `parent_code` | `VARCHAR(6)`  | 否  | `''`        | FK→kx_wo_type.type_code · IDX |
| `sort_no`     | `INTEGER`     | 否  | `0`         | —                             |
| `status`      | `VARCHAR(16)` | 否  | `'ENABLED'` | —                             |
| `prefix`      | `VARCHAR(4)`  | 是  | —           | UQ                            |
| `source`      | `VARCHAR(16)` | 否  | `'CUSTOM'`  | IDX                           |
| `version_no`  | `BIGINT`      | 否  | `0`         | —                             |
| `create_by`   | `VARCHAR(64)` | 否  | —           | —                             |
| `create_time` | `TIMESTAMPTZ` | 否  | —           | —                             |
| `update_by`   | `VARCHAR(64)` | 否  | —           | —                             |
| `update_time` | `TIMESTAMPTZ` | 否  | —           | —                             |

#### `kx_dict_type`

用途：字典类型（`dict_key` 唯一；`FLAT/TREE` 创建后不可改）。

- 主键：`id`
- 键与索引：
  - `uk_dict_type_key`（`dict_key`，唯一）
  - `idx_dict_type_status`（`status`）

| 列            | 类型           | 空  | 默认        | 键  |
| ------------- | -------------- | --- | ----------- | --- |
| `id`          | `BIGINT`       | 否  | identity    | PK  |
| `dict_key`    | `VARCHAR(64)`  | 否  | —           | UQ  |
| `name`        | `VARCHAR(128)` | 否  | —           | —   |
| `description` | `VARCHAR(512)` | 是  | —           | —   |
| `structure`   | `VARCHAR(8)`   | 否  | —           | —   |
| `status`      | `VARCHAR(16)`  | 否  | `'ENABLED'` | IDX |
| `version_no`  | `BIGINT`       | 否  | `0`         | —   |
| `create_by`   | `VARCHAR(64)`  | 否  | —           | —   |
| `create_time` | `TIMESTAMPTZ`  | 否  | —           | —   |
| `update_by`   | `VARCHAR(64)`  | 否  | —           | —   |
| `update_time` | `TIMESTAMPTZ`  | 否  | —           | —   |

#### `kx_dict_item`

用途：字典项（`dict_key + item_code` 唯一即存储码；`ext_json` 承载图标/颜色等扩展）。

- 主键：`id`
- 键与索引：
  - `uk_dict_item`（`dict_key`, `item_code`，唯一）
  - `idx_dict_item_parent`（`dict_key`, `parent_code`）

| 列            | 类型           | 空  | 默认        | 键                       |
| ------------- | -------------- | --- | ----------- | ------------------------ |
| `id`          | `BIGINT`       | 否  | identity    | PK                       |
| `dict_key`    | `VARCHAR(64)`  | 否  | —           | FK→kx_dict_type.dict_key |
| `item_code`   | `VARCHAR(64)`  | 否  | —           | —                        |
| `label`       | `VARCHAR(128)` | 否  | —           | —                        |
| `parent_code` | `VARCHAR(64)`  | 否  | `''`        | —                        |
| `sort_no`     | `INTEGER`      | 否  | `0`         | —                        |
| `status`      | `VARCHAR(16)`  | 否  | `'ENABLED'` | —                        |
| `ext_json`    | `JSONB`        | 是  | —           | —                        |
| `version_no`  | `BIGINT`       | 否  | `0`         | —                        |
| `create_by`   | `VARCHAR(64)`  | 否  | —           | —                        |
| `create_time` | `TIMESTAMPTZ`  | 否  | —           | —                        |
| `update_by`   | `VARCHAR(64)`  | 否  | —           | —                        |
| `update_time` | `TIMESTAMPTZ`  | 否  | —           | —                        |

#### `kx_form_table_group`

用途：表单表组草稿（MAIN/SUB/MANAGED/ASSOC 角色；`form_key + table_name` 唯一，一表单族一表组）。

- 主键：`id`
- 键与索引：
  - `uk_form_table_group`（`form_key`, `table_name`，唯一）
  - `idx_form_table_group_form`（`form_key`）
  - `idx_form_table_group_table`（`table_name`）

| 列                  | 类型           | 空  | 默认 | 键                                    |
| ------------------- | -------------- | --- | ---- | ------------------------------------- |
| `id`                | `BIGSERIAL`    | 否  | 自增 | PK                                    |
| `form_key`          | `VARCHAR(64)`  | 否  | —    | FK→kx_form_def.form_key · IDX         |
| `table_name`        | `VARCHAR(64)`  | 否  | —    | FK→kx_table_registry.table_name · IDX |
| `role`              | `VARCHAR(16)`  | 否  | —    | —                                     |
| `parent_table_name` | `VARCHAR(64)`  | 是  | —    | —                                     |
| `join_column`       | `VARCHAR(64)`  | 是  | —    | —                                     |
| `display_name`      | `VARCHAR(128)` | 是  | —    | —                                     |
| `sort_no`           | `INTEGER`      | 否  | `0`  | —                                     |
| `version_no`        | `BIGINT`       | 否  | `0`  | —                                     |
| `create_by`         | `VARCHAR(64)`  | 否  | —    | —                                     |
| `create_time`       | `TIMESTAMPTZ`  | 否  | —    | —                                     |
| `update_by`         | `VARCHAR(64)`  | 否  | —    | —                                     |
| `update_time`       | `TIMESTAMPTZ`  | 否  | —    | —                                     |

### 6.3 工单运行态域

工单六态状态机的持久化面；`kx_work_order` 是单据聚合根，其余为迁移日志、池、延期、数据快照与闸位。

共 7 张表。

#### `kx_work_order`

用途：工单主表（ORDER 表组根；单据维度权威列集 + 六态状态机）。

- 主键：`id`
- 键与索引：
  - `uk_wo_business_key`（`business_key`，唯一）
  - `idx_wo_status`（`status`）
  - `idx_wo_type_code`（`wo_type_code`）
  - `idx_wo_dept_code`（`dept_code`）
  - `idx_wo_started_by`（`started_by`）
  - `idx_wo_started_at`（`started_at`）
  - `idx_wo_deadline_at`（`deadline_at`）
  - `idx_wo_status_handler`（`status`, `handler_actor`, `assigned_at`）
  - `idx_wo_status_pool`（`status`, `pool_key`, `assigned_at`）
  - `idx_wo_handler_actor`（`handler_actor`）
- `status` 六态封闭集：`PENDING_APPROVAL` / `PENDING_DISPATCH` / `PENDING_ACCEPT` / `PROCESSING` / `CLOSED` / `CANCELLED`。
- 管控列（`status` 与各时刻列）只经状态命令写，表单数据不可写；`doc_version` 单调递增。
- `business_key` 是行内唯一业务键，全链路（流程/分派/SLA/消息/审计/动态表）以它关联。

| 列                      | 类型            | 空  | 默认       | 键                                                                                   |
| ----------------------- | --------------- | --- | ---------- | ------------------------------------------------------------------------------------ |
| `id`                    | `BIGINT`        | 否  | identity   | PK                                                                                   |
| `business_key`          | `VARCHAR(64)`   | 否  | —          | UQ                                                                                   |
| `form_key`              | `VARCHAR(64)`   | 否  | —          | FK→kx_form_def.form_key                                                              |
| `form_version`          | `INTEGER`       | 否  | —          | —                                                                                    |
| `dispatch_release_id`   | `VARCHAR(64)`   | 是  | —          | 逻辑引用 `kx_flow_form_release.release_id`；建单锁定                                 |
| `flow_release_id`       | `VARCHAR(64)`   | 是  | —          | 逻辑引用 `kx_flow_form_release.release_id`；建单锁定，本单全部审批闸位与节点视图共读 |
| `wo_type_code`          | `VARCHAR(6)`    | 否  | —          | FK→kx_wo_type.type_code · IDX                                                        |
| `wo_type_sub_code`      | `VARCHAR(6)`    | 是  | —          | —                                                                                    |
| `dept_code`             | `VARCHAR(64)`   | 否  | —          | FK→kx_org_unit.org_key · IDX                                                         |
| `dept_name`             | `VARCHAR(128)`  | 否  | —          | —                                                                                    |
| `title`                 | `VARCHAR(256)`  | 是  | —          | —                                                                                    |
| `description`           | `VARCHAR(2048)` | 是  | —          | —                                                                                    |
| `priority`              | `VARCHAR(16)`   | 否  | `'NORMAL'` | —                                                                                    |
| `started_by`            | `VARCHAR(64)`   | 否  | —          | FK→kx_person.username · IDX                                                          |
| `started_by_name`       | `VARCHAR(64)`   | 是  | —          | —                                                                                    |
| `started_at`            | `TIMESTAMPTZ`   | 否  | —          | IDX                                                                                  |
| `handler_actor`         | `VARCHAR(64)`   | 是  | —          | FK→kx_person.username · IDX                                                          |
| `handler_name`          | `VARCHAR(64)`   | 是  | —          | —                                                                                    |
| `pool_key`              | `VARCHAR(64)`   | 是  | —          | FK→kx_wo_pool.pool_key                                                               |
| `pool_name`             | `VARCHAR(128)`  | 是  | —          | —                                                                                    |
| `source_channel`        | `VARCHAR(16)`   | 否  | —          | —                                                                                    |
| `source_system`         | `VARCHAR(64)`   | 是  | —          | FK→kx_intake_credential.system_key                                                   |
| `deadline_at`           | `TIMESTAMPTZ`   | 是  | —          | IDX                                                                                  |
| `longitude`             | `NUMERIC(10,7)` | 是  | —          | —                                                                                    |
| `latitude`              | `NUMERIC(9,7)`  | 是  | —          | —                                                                                    |
| `coord_system`          | `VARCHAR(8)`    | 是  | `'GCJ02'`  | —                                                                                    |
| `processing_started_at` | `TIMESTAMPTZ`   | 是  | —          | —                                                                                    |
| `completed_at`          | `TIMESTAMPTZ`   | 是  | —          | —                                                                                    |
| `assigned_at`           | `TIMESTAMPTZ`   | 是  | —          | —                                                                                    |
| `close_reason`          | `VARCHAR(32)`   | 是  | —          | —                                                                                    |
| `status`                | `VARCHAR(24)`   | 否  | —          | IDX                                                                                  |
| `doc_version`           | `INTEGER`       | 否  | `1`        | —                                                                                    |
| `version_no`            | `BIGINT`        | 否  | `0`        | —                                                                                    |
| `create_by`             | `VARCHAR(64)`   | 否  | —          | —                                                                                    |
| `create_time`           | `TIMESTAMPTZ`   | 否  | —          | —                                                                                    |
| `update_by`             | `VARCHAR(64)`   | 否  | —          | —                                                                                    |
| `update_time`           | `TIMESTAMPTZ`   | 否  | —          | —                                                                                    |

#### `kx_wo_transition`

用途：工单迁移日志（append-only 业务审计权威；`business_key + seq` 唯一，`event_id` 幂等）。

- 主键：`id`
- 键与索引：
  - `uk_wo_transition_event`（`event_id`，唯一）
  - `uk_wo_transition_seq`（`business_key`, `seq`，唯一）
  - `idx_wo_transition_business_time`（`business_key`, `occurred_at`）
- `seq` = 迁移后的 `version_no`；`business_key + seq` 唯一，`event_id` 唯一即幂等层。
- 只追加业务审计权威；`detail` JSONB 承载动作上下文。

| 列             | 类型           | 空  | 默认      | 键                            |
| -------------- | -------------- | --- | --------- | ----------------------------- |
| `id`           | `BIGINT`       | 否  | identity  | PK                            |
| `business_key` | `VARCHAR(64)`  | 否  | —         | FK→kx_work_order.business_key |
| `seq`          | `BIGINT`       | 否  | —         | —                             |
| `from_status`  | `VARCHAR(24)`  | 是  | —         | —                             |
| `to_status`    | `VARCHAR(24)`  | 否  | —         | —                             |
| `action`       | `VARCHAR(24)`  | 否  | —         | —                             |
| `actor_key`    | `VARCHAR(64)`  | 否  | —         | —                             |
| `actor_name`   | `VARCHAR(64)`  | 是  | —         | —                             |
| `actor_type`   | `VARCHAR(8)`   | 否  | `'HUMAN'` | —                             |
| `reason`       | `VARCHAR(512)` | 是  | —         | —                             |
| `event_id`     | `VARCHAR(64)`  | 否  | —         | UQ                            |
| `occurred_at`  | `TIMESTAMPTZ`  | 否  | —         | —                             |
| `detail`       | `JSONB`        | 是  | —         | —                             |
| `create_by`    | `VARCHAR(64)`  | 否  | —         | —                             |
| `create_time`  | `TIMESTAMPTZ`  | 否  | —         | —                             |
| `update_by`    | `VARCHAR(64)`  | 否  | —         | —                             |
| `update_time`  | `TIMESTAMPTZ`  | 否  | —         | —                             |

#### `kx_wo_handle_record`

用途：人员办理台账（人 + 动作 + 工单，append-only）：按用户名查询历史工单（我经手）与人员维度统计。与 `kx_wo_transition` 同事务双写、`event_id` 同锚；`action` 词表 = 状态命令动作 ∪ `PRIORITY_CHANGE`。

- 主键：`id`
- 键与索引：
  - `uk_wo_handle_event`（`event_id`，唯一）
  - `idx_wo_handle_actor_time`（`actor_key`, `occurred_at` DESC, `id` DESC）
  - `idx_wo_handle_business_time`（`business_key`, `occurred_at`）
- 只追加：无 update/delete 语义；`update_*` 恒等 `create_*`。
- `actor_type` 区分 HUMAN / SYSTEM（统计口径取 HUMAN）；`from_status` 可空（空派单 / 优先级调整不改状态）。

| 列             | 类型          | 空  | 默认      | 键                            |
| -------------- | ------------- | --- | --------- | ----------------------------- |
| `id`           | `BIGINT`      | 否  | identity  | PK                            |
| `business_key` | `VARCHAR(64)` | 否  | —         | FK→kx_work_order.business_key |
| `actor_key`    | `VARCHAR(64)` | 否  | —         | IDX                           |
| `actor_name`   | `VARCHAR(64)` | 是  | —         | —                             |
| `actor_type`   | `VARCHAR(8)`  | 否  | `'HUMAN'` | —                             |
| `action`       | `VARCHAR(24)` | 否  | —         | —                             |
| `from_status`  | `VARCHAR(24)` | 是  | —         | —                             |
| `to_status`    | `VARCHAR(24)` | 是  | —         | —                             |
| `event_id`     | `VARCHAR(64)` | 否  | —         | UQ                            |
| `occurred_at`  | `TIMESTAMPTZ` | 否  | —         | IDX                           |
| `create_by`    | `VARCHAR(64)` | 否  | —         | —                             |
| `create_time`  | `TIMESTAMPTZ` | 否  | —         | —                             |
| `update_by`    | `VARCHAR(64)` | 否  | —         | —                             |
| `update_time`  | `TIMESTAMPTZ` | 否  | —         | —                             |

#### `kx_wo_pool`

用途：工单池（成员资格派生不建成员表：scope_type × scope_keys）。

- 主键：`id`
- 键与索引：
  - `uk_wo_pool_key`（`pool_key`，唯一）

| 列            | 类型           | 空  | 默认        | 键  |
| ------------- | -------------- | --- | ----------- | --- |
| `id`          | `BIGINT`       | 否  | identity    | PK  |
| `pool_key`    | `VARCHAR(64)`  | 否  | —           | UQ  |
| `name`        | `VARCHAR(128)` | 否  | —           | —   |
| `scope_type`  | `VARCHAR(16)`  | 否  | `'ORG'`     | —   |
| `scope_keys`  | `JSONB`        | 是  | —           | —   |
| `strategy`    | `VARCHAR(16)`  | 否  | `'MANUAL'`  | —   |
| `status`      | `VARCHAR(16)`  | 否  | `'ENABLED'` | —   |
| `version_no`  | `BIGINT`       | 否  | `0`         | —   |
| `create_by`   | `VARCHAR(64)`  | 否  | —           | —   |
| `create_time` | `TIMESTAMPTZ`  | 否  | —           | —   |
| `update_by`   | `VARCHAR(64)`  | 否  | —           | —   |
| `update_time` | `TIMESTAMPTZ`  | 否  | —           | —   |

#### `kx_wo_extension`

用途：普适延期申请（每单至多一条 PENDING；部分唯一索引兜底）。

- 主键：`id`
- 键与索引：
  - `uq_wo_extension_pending`（`business_key`）WHERE `status = 'PENDING'`

| 列                      | 类型           | 空  | 默认     | 键                                 |
| ----------------------- | -------------- | --- | -------- | ---------------------------------- |
| `id`                    | `BIGINT`       | 否  | identity | PK                                 |
| `business_key`          | `VARCHAR(64)`  | 否  | —        | UQ · FK→kx_work_order.business_key |
| `applicant`             | `VARCHAR(64)`  | 否  | —        | —                                  |
| `orig_deadline_at`      | `TIMESTAMPTZ`  | 是  | —        | —                                  |
| `requested_deadline_at` | `TIMESTAMPTZ`  | 否  | —        | —                                  |
| `reason`                | `VARCHAR(512)` | 否  | —        | —                                  |
| `status`                | `VARCHAR(16)`  | 否  | —        | —                                  |
| `dispatch_rule_key`     | `VARCHAR(64)`  | 是  | —        | —                                  |
| `approver_source`       | `VARCHAR(32)`  | 是  | —        | —                                  |
| `resolved_approvers`    | `JSONB`        | 是  | —        | —                                  |
| `approver_actor`        | `VARCHAR(64)`  | 是  | —        | —                                  |
| `approved_at`           | `TIMESTAMPTZ`  | 是  | —        | —                                  |
| `approve_comment`       | `VARCHAR(512)` | 是  | —        | —                                  |
| `create_by`             | `VARCHAR(64)`  | 否  | —        | —                                  |
| `create_time`           | `TIMESTAMPTZ`  | 否  | —        | —                                  |
| `update_by`             | `VARCHAR(64)`  | 否  | —        | —                                  |
| `update_time`           | `TIMESTAMPTZ`  | 否  | —        | —                                  |

#### `kx_form_data_version`

用途：表单数据版本快照（提交时点冻结数据树；`business_key + doc_version` 唯一）。

- 主键：`id`
- 键与索引：
  - `uk_form_data_version`（`business_key`, `doc_version`，唯一）
- `doc_version` 快照读：提交时点冻结数据树；`(business_key, doc_version)` 唯一。

| 列             | 类型          | 空  | 默认     | 键                            |
| -------------- | ------------- | --- | -------- | ----------------------------- |
| `id`           | `BIGINT`      | 否  | identity | PK                            |
| `business_key` | `VARCHAR(64)` | 否  | —        | FK→kx_work_order.business_key |
| `doc_version`  | `INTEGER`     | 否  | —        | —                             |
| `payload`      | `JSONB`       | 否  | —        | —                             |
| `create_by`    | `VARCHAR(64)` | 否  | —        | —                             |
| `create_time`  | `TIMESTAMPTZ` | 否  | —        | —                             |

#### `kx_wo_draft`

用途：工单草稿（两步向导 30s 自动暂存；发起人本人可见，PUT 走 version_no CAS）。

- 主键：`id`
- 键与索引：
  - `uk_wo_draft_id`（`draft_id`，唯一）
  - `idx_wo_draft_actor_time`（`create_by`, `update_time DESC`）

| 列               | 类型           | 空  | 默认     | 键                      |
| ---------------- | -------------- | --- | -------- | ----------------------- |
| `id`             | `BIGINT`       | 否  | identity | PK                      |
| `draft_id`       | `VARCHAR(64)`  | 否  | —        | UQ                      |
| `form_key`       | `VARCHAR(64)`  | 否  | —        | FK→kx_form_def.form_key |
| `schema_version` | `INTEGER`      | 否  | —        | —                       |
| `title`          | `VARCHAR(200)` | 是  | —        | —                       |
| `payload`        | `JSONB`        | 否  | —        | —                       |
| `version_no`     | `BIGINT`       | 否  | `0`      | —                       |
| `deleted`        | `BOOLEAN`      | 否  | `FALSE`  | —                       |
| `create_by`      | `VARCHAR(64)`  | 否  | —        | —                       |
| `create_time`    | `TIMESTAMPTZ`  | 否  | —        | —                       |
| `update_by`      | `VARCHAR(64)`  | 否  | —        | —                       |
| `update_time`    | `TIMESTAMPTZ`  | 否  | —        | —                       |

#### `kx_wo_gate_instance`

用途：工单审批闸位实例（PRE / 中后置；闸位不是工单状态，与六态解耦）。

- 主键：`id`
- 键与索引：
  - `uk_wo_gate_inflight`（`business_key`, `gate`）WHERE `status = 'IN_FLIGHT'`
  - `uk_wo_gate_approval_instance`（`approval_instance_id`，唯一）
  - `idx_wo_gate_business`（`business_key`, `create_time`）

| 列                     | 类型            | 空  | 默认 | 键                                     |
| ---------------------- | --------------- | --- | ---- | -------------------------------------- |
| `id`                   | `VARCHAR(32)`   | 否  | —    | PK                                     |
| `business_key`         | `VARCHAR(64)`   | 否  | —    | FK→kx_work_order.business_key          |
| `gate`                 | `VARCHAR(16)`   | 否  | —    | —                                      |
| `def_key`              | `VARCHAR(128)`  | 否  | —    | —                                      |
| `approval_instance_id` | `VARCHAR(128)`  | 否  | —    | UQ · FK→kx_flow_execution.business_key |
| `submit_doc_version`   | `INTEGER`       | 否  | —    | —                                      |
| `request_payload`      | `JSONB`         | 是  | —    | —                                      |
| `status`               | `VARCHAR(16)`   | 否  | —    | —                                      |
| `decided_by`           | `VARCHAR(64)`   | 是  | —    | —                                      |
| `decided_at`           | `TIMESTAMPTZ`   | 是  | —    | —                                      |
| `comment`              | `VARCHAR(2000)` | 是  | —    | —                                      |
| `create_by`            | `VARCHAR(64)`   | 否  | —    | —                                      |
| `create_time`          | `TIMESTAMPTZ`   | 否  | —    | —                                      |
| `update_by`            | `VARCHAR(64)`   | 否  | —    | —                                      |
| `update_time`          | `TIMESTAMPTZ`   | 否  | —    | —                                      |

### 6.4 流程域

定义资产与执行态内核分置：定义三表可变（含草稿轴），执行态四表 `rev` 乐观锁，历史四表只追加。

共 14 张表。

#### `kx_process_def`

用途：流程定义资产（定义态可变 + 草稿轴 `draft_xml`；`process_def_key` 唯一）。

- 主键：`id`
- 键与索引：
  - `uk_process_def_key`（`process_def_key`，唯一）
  - `idx_process_def_category`（`category_key`）
  - `idx_process_def_status`（`status`）

| 列                 | 类型           | 空  | 默认        | 键  |
| ------------------ | -------------- | --- | ----------- | --- |
| `id`               | `BIGSERIAL`    | 否  | 自增        | PK  |
| `process_def_key`  | `VARCHAR(128)` | 否  | —           | UQ  |
| `name`             | `VARCHAR(128)` | 否  | —           | —   |
| `description`      | `VARCHAR(512)` | 是  | —           | —   |
| `category_key`     | `VARCHAR(64)`  | 是  | —           | IDX |
| `source`           | `VARCHAR(16)`  | 否  | `'CUSTOM'`  | —   |
| `status`           | `VARCHAR(16)`  | 否  | `'EDITING'` | IDX |
| `deleted`          | `BOOLEAN`      | 否  | `FALSE`     | —   |
| `version_no`       | `BIGINT`       | 否  | `0`         | —   |
| `create_by`        | `VARCHAR(64)`  | 否  | —           | —   |
| `create_time`      | `TIMESTAMPTZ`  | 否  | —           | —   |
| `update_by`        | `VARCHAR(64)`  | 否  | —           | —   |
| `update_time`      | `TIMESTAMPTZ`  | 否  | —           | —   |
| `draft_xml`        | `TEXT`         | 是  | —           | —   |
| `draft_version_no` | `BIGINT`       | 否  | `0`         | —   |

#### `kx_process_version`

用途：流程版本资产（BPMN XML 原文 + 编译 IR + 扩展 + layout；发布后不可变）。

- 主键：`id`
- 键与索引：
  - `uk_process_version`（`process_def_key`, `version`，唯一）

| 列                  | 类型           | 空  | 默认 | 键                                |
| ------------------- | -------------- | --- | ---- | --------------------------------- |
| `id`                | `BIGSERIAL`    | 否  | 自增 | PK                                |
| `process_def_key`   | `VARCHAR(128)` | 否  | —    | FK→kx_process_def.process_def_key |
| `version`           | `INTEGER`      | 否  | —    | —                                 |
| `bpmn_xml`          | `TEXT`         | 否  | —    | —                                 |
| `ext_json`          | `JSONB`        | 是  | —    | —                                 |
| `flow_config_json`  | `JSONB`        | 是  | —    | —                                 |
| `layout_json`       | `JSONB`        | 是  | —    | —                                 |
| `ir_json`           | `JSONB`        | 是  | —    | —                                 |
| `ir_schema_version` | `INTEGER`      | 否  | `1`  | —                                 |
| `ir_hash`           | `VARCHAR(64)`  | 是  | —    | —                                 |
| `compiler_version`  | `VARCHAR(32)`  | 是  | —    | —                                 |
| `published_at`      | `TIMESTAMPTZ`  | 是  | —    | —                                 |
| `version_no`        | `BIGINT`       | 否  | `0`  | —                                 |
| `create_by`         | `VARCHAR(64)`  | 否  | —    | —                                 |
| `create_time`       | `TIMESTAMPTZ`  | 否  | —    | —                                 |
| `update_by`         | `VARCHAR(64)`  | 否  | —    | —                                 |
| `update_time`       | `TIMESTAMPTZ`  | 否  | —    | —                                 |

#### `kx_process_publish_snapshot`

用途：流程发布快照（INSERT-only；三元锁定 + `ir_hash` 完整性锚）。

- 主键：`id`
- 键与索引：
  - `uk_process_publish_snapshot`（`process_def_key`, `process_version`，唯一）

| 列                  | 类型           | 空  | 默认 | 键                                |
| ------------------- | -------------- | --- | ---- | --------------------------------- |
| `id`                | `BIGSERIAL`    | 否  | 自增 | PK                                |
| `process_def_key`   | `VARCHAR(128)` | 否  | —    | FK→kx_process_def.process_def_key |
| `process_version`   | `INTEGER`      | 否  | —    | —                                 |
| `snapshot_json`     | `JSONB`        | 是  | —    | —                                 |
| `references_json`   | `JSONB`        | 是  | —    | —                                 |
| `node_configs_json` | `JSONB`        | 是  | —    | —                                 |
| `ir_hash`           | `VARCHAR(64)`  | 是  | —    | —                                 |
| `created_at`        | `TIMESTAMPTZ`  | 否  | —    | —                                 |

#### `kx_flow_execution`

用途：执行树 / token 载体（根执行行 = 实例头，持 `business_key` 唯一 + 钉版 IR）。

- 主键：`id`
- 键与索引：
  - `uk_flow_business_key`（`business_key`，唯一）
  - `idx_flow_execution_instance`（`instance_id`）
  - `idx_flow_execution_parent`（`parent_execution_id`）
  - `idx_flow_execution_state`（`state`）
- 根执行行 = 实例头：`def_key` / `process_version` / `ir_json` / `release_id` 仅根行非空。
- `business_key` 在根行唯一（`uk_flow_business_key`）；行 id 由 `kx_flow_row_seq` 跨四表分配。
- `rev` 为内核 CAS 载体（等价 `version_no`），执行态表无审计四件套。

| 列                    | 类型           | 空  | 默认        | 键                                 |
| --------------------- | -------------- | --- | ----------- | ---------------------------------- |
| `id`                  | `BIGINT`       | 否  | —           | PK                                 |
| `instance_id`         | `VARCHAR(64)`  | 否  | —           | IDX                                |
| `parent_execution_id` | `BIGINT`       | 是  | —           | FK→kx_flow_execution.id · IDX      |
| `business_key`        | `VARCHAR(64)`  | 是  | —           | UQ · FK→kx_work_order.business_key |
| `activity_id`         | `VARCHAR(128)` | 是  | —           | —                                  |
| `scope`               | `VARCHAR(16)`  | 否  | `'PROCESS'` | —                                  |
| `state`               | `VARCHAR(16)`  | 否  | `'RUNNING'` | IDX                                |
| `is_active`           | `BOOLEAN`      | 否  | `TRUE`      | —                                  |
| `started_at`          | `TIMESTAMPTZ`  | 否  | —           | —                                  |
| `ended_at`            | `TIMESTAMPTZ`  | 是  | —           | —                                  |
| `rev`                 | `BIGINT`       | 否  | `0`         | —                                  |
| `started_by`          | `VARCHAR(64)`  | 是  | —           | —                                  |
| `def_key`             | `VARCHAR(128)` | 是  | —           | FK→kx_process_def.process_def_key  |
| `process_version`     | `INTEGER`      | 是  | —           | —                                  |
| `ir_json`             | `JSONB`        | 是  | —           | —                                  |
| `release_id`          | `VARCHAR(64)`  | 是  | —           | FK→kx_flow_form_release.release_id |

#### `kx_flow_activity_inst`

用途：活动实例（join 与多实例的串行化点）。

- 主键：`id`
- 键与索引：
  - `idx_flow_act_inst_instance`（`instance_id`）
  - `idx_flow_act_inst_execution`（`execution_id`）
  - `idx_flow_act_inst_state`（`state`）
  - `idx_flow_act_inst_parent`（`parent_inst_id`）
  - `uk_flow_join_active`（`instance_id`, `activity_id)
WHERE fork_base IS NOT NULL AND state IN ('READY'`, `'ACTIVE'`，唯一）
- `uk_flow_join_active`（部分唯一）保证并发首达 join 记账收敛；`fork_base` / `arrived_count` 是 join 计数位。

| 列                       | 类型           | 空  | 默认       | 键                                                         |
| ------------------------ | -------------- | --- | ---------- | ---------------------------------------------------------- |
| `id`                     | `BIGINT`       | 否  | —          | PK                                                         |
| `instance_id`            | `VARCHAR(64)`  | 否  | —          | FK→kx_flow_execution.instance_id · IDX                     |
| `execution_id`           | `BIGINT`       | 否  | —          | FK→kx_flow_execution.id · IDX                              |
| `activity_id`            | `VARCHAR(128)` | 否  | —          | —                                                          |
| `parent_inst_id`         | `BIGINT`       | 是  | —          | FK→kx_flow_activity_inst.id · IDX                          |
| `mi_role`                | `VARCHAR(8)`   | 是  | —          | —                                                          |
| `mi_index`               | `INTEGER`      | 是  | —          | —                                                          |
| `state`                  | `VARCHAR(32)`  | 否  | `'ACTIVE'` | IDX                                                        |
| `fork_base`              | `INTEGER`      | 是  | —          | —                                                          |
| `arrived_count`          | `INTEGER`      | 否  | `0`        | —                                                          |
| `mi_total`               | `INTEGER`      | 否  | `0`        | —                                                          |
| `mi_active`              | `INTEGER`      | 否  | `0`        | —                                                          |
| `mi_completed`           | `INTEGER`      | 否  | `0`        | —                                                          |
| `mi_reject`              | `INTEGER`      | 否  | `0`        | —                                                          |
| `mi_remaining_assignees` | `JSONB`        | 是  | —          | V9：顺序会签剩余人员的冻结顺序；并行与无可信名单的存量为空 |
| `entered_at`             | `TIMESTAMPTZ`  | 否  | —          | —                                                          |
| `completed_at`           | `TIMESTAMPTZ`  | 是  | —          | —                                                          |
| `rev`                    | `BIGINT`       | 否  | `0`        | —                                                          |

#### `kx_flow_task`

用途：流程任务（人工任务；含 R12-c `seed_json` 二开预留）。

- 主键：`id`
- 键与索引：
  - `idx_flow_task_instance`（`instance_id`）
  - `idx_flow_task_activity_inst`（`activity_inst_id`）
  - `idx_flow_task_business_key`（`business_key`）
  - `idx_flow_task_assignee_state`（`assignee`, `state`）
  - `idx_flow_task_mi_inst`（`mi_inst_id`）
  - `uk_flow_task_idempotency`（`idempotency_key`）WHERE `idempotency_key IS NOT NULL`
  - `idx_flow_task_candidate_users_gin`（`candidate_users`）
  - `idx_flow_task_candidate_groups_gin`（`candidate_groups`）
  - `idx_flow_task_node`（`node_key`）
- `uk_flow_task_idempotency`（部分唯一）兜底完成幂等；`candidate_users/groups` 建 GIN 索引供待办查询。
- `seed_json` 为 R12-c 二开预留；`mi_inst_id` 指向多实例活动实例。

| 列                 | 类型            | 空  | 默认        | 键                                     |
| ------------------ | --------------- | --- | ----------- | -------------------------------------- |
| `id`               | `BIGINT`        | 否  | —           | PK                                     |
| `instance_id`      | `VARCHAR(64)`   | 否  | —           | FK→kx_flow_execution.instance_id · IDX |
| `activity_inst_id` | `BIGINT`        | 否  | —           | FK→kx_flow_activity_inst.id · IDX      |
| `business_key`     | `VARCHAR(64)`   | 否  | —           | FK→kx_work_order.business_key · IDX    |
| `node_key`         | `VARCHAR(128)`  | 否  | —           | IDX                                    |
| `node_name`        | `VARCHAR(128)`  | 是  | —           | —                                      |
| `assignee`         | `VARCHAR(64)`   | 是  | —           | —                                      |
| `candidate_users`  | `JSONB`         | 是  | —           | IDX                                    |
| `candidate_groups` | `JSONB`         | 是  | —           | IDX                                    |
| `state`            | `VARCHAR(32)`   | 否  | `'CREATED'` | —                                      |
| `vote`             | `VARCHAR(8)`    | 是  | —           | —                                      |
| `comment`          | `VARCHAR(2000)` | 是  | —           | —                                      |
| `mi_inst_id`       | `BIGINT`        | 是  | —           | FK→kx_flow_activity_inst.id · IDX      |
| `claim_at`         | `TIMESTAMPTZ`   | 是  | —           | —                                      |
| `complete_at`      | `TIMESTAMPTZ`   | 是  | —           | —                                      |
| `idempotency_key`  | `VARCHAR(64)`   | 是  | —           | UQ                                     |
| `seed_json`        | `JSONB`         | 是  | —           | —                                      |
| `rev`              | `BIGINT`        | 否  | `0`         | —                                      |
| `created_at`       | `TIMESTAMPTZ`   | 否  | `now()`     | —                                      |

#### `kx_flow_job`

用途：流程作业（定时器 / 异步作业；锁主、锁期、认领归调度器）。

- 主键：`id`
- 键与索引：
  - `idx_flow_job_instance`（`instance_id`）
  - `idx_flow_job_business_key`（`business_key`）
  - `idx_flow_job_due_claim`（`state`, `due_at)
WHERE state IN ('READY'`, `'LOCKED'`）
  - `idx_flow_job_lock_reclaim`（`lock_expires_at`）WHERE `state = 'LOCKED'`

| 列                 | 类型           | 空  | 默认      | 键                                     |
| ------------------ | -------------- | --- | --------- | -------------------------------------- |
| `id`               | `BIGINT`       | 否  | —         | PK                                     |
| `job_type`         | `VARCHAR(16)`  | 否  | —         | —                                      |
| `instance_id`      | `VARCHAR(64)`  | 否  | —         | FK→kx_flow_execution.instance_id · IDX |
| `business_key`     | `VARCHAR(64)`  | 否  | —         | FK→kx_work_order.business_key · IDX    |
| `activity_inst_id` | `BIGINT`       | 是  | —         | FK→kx_flow_activity_inst.id            |
| `node_key`         | `VARCHAR(128)` | 否  | —         | —                                      |
| `attached_to_key`  | `VARCHAR(128)` | 否  | —         | —                                      |
| `task_id`          | `BIGINT`       | 是  | —         | FK→kx_flow_task.id                     |
| `due_at`           | `TIMESTAMPTZ`  | 否  | —         | —                                      |
| `cancel_activity`  | `BOOLEAN`      | 否  | `FALSE`   | —                                      |
| `payload`          | `JSONB`        | 是  | —         | —                                      |
| `state`            | `VARCHAR(16)`  | 否  | `'READY'` | —                                      |
| `lock_owner`       | `VARCHAR(64)`  | 是  | —         | —                                      |
| `lock_expires_at`  | `TIMESTAMPTZ`  | 是  | —         | IDX                                    |
| `retry_count`      | `INTEGER`      | 否  | `0`       | —                                      |
| `created_at`       | `TIMESTAMPTZ`  | 是  | —         | —                                      |
| `done_at`          | `TIMESTAMPTZ`  | 是  | —         | —                                      |
| `rev`              | `BIGINT`       | 否  | `0`       | —                                      |

#### `kx_flow_hi_activity`

用途：活动历史（瞬态节点 entered = completed 同刻）。

- 主键：`id`
- 键与索引：
  - `idx_flow_hi_act_instance`（`instance_id`）
  - `idx_flow_hi_act_business`（`business_key`）

| 列             | 类型           | 空  | 默认 | 键                                     |
| -------------- | -------------- | --- | ---- | -------------------------------------- |
| `id`           | `BIGSERIAL`    | 否  | 自增 | PK                                     |
| `instance_id`  | `VARCHAR(64)`  | 否  | —    | FK→kx_flow_execution.instance_id · IDX |
| `business_key` | `VARCHAR(64)`  | 否  | —    | IDX                                    |
| `activity_id`  | `VARCHAR(128)` | 否  | —    | —                                      |
| `execution_id` | `BIGINT`       | 否  | —    | FK→kx_flow_execution.id                |
| `final_state`  | `VARCHAR(32)`  | 是  | —    | —                                      |
| `mi_index`     | `INTEGER`      | 是  | —    | —                                      |
| `entered_at`   | `TIMESTAMPTZ`  | 否  | —    | —                                      |
| `completed_at` | `TIMESTAMPTZ`  | 否  | —    | —                                      |

#### `kx_flow_hi_task`

用途：任务历史（vote / comment / finish_type）。

- 主键：`id`
- 键与索引：
  - `idx_flow_hi_task_instance`（`instance_id`）
  - `idx_flow_hi_task_business`（`business_key`）
  - `idx_flow_hi_task_assignee`（`assignee`）

| 列                | 类型            | 空  | 默认         | 键                                     |
| ----------------- | --------------- | --- | ------------ | -------------------------------------- |
| `id`              | `BIGSERIAL`     | 否  | 自增         | PK                                     |
| `instance_id`     | `VARCHAR(64)`   | 否  | —            | FK→kx_flow_execution.instance_id · IDX |
| `business_key`    | `VARCHAR(64)`   | 否  | —            | IDX                                    |
| `task_id`         | `BIGINT`        | 否  | —            | FK→kx_flow_task.id                     |
| `node_key`        | `VARCHAR(128)`  | 否  | —            | —                                      |
| `assignee`        | `VARCHAR(64)`   | 是  | —            | IDX                                    |
| `candidate_users` | `JSONB`         | 是  | —            | —                                      |
| `vote`            | `VARCHAR(8)`    | 是  | —            | —                                      |
| `comment`         | `VARCHAR(2000)` | 是  | —            | —                                      |
| `claim_at`        | `TIMESTAMPTZ`   | 是  | —            | —                                      |
| `complete_at`     | `TIMESTAMPTZ`   | 是  | —            | —                                      |
| `finish_type`     | `VARCHAR(32)`   | 否  | `'COMPLETE'` | —                                      |

#### `kx_flow_hi_job`

用途：作业历史（重试轨迹 outcomes）。

- 主键：`id`
- 键与索引：
  - `idx_flow_hi_job_instance`（`instance_id`）

| 列             | 类型           | 空  | 默认     | 键                                     |
| -------------- | -------------- | --- | -------- | -------------------------------------- |
| `id`           | `BIGSERIAL`    | 否  | 自增     | PK                                     |
| `instance_id`  | `VARCHAR(64)`  | 否  | —        | FK→kx_flow_execution.instance_id · IDX |
| `business_key` | `VARCHAR(64)`  | 否  | —        | —                                      |
| `job_id`       | `BIGINT`       | 否  | —        | FK→kx_flow_job.id                      |
| `node_key`     | `VARCHAR(128)` | 否  | —        | —                                      |
| `outcome`      | `VARCHAR(32)`  | 否  | —        | —                                      |
| `attempts`     | `INTEGER`      | 否  | `1`      | —                                      |
| `outcomes`     | `JSONB`        | 是  | —        | —                                      |
| `executed_at`  | `TIMESTAMPTZ`  | 否  | —        | —                                      |
| `final_state`  | `VARCHAR(16)`  | 否  | `'DONE'` | —                                      |

#### `kx_flow_transition_log`

用途：流程转移日志（append-only 业务审计权威；trigger 全集见流程引擎设计 §2.6）。

- 主键：`id`
- 键与索引：
  - `idx_flow_log_instance`（`instance_id`）
  - `idx_flow_log_business`（`business_key`）

| 列             | 类型           | 空  | 默认 | 键                                     |
| -------------- | -------------- | --- | ---- | -------------------------------------- |
| `id`           | `BIGSERIAL`    | 否  | 自增 | PK                                     |
| `instance_id`  | `VARCHAR(64)`  | 否  | —    | FK→kx_flow_execution.instance_id · IDX |
| `business_key` | `VARCHAR(64)`  | 否  | —    | IDX                                    |
| `trigger`      | `VARCHAR(32)`  | 否  | —    | —                                      |
| `from_ref`     | `VARCHAR(256)` | 是  | —    | —                                      |
| `to_ref`       | `VARCHAR(256)` | 是  | —    | —                                      |
| `detail`       | `JSONB`        | 是  | —    | —                                      |
| `trace_id`     | `VARCHAR(64)`  | 是  | —    | —                                      |
| `at`           | `TIMESTAMPTZ`  | 否  | —    | —                                      |

#### `kx_node_binding`

用途：节点×块绑定发布态（BPMN `kortex:formBinding` 落点；一节点一绑定，upsert 幂等）。

- 主键：`id`
- 键与索引：
  - `uk_node_binding`（`process_def_key`, `process_version`, `node_key`，唯一）

| 列                | 类型          | 空  | 默认 | 键                                |
| ----------------- | ------------- | --- | ---- | --------------------------------- |
| `id`              | `BIGSERIAL`   | 否  | 自增 | PK                                |
| `process_def_key` | `VARCHAR(64)` | 否  | —    | FK→kx_process_def.process_def_key |
| `process_version` | `INTEGER`     | 否  | —    | —                                 |
| `node_key`        | `VARCHAR(64)` | 否  | —    | —                                 |
| `form_key`        | `VARCHAR(64)` | 否  | —    | FK→kx_form_def.form_key           |
| `form_version`    | `INTEGER`     | 否  | —    | —                                 |
| `blocks`          | `JSONB`       | 否  | —    | —                                 |
| `created_at`      | `TIMESTAMPTZ` | 否  | —    | —                                 |

#### `kx_flow_form_release`

用途：联合发布快照台账（R15；`release_id` 业务主键，INSERT-only，`manifest_hash` 完整性锚）。

- 主键：`release_id`
- 键与索引：
  - `uk_flow_form_release_version`（`form_key`, `release_version`，唯一）
  - `uk_flow_form_release_idem`（`idempotency_key`，唯一）
  - `idx_flow_form_release_form`（`form_key`, `release_version DESC`）

| 列                | 类型           | 空  | 默认 | 键                                     |
| ----------------- | -------------- | --- | ---- | -------------------------------------- |
| `release_id`      | `VARCHAR(64)`  | 否  | —    | PK                                     |
| `form_key`        | `VARCHAR(64)`  | 否  | —    | FK→kx_form_def.form_key                |
| `process_def_key` | `VARCHAR(64)`  | 否  | —    | FK→kx_process_def.process_def_key      |
| `release_version` | `INTEGER`      | 否  | —    | —                                      |
| `form_version`    | `INTEGER`      | 否  | —    | —                                      |
| `process_version` | `INTEGER`      | 否  | —    | —                                      |
| `table_versions`  | `JSONB`        | 否  | —    | —                                      |
| `table_group`     | `JSONB`        | 否  | —    | —                                      |
| `blocks`          | `JSONB`        | 否  | —    | —                                      |
| `node_bindings`   | `JSONB`        | 否  | —    | —                                      |
| `dispatch_refs`   | `JSONB`        | 否  | —    | 仅流程任务分派引用                     |
| `wo_dispatch_ref` | `JSONB`        | 是  | —    | 工单规则键、版本、多人策略与有序兜底链 |
| `ir_hash`         | `VARCHAR(64)`  | 否  | —    | —                                      |
| `manifest_hash`   | `VARCHAR(64)`  | 否  | —    | —                                      |
| `idempotency_key` | `VARCHAR(128)` | 是  | —    | UQ                                     |
| `published_by`    | `VARCHAR(64)`  | 否  | —    | —                                      |
| `published_at`    | `TIMESTAMPTZ`  | 否  | —    | —                                      |

#### `kx_flow_variable`

用途：流程实例变量（`instance_id × var_key` 复合主键；upsert 覆盖写，无审计列）。

- 主键：`instance_id`, `var_key`
- 键与索引：无

| 列            | 类型           | 空  | 默认    | 键                                    |
| ------------- | -------------- | --- | ------- | ------------------------------------- |
| `instance_id` | `VARCHAR(64)`  | 否  | —       | PK · FK→kx_flow_execution.instance_id |
| `var_key`     | `VARCHAR(128)` | 否  | —       | PK                                    |
| `var_value`   | `JSONB`        | 否  | —       | —                                     |
| `updated_at`  | `TIMESTAMPTZ`  | 否  | `now()` | —                                     |

### 6.5 分派域

规则资产 + 决策日志 + 地理区域/组织映射；决策只追加并钉规则版本。

共 7 张表。

#### `kx_dispatch_rule`

用途：分派规则资产（一行一版本；组合语义全在 `steps_json` 步骤级）。

- 主键：`id`
- 键与索引：
  - `uk_dispatch_rule_key_version`（`rule_key`, `version`，唯一）
  - `idx_dispatch_rule_key`（`rule_key`）
  - `idx_dispatch_rule_status`（`status`）
  - `idx_dispatch_rule_source`（`source`）

| 列                   | 类型           | 空  | 默认        | 键  |
| -------------------- | -------------- | --- | ----------- | --- |
| `id`                 | `BIGINT`       | 否  | identity    | PK  |
| `tenant_id`          | `VARCHAR(32)`  | 否  | `'DEFAULT'` | —   |
| `rule_key`           | `VARCHAR(64)`  | 否  | —           | IDX |
| `version`            | `INTEGER`      | 否  | —           | —   |
| `name`               | `VARCHAR(128)` | 否  | —           | —   |
| `status`             | `VARCHAR(16)`  | 否  | —           | IDX |
| `source`             | `VARCHAR(16)`  | 否  | `'CUSTOM'`  | IDX |
| `decision_visible`   | `BOOLEAN`      | 否  | `FALSE`     | —   |
| `steps_json`         | `JSONB`        | 否  | —           | —   |
| `input_vars_json`    | `JSONB`        | 否  | —           | —   |
| `condition_json`     | `JSONB`        | 是  | —           | —   |
| `condition_script`   | `TEXT`         | 是  | —           | —   |
| `geo_list_keys_json` | `JSONB`        | 是  | —           | —   |
| `effective_from`     | `TIMESTAMPTZ`  | 是  | —           | —   |
| `effective_to`       | `TIMESTAMPTZ`  | 是  | —           | —   |
| `deleted`            | `BOOLEAN`      | 否  | `FALSE`     | —   |
| `version_no`         | `BIGINT`       | 否  | `0`         | —   |
| `create_by`          | `VARCHAR(64)`  | 否  | —           | —   |
| `create_time`        | `TIMESTAMPTZ`  | 否  | —           | —   |
| `update_by`          | `VARCHAR(64)`  | 否  | —           | —   |
| `update_time`        | `TIMESTAMPTZ`  | 否  | —           | —   |

#### `kx_dispatch_decision`

用途：分派决策日志（只追加；钉规则版本，`ai_*` 列预留不落值）。

- 主键：`id`
- 键与索引：
  - `idx_dispatch_decision_trace`（`trace_id`）
  - `idx_dispatch_decision_instance`（`process_instance_id`）
  - `idx_dispatch_decision_def_node`（`process_def_key`, `process_version`, `node_key`）
  - `idx_dispatch_decision_task`（`task_id`）
  - `idx_dispatch_decision_business`（`business_key`）
  - `idx_dispatch_decision_parent`（`parent_decision_id`）
  - `idx_dispatch_decision_primary_rule`（`primary_rule_key`）
  - `idx_dispatch_decision_created_time`（`create_time`）
- 只追加决策日志：输入快照、命中链、候选、过滤轨迹、最终人、耗时与降级原因。
- `primary_rule_key + primary_rule_version` 钉死规则版本；`ai_*` 列预留不落值。

| 列                      | 类型           | 空  | 默认        | 键                                     |
| ----------------------- | -------------- | --- | ----------- | -------------------------------------- |
| `id`                    | `BIGINT`       | 否  | identity    | PK                                     |
| `tenant_id`             | `VARCHAR(32)`  | 否  | `'DEFAULT'` | —                                      |
| `trace_id`              | `VARCHAR(64)`  | 是  | —           | IDX                                    |
| `process_def_key`       | `VARCHAR(64)`  | 否  | —           | —                                      |
| `process_version`       | `INTEGER`      | 否  | —           | —                                      |
| `process_instance_id`   | `VARCHAR(64)`  | 否  | —           | FK→kx_flow_execution.instance_id · IDX |
| `node_key`              | `VARCHAR(64)`  | 否  | —           | —                                      |
| `task_id`               | `VARCHAR(64)`  | 是  | —           | FK→kx_flow_task.id · IDX               |
| `business_key`          | `VARCHAR(64)`  | 是  | —           | FK→kx_work_order.business_key · IDX    |
| `parent_decision_id`    | `BIGINT`       | 是  | —           | FK→kx_dispatch_decision.id · IDX       |
| `dispatch_role`         | `VARCHAR(16)`  | 否  | —           | —                                      |
| `trigger_type`          | `VARCHAR(32)`  | 否  | —           | —                                      |
| `manual_reason`         | `VARCHAR(512)` | 是  | —           | —                                      |
| `actor_id`              | `VARCHAR(64)`  | 是  | —           | —                                      |
| `actor_name`            | `VARCHAR(64)`  | 是  | —           | —                                      |
| `input_snapshot_json`   | `JSONB`        | 是  | —           | —                                      |
| `matched_region_key`    | `VARCHAR(64)`  | 是  | —           | FK→kx_geo_region.region_key            |
| `matched_region_level`  | `VARCHAR(16)`  | 是  | —           | —                                      |
| `geo_index_version`     | `INTEGER`      | 是  | —           | —                                      |
| `strategy_type`         | `VARCHAR(16)`  | 是  | —           | —                                      |
| `apply_mode`            | `VARCHAR(16)`  | 是  | —           | —                                      |
| `combine_mode`          | `VARCHAR(16)`  | 是  | —           | —                                      |
| `rule_hit_chain_json`   | `JSONB`        | 是  | —           | —                                      |
| `primary_rule_key`      | `VARCHAR(64)`  | 是  | —           | FK→kx_dispatch_rule.rule_key · IDX     |
| `primary_rule_version`  | `INTEGER`      | 是  | —           | —                                      |
| `ai_model_version`      | `VARCHAR(64)`  | 是  | —           | —                                      |
| `ai_confidence`         | `NUMERIC(5,4)` | 是  | —           | —                                      |
| `ai_reason`             | `TEXT`         | 是  | —           | —                                      |
| `ai_latency_ms`         | `INTEGER`      | 是  | —           | —                                      |
| `candidates_json`       | `JSONB`        | 是  | —           | —                                      |
| `filter_trace_json`     | `JSONB`        | 是  | —           | —                                      |
| `final_assignees_json`  | `JSONB`        | 是  | —           | —                                      |
| `final_assignee_keys`   | `VARCHAR(512)` | 是  | —           | —                                      |
| `multi_person_strategy` | `VARCHAR(16)`  | 是  | —           | —                                      |
| `write_back_json`       | `JSONB`        | 是  | —           | —                                      |
| `fallback_reason`       | `VARCHAR(32)`  | 是  | —           | —                                      |
| `fallback_level`        | `VARCHAR(16)`  | 是  | —           | —                                      |
| `duration_ms`           | `INTEGER`      | 是  | —           | —                                      |
| `create_by`             | `VARCHAR(64)`  | 否  | —           | —                                      |
| `create_time`           | `TIMESTAMPTZ`  | 否  | —           | IDX                                    |
| `update_by`             | `VARCHAR(64)`  | 否  | —           | —                                      |
| `update_time`           | `TIMESTAMPTZ`  | 否  | —           | —                                      |

#### `kx_dispatch_rr_counter`

用途：轮询计数器（RR 多人策略；取最小与自增同独立短事务）。

- 主键：`id`
- 键与索引：
  - `uk_dispatch_rr_target`（`target_key`，唯一）

| 列            | 类型           | 空  | 默认        | 键  |
| ------------- | -------------- | --- | ----------- | --- |
| `id`          | `BIGINT`       | 否  | identity    | PK  |
| `tenant_id`   | `VARCHAR(32)`  | 否  | `'DEFAULT'` | —   |
| `target_key`  | `VARCHAR(192)` | 否  | —           | UQ  |
| `counter`     | `BIGINT`       | 否  | `0`         | —   |
| `create_by`   | `VARCHAR(64)`  | 否  | —           | —   |
| `create_time` | `TIMESTAMPTZ`  | 否  | —           | —   |
| `update_by`   | `VARCHAR(64)`  | 否  | —           | —   |
| `update_time` | `TIMESTAMPTZ`  | 否  | —           | —   |

#### `kx_dispatch_dispatcher_state`

用途：分派器类型级启停（无行 = 启用缺省语义）。

- 主键：`id`
- 键与索引：
  - `uk_dispatch_dispatcher_type`（`type_key`，唯一）

| 列            | 类型          | 空  | 默认        | 键  |
| ------------- | ------------- | --- | ----------- | --- |
| `id`          | `BIGINT`      | 否  | identity    | PK  |
| `tenant_id`   | `VARCHAR(32)` | 否  | `'DEFAULT'` | —   |
| `type_key`    | `VARCHAR(64)` | 否  | —           | UQ  |
| `enabled`     | `BOOLEAN`     | 否  | `TRUE`      | —   |
| `create_by`   | `VARCHAR(64)` | 否  | —           | —   |
| `create_time` | `TIMESTAMPTZ` | 否  | —           | —   |
| `update_by`   | `VARCHAR(64)` | 否  | —           | —   |
| `update_time` | `TIMESTAMPTZ` | 否  | —           | —   |

#### `kx_region_list`

用途：区域列表（场景区域集；SYSTEM 仅内置 ADMIN 一个）。

- 主键：`id`
- 键与索引：
  - `uk_region_list_key`（`list_key`，唯一）
  - `idx_region_list_status`（`status`）

| 列                          | 类型           | 空  | 默认        | 键  |
| --------------------------- | -------------- | --- | ----------- | --- |
| `id`                        | `BIGINT`       | 否  | identity    | PK  |
| `tenant_id`                 | `VARCHAR(32)`  | 否  | `'DEFAULT'` | —   |
| `list_key`                  | `VARCHAR(64)`  | 否  | —           | UQ  |
| `name`                      | `VARCHAR(128)` | 否  | —           | —   |
| `description`               | `VARCHAR(512)` | 是  | —           | —   |
| `list_type`                 | `VARCHAR(16)`  | 否  | —           | —   |
| `allowed_region_types_json` | `JSONB`        | 是  | —           | —   |
| `status`                    | `VARCHAR(16)`  | 否  | `'ENABLED'` | IDX |
| `version_no`                | `BIGINT`       | 否  | `0`         | —   |
| `create_by`                 | `VARCHAR(64)`  | 否  | —           | —   |
| `create_time`               | `TIMESTAMPTZ`  | 否  | —           | —   |
| `update_by`                 | `VARCHAR(64)`  | 否  | —           | —   |
| `update_time`               | `TIMESTAMPTZ`  | 否  | —           | —   |

#### `kx_geo_region`

用途：地理区域（ADMIN + 自定义一表两用；单隶属列表、层级树限同列表）。

- 主键：`id`
- 键与索引：
  - `uk_geo_region_key`（`region_key`，唯一）
  - `idx_geo_region_list_status`（`list_key`, `status`）
  - `idx_geo_region_admin_code`（`admin_code`）
  - `idx_geo_region_parent`（`parent_key`）
  - `idx_geo_region_status`（`status`）
  - `uk_geo_region_admin_code`（`admin_code`）WHERE `region_type = 'ADMIN' AND admin_code IS NOT NULL`

| 列               | 类型            | 空  | 默认        | 键                                |
| ---------------- | --------------- | --- | ----------- | --------------------------------- |
| `id`             | `BIGINT`        | 否  | identity    | PK                                |
| `tenant_id`      | `VARCHAR(32)`   | 否  | `'DEFAULT'` | —                                 |
| `region_key`     | `VARCHAR(64)`   | 否  | —           | UQ                                |
| `list_key`       | `VARCHAR(64)`   | 否  | —           | FK→kx_region_list.list_key        |
| `name`           | `VARCHAR(128)`  | 否  | —           | —                                 |
| `region_type`    | `VARCHAR(16)`   | 否  | —           | —                                 |
| `level`          | `VARCHAR(16)`   | 否  | —           | —                                 |
| `admin_code`     | `VARCHAR(12)`   | 是  | —           | UQ · IDX                          |
| `parent_key`     | `VARCHAR(64)`   | 是  | —           | FK→kx_geo_region.region_key · IDX |
| `geojson`        | `JSONB`         | 是  | —           | —                                 |
| `radius_meter`   | `NUMERIC(12,2)` | 是  | —           | —                                 |
| `coord_system`   | `VARCHAR(8)`    | 否  | `'GCJ02'`   | —                                 |
| `priority`       | `INTEGER`       | 否  | `0`         | —                                 |
| `effective_from` | `TIMESTAMPTZ`   | 是  | —           | —                                 |
| `effective_to`   | `TIMESTAMPTZ`   | 是  | —           | —                                 |
| `status`         | `VARCHAR(16)`   | 否  | `'ENABLED'` | IDX                               |
| `version_no`     | `BIGINT`        | 否  | `0`         | —                                 |
| `create_by`      | `VARCHAR(64)`   | 否  | —           | —                                 |
| `create_time`    | `TIMESTAMPTZ`   | 否  | —           | —                                 |
| `update_by`      | `VARCHAR(64)`   | 否  | —           | —                                 |
| `update_time`    | `TIMESTAMPTZ`   | 否  | —           | —                                 |

#### `kx_region_org_mapping`

用途：区域-组织映射（组织/班组展开为成员处置人 + 负责人主管）。

- 主键：`id`
- 键与索引：
  - `idx_region_mapping_region`（`region_key`）
  - `uk_region_mapping_target`（`region_key`, `target_type`, `target_key`，唯一）

| 列                 | 类型          | 空  | 默认        | 键                                |
| ------------------ | ------------- | --- | ----------- | --------------------------------- |
| `id`               | `BIGINT`      | 否  | identity    | PK                                |
| `tenant_id`        | `VARCHAR(32)` | 否  | `'DEFAULT'` | —                                 |
| `region_key`       | `VARCHAR(64)` | 否  | —           | FK→kx_geo_region.region_key · IDX |
| `target_type`      | `VARCHAR(16)` | 否  | —           | —                                 |
| `target_key`       | `VARCHAR(64)` | 否  | —           | —                                 |
| `mapping_priority` | `INTEGER`     | 否  | `0`         | —                                 |
| `version_no`       | `BIGINT`      | 否  | `0`         | —                                 |
| `create_by`        | `VARCHAR(64)` | 否  | —           | —                                 |
| `create_time`      | `TIMESTAMPTZ` | 否  | —           | —                                 |
| `update_by`        | `VARCHAR(64)` | 否  | —           | —                                 |
| `update_time`      | `TIMESTAMPTZ` | 否  | —           | —                                 |

### 6.6 SLA 域

策略资产与两类时钟投影行；扫描器按状态谓词 CAS 落标，`conclusion` 是按时/超时权威词表。

共 6 张表。

#### `kx_sla_policy`

用途：SLA 策略资产（TTO/TTR/暂停配置 + 升级链引用；`sla_key` 唯一）。

- 主键：`id`
- 键与索引：
  - `uk_sla_policy_key`（`sla_key`，唯一）

| 列                  | 类型           | 空  | 默认        | 键                                     |
| ------------------- | -------------- | --- | ----------- | -------------------------------------- |
| `id`                | `BIGSERIAL`    | 否  | 自增        | PK                                     |
| `sla_key`           | `VARCHAR(64)`  | 否  | —           | UQ                                     |
| `name`              | `VARCHAR(128)` | 否  | —           | —                                      |
| `enabled`           | `INTEGER`      | 否  | `1`         | —                                      |
| `tto_config`        | `JSONB`        | 否  | —           | —                                      |
| `ttr_config`        | `JSONB`        | 否  | —           | —                                      |
| `calendar_key`      | `VARCHAR(64)`  | 是  | —           | —                                      |
| `pause_config`      | `JSONB`        | 否  | —           | —                                      |
| `tto_breach_action` | `VARCHAR(32)`  | 否  | `'REMIND'`  | —                                      |
| `escalation_key`    | `VARCHAR(64)`  | 是  | —           | FK→kx_escalation_policy.escalation_key |
| `description`       | `VARCHAR(512)` | 是  | —           | —                                      |
| `version_no`        | `BIGINT`       | 否  | `0`         | —                                      |
| `tenant_id`         | `VARCHAR(32)`  | 否  | `'DEFAULT'` | —                                      |
| `create_by`         | `VARCHAR(64)`  | 否  | —           | —                                      |
| `create_time`       | `TIMESTAMPTZ`  | 否  | —           | —                                      |
| `update_by`         | `VARCHAR(64)`  | 否  | —           | —                                      |
| `update_time`       | `TIMESTAMPTZ`  | 否  | —           | —                                      |

#### `kx_escalation_policy`

用途：升级链资产（档位 `tiers_json` + 最小间隔 / 重复间隔）。

- 主键：`id`
- 键与索引：
  - `uk_escalation_policy_key`（`escalation_key`，唯一）

| 列                        | 类型           | 空  | 默认        | 键  |
| ------------------------- | -------------- | --- | ----------- | --- |
| `id`                      | `BIGSERIAL`    | 否  | 自增        | PK  |
| `escalation_key`          | `VARCHAR(64)`  | 否  | —           | UQ  |
| `name`                    | `VARCHAR(128)` | 否  | —           | —   |
| `enabled`                 | `INTEGER`      | 否  | `1`         | —   |
| `tiers_json`              | `JSONB`        | 否  | —           | —   |
| `min_gap_minutes`         | `INTEGER`      | 是  | —           | —   |
| `repeat_interval_minutes` | `INTEGER`      | 是  | —           | —   |
| `description`             | `VARCHAR(512)` | 是  | —           | —   |
| `version_no`              | `BIGINT`       | 否  | `0`         | —   |
| `tenant_id`               | `VARCHAR(32)`  | 否  | `'DEFAULT'` | —   |
| `create_by`               | `VARCHAR(64)`  | 否  | —           | —   |
| `create_time`             | `TIMESTAMPTZ`  | 否  | —           | —   |
| `update_by`               | `VARCHAR(64)`  | 否  | —           | —   |
| `update_time`             | `TIMESTAMPTZ`  | 否  | —           | —   |

#### `kx_wo_deadline`

用途：工单时钟投影行（1:1 工单；截止/首响/催办/越限/结论；单行复活制）。

- 主键：`id`
- 键与索引：
  - `uk_wo_deadline_business`（`business_key`，唯一）
  - `idx_wo_deadline_scan`（`status`, `doc_status`, `deadline_at`）
  - `idx_wo_deadline_doc_overdue`（`doc_status`, `overdue_at`）
  - `idx_wo_deadline_conclusion_update`（`conclusion`, `update_time`）
  - `idx_wo_deadline_urged_at`（`urged_at`）
  - `idx_wo_deadline_sla_scan`（`status`, `sla_key`, `escalated_at`, `next_due_at`）
- 单行复活制：`business_key` 唯一，重开复用同键；`conclusion` 是按时/超时权威词表。
- `expected_response_at` 兼首响钟武装位，`response_breached_at` 为越限一次 CAS 落标。

| 列                     | 类型          | 空  | 默认                 | 键                                 |
| ---------------------- | ------------- | --- | -------------------- | ---------------------------------- |
| `id`                   | `BIGSERIAL`   | 否  | 自增                 | PK                                 |
| `business_key`         | `VARCHAR(64)` | 否  | —                    | UQ · FK→kx_work_order.business_key |
| `deadline_at`          | `TIMESTAMPTZ` | 是  | —                    | —                                  |
| `doc_status`           | `VARCHAR(16)` | 否  | `'PENDING_DISPATCH'` | —                                  |
| `suspended`            | `INTEGER`     | 否  | `0`                  | —                                  |
| `urge_deadline_at`     | `TIMESTAMPTZ` | 是  | —                    | —                                  |
| `urged_at`             | `TIMESTAMPTZ` | 是  | —                    | IDX                                |
| `overdue_at`           | `TIMESTAMPTZ` | 是  | —                    | —                                  |
| `conclusion`           | `VARCHAR(16)` | 是  | —                    | —                                  |
| `status`               | `VARCHAR(16)` | 否  | `'ACTIVE'`           | —                                  |
| `sla_key`              | `VARCHAR(64)` | 是  | —                    | FK→kx_sla_policy.sla_key           |
| `escalated_at`         | `TIMESTAMPTZ` | 是  | —                    | —                                  |
| `next_due_at`          | `TIMESTAMPTZ` | 是  | —                    | —                                  |
| `version_no`           | `BIGINT`      | 否  | `0`                  | —                                  |
| `tenant_id`            | `VARCHAR(32)` | 否  | `'DEFAULT'`          | —                                  |
| `create_by`            | `VARCHAR(64)` | 否  | —                    | —                                  |
| `create_time`          | `TIMESTAMPTZ` | 否  | —                    | —                                  |
| `update_by`            | `VARCHAR(64)` | 否  | —                    | —                                  |
| `update_time`          | `TIMESTAMPTZ` | 否  | —                    | —                                  |
| `expected_response_at` | `TIMESTAMPTZ` | 是  | —                    | —                                  |
| `response_breached_at` | `TIMESTAMPTZ` | 是  | —                    | —                                  |

#### `kx_urge_record`

用途：催办频控行（`business_key × recipient` 唯一；只追加）。

- 主键：`id`
- 键与索引：
  - `uk_urge_record_business_recipient`（`business_key`, `recipient_actor_key`，唯一）

| 列                    | 类型          | 空  | 默认        | 键                            |
| --------------------- | ------------- | --- | ----------- | ----------------------------- |
| `id`                  | `BIGSERIAL`   | 否  | 自增        | PK                            |
| `business_key`        | `VARCHAR(64)` | 否  | —           | FK→kx_work_order.business_key |
| `recipient_actor_key` | `VARCHAR(64)` | 否  | —           | —                             |
| `last_urge_time`      | `TIMESTAMPTZ` | 否  | —           | —                             |
| `urge_count`          | `INTEGER`     | 否  | `0`         | —                             |
| `tenant_id`           | `VARCHAR(32)` | 否  | `'DEFAULT'` | —                             |
| `create_by`           | `VARCHAR(64)` | 否  | —           | —                             |
| `create_time`         | `TIMESTAMPTZ` | 否  | —           | —                             |
| `update_by`           | `VARCHAR(64)` | 否  | —           | —                             |
| `update_time`         | `TIMESTAMPTZ` | 否  | —           | —                             |

#### `kx_escalation_execution`

用途：升级链档位执行记录（只追加；`object_type` = DOC/TASK）。

- 主键：`id`
- 键与索引：
  - `idx_escalation_exec_lookup`（`escalation_key`, `object_key`, `tier_index`, `status`）
  - `idx_escalation_exec_time`（`executed_at`）

| 列               | 类型           | 空  | 默认        | 键                                     |
| ---------------- | -------------- | --- | ----------- | -------------------------------------- |
| `id`             | `BIGSERIAL`    | 否  | 自增        | PK                                     |
| `escalation_key` | `VARCHAR(64)`  | 否  | —           | FK→kx_escalation_policy.escalation_key |
| `object_type`    | `VARCHAR(16)`  | 否  | —           | —                                      |
| `object_key`     | `VARCHAR(128)` | 否  | —           | —                                      |
| `business_key`   | `VARCHAR(64)`  | 是  | —           | FK→kx_work_order.business_key          |
| `tier_index`     | `INTEGER`      | 否  | —           | —                                      |
| `trigger_type`   | `VARCHAR(32)`  | 否  | —           | —                                      |
| `action`         | `VARCHAR(64)`  | 否  | —           | —                                      |
| `targets_json`   | `JSONB`        | 是  | —           | —                                      |
| `status`         | `VARCHAR(16)`  | 否  | —           | —                                      |
| `detail`         | `VARCHAR(512)` | 是  | —           | —                                      |
| `executed_at`    | `TIMESTAMPTZ`  | 否  | —           | IDX                                    |
| `tenant_id`      | `VARCHAR(32)`  | 否  | `'DEFAULT'` | —                                      |
| `create_by`      | `VARCHAR(64)`  | 否  | —           | —                                      |
| `create_time`    | `TIMESTAMPTZ`  | 否  | —           | —                                      |
| `update_by`      | `VARCHAR(64)`  | 否  | —           | —                                      |
| `update_time`    | `TIMESTAMPTZ`  | 否  | —           | —                                      |

#### `kx_task_deadline`

用途：任务时钟行（1:1 流程任务；TTO 签收时限 + 节点停留段）。

- 主键：`id`
- 键与索引：
  - `uk_task_deadline_task`（`task_id`，唯一）
  - `idx_task_deadline_scan`（`status`, `escalated_at`）
  - `idx_task_deadline_business`（`business_key`）
  - `idx_task_deadline_started`（`started_at`）
- `task_id` 唯一（`varchar(64)`，流程任务 id 的字符串形态）；`dwell_threshold_ms` / `dwell_breached_at` 为节点停留段预留。

| 列                   | 类型          | 空  | 默认         | 键                                  |
| -------------------- | ------------- | --- | ------------ | ----------------------------------- |
| `id`                 | `BIGSERIAL`   | 否  | 自增         | PK                                  |
| `task_id`            | `VARCHAR(64)` | 否  | —            | UQ · FK→kx_flow_task.id             |
| `instance_id`        | `VARCHAR(64)` | 否  | —            | FK→kx_flow_execution.instance_id    |
| `business_key`       | `VARCHAR(64)` | 否  | —            | FK→kx_work_order.business_key · IDX |
| `node_key`           | `VARCHAR(64)` | 是  | —            | —                                   |
| `sla_key`            | `VARCHAR(64)` | 否  | —            | FK→kx_sla_policy.sla_key            |
| `started_at`         | `TIMESTAMPTZ` | 否  | —            | IDX                                 |
| `signed_at`          | `TIMESTAMPTZ` | 是  | —            | —                                   |
| `stopped_at`         | `TIMESTAMPTZ` | 是  | —            | —                                   |
| `conclusion`         | `VARCHAR(16)` | 是  | —            | —                                   |
| `escalated_at`       | `TIMESTAMPTZ` | 是  | —            | —                                   |
| `tto_type`           | `VARCHAR(16)` | 否  | `'DURATION'` | —                                   |
| `tto_value`          | `VARCHAR(64)` | 否  | —            | —                                   |
| `remind_count`       | `INTEGER`     | 否  | `0`          | —                                   |
| `last_remind_at`     | `TIMESTAMPTZ` | 是  | —            | —                                   |
| `paused_at`          | `TIMESTAMPTZ` | 是  | —            | —                                   |
| `paused_total_ms`    | `BIGINT`      | 否  | `0`          | —                                   |
| `status`             | `VARCHAR(16)` | 否  | `'RUNNING'`  | —                                   |
| `dwell_threshold_ms` | `BIGINT`      | 是  | —            | —                                   |
| `dwell_breached_at`  | `TIMESTAMPTZ` | 是  | —            | —                                   |
| `version_no`         | `BIGINT`      | 否  | `0`          | —                                   |
| `tenant_id`          | `VARCHAR(32)` | 否  | `'DEFAULT'`  | —                                   |
| `create_by`          | `VARCHAR(64)` | 否  | —            | —                                   |
| `create_time`        | `TIMESTAMPTZ` | 否  | —            | —                                   |
| `update_by`          | `VARCHAR(64)` | 否  | —            | —                                   |
| `update_time`        | `TIMESTAMPTZ` | 否  | —            | —                                   |

### 6.7 人员组织域

组织/人员主数据；行政树与班组树双轨，人员 `username` 是全平台 actor 键。

共 9 张表。

#### `kx_org_unit`

用途：组织单元（行政树 `path` 物化 + 班组树双轨）。

- 主键：`id`
- 键与索引：
  - `uk_org_unit_key`（`org_key`，唯一）
  - `idx_org_unit_parent`（`parent_id`）
  - `idx_org_unit_path`（`path`）
  - `idx_org_unit_status`（`status`）
  - `idx_org_unit_crew_tree`（`crew_tree_key`）
  - `idx_org_unit_crew_parent`（`crew_parent_id`）
- `path` 物化路径承载行政树；班组树双轨用 `crew_tree_key` + `crew_parent_id`。

| 列                          | 类型           | 空  | 默认              | 键                             |
| --------------------------- | -------------- | --- | ----------------- | ------------------------------ |
| `id`                        | `BIGINT`       | 否  | identity          | PK                             |
| `tenant_id`                 | `VARCHAR(32)`  | 否  | `'DEFAULT'`       | —                              |
| `org_key`                   | `VARCHAR(64)`  | 否  | —                 | UQ                             |
| `name`                      | `VARCHAR(128)` | 否  | —                 | —                              |
| `org_type`                  | `VARCHAR(16)`  | 否  | —                 | —                              |
| `parent_id`                 | `BIGINT`       | 是  | —                 | FK→kx_org_unit.id · IDX        |
| `path`                      | `VARCHAR(512)` | 否  | —                 | IDX                            |
| `crew_tree_key`             | `VARCHAR(64)`  | 是  | —                 | FK→kx_crew_tree.tree_key · IDX |
| `crew_parent_id`            | `BIGINT`       | 是  | —                 | FK→kx_org_unit.id · IDX        |
| `sort_order`                | `INTEGER`      | 否  | `0`               | —                              |
| `status`                    | `VARCHAR(16)`  | 否  | `'ENABLED'`       | IDX                            |
| `dispatch_center_actor`     | `VARCHAR(64)`  | 是  | —                 | —                              |
| `departure_handover_policy` | `VARCHAR(24)`  | 否  | `'PROMPT_MANUAL'` | —                              |
| `leader_id`                 | `BIGINT`       | 是  | —                 | FK→kx_person.id                |
| `crew_group_roster_enabled` | `BOOLEAN`      | 否  | `TRUE`            | —                              |
| `version_no`                | `BIGINT`       | 否  | `0`               | —                              |
| `create_by`                 | `VARCHAR(64)`  | 否  | —                 | —                              |
| `create_time`               | `TIMESTAMPTZ`  | 否  | —                 | —                              |
| `update_by`                 | `VARCHAR(64)`  | 否  | —                 | —                              |
| `update_time`               | `TIMESTAMPTZ`  | 否  | —                 | —                              |

#### `kx_crew_tree`

用途：班组树主数据（`tree_key` 唯一；逻辑删与状态正交）。

- 主键：`id`
- 键与索引：
  - `uk_crew_tree_key`（`tree_key`，唯一）
  - `idx_crew_tree_status`（`status`）

| 列            | 类型           | 空  | 默认        | 键  |
| ------------- | -------------- | --- | ----------- | --- |
| `id`          | `BIGINT`       | 否  | identity    | PK  |
| `tenant_id`   | `VARCHAR(32)`  | 否  | `'DEFAULT'` | —   |
| `tree_key`    | `VARCHAR(64)`  | 否  | —           | UQ  |
| `name`        | `VARCHAR(128)` | 否  | —           | —   |
| `description` | `VARCHAR(512)` | 是  | —           | —   |
| `status`      | `VARCHAR(16)`  | 否  | `'ENABLED'` | IDX |
| `version_no`  | `BIGINT`       | 否  | `0`         | —   |
| `deleted`     | `BOOLEAN`      | 否  | `FALSE`     | —   |
| `create_by`   | `VARCHAR(64)`  | 否  | —           | —   |
| `create_time` | `TIMESTAMPTZ`  | 否  | —           | —   |
| `update_by`   | `VARCHAR(64)`  | 否  | —           | —   |
| `update_time` | `TIMESTAMPTZ`  | 否  | —           | —   |

#### `kx_person`

用途：人员主数据（`username` 全平台 actor 规范键；`employee_no` 唯一）。

- 主键：`id`
- 键与索引：
  - `uk_username`（`username`，唯一）
  - `uk_person_employee_no`（`employee_no`，唯一）
  - `idx_person_status`（`status`）
  - `idx_person_superior`（`superior_id`）
- `username` 是全平台 actor 规范键；`employee_no` 唯一但依 PG `NULLS DISTINCT` 允许多 NULL。

| 列                    | 类型           | 空  | 默认        | 键                          |
| --------------------- | -------------- | --- | ----------- | --------------------------- |
| `id`                  | `BIGINT`       | 否  | identity    | PK                          |
| `tenant_id`           | `VARCHAR(32)`  | 否  | `'DEFAULT'` | —                           |
| `username`            | `VARCHAR(64)`  | 否  | —           | UQ                          |
| `employee_no`         | `VARCHAR(64)`  | 是  | —           | UQ                          |
| `name`                | `VARCHAR(64)`  | 否  | —           | —                           |
| `status`              | `VARCHAR(16)`  | 否  | `'ACTIVE'`  | IDX                         |
| `superior_id`         | `BIGINT`       | 是  | —           | FK→kx_person.id · IDX       |
| `home_region_key`     | `VARCHAR(64)`  | 是  | —           | FK→kx_geo_region.region_key |
| `service_region_keys` | `JSONB`        | 是  | —           | —                           |
| `mobile`              | `VARCHAR(32)`  | 是  | —           | —                           |
| `email`               | `VARCHAR(128)` | 是  | —           | —                           |
| `ext_json`            | `JSONB`        | 是  | —           | —                           |
| `version_no`          | `BIGINT`       | 否  | `0`         | —                           |
| `create_by`           | `VARCHAR(64)`  | 否  | —           | —                           |
| `create_time`         | `TIMESTAMPTZ`  | 否  | —           | —                           |
| `update_by`           | `VARCHAR(64)`  | 否  | —           | —                           |
| `update_time`         | `TIMESTAMPTZ`  | 否  | —           | —                           |

#### `kx_person_org`

用途：人员-组织关系（`person_id + org_id` 唯一；整组替换 PUT 语义）。

- 主键：`id`
- 键与索引：
  - `uk_person_org`（`person_id`, `org_id`，唯一）
  - `idx_person_org_org`（`org_id`）
  - `uk_person_org_primary`（`person_id`）WHERE `rel_type = 'PRIMARY'`

| 列            | 类型          | 空  | 默认        | 键                      |
| ------------- | ------------- | --- | ----------- | ----------------------- |
| `id`          | `BIGINT`      | 否  | identity    | PK                      |
| `tenant_id`   | `VARCHAR(32)` | 否  | `'DEFAULT'` | —                       |
| `person_id`   | `BIGINT`      | 否  | —           | UQ · FK→kx_person.id    |
| `org_id`      | `BIGINT`      | 否  | —           | FK→kx_org_unit.id · IDX |
| `rel_type`    | `VARCHAR(16)` | 否  | —           | —                       |
| `create_by`   | `VARCHAR(64)` | 否  | —           | —                       |
| `create_time` | `TIMESTAMPTZ` | 否  | —           | —                       |
| `update_by`   | `VARCHAR(64)` | 否  | —           | —                       |
| `update_time` | `TIMESTAMPTZ` | 否  | —           | —                       |

#### `kx_person_skill`

用途：人员技能（在册画像键集即目录，无技能主数据表；level 1–5 服务层钳制）。

- 主键：`id`
- 键与索引：
  - `uk_person_skill`（`person_id`, `skill_key`，唯一）

| 列            | 类型          | 空  | 默认        | 键              |
| ------------- | ------------- | --- | ----------- | --------------- |
| `id`          | `BIGINT`      | 否  | identity    | PK              |
| `tenant_id`   | `VARCHAR(32)` | 否  | `'DEFAULT'` | —               |
| `person_id`   | `BIGINT`      | 否  | —           | FK→kx_person.id |
| `skill_key`   | `VARCHAR(64)` | 否  | —           | —               |
| `level`       | `INTEGER`     | 否  | —           | —               |
| `create_by`   | `VARCHAR(64)` | 否  | —           | —               |
| `create_time` | `TIMESTAMPTZ` | 否  | —           | —               |
| `update_by`   | `VARCHAR(64)` | 否  | —           | —               |
| `update_time` | `TIMESTAMPTZ` | 否  | —           | —               |

#### `kx_role`

用途：角色（业务/分派语义角色，与平台访问角色两层分立）。

- 主键：`id`
- 键与索引：
  - `uk_role_key`（`role_key`，唯一）
  - `idx_role_name`（`name`）

| 列            | 类型           | 空  | 默认        | 键  |
| ------------- | -------------- | --- | ----------- | --- |
| `id`          | `BIGINT`       | 否  | identity    | PK  |
| `tenant_id`   | `VARCHAR(32)`  | 否  | `'DEFAULT'` | —   |
| `role_key`    | `VARCHAR(64)`  | 否  | —           | UQ  |
| `name`        | `VARCHAR(128)` | 否  | —           | IDX |
| `description` | `VARCHAR(512)` | 是  | —           | —   |
| `status`      | `VARCHAR(16)`  | 否  | `'ENABLED'` | —   |
| `deleted`     | `BOOLEAN`      | 否  | `FALSE`     | —   |
| `create_by`   | `VARCHAR(64)`  | 否  | —           | —   |
| `create_time` | `TIMESTAMPTZ`  | 否  | —           | —   |
| `update_by`   | `VARCHAR(64)`  | 否  | —           | —   |
| `update_time` | `TIMESTAMPTZ`  | 否  | —           | —   |

#### `kx_person_role`

用途：人员-角色多对多（人员编辑页批量勾选；整组替换 PUT 语义）。

- 主键：`id`
- 键与索引：
  - `uk_person_role`（`person_id`, `role_id`，唯一）
  - `idx_person_role_role`（`role_id`）

| 列            | 类型          | 空  | 默认        | 键                  |
| ------------- | ------------- | --- | ----------- | ------------------- |
| `id`          | `BIGINT`      | 否  | identity    | PK                  |
| `tenant_id`   | `VARCHAR(32)` | 否  | `'DEFAULT'` | —                   |
| `person_id`   | `BIGINT`      | 否  | —           | FK→kx_person.id     |
| `role_id`     | `BIGINT`      | 否  | —           | FK→kx_role.id · IDX |
| `create_by`   | `VARCHAR(64)` | 否  | —           | —                   |
| `create_time` | `TIMESTAMPTZ` | 否  | —           | —                   |
| `update_by`   | `VARCHAR(64)` | 否  | —           | —                   |
| `update_time` | `TIMESTAMPTZ` | 否  | —           | —                   |

#### `kx_proxy_config`

用途：代理关系（同时段仅一个有效代理：服务层校验 + 排他约束双保险）。

- 主键：`id`
- 键与索引：
  - `idx_proxy_person`（`person_id`）
  - `idx_proxy_proxy_person`（`proxy_person_id`）
  - `idx_proxy_end_at`（`end_at`）
- `ex_proxy_config_person_period`（btree_gist 排他约束）保证同一被代理人时段不重叠。

| 列                | 类型           | 空  | 默认        | 键                    |
| ----------------- | -------------- | --- | ----------- | --------------------- |
| `id`              | `BIGINT`       | 否  | identity    | PK                    |
| `tenant_id`       | `VARCHAR(32)`  | 否  | `'DEFAULT'` | —                     |
| `person_id`       | `BIGINT`       | 否  | —           | FK→kx_person.id · IDX |
| `proxy_person_id` | `BIGINT`       | 否  | —           | FK→kx_person.id · IDX |
| `start_at`        | `TIMESTAMPTZ`  | 否  | —           | —                     |
| `end_at`          | `TIMESTAMPTZ`  | 是  | —           | IDX                   |
| `reason`          | `VARCHAR(512)` | 是  | —           | —                     |
| `create_by`       | `VARCHAR(64)`  | 否  | —           | —                     |
| `create_time`     | `TIMESTAMPTZ`  | 否  | —           | —                     |
| `update_by`       | `VARCHAR(64)`  | 否  | —           | —                     |
| `update_time`     | `TIMESTAMPTZ`  | 否  | —           | —                     |

#### `kx_workload_snapshot`

用途：负载快照（一行一人五口径计数；原子自增无乐观锁）。

- 主键：`id`
- 键与索引：
  - `uk_workload_person`（`person_id`，唯一）
  - `idx_workload_in_flight`（`in_flight_count`）

| 列                | 类型          | 空  | 默认        | 键                   |
| ----------------- | ------------- | --- | ----------- | -------------------- |
| `id`              | `BIGINT`      | 否  | identity    | PK                   |
| `tenant_id`       | `VARCHAR(32)` | 否  | `'DEFAULT'` | —                    |
| `person_id`       | `BIGINT`      | 否  | —           | UQ · FK→kx_person.id |
| `in_flight_count` | `INTEGER`     | 否  | `0`         | IDX                  |
| `signed_count`    | `INTEGER`     | 否  | `0`         | —                    |
| `candidate_count` | `INTEGER`     | 否  | `0`         | —                    |
| `delegated_count` | `INTEGER`     | 否  | `0`         | —                    |
| `subtask_count`   | `INTEGER`     | 否  | `0`         | —                    |
| `last_updated`    | `TIMESTAMPTZ` | 否  | —           | —                    |
| `create_by`       | `VARCHAR(64)` | 否  | —           | —                    |
| `create_time`     | `TIMESTAMPTZ` | 否  | —           | —                    |
| `update_by`       | `VARCHAR(64)` | 否  | —           | —                    |
| `update_time`     | `TIMESTAMPTZ` | 否  | —           | —                    |

#### UWOC 自有表（`uwoc_` 前缀，V200 段起）

人力主数据（部门 / 人员 / 角色）自 2026-12-08 起实时代理公司 base-service，**不落本地镜像表**；
`uwoc_workforce_proxy_config` 是 UWOC 人力层的唯一本地表——「请假委托」在公司人力体系无对应面，属本层自有运营配置。
因此本表无外键：`person_id` / `proxy_person_id` = 公司 `userId`（跨系统标识，本地不校验存在性，
写入前由 `WorkforceProxyService` 实时核验上游人员存在且在职）。

**`uwoc_workforce_proxy_config`** · 请假代理配置（迁移 V200；约束双保险 = 服务前置校验 + `btree_gist` 排他）

| 列                | 类型           | 空  | 默认        | 键 / 约束                                                              |
| ----------------- | -------------- | --- | ----------- | ---------------------------------------------------------------------- |
| `id`              | `BIGINT`       | 否  | identity    | PK                                                                     |
| `tenant_id`       | `VARCHAR(32)`  | 否  | `'DEFAULT'` | —（预留，未启用多租户）                                                |
| `person_id`       | `BIGINT`       | 否  | —           | IDX；被代理人 = 公司 `userId`（**无 FK**，上游标识）                   |
| `proxy_person_id` | `BIGINT`       | 否  | —           | IDX；代理人 = 公司 `userId`（无 FK）                                   |
| `start_at`        | `TIMESTAMPTZ`  | 否  | —           | 区间起（闭）                                                           |
| `end_at`          | `TIMESTAMPTZ`  | 是  | —           | IDX；区间止（开）；`NULL` = 长期有效（排他式内 `COALESCE → infinity`） |
| `reason`          | `VARCHAR(512)` | 是  | —           | 事由自由文本                                                           |
| `create_by`       | `VARCHAR(64)`  | 否  | —           | 审计四件套（`AuditColumns`，无请求上下文落 `system`）                  |
| `create_time`     | `TIMESTAMPTZ`  | 否  | —           | —                                                                      |
| `update_by`       | `VARCHAR(64)`  | 否  | —           | —                                                                      |
| `update_time`     | `TIMESTAMPTZ`  | 否  | —           | —                                                                      |

约束：`ex_uwoc_proxy_person_period EXCLUDE USING gist (person_id WITH =, tstzrange(start_at,
COALESCE(end_at,'infinity'),'[)') WITH &&)` —— 同一被代理人同时段仅一个有效代理，端点相接放行（`[)`）；
违例 SQLSTATE `23P01` 由 `WorkforceProxyService.mapExclusion` 转 42201 语义拒（并发窗口第二道，前置校验为第一道）。
逻辑删除位：无（区间自然失效，删除面未开）。

#### UWOC 网格与运营配置表（V201–V202 段，2026-12-08 批次1 起）

取材 = 只读参考仓 `grid-service`（`tb_grid_version_maintain` / `tb_grid_maintain` / `gis.tb_grid_base` /
`tb_repair_site_base_info` / `tb_wo_dispatch_config`），**带过滤移植**：PostGIS 与 4549 平面米坐标整套不迁移
（几何 = GeoJSON `EPSG:4326` 落 `jsonb`，有效性修复与点面判定在应用侧 JTS 完成）；MySQL collation 钉死、
`datetime(3)`、`data_status` 逻辑删除位属方言噪音或不存在的端点面，均不迁移。四表均无逻辑删除位——
**本批无删除端点**（网格只在整版保存的差集里物理移除，其余表只启停不删）。

**`uwoc_grid_version`** · 网格版本（迁移 V201；一次网格划分的整体快照）

| 列             | 类型          | 空  | 默认        | 键 / 约束                                                                |
| -------------- | ------------- | --- | ----------- | ------------------------------------------------------------------------ |
| `id`           | `BIGINT`      | 否  | identity    | PK                                                                       |
| `tenant_id`    | `VARCHAR(32)` | 否  | `'DEFAULT'` | —（预留，未启用多租户）                                                  |
| `version_name` | `VARCHAR(40)` | 否  | —           | 可重名（不同版本可有同名版本，版本 id 才是锚）                           |
| `active`       | `BOOLEAN`     | 否  | `FALSE`     | **partial unique** `uk_uwoc_grid_version_active (active) WHERE active`   |
| `enable_at`    | `TIMESTAMPTZ` | 是  | —           | 启用时刻；`NULL` = 未启用（替代参考仓 `1970-01-01` 哨兵时间）            |
| `disable_at`   | `TIMESTAMPTZ` | 是  | —           | 停用时刻；仍生效时 `NULL`                                                |
| `version_no`   | `INTEGER`     | 否  | `0`         | 乐观锁 CAS（切换版本 = 读后写，参考仓并发切换无锁）                      |
| 审计四件套     | —             | 否  | —           | `create_by/create_time/update_by/update_time`（无请求上下文落 `system`） |

索引另有 `idx_uwoc_grid_version_create_time (create_time DESC)`。「至多一个生效版本」是**参考仓缺、下游却
依赖其结果**的三处补强之一：参考仓取生效版本用无 `ORDER BY` 的 `selectOneByQuery`，多行启用时取到哪行由数据库决定。

**`uwoc_grid`** · 版本内网格（迁移 V201，四张名单列已折进建表段；`grid_id` = 派单配置 GRID 档的匹配轴）

| 列                  | 类型            | 空  | 默认        | 键 / 约束                                                                                                        |
| ------------------- | --------------- | --- | ----------- | ---------------------------------------------------------------------------------------------------------------- |
| `id`                | `BIGINT`        | 否  | identity    | PK；坐标重叠多命中时**按 id 升序取第一条**（可复现的全部依据）                                                   |
| `tenant_id`         | `VARCHAR(32)`   | 否  | `'DEFAULT'` | —                                                                                                                |
| `version_id`        | `BIGINT`        | 否  | —           | FK → `uwoc_grid_version.id`；IDX `(version_id, enabled)`                                                         |
| `grid_id`           | `VARCHAR(40)`   | 否  | —           | **UNIQUE**；UUID 业务键，整版复制时**重新生成**（同一块网格在不同版本是不同 `grid_id`）                          |
| `grid_name`         | `VARCHAR(120)`  | 否  | —           | UNIQUE `(version_id, grid_name)`（同版本内名称唯一 = 补强之二）                                                  |
| `dept_id`           | `VARCHAR(64)`   | 否  | `''`        | 基础平台部门树节点 id 字符串（空串 = 未配）；IDX                                                                 |
| `dept_name`         | `VARCHAR(120)`  | 否  | `''`        | 展示位（写入时按部门树解析落快照，读面不再回查）                                                                 |
| `belong_center`     | `VARCHAR(120)`  | 否  | `''`        | 归属营业厅/中心（自由文本）                                                                                      |
| `belong_area`       | `VARCHAR(255)`  | 否  | `''`        | 归属辖区（自由文本）                                                                                             |
| `grid_admins`       | `JSONB`         | 否  | `'[]'`      | **网格长名单**（V201 建表段，承参考仓 `grid_admin`）；条目 `{"username","name"}`；CHECK `jsonb_typeof = 'array'` |
| `grid_members`      | `JSONB`         | 否  | `'[]'`      | 网格员名单（承 `grid_member`）；同上                                                                             |
| `meter_readers`     | `JSONB`         | 否  | `'[]'`      | 抄表员名单（承 `meter_member`）；同上                                                                            |
| `other_members`     | `JSONB`         | 否  | `'[]'`      | 其他人员名单（承 `other_member`）；同上                                                                          |
| `geom`              | `JSONB`         | 否  | —           | GeoJSON Geometry（`EPSG:4326`，`Polygon`/`MultiPolygon`）；无 PostGIS，判定走 JTS                                |
| `area_sqm`          | `NUMERIC(18,2)` | 否  | `0`         | 写入时算定的平方米面积（统计与重叠排序用，**不参与命中判定**）                                                   |
| `geometry_repaired` | `BOOLEAN`       | 否  | `FALSE`     | 是否经 `buffer(0)` 自交修复落库（修复失败不落库，回 42284）                                                      |
| `enabled`           | `BOOLEAN`       | 否  | `TRUE`      | 停用 = 退出坐标命中判定，但目录端口仍能解析历史配置引用的网格                                                    |
| `version_no`        | `INTEGER`       | 否  | `0`         | 乐观锁 CAS（整版保存、启停、名单整组替换三者互斥）                                                               |
| 审计四件套          | —               | 否  | —           | 同上                                                                                                             |

四张名单列（V201）的三条口径，逐条都是「不收口就会出错」的形态：

- **角色即列，条目不带 `humanType`**——参考仓旧版 `tb_grid_base.grid_member` 是一张 `memberList` + 条目上的
  `humanType`（`grid-admin` / `grid-member` / `grid-meter-reader`），其统计侧要整份展开这一列才能回答
  「这个人算不算网格员」，且基础平台新增一个 humanType 就静默把新人算成网格员；新版 `tb_grid_maintain`
  已拆成四列，本仓只取新形态——他出现在哪张名单里就是什么角色，不存在自相矛盾的存量数据。
- **`username` 是唯一的匹配/派单/反查轴，`name` 只是写入时的展示快照**（与同表 `dept_name` 同一定式：
  不参与匹配、主数据改名即为漂移）。参考仓条目上的 `id`/`userId`/`jobNumber` 不迁移：那是基础平台人员表
  主键与别名，派单与统计都不认。
- **写入即整组替换**：`username` trim 后按首现去重（同账号重复提交是前端重复选人的常态）、单张 ≤ 50 人、
  空账号显式拒（42201）；未提交那张 = 清空那张（`PUT …/rosters` 与整版保存同一口径，写进契约不留实现发挥）。
  读面对脏条目**跳过**而不是整列变空或 50001（库侧 CHECK 只钉到「是数组」，钉不住条目形状）。
  **未建 jsonb GIN 索引**：按人反查（`GET /uwoc/grid-memberships`）展开单版本网格全量在应用侧扫名单，
  与坐标命中同一份读量；单版本网格数远超千级时再补 `@>` 容器索引（AGENTS 挂账）。

「一 feature 一行 + `grid_block_id`」在本仓退化为「一网格一行 + `MultiPolygon`」——参考仓那个维度只服务
于它按 feature 逐个回写几何的实现方式，没有独立业务含义。

**`uwoc_repair_site`** · 抢修站点（迁移 V202；`site_code` = 唯一匹配轴）

| 列                 | 类型            | 空  | 默认        | 键 / 约束                                                                                                                                                   |
| ------------------ | --------------- | --- | ----------- | ----------------------------------------------------------------------------------------------------------------------------------------------------------- |
| `id`               | `BIGINT`        | 否  | identity    | PK                                                                                                                                                          |
| `tenant_id`        | `VARCHAR(32)`   | 否  | `'DEFAULT'` | —                                                                                                                                                           |
| `site_code`        | `VARCHAR(64)`   | 否  | —           | **UNIQUE** `uk_uwoc_repair_site_code`；保存后不可改（派单配置行存的是它）                                                                                   |
| `site_name`        | `VARCHAR(128)`  | 否  | `''`        | 只作展示与模糊检索，匹配一律用 `site_code`                                                                                                                  |
| `dept_id`          | `VARCHAR(60)`   | 否  | —           | 基础平台部门树节点 id（与工单总表 `dept_id` 同 id 空间；⛔不是本地组织表主键）                                                                              |
| `dept_name`        | `VARCHAR(60)`   | 否  | `''`        | 展示位                                                                                                                                                      |
| `address`          | `VARCHAR(255)`  | 否  | `''`        | 自由文本                                                                                                                                                    |
| `longitude`        | `NUMERIC(10,7)` | 是  | —           | WGS84 十进制度（**禁 double、禁平面米坐标**，写入零换算）；值域与成对同条 CHECK 兜底                                                                        |
| `latitude`         | `NUMERIC(10,7)` | 是  | —           | 同上；`ck_uwoc_repair_site_lonlat` 要求两列**成对**存在或成对为空——单侧为空即双双为空，只给一列的写入被拒（成对臂显式带 `IS NOT NULL`，已折进 V202 建表段） |
| `manage_area`      | `VARCHAR(1024)` | 否  | `''`        | 负责区域自由文本                                                                                                                                            |
| `enabled`          | `BOOLEAN`       | 否  | `TRUE`      | 停用 = 不再被新增推荐，**既有派单配置行一律不动**                                                                                                           |
| `team_member_list` | `JSONB`         | 否  | `'[]'`      | 班组成员数组；键闭集 `name/phoneNumber/username/userId/userType`，仅 `name` 必填，`userId` 是**字符串**（19 位雪花，数字载体必丢精度）                      |
| `contact_list`     | `JSONB`         | 否  | `'[]'`      | 联系人数组，同闭集                                                                                                                                          |
| `version_no`       | `INTEGER`       | 否  | `0`         | 乐观锁 CAS                                                                                                                                                  |
| 审计四件套         | —               | 否  | —           | 同上                                                                                                                                                        |

索引另有 `idx_uwoc_repair_site_dept (dept_id, enabled)`。坐标 CHECK 是第二道，应用层 42287 是第一道（与参考仓「先本地校验后落库」同序）。

**`uwoc_wo_dispatch_config`** · 工单处置人 / 审核人配置（迁移 V202；一行 = 一个「工单类型 × 范围」轴）

| 列                       | 类型           | 空  | 默认        | 键 / 约束                                                                            |
| ------------------------ | -------------- | --- | ----------- | ------------------------------------------------------------------------------------ |
| `id`                     | `BIGINT`       | 否  | identity    | PK                                                                                   |
| `tenant_id`              | `VARCHAR(32)`  | 否  | `'DEFAULT'` | —                                                                                    |
| `work_order_type`        | `VARCHAR(32)`  | 否  | —           | 业务键第一段；**不校验工单类型字典**（承参考仓：配置先于类型建立是常态）             |
| `scope_type`             | `VARCHAR(16)`  | 否  | —           | `CHECK IN ('GRID','REPAIR_SITE','DEFAULT')`；库里出现闭集外的值抛 42288 不静默当兜底 |
| `scope_key`              | `VARCHAR(64)`  | 否  | `''`        | `ck_uwoc_wodc_scope_key`：`DEFAULT` 档 ⇔ 空串，非 `DEFAULT` 档 ⇔ 非空（双向）        |
| `scope_name`             | `VARCHAR(128)` | 否  | `''`        | 解析主数据后落**权威规范名**（不是用户填的原文）                                     |
| `scope_id`               | `VARCHAR(64)`  | 否  | `''`        | 主数据 id，只作漂移展示，**⛔ 不参与匹配**                                           |
| `handler_usernames`      | `JSONB`        | 否  | `'[]'`      | 处置人账号数组；四列同构，去重后总数受 `uwoc.config.max-usernames-per-row` 约束      |
| `a_plus_1_reviewer_list` | `JSONB`        | 否  | `'[]'`      | A+1 审核人                                                                           |
| `a_plus_2_reviewer_list` | `JSONB`        | 否  | `'[]'`      | A+2 审核人                                                                           |
| `a_plus_3_reviewer_list` | `JSONB`        | 否  | `'[]'`      | A+3 审核人                                                                           |
| `enabled`                | `BOOLEAN`      | 否  | `TRUE`      | 匹配 SQL 内带 `ENABLED = TRUE` ⇒ 停用行在匹配时**视为不存在**                        |
| `remark`                 | `VARCHAR(512)` | 否  | `''`        | 自由文本                                                                             |
| `version_no`             | `INTEGER`      | 否  | `0`         | 乐观锁 CAS                                                                           |
| 审计四件套               | —              | 否  | —           | 同上                                                                                 |

唯一键 `uk_uwoc_wodc_scope (work_order_type, scope_type, scope_key)` = 匹配轴本体；IDX
`idx_uwoc_wodc_scope (scope_type, scope_key)` 服务「精确命中 → 该类型 DEFAULT 兜底 → 无」三级匹配的两次探测。
`GRID` 档的 `scope_key` 经 `uwoc-common` 的 `UwocGridDirectory` 端口解析（**不跨模块依赖 `:uwoc-grid`**），
`REPAIR_SITE` 档查本地 `uwoc_repair_site.site_code`；解析不到就抛 42288，不静默落一行永远匹配不上的配置。

### 6.8 消息通知域

事件发件箱 → 规则匹配 → 待发消息 → 投递日志/站内信的完整管道；运行态表无审计四件套。

共 9 张表。

#### `kx_outbox_event`

用途：发件箱事件（全仓单 outbox；各域事件经 OutboxPublisher 入箱，匹配三态机）。

- 主键：`id`
- 键与索引：
  - `uk_outbox_event_id`（`event_id`，唯一）
  - `idx_outbox_event_status`（`status`, `create_time`）
  - `idx_outbox_event_business`（`business_key`）
  - `idx_outbox_event_status_next`（`status`, `next_match_at`）

| 列               | 类型           | 空  | 默认        | 键                                  |
| ---------------- | -------------- | --- | ----------- | ----------------------------------- |
| `id`             | `BIGINT`       | 否  | identity    | PK                                  |
| `tenant_id`      | `VARCHAR(32)`  | 否  | `'DEFAULT'` | —                                   |
| `event_id`       | `VARCHAR(64)`  | 否  | —           | UQ                                  |
| `event_type`     | `VARCHAR(64)`  | 否  | —           | —                                   |
| `occurred_at`    | `TIMESTAMPTZ`  | 否  | —           | —                                   |
| `actor_snapshot` | `VARCHAR(128)` | 是  | —           | —                                   |
| `payload`        | `JSONB`        | 否  | —           | —                                   |
| `trace_id`       | `VARCHAR(64)`  | 是  | —           | —                                   |
| `business_key`   | `VARCHAR(64)`  | 是  | —           | FK→kx_work_order.business_key · IDX |
| `form_key`       | `VARCHAR(64)`  | 是  | —           | —                                   |
| `doc_version`    | `INTEGER`      | 是  | —           | —                                   |
| `status`         | `VARCHAR(16)`  | 否  | `'PENDING'` | —                                   |
| `create_time`    | `TIMESTAMPTZ`  | 否  | —           | —                                   |
| `match_result`   | `TEXT`         | 否  | `0,         |

    ADD COLUMN next_match_at     TIMESTAMPTZ,
    ADD COLUMN task_id           VARCHAR(64)` | — |

#### `kx_msg_channel`

用途：消息渠道（内置 `in-site`；配置密文 + 限流/重试/超时参数）。

- 主键：`id`
- 键与索引：
  - `uk_msg_channel_key`（`channel_key`，唯一）

| 列                     | 类型           | 空  | 默认        | 键  |
| ---------------------- | -------------- | --- | ----------- | --- |
| `id`                   | `BIGSERIAL`    | 否  | 自增        | PK  |
| `tenant_id`            | `VARCHAR(32)`  | 否  | `'DEFAULT'` | —   |
| `channel_key`          | `VARCHAR(64)`  | 否  | —           | UQ  |
| `source`               | `VARCHAR(64)`  | 否  | `'CORE'`    | —   |
| `name`                 | `VARCHAR(128)` | 否  | —           | —   |
| `default_template_key` | `VARCHAR(64)`  | 是  | —           | —   |
| `config_schema`        | `JSONB`        | 是  | —           | —   |
| `config_ciphertext`    | `TEXT`         | 是  | —           | —   |
| `rate_limit_per_min`   | `INTEGER`      | 否  | `0`         | —   |
| `retry_max`            | `INTEGER`      | 否  | `5`         | —   |
| `send_timeout_sec`     | `INTEGER`      | 否  | `60`        | —   |
| `status`               | `VARCHAR(16)`  | 否  | `'ENABLED'` | —   |
| `health_status`        | `VARCHAR(16)`  | 否  | `'UNKNOWN'` | —   |
| `last_health_at`       | `TIMESTAMPTZ`  | 是  | —           | —   |
| `version_no`           | `BIGINT`       | 否  | `0`         | —   |
| `create_by`            | `VARCHAR(64)`  | 否  | —           | —   |
| `create_time`          | `TIMESTAMPTZ`  | 否  | —           | —   |
| `update_by`            | `VARCHAR(64)`  | 否  | —           | —   |
| `update_time`          | `TIMESTAMPTZ`  | 否  | —           | —   |

#### `kx_msg_template`

用途：消息模板（`template_key × version` 唯一；渠道差异化各建各的）。

- 主键：`id`
- 键与索引：
  - `uk_msg_template_key_version`（`template_key`, `version`，唯一）

| 列             | 类型           | 空  | 默认        | 键                            |
| -------------- | -------------- | --- | ----------- | ----------------------------- |
| `id`           | `BIGSERIAL`    | 否  | 自增        | PK                            |
| `tenant_id`    | `VARCHAR(32)`  | 否  | `'DEFAULT'` | —                             |
| `template_key` | `VARCHAR(64)`  | 否  | —           | —                             |
| `version`      | `INTEGER`      | 否  | —           | —                             |
| `channel_key`  | `VARCHAR(64)`  | 否  | —           | FK→kx_msg_channel.channel_key |
| `title`        | `VARCHAR(255)` | 否  | —           | —                             |
| `body`         | `TEXT`         | 否  | —           | —                             |
| `status`       | `VARCHAR(16)`  | 否  | `'DRAFT'`   | —                             |
| `create_by`    | `VARCHAR(64)`  | 否  | —           | —                             |
| `create_time`  | `TIMESTAMPTZ`  | 否  | —           | —                             |
| `update_by`    | `VARCHAR(64)`  | 否  | —           | —                             |
| `update_time`  | `TIMESTAMPTZ`  | 否  | —           | —                             |

#### `kx_msg_rule`

用途：消息规则（事件 → 渠道/模板/接收人；锁定模板版本 + 发送模式）。

- 主键：`id`
- 键与索引：
  - `uk_msg_rule_key`（`rule_key`，唯一）
  - `idx_msg_rule_status_event`（`status`, `event_type`）
- V10 预置 17 条规则与 17 个模板（生产平台资产，随迁移链必载）；催办/超时族缺省 `MERGE 300` 秒抑制风暴。

| 列                        | 类型           | 空  | 默认          | 键                              |
| ------------------------- | -------------- | --- | ------------- | ------------------------------- |
| `id`                      | `BIGSERIAL`    | 否  | 自增          | PK                              |
| `tenant_id`               | `VARCHAR(32)`  | 否  | `'DEFAULT'`   | —                               |
| `rule_key`                | `VARCHAR(64)`  | 否  | —             | UQ                              |
| `name`                    | `VARCHAR(128)` | 否  | —             | —                               |
| `status`                  | `VARCHAR(16)`  | 否  | `'DISABLED'`  | —                               |
| `event_type`              | `VARCHAR(64)`  | 否  | —             | —                               |
| `scope_form_key`          | `VARCHAR(64)`  | 是  | —             | —                               |
| `condition_script`        | `TEXT`         | 是  | —             | —                               |
| `channel_key`             | `VARCHAR(64)`  | 否  | —             | FK→kx_msg_channel.channel_key   |
| `template_key`            | `VARCHAR(64)`  | 否  | —             | FK→kx_msg_template.template_key |
| `locked_template_version` | `INTEGER`      | 是  | —             | —                               |
| `recipient_rules`         | `JSONB`        | 否  | —             | —                               |
| `cc_rules`                | `JSONB`        | 是  | —             | —                               |
| `send_mode`               | `VARCHAR(16)`  | 否  | `'IMMEDIATE'` | —                               |
| `merge_window_sec`        | `INTEGER`      | 是  | —             | —                               |
| `version`                 | `INTEGER`      | 否  | `0`           | —                               |
| `version_no`              | `BIGINT`       | 否  | `0`           | —                               |
| `create_by`               | `VARCHAR(64)`  | 否  | —             | —                               |
| `create_time`             | `TIMESTAMPTZ`  | 否  | —             | —                               |
| `update_by`               | `VARCHAR(64)`  | 否  | —             | —                               |
| `update_time`             | `TIMESTAMPTZ`  | 否  | —             | —                               |

#### `kx_outbox_message`

用途：待发消息（规则匹配产物；发送状态机 + 重试退避）。

- 主键：`id`
- 键与索引：
  - `uk_outbox_message_unique`（`unique_id`，唯一）
  - `idx_outbox_message_status_next`（`status`, `next_attempt_at`）
  - `idx_outbox_message_event`（`event_id`）
  - `idx_outbox_message_business`（`business_key`）
  - `idx_outbox_message_recipient`（`recipient_id`, `status`）
  - `idx_outbox_message_merge_group`（`merge_group_key`）
- `unique_id` 是投递幂等键；`merge_group_key` 支持合并窗口聚合。

| 列                 | 类型           | 空  | 默认        | 键                                |
| ------------------ | -------------- | --- | ----------- | --------------------------------- |
| `id`               | `BIGSERIAL`    | 否  | 自增        | PK                                |
| `tenant_id`        | `VARCHAR(32)`  | 否  | `'DEFAULT'` | —                                 |
| `unique_id`        | `VARCHAR(64)`  | 否  | —           | UQ                                |
| `event_id`         | `VARCHAR(64)`  | 否  | —           | FK→kx_outbox_event.event_id · IDX |
| `business_key`     | `VARCHAR(64)`  | 是  | —           | IDX                               |
| `trace_id`         | `VARCHAR(64)`  | 是  | —           | —                                 |
| `rule_key`         | `VARCHAR(64)`  | 否  | —           | FK→kx_msg_rule.rule_key           |
| `rule_version`     | `INTEGER`      | 否  | —           | —                                 |
| `template_key`     | `VARCHAR(64)`  | 否  | —           | FK→kx_msg_template.template_key   |
| `template_version` | `INTEGER`      | 否  | —           | —                                 |
| `channel_key`      | `VARCHAR(64)`  | 否  | —           | FK→kx_msg_channel.channel_key     |
| `recipient_id`     | `VARCHAR(64)`  | 否  | —           | —                                 |
| `recipient_name`   | `VARCHAR(128)` | 是  | —           | —                                 |
| `recipient_type`   | `VARCHAR(8)`   | 否  | `'TO'`      | —                                 |
| `title`            | `VARCHAR(255)` | 否  | —           | —                                 |
| `body`             | `TEXT`         | 否  | —           | —                                 |
| `merge_group_key`  | `VARCHAR(64)`  | 是  | —           | IDX                               |
| `merged_events`    | `JSONB`        | 是  | —           | —                                 |
| `status`           | `VARCHAR(16)`  | 否  | `'PENDING'` | —                                 |
| `sending_since`    | `TIMESTAMPTZ`  | 是  | —           | —                                 |
| `retry_count`      | `INTEGER`      | 否  | `0`         | —                                 |
| `max_retry`        | `INTEGER`      | 否  | `5`         | —                                 |
| `next_attempt_at`  | `TIMESTAMPTZ`  | 是  | —           | —                                 |
| `last_error`       | `VARCHAR(512)` | 是  | —           | —                                 |
| `sent_at`          | `TIMESTAMPTZ`  | 是  | —           | —                                 |
| `manual_resent`    | `BOOLEAN`      | 否  | `FALSE`     | —                                 |
| `create_time`      | `TIMESTAMPTZ`  | 否  | —           | —                                 |
| `update_time`      | `TIMESTAMPTZ`  | 否  | —           | —                                 |

#### `kx_msg_dead_letter`

用途：消息死信（一消息一行，重复死亡 UPSERT；人工处置留痕）。

- 主键：`id`
- 键与索引：
  - `uk_msg_dead_letter_message`（`message_id`，唯一）
  - `idx_msg_dead_letter_status_dead`（`handle_status`, `dead_at`）

| 列              | 类型           | 空  | 默认          | 键                           |
| --------------- | -------------- | --- | ------------- | ---------------------------- |
| `id`            | `BIGSERIAL`    | 否  | 自增          | PK                           |
| `tenant_id`     | `VARCHAR(32)`  | 否  | `'DEFAULT'`   | —                            |
| `message_id`    | `BIGINT`       | 否  | —             | UQ · FK→kx_outbox_message.id |
| `unique_id`     | `VARCHAR(64)`  | 否  | —             | —                            |
| `event_id`      | `VARCHAR(64)`  | 否  | —             | —                            |
| `business_key`  | `VARCHAR(64)`  | 是  | —             | —                            |
| `rule_key`      | `VARCHAR(64)`  | 否  | —             | —                            |
| `channel_key`   | `VARCHAR(64)`  | 否  | —             | —                            |
| `recipient_id`  | `VARCHAR(64)`  | 否  | —             | —                            |
| `title`         | `VARCHAR(255)` | 否  | —             | —                            |
| `fail_reason`   | `VARCHAR(512)` | 否  | —             | —                            |
| `retry_count`   | `INTEGER`      | 否  | —             | —                            |
| `dead_at`       | `TIMESTAMPTZ`  | 否  | —             | —                            |
| `handle_status` | `VARCHAR(16)`  | 否  | `'UNHANDLED'` | —                            |
| `handled_by`    | `VARCHAR(64)`  | 是  | —             | —                            |
| `handle_note`   | `VARCHAR(255)` | 是  | —             | —                            |
| `handle_time`   | `TIMESTAMPTZ`  | 是  | —             | —                            |
| `create_time`   | `TIMESTAMPTZ`  | 否  | —             | —                            |

#### `kx_msg_send_log`

用途：发送日志（只追加，每次生效尝试一条）。

- 主键：`id`
- 键与索引：
  - `idx_msg_send_log_unique`（`unique_id`）
  - `idx_msg_send_log_business`（`business_key`）
  - `idx_msg_send_log_channel_sent`（`channel_key`, `sent_at`）

| 列              | 类型           | 空  | 默认        | 键                      |
| --------------- | -------------- | --- | ----------- | ----------------------- |
| `id`            | `BIGSERIAL`    | 否  | 自增        | PK                      |
| `tenant_id`     | `VARCHAR(32)`  | 否  | `'DEFAULT'` | —                       |
| `unique_id`     | `VARCHAR(64)`  | 否  | —           | IDX                     |
| `message_id`    | `BIGINT`       | 否  | —           | FK→kx_outbox_message.id |
| `event_id`      | `VARCHAR(64)`  | 否  | —           | —                       |
| `business_key`  | `VARCHAR(64)`  | 是  | —           | IDX                     |
| `trace_id`      | `VARCHAR(64)`  | 是  | —           | —                       |
| `rule_key`      | `VARCHAR(64)`  | 否  | —           | —                       |
| `template_key`  | `VARCHAR(64)`  | 否  | —           | —                       |
| `channel_key`   | `VARCHAR(64)`  | 否  | —           | —                       |
| `recipient_id`  | `VARCHAR(64)`  | 否  | —           | —                       |
| `attempt_no`    | `INTEGER`      | 否  | —           | —                       |
| `result`        | `VARCHAR(16)`  | 否  | —           | —                       |
| `error_code`    | `VARCHAR(64)`  | 是  | —           | —                       |
| `error_message` | `VARCHAR(512)` | 是  | —           | —                       |
| `sent_at`       | `TIMESTAMPTZ`  | 否  | —           | —                       |
| `create_time`   | `TIMESTAMPTZ`  | 否  | —           | —                       |

#### `kx_notification`

用途：站内信（通知中心数据权威，写面唯一入口 = 投递管道；`idempotent_id` 唯一）。

- 主键：`id`
- 键与索引：
  - `uk_notification_idempotent`（`idempotent_id`，唯一）
  - `idx_notification_recipient_read`（`recipient_id`, `read_status`, `create_time`）

| 列              | 类型           | 空  | 默认        | 键                            |
| --------------- | -------------- | --- | ----------- | ----------------------------- |
| `id`            | `BIGSERIAL`    | 否  | 自增        | PK                            |
| `tenant_id`     | `VARCHAR(32)`  | 否  | `'DEFAULT'` | —                             |
| `recipient_id`  | `VARCHAR(64)`  | 否  | —           | —                             |
| `title`         | `VARCHAR(255)` | 否  | —           | —                             |
| `content`       | `TEXT`         | 否  | —           | —                             |
| `event_type`    | `VARCHAR(64)`  | 否  | —           | —                             |
| `business_key`  | `VARCHAR(64)`  | 是  | —           | FK→kx_work_order.business_key |
| `target_type`   | `VARCHAR(16)`  | 否  | `'DETAIL'`  | —                             |
| `task_id`       | `VARCHAR(64)`  | 是  | —           | —                             |
| `source_link`   | `VARCHAR(512)` | 是  | —           | —                             |
| `idempotent_id` | `VARCHAR(64)`  | 否  | —           | UQ                            |
| `read_status`   | `VARCHAR(16)`  | 否  | `'UNREAD'`  | —                             |
| `read_at`       | `TIMESTAMPTZ`  | 是  | —           | —                             |
| `create_time`   | `TIMESTAMPTZ`  | 否  | —           | —                             |

#### `kx_msg_health_log`

用途：渠道探活留痕（只追加；N4 health-check 承载体）。

- 主键：`id`
- 键与索引：
  - `idx_msg_health_log_channel`（`channel_key`, `checked_at`）

| 列            | 类型           | 空  | 默认        | 键                            |
| ------------- | -------------- | --- | ----------- | ----------------------------- |
| `id`          | `BIGSERIAL`    | 否  | 自增        | PK                            |
| `tenant_id`   | `VARCHAR(32)`  | 否  | `'DEFAULT'` | —                             |
| `channel_key` | `VARCHAR(64)`  | 否  | —           | FK→kx_msg_channel.channel_key |
| `healthy`     | `BOOLEAN`      | 否  | —           | —                             |
| `detail`      | `VARCHAR(512)` | 是  | —           | —                             |
| `checked_by`  | `VARCHAR(64)`  | 是  | —           | —                             |
| `checked_at`  | `TIMESTAMPTZ`  | 否  | —           | —                             |
| `create_time` | `TIMESTAMPTZ`  | 否  | —           | —                             |

### 6.9 审计域

操作日志双表，只追加；复合主键为按月分区预留。

共 2 张表。

#### `kx_op_log`

用途：操作审计主日志（actor 快照 + 溯源三元组 + 业务/表单上下文；只追加）。

- 主键：`id`, `create_time`
- 键与索引：
  - `idx_op_log_trace`（`trace_id`）
  - `idx_op_log_type`（`log_type`, `create_time`）
  - `idx_op_log_actor`（`actor_id`, `create_time`）
  - `idx_op_log_actor_key`（`actor_key`, `business_key`）
  - `idx_op_log_business`（`business_key`, `create_time`）
- 复合主键 `(id, create_time)` 为按月分区预留；应用运行角色仅 `SELECT/INSERT`（V5 授权段）。

| 列              | 类型           | 空  | 默认        | 键                            |
| --------------- | -------------- | --- | ----------- | ----------------------------- |
| `id`            | `BIGINT`       | 否  | identity    | PK                            |
| `tenant_id`     | `VARCHAR(32)`  | 否  | `'DEFAULT'` | —                             |
| `trace_id`      | `VARCHAR(64)`  | 是  | —           | IDX                           |
| `log_type`      | `VARCHAR(24)`  | 否  | —           | —                             |
| `op_type`       | `VARCHAR(48)`  | 否  | —           | —                             |
| `op_result`     | `VARCHAR(16)`  | 否  | —           | —                             |
| `error_code`    | `VARCHAR(64)`  | 是  | —           | —                             |
| `error_msg`     | `VARCHAR(512)` | 是  | —           | —                             |
| `actor_id`      | `VARCHAR(64)`  | 是  | —           | —                             |
| `actor_key`     | `VARCHAR(64)`  | 否  | —           | —                             |
| `actor_name`    | `VARCHAR(128)` | 否  | —           | —                             |
| `actor_org_id`  | `VARCHAR(64)`  | 是  | —           | —                             |
| `actor_source`  | `VARCHAR(16)`  | 否  | —           | —                             |
| `source_system` | `VARCHAR(64)`  | 是  | —           | —                             |
| `ip`            | `VARCHAR(64)`  | 是  | —           | —                             |
| `user_agent`    | `VARCHAR(256)` | 是  | —           | —                             |
| `duration_ms`   | `INTEGER`      | 是  | —           | —                             |
| `business_key`  | `VARCHAR(64)`  | 是  | —           | FK→kx_work_order.business_key |
| `biz_type`      | `VARCHAR(32)`  | 是  | —           | —                             |
| `form_key`      | `VARCHAR(64)`  | 是  | —           | —                             |
| `form_version`  | `INTEGER`      | 是  | —           | —                             |
| `create_by`     | `VARCHAR(64)`  | 否  | —           | —                             |
| `create_time`   | `TIMESTAMPTZ`  | 否  | —           | PK                            |
| `update_by`     | `VARCHAR(64)`  | 否  | —           | —                             |
| `update_time`   | `TIMESTAMPTZ`  | 否  | —           | —                             |

#### `kx_op_detail`

用途：操作明细（字段级前后值；无审计四件套，仅 `create_time`）。

- 主键：`id`, `create_time`
- 键与索引：
  - `idx_op_detail_log`（`op_log_id`）

| 列             | 类型           | 空  | 默认        | 键                    |
| -------------- | -------------- | --- | ----------- | --------------------- |
| `id`           | `BIGINT`       | 否  | identity    | PK                    |
| `tenant_id`    | `VARCHAR(32)`  | 否  | `'DEFAULT'` | —                     |
| `op_log_id`    | `BIGINT`       | 否  | —           | FK→kx_op_log.id · IDX |
| `field_path`   | `VARCHAR(256)` | 否  | —           | —                     |
| `field_label`  | `VARCHAR(128)` | 是  | —           | —                     |
| `value_type`   | `VARCHAR(24)`  | 否  | —           | —                     |
| `change_type`  | `VARCHAR(16)`  | 否  | —           | —                     |
| `before_value` | `TEXT`         | 是  | —           | —                     |
| `after_value`  | `TEXT`         | 是  | —           | —                     |
| `masked`       | `BOOLEAN`      | 否  | `FALSE`     | —                     |
| `create_time`  | `TIMESTAMPTZ`  | 否  | —           | PK                    |

## 7. 迁移与演进

### 7.1 迁移清单

本检出迁移链共 12 个脚本（Kortex 段 V1–V10 + dev 种子段 V900/V901；历史表 = `kx_database_changelog`，缺省 contexts 哨兵 `platform` 记 **10 行**，开 `SPRING_LIQUIBASE_CONTEXTS=dev-seed` 记 **12 行**）。下表 V200–V202 与 V206 四行属上游同步包的 UWOC 段，**本检出未引入**，保留为扩展口径：

| 版本 | 内容                                                                                                                                                                                     | 表数        |
| ---- | ---------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- | ----------- |
| V1   | 设计域：表建模（表 / 列 / 审核）+ 表单（`kx_form_def` 含 `publish_config`、field / layout / version / widget / field_binding）+ 字典两表 + `kx_wo_type` + 表组草稿 `kx_form_table_group` | 15          |
| V2   | 平台横切三表（幂等 / 发件箱含 N1 匹配状态机列 / 数据变更）                                                                                                                               | 3           |
| V3   | 运行态工单八表（主表族含分派与联合发布钉版列 / 草稿 / 审批闸位实例 / 办理台账）                                                                                                          | 8           |
| V4   | 分派域七表 + `kx_region_list` ADMIN 系统列表与 `kx_dispatch_dispatcher_state` CAPACITY 停用行种子                                                                                        | 7           |
| V5   | 审计双表 + 只追加授权（GRANT/REVOKE 只覆盖 `kx_op_log` / `kx_op_detail` / `kx_form_data_change`）                                                                                        | 2           |
| V6   | 接入凭证                                                                                                                                                                                 | 1           |
| V7   | 人员组织九表（组织 / 班组 / 人员 / 角色 / 代理 / 负载）+ `btree_gist` 扩展与 `ex_proxy_config_person_period` 排他约束                                                                    | 9           |
| V8   | SLA 策略 / 升级链 / 工单双时钟（含首响与首响越限列）/ 催办 / 升级执行 / 任务期限                                                                                                         | 6           |
| V9   | 流程域：引擎 11 表 + 行号序列 + `kx_node_binding` / `kx_flow_form_release` / `kx_flow_variable` + `kx_process_def` 草稿两列与顺序 MI 剩余名单列                                          | 14          |
| V10  | 消息渠道 / 模板 / 规则三表 + in-site 内置渠道与 17 模板 / 17 规则预置行（生产平台资产，`ON CONFLICT DO NOTHING`）+ 待发消息五表                                                          | 8           |
| V200 | UWOC 段首表 `uwoc_workforce_proxy_config` + 三索引 + `btree_gist` 排他约束                                                                                                               | 1           |
| V201 | UWOC 网格版本 + 版本内网格（几何 jsonb / 无 PostGIS、partial unique 生效版本键、四张名单列与数组形态 CHECK）                                                                             | 2           |
| V202 | UWOC 抢修站点 `uwoc_repair_site`（`ck_uwoc_repair_site_lonlat` 取 NULL-safe 终态：成对臂带显式 `IS NOT NULL`）+ `uwoc_wo_dispatch_config`（轴唯一键 + 档位与范围键两条 CHECK）           | 2           |
| V900 | dev seed：人员组织演示数据（demo-alice 等）                                                                                                                                              | 0           |
| V901 | dev seed：远传表报警、异常上报（动态表示例 + 表单 + 类型）+ 表单发布配置固化 UPDATE                                                                                                      | 2（业务表） |

> V200+ = UWOC 业务层保留段（表名不带 `kx_` 前缀，见 §6.7「UWOC 自有表」，本检出未引入）；V900+ = dev 种子保留段
> （Liquibase `context: dev-seed`，旧 `kortex.migration.dev-seed` 键已退役）。changelog 按登记序应用，种子段恒在所有
> 平台 DDL 之后；contexts 不含 `dev-seed` 时 V900 / V901 不应用也不记史（本检出历史表 10 行）。

### 7.2 结构治理规则

| 规则         | 内容                                                                                                                                                          |
| ------------ | ------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| 唯一权威     | Kotlin Exposed `Table` 对象是 schema 唯一权威源；迁移 SQL 是人工审核后的执行产物，由 Liquibase 逐条登记执行（`db.changelog-master.yaml`，changelog 内零 DDL） |
| 双源校验     | IT 用 `SchemaUtils.validateTableScheme` 校验迁移 SQL 与 Table 对象逐列一致                                                                                    |
| 只增不删     | 平台自有表演进只允许新增表 / 加列 / 加索引 / 无损放大列类型；不删列、不改名、不收窄类型                                                                       |
| 动态表白名单 | `CREATE_TABLE` / `ADD_COLUMN` / `CREATE_INDEX` / `ALTER_COL_TYPE` 四类；回滚 SQL 归档                                                                         |
| 登记顺序     | `db.changelog-master.yaml` 逐条显式登记（**不用 `includeAll`**——字典序 `V10 < V2` 是实证坑）；已应用脚本被改即校验和不匹配、启动失败                          |
| 时间列       | 一律 `timestamptz`（D42）；新表不得出现 naive `timestamp`                                                                                                     |
| 索引命名     | `uk_`（唯一）/ `idx_`（普通）/ `uq_`（历史遗留唯一）；部分唯一索引显式命名并注明不变式                                                                        |
| 枚举         | `varchar` 无 `CHECK`；值域登记在就近 Kotlin enum 与 OpenAPI 契约                                                                                              |

### 7.3 新增表检查清单

- [ ] 表名 `kx_` 前缀（动态业务表为 `wo_` 前缀），复数/下划线风格与既有表一致。
- [ ] 主键、`tenant_id`、审计四件套、`version_no`（可变表）按 §1.4 定式取舍，并在表注释写明理由。
- [ ] 每列有中文注释或表注释覆盖用途；状态列注明值域 enum 出处。
- [ ] 索引显式命名；业务不变式优先用部分唯一索引兜底。
- [ ] 新增迁移脚本 `V11__...sql`（只增），同步 Exposed `Table` 对象与行 POJO。
- [ ] 更新本文档 §1.2 表量、§3 分域图、§4 关系字典与 §6 数据字典。
- [ ] 若引入跨域引用，登记逻辑外键与约束归属（应用层 / 部分唯一索引 / 软关联）。

## 8. 未落表与模型缺口

当前设计文档已覆盖、但迁移链中尚无对应表的域与对象（据实登记，避免把设计当现状）：

| 域 / 设计  | 未落表对象                                                             | 状态            | 影响                                                        |
| ---------- | ---------------------------------------------------------------------- | --------------- | ----------------------------------------------------------- |
| 统计报表域 | 实时聚合表、月度离线结果表、看板快照                                   | 二期            | 看板读面暂无持久化聚合，实时统计走在线查询                  |
| 排班值班域 | 班次定义、排班表、值班表、调班记录                                     | 二期            | 排班/值班能力未落数据面                                     |
| 审计域     | `kx_audit_export_task`、`kx_archive_batch`                             | A6/A7+ 批       | 审计导出与归档任务无台账表                                  |
| SLA 域     | `kx_sla_node_binding`（节点停留段绑定）                                | 挂账            | 节点级 SLA 绑定暂由发布快照承载                             |
| 分派域     | 无流程表单的工单分派配置                                               | 另批            | 无 BPMN 的表单维持原派单行为                                |
| 流程域     | `kx_flow_approval` / `kx_flow_approval_item`、`kx_process_migration_*` | 延期（R4） / F7 | 审批复用表单域表单；流程迁移工具未立项                      |
| 流程域     | `kx_flow_outbox`                                                       | 裁定不建        | 统一走 `kx_outbox_event`                                    |
| 表单域     | 组件插件元数据表                                                       | 无独立表        | 插件组件登记在 `kx_form_widget.source=PLUGIN` + `plugin_id` |

## 9. 维护与复现

- **事实源**：`kortex-app/src/main/resources/migrations/` 合并链（本检出 V1–V10 平台表 + dev 种子段 V900/V901；UWOC 表见上游同步包）+ `modules/**/domain/table/*Tables.kt`（映射）；执行器 = Liquibase（`db.changelog-master.yaml` 登记）；动态表以 `kx_table_registry.structure_def` 与 `kx_schema_version.structure_snapshot` 为准。
- **复现**：本文 §6 的列/类型/默认值/索引由迁移 DDL 机械解析生成；表注释取自迁移脚本注释，人工校订。
- **校验**：`node website/scripts/check-mermaid.mjs` 解析全部 Mermaid 块；`node website/scripts/check-sidebar.mjs` 校验文档已在 `website/sidebars.js` 登记；`pnpm docs:build` 为文档站门禁。
- **更新时机**：新增迁移、新增/删除表、列语义变更、跨域引用变更时同步更新本文，并在 §7.1 迁移清单追加版本行。
- **与域文档的关系**：表级设计理由见各域《核心设计》对应章节；本文只保证「数据面事实」与 DDL 同步。发现 DDL 与 Table 对象不一致时，以 `./gradlew build` 的双源校验 IT 为准。
