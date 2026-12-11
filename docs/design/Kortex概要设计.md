# Kortex 概要设计

- 状态：**汇编（读序入口）**（2026-11-08）。本文是既有权威文档与裁定的系统级汇编，不引入新裁定、不承载待裁定条目；一切细节以指针指向的权威文档为准，冲突时以 AGENTS.md 与各域核心设计文档为准。
- 范围：Kortex 全系统概貌——系统定位 / 总体架构 / 域职责地图 / 技术栈基线 / 平台横切内核 / 关键机制横览 / 数据架构 / 运行形态 / 工程门禁 / 里程碑排期 / 文档地图。
- 口径：取材 = AGENTS.md（项目级权威）+ `docs/design/` 13 篇域文档（各自头部状态行为准）+ `docs/rewrite-plan.md`；本文只做汇编与读序导航，不复制域内细节，数字为提案/切片期口径，随落码以域文档为准。
- 与他文关系：上位读序入口。细化下沉路径——域细节 → 各域核心设计；结构 → 包结构规范；横切定式 → 设计模式与架构模式应用；排期 → rewrite-plan §4；裁定全文 → 各篇 archive/ 归档。

## 0 本文读法

首次接触本仓按此序建立全貌，约一小时：

1. §1–§3 建立系统定位、总体架构与域地图（本文主体）；
2. 按 §11 文档地图进入主链域文档：表单域核心设计 → 流程域核心设计 → 流程引擎核心设计（2026-11-10 自流程域拆出，引擎本体） → 工单工作台读面核心设计；
3. 落码前补：包结构规范（结构面硬约束）+ 前端另补 UI风格与布局规范（视觉与布局硬约束）+ rewrite-plan §2 步进纪律 + AGENTS.md 门禁节；
4. 改敏感区前按 AGENTS.md「权威文档」节回读对应权威源。

老读者可直接用 §3.1 域一览表与 §11 文档地图当索引入口。

## 1 系统定位与范围

### 1.1 定位

Kortex 是集团内部的工单业务平台：以**动态表单为数据轴心**，覆盖工单从多源接入、（可选）审批、分派、接单处理、SLA 时限到回复关闭的全生命周期，并向管理者提供时效与绩效统计。业务背景与工单类型谱（巡检 / 告警 / 热线 / 现场处置等 30+ 种）见 `docs/工单业务流程/`（业务流程文档，按业务族 13 个子目录分组——23 族档 + 35 类型配置卡覆盖 58 类型码，入口 INDEX.md；原证据档已归档至 `docs/工单业务流程/_archive/工单业务流程梳理/`，不再阅读）。

本仓（Kortex2）是对原 Kortex（`/Users/yidafu/github/Kortex`，**只读参考仓**）中表单系统的全栈重新实现：技术栈沿用原 Kortex 选型（Kotlin / Spring Boot / Exposed / PostgreSQL + React / Vite / StyleX），行为对齐原仓冻结基线，结构按设计模式系统性重组。2026-11-05 用户裁定：原仓已废弃，角色从活的参照转为**冻结行为基线 + 文档存档**；Kortex2 为表单域唯一存续实现，无回退目标。

起点范围 = 表单子系统及其直接依赖面；随域设计展开（2026-11-06 至 11-08 十余篇域文档）演进为**以表单为轴心的工单业务主链全域**——表单 / 流程 / 工单工作台 / 分派 / SLA / 人员组织 / 排班值班 / 消息通知 / 统计报表 / 审计 / 接入集成共 12 个域，**不是原仓整平台复制**。

### 1.2 范围边界

在范围内的面（各域文档「范围」行为准）：

- 表单设计态全生命周期（定义 / 字段 / 布局 / 发布 / 版本 / 组件注册表 / 字典 / 工单类型）；
- 表单运行态读写面与工单状态机（R11 六态）；
- 审批流程（自研 BPMN 2.0 子集引擎，工单可选前置段）；
- 工单分派（指派 / 认领双模型 + 12 类分派器含 GRID）、SLA 时效、消息通知、统计报表、审计、多源机器接入。

明确不在范围内的面（代表性裁剪，全集见各域文档「不含」段）：

- 原仓治理大盘本体、BI、h5 面、插件机制、MCP、出站 Webhook、外部 MQ 桥；
- 多租户展开（tenant_id 仅预留列位）、分库分表；
- 通用流程引擎野心（自研对象封闭于 BPMN 子集 + 工单状态机四项职责，见 §6.5/§6.6）。

### 1.3 运行规模假设与容量结论

统一设计输入（2026-11-06 用户提供，全仓单一出处 = AGENTS.md 运行规模假设节）：

| 维度     | 假设                                                                                       |
| -------- | ------------------------------------------------------------------------------------------ |
| 组织规模 | 集团 1 万人；活跃工单用户约 1,000                                                          |
| 业务种类 | 工单类型 30+（巡检 / 告警 / 热线 / 现场处置四类为代表）                                    |
| 写入包络 | 人均日经手 10–20 单 → 全网日增 1–2 万单；告警类风暴为峰值主源                              |
| 接入渠道 | 多源六类：电话录入 / APP 自助 / 系统 API / IoT 告警 / 热线推送 / 轮询拉取                  |
| 统计口径 | 部门（人员）× 日 × 工单类型三轴聚合；指标族 = 受理量 / 按时率 / 超时率 / 满意度 / 人员绩效 |

结构性结论：**单 PostgreSQL 单库 + kortex-app 模块化单体装配充裕**；机器通道重试与风暴重复 → 创建面幂等必选（接入集成域收口）；统计走双层形态（实时看板聚合表 / 离线批处理）不占在线容量；压测定参归 M8。

## 2 总体架构

### 2.1 架构形态

三条切面决定整体形态：

1. **前后端之间以 openapi 契约切面**——`openapi/` 是接口唯一来源，后端不渲染页面，前后端实现整体可替换；
2. **域以 Gradle 模块为切面**——模块化单体：`kortex-app` 为唯一装配根与部署单元，域模块编译期零相互依赖，跨域协作走 kortex-api 契约接口、平台件（outbox / 幂等 / SPI）或 app 组装层编排；
3. **持久化以 common.db + 域 domain 层 + 迁移链路为切面**——Kotlin `Table` 对象为 schema 唯一权威源，替换持久化栈时 core / web 契约面不动。

前端为 pnpm workspace 双链（与后端 Gradle 链互不感知）：`apps/web` 应用入口 + `packages/*` 库包，form-designer 与 form-runtime 互不依赖，共享面收敛在 api-client / ui / i18n。

### 2.2 后端模块图

```mermaid
graph TB
  APP["kortex-app<br/>组装根：Boot 装配 + migrations 唯一 SQL 落点"]

  subgraph chain["主链域"]
    DESIGN["kortex-design<br/>表单设计态 + dict / wotype 元数据"]
    RUNTIME["kortex-runtime<br/>运行态数据面 + 工单状态机"]
    FLOW["kortex-flow + kortex-flow-compiler（提案）<br/>BPMN 子集引擎"]
  end

  subgraph support["支撑域"]
    DISPATCH["kortex-dispatch<br/>分派"]
    SLA["kortex-sla（提案）<br/>SLA 时钟"]
  end

  subgraph master["主数据域"]
    WORKFORCE["kortex-workforce（提案）<br/>人员组织"]
    ROSTER["kortex-roster（提案）<br/>排班值班"]
  end

  subgraph cross["横切域"]
    MESSAGE["kortex-message（提案）<br/>事件 + 通知"]
    REPORT["kortex-report（提案）<br/>统计报表"]
    AUDIT["kortex-audit（提案）<br/>审计"]
    INTAKE["kortex-intake（提案）<br/>接入集成"]
  end

  subgraph platform["平台（无业务）"]
    API["kortex-api<br/>契约生成收口 + 手写跨域契约包"]
    COMMON["kortex-common<br/>平台横切内核（§5）"]
    BOM["kortex-bom<br/>版本约束（java-platform）"]
  end

  subgraph uwoc["UWOC 业务层（包根 com.hzwaterit.uwoc）"]
    INTRANET["uwoc-intranet<br/>公司内网接入面：base-service Feign 通道 + 公司登录态"]
  end

  APP --> chain
  APP --> support
  APP --> master
  APP --> cross
  APP -. "仅 scanBasePackages 字符串装配，零 UWOC import" .-> INTRANET
  chain --> API
  chain --> COMMON
  support --> API
  support --> COMMON
  master --> API
  master --> COMMON
  cross --> API
  cross --> COMMON
  INTRANET --> API
  INTRANET --> COMMON
```

依赖方向单向无环：`kortex-app → 域模块 → {kortex-api, kortex-common}`；域间零编译期依赖；common / api 不反向依赖域模块。UWOC 业务层在同一装配根下装配（装配根对 UWOC 只登记 Gradle 依赖 + `scanBasePackages` 字符串，不 import UWOC 类型——由 ArchUnit 双向守卫钉住）：模块登记状态（包结构规范 §2.1 为登记权威）：

| 模块                                                                                   | 状态                                                                        |
| -------------------------------------------------------------------------------------- | --------------------------------------------------------------------------- |
| kortex-app / bom / common / api                                                        | 已落地（脚手架，双链门禁绿）                                                |
| kortex-design                                                                          | 已注册空壳，依赖面备齐；落码随切片 A2                                       |
| kortex-runtime                                                                         | 已注册壳（2026-11-07 切片）；落码随切片 A4                                  |
| kortex-dispatch                                                                        | 已注册壳（2026-11-07 切片）；落码随切片 B                                   |
| kortex-flow（+compiler）/ sla / workforce / roster / message / report / audit / intake | 提案登记态，随各域评审通过与里程碑排期注册落码                              |
| uwoc-intranet                                                                          | 已落地（2026-12-08）：UWOC 首模块 = 公司内网接入面，全工程唯一公司 SDK 落点 |
| uwoc-\<域\>                                                                            | 待落：大工单中心业务域模块，随首个业务域批次登记号段与契约                  |

### 2.3 前端结构

| 单元                       | 职责                                                                     | 状态          |
| -------------------------- | ------------------------------------------------------------------------ | ------------- |
| apps/web                   | 应用入口（路由表 / 页面组合壳 / AppShell）；React Compiler 已启用        | 占位已落地    |
| packages/api-client        | 契约客户端（openapi-fetch + 信封解包 + ApiError）；gen/ 入库走 diff 门禁 | 已落地        |
| packages/form-runtime      | 动态表单渲染器（registry / condition / pipeline / validate 等）          | 空壳，P4      |
| packages/form-designer     | 表单设计器工作台（画布 / 属性卡 / 绑定编辑器）                           | 空壳，P5      |
| packages/ui                | StyleX 组件层 + tokens.css token 基线                                    | 已落地        |
| packages/i18n / test-utils | zh-CN 文案基线 / dev-only 测试装配（stubFetch，不引 MSW）                | 已落地        |
| packages/bpmn              | 流程设计器画布（bpmn-js + moddle kortex 扩展）                           | 登记态，随 F8 |

前端纪律：表单状态机 = TanStack Form（不引 Redux/Zustand）；样式只用 StyleX 原子样式；路由代码式集中；服务端状态走 TanStack Query；禁手写 rolldown 分组（原仓白屏事故），产物级冒烟为唯一可信产物门禁。

### 2.4 契约层

spec-first：`openapi/` 为接口唯一来源，改接口先改 spec 再生成，破坏性变更走 oasdiff 门禁（tag `contract-baseline`，ERR 拦 / WARN 放行）。

| 契约文件                                                          | 状态                           | 面                                                                        |
| ----------------------------------------------------------------- | ------------------------------ | ------------------------------------------------------------------------- |
| common.yaml                                                       | 已切片                         | 平台共享组件：分页 / 幂等参数 + ErrorEnvelope / FieldIssue + 标准错误响应 |
| design.yaml                                                       | 已切片（37 path）              | 表单 / 组件 / 字典 / 工单类型 + 聚合面；流程域 /flow\* 族分批进           |
| dispatch.yaml                                                     | 已切片（22 path）              | 分派 D1 + geo 族 + resolve                                                |
| runtime.yaml                                                      | 已手铸（10 path）              | K2 原生 R11 运行态面（/form-data 族）；工作台读面 WB 批扩展               |
| sla / workforce / roster / message / report / audit / intake.yaml | 提案态（各域文档 §2.6 契约面） | 随域落码起草                                                              |

双侧生成链：后端 openapi-generator（kotlin-spring，kotlinx.serialization 注解口径，生成物不入库每构建再生成）；前端 openapi-typescript（gen/ 入库走 diff 门禁）。oneOf 判别族（ConditionNode）等复杂建模经 schemaMappings 跳过生成器 + kortex-api 手写密封族贯穿。

## 3 域职责地图

### 3.1 域一览

按架构读序排列（主链 → 主链支撑 → 主数据 → 横切，2026-11-07 用户裁定；与侧边栏、`docs/design/README.md` 同序）。文档状态以各篇头部为准；「提案（评审稿）」经评审后升权威并回填 AGENTS.md。

| 域                 | 模块（状态）                         | 职责一句话                                                                  | 核心裁定锚点                       | 契约面（提案数字约计）      | 落码批次       |
| ------------------ | ------------------------------------ | --------------------------------------------------------------------------- | ---------------------------------- | --------------------------- | -------------- |
| 表单域             | kortex-design + kortex-runtime（壳） | 表单设计态全生命周期 + 运行态单据读写接管 + 工单元数据（dict / wotype）     | R1–R12（已裁定）                   | design 37 + runtime 10 path | P2–P6 · 切片 A |
| 表单设计器（前端） | packages/form-designer               | 分节表画布 + 11 属性卡 + storage 绑定编辑器 + 保存 / 发布流                 | FD1–FD7（提案）                    | 消费 design.yaml            | P5.0–P5.5      |
| 流程域             | kortex-flow + compiler（提案）       | 自研 BPMN 2.0 子集引擎：XML 作者层 → 发布期编译 IR → 运行时只执行 IR        | FL0–FL9（已批准生效）              | design.yaml /flow\* 分批    | F0–F8          |
| 工单工作台读面     | 无新模块（kortex-runtime 扩展）      | 个人工作台纯读面：列表 / 详情 / 创建向导 / 数据查询 / 负载摘要              | 承接 R10 / R11                     | runtime.yaml 扩展           | WB1–WB6        |
| 分派域             | kortex-dispatch（壳）                | 办理人解析六阶段管道 + 12 类原子分派器（含 GRID）+ 决策留痕                 | 指派 / 认领双模型一等支持          | dispatch 22 path            | D0–D6 · 切片 B |
| SLA 域             | kortex-sla（提案）                   | TTR / TTO 双时钟 arm/disarm + 催办 + 延期 + 逐级升级链；按时 / 超时判定权威 | conclusion 词表 ON_TIME / OVERDUE  | sla.yaml 约 15 path         | S0–S7          |
| 人员组织域         | kortex-workforce（提案）             | 组织树 / 班组树 / 人员 / 角色 / 代理 / 负载主数据，分派五端口真实供给方     | 最小供给起步，缺位恒 null          | workforce.yaml 36 path      | W0–W5          |
| 排班值班域         | kortex-roster（提案）                | 班表定义-计划-发布-变更-运行五段流水线 + 值班视图供给                       | D34 调班族先删（管理员手动调整）   | roster.yaml 55 path         | RS0–RS8        |
| 消息通知域         | kortex-message（提案）               | 事务发件箱事件底座 + 规则 / 模板 / 渠道管理 + 站内信消费面                  | 锚点 = 事件 × 工单类型，非节点     | message.yaml 29 path        | N0–N5          |
| 统计报表域         | kortex-report（提案）                | 双层统计（实时看板 + 离线批处理）；受理量 / 按时率 / 满意度 / 绩效          | 三轴聚合，PROCESS 维随去流程化消失 | report.yaml 约 8 path       | R0–R6          |
| 审计域             | kortex-audit（提案）                 | 操作审计 + 表单数据变更留痕（同事务 / 只追加 / 最小脱敏）+ 统一导出底座     | log_type 收敛四值                  | audit.yaml 8 path           | A1–A6          |
| 接入集成域         | kortex-intake（提案）                | 六通道统一接入（AK 验签 / 去重 / 幂等 / 盖戳 / 建单）+ 全平台幂等底座       | R5 机器主体 sys:\* 执行方          | intake.yaml                 | I1–I6          |

全仓级规范（非域）：包结构规范（结构面权威）、UI风格与布局规范（前端视觉与布局权威，2026-11-09）、设计模式与架构模式应用（C1–C12 横切上收 + D1–D15 域内补强，提案态 PA 系列待裁定）、错误码占用表（新码必查必登记）。

### 3.2 主链与工单生命周期

系统的价值主链 = **建单 →（可选）审批 → 派单 → 接单 → 处理 → 关闭**，工单状态机六态封闭集承载（R11，权威 = 表单域核心设计 §4.11）：

```mermaid
graph LR
  SRC["多源建单<br/>六渠道（intake 盖戳 sys:* / 渠道溯源）"] --> PA["PENDING_APPROVAL<br/>待审批（可选前置段）"]
  SRC --> PD["PENDING_DISPATCH<br/>待分派"]
  PA -- "审批通过（流程域 BPMN）" --> PD
  PA -.-> CANCELLED["CANCELLED<br/>已取消"]
  PD -- "派单（分派域指派 / 认领）" --> PACC["PENDING_ACCEPT<br/>待接单"]
  PACC -- "接单" --> PROC["PROCESSING<br/>处理中"]
  PROC -- "完成回复" --> CLOSED["CLOSED<br/>已关闭"]
  PROC -.-> CANCELLED
  PACC -.-> CANCELLED
```

实线 = 主迁移，虚线 = 终止迁移；完整 11 条迁移表与基础字段（handler / pool / priority / deadline_at 等 R4 主表权威列集）见 表单域核心设计 §4.9 / §4.11。审批与工单分流：审批前置段归流程域，工单不建流程实例、不进引擎变量面；出现并行 / 会签 / 定时改道需求时建模为审批流程，不扩状态机。

各域在主链上的挂载：建单面 = 接入集成域（机器通道）+ 表单运行态（写接管）；审批段 = 流程域；派单 = 分派域（WorkOrderDispatchPort）；时效 = SLA 域（双时钟随状态 arm/disarm）；读写工作台 = 工单工作台读面；留痕 = 审计域；告知 = 消息通知域；复盘 = 统计报表域。

### 3.3 域协作机制

域间零编译期依赖，协作收敛在四个通道：

1. **kortex-api 契约接口**——跨域进程内调用唯一形态（如 SlaDocumentClockPort、WorkOrderDispatchPort、RosterViewApi、FlowTaskQueryApi），接口落 kortex-api 手写契约包，实现经 app 组装层注入；
2. **app 组装层编排**——装配根按里程碑接线真实实现 / stub（如切片 A4 的 WorkOrderDispatchPort = stub 落池，M7 换真）；
3. **事务发件箱事件**——业务事务内只写 kx_outbox_event（OutboxPublisher），消息域投递，事件词表各域声明、MessageEvents 统一登记（消息域核心设计 §2.4.1）；
4. **平台件承载**——SpiRegistry（E 系列扩展点注册）、IdempotencyPort（幂等单域收口）、AuditRecorder（留痕）。

关键供给端口矩阵（消费方 → 供给端口，全集见各域 §2 / §3 供给衔接章）：

| 消费方          | 主要供给方与端口                                                                                                      |
| --------------- | --------------------------------------------------------------------------------------------------------------------- |
| 表单域 / 运行态 | 分派域 WorkOrderDispatchPort；SLA 域 SlaDocumentClockPort；流程域 WorkOrderApprovalPort；人员组织域 OrgMembershipPort |
| 工单工作台读面  | 表单域快照与 E8 权限；SLA 域 SlaProjectionPort；流程域 FlowExecutionApi / FlowTaskQueryApi；审计域时间线              |
| 分派域          | 人员组织域五端口（OrgQuery / PersonProfile / Proxy / Workload / RosterView）；流程域 TaskAssignmentPort 写回          |
| SLA 域          | 排班域 RosterViewApi.dateType（业务日历）；人员组织域升级目标；流程域 outbox TTO 事件                                 |
| 统计报表域      | 四族事实端口：表单运行态 DocumentFacts / SLA 域 SlaConclusion / 分派域 HandlerFacts / 满意度面                        |
| 全域            | 消息域 OutboxPublisher 底座；接入集成域 IdempotencyPort；审计域 AuditRecorder                                         |

### 3.4 扩展点体系

表单域核心设计 §4.7 登记 E1–E18 全量扩展点目录（写接管 SPI/脚本、读接管、脚本三键、提交校验、权限视图 E8、PLUGIN 组件注册、域事件订阅、前端叠加注册表、配置卡、宿主钩子、headless 内核、QuickJS 函数库 E17、任务同步钩子 E18 等），统一经 kortex-common SpiRegistry 注册（typeKey 声明）；新扩展点须过包结构规范 §4.3 四字段准入（声明面 / 作用域 / 落点 / 出处）。二开预留（R12 激进档）：E8 节点视图解析 SpiRegistry 化、E17 QuickJS 宿主函数库（表单三键与流程网关共用）、E18 任务生命周期同步钩子。

## 4 技术栈基线

偏离原仓处以裁定注明，重验义务与技术细节见 AGENTS.md 技术栈节（唯一权威，此处仅索引级汇总）。

| 面     | 选型                                                                                                                                                                                         |
| ------ | -------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| 后端   | Kotlin 2.4.10 + JDK 25（jvmToolchain 钉版）+ Spring Boot 4.1 WebMVC + Exposed 1.6.1 + Liquibase 作 DDL 执行器（人工审核的 `V*.sql` 原文逐条登记执行，2026-12-11 裁定）+ 虚拟线程最大限度启用 |
| 存储   | PostgreSQL 19（落地期镜像 18-alpine 占位）；JSONB 快照 / JSON 列；kotlinx.serialization 1.12.0 全仓统一（Jackson 全家移除，KJson 单例三开关）                                                |
| 构建   | Gradle 9.8.2 + kortex-bom（java-platform）+ libs.versions.toml；ktlint + detekt 2.0.0-alpha.6 双硬门禁                                                                                       |
| 前端   | React 19 + TypeScript 7 + Vite 8（rolldown/oxc）+ StyleX + Radix Primitives + TanStack Query/Router/Form/Table；React Compiler 启用（oxc-transform-react）                                   |
| 契约   | spec-first OpenAPI → openapi-generator（kotlin-spring，kotlinx 口径）+ openapi-typescript；oasdiff breaking 门禁                                                                             |
| 测试   | JUnit 5 + Testcontainers（podman / PostgreSQL）；Vitest + Testing Library + stubFetch（不引 MSW）；Playwright 主链路 E2E 1 条                                                                |
| 表达式 | 单栈 QuickJS（D2，FL2 修订）：表单校验 / 计算 / 默认值 + 写接管变更集 + 流程网关条件同栈，服务端沙箱求值，一套超时 / 配额 / 异常隔离                                                         |
| 文档站 | Docusaurus 3.10.2（website/ npm 独立链，内容直连 docs/ 不搬移）                                                                                                                              |

## 5 平台横切内核（kortex-common）

平台横切面唯一落点，域业务类型禁入（膨胀时按面拆分仍守依赖方向）。现有与已定件：

| 件                                                                | 职责                                                                                                                                                |
| ----------------------------------------------------------------- | --------------------------------------------------------------------------------------------------------------------------------------------------- |
| api/ApiEnvelope + web converter                                   | 统一响应信封 `{code, message, data, traceId, messageKey}`；自研 kotlinx converter（运行时类型自构 serializer）                                      |
| web/GlobalExceptionHandler                                        | 全部错误同构信封 + messageKey（FE i18n 稳定检索键）                                                                                                 |
| api/ErrorCodes + KortexException                                  | 五位错误码 = 三位 HTTP 状态 + 段内序号；新码随域落码登记错误码占用表                                                                                |
| json/KJson + web/KortexWebConfiguration                           | 全仓唯一 Json 单例（ignoreUnknownKeys 等三开关）+ /api 前缀 + converter 装配                                                                        |
| db/AuditColumns                                                   | 审计四件套（create_by / create_time / update_by / update_time），时间列恒 timestamptz（D42）                                                        |
| assembly/migration/LiquibaseLegacyHistoryConfiguration            | 切换期一次性归一：旧 runner 历史表 → Liquibase 历史表（趟外独立连接跑基线 changelog）                                                               |
| spi/SpiRegistry                                                   | 扩展点注册（SpiTypeKeys 续编）                                                                                                                      |
| api/audit + IdempotencyPort + OutboxPublisher + KEvent + 平台三表 | 域收编前暂承载（消息域 N1 / 接入域 I2 收编，切片 A 偏离注记）                                                                                       |
| ActorContext / ActorContextFilter                                 | X-Actor-Id 头最小身份载体（登录态闸关时的缺省态）；开启 `kortex.auth.enabled` 后由公司登录态回填同一快照（AGENTS.md 内网接入面裁定）                |
| actor/CurrentUserPort + LoginUser                                 | 公司登录用户中立投影（2026-12-08）：`require()` 直接拿人，缺登录态 40101；身份提供方类型止步 `uwoc-intranet` 的 `intranet.auth`（接入集成域 §2-16） |

## 6 关键机制横览

每条一句话 + 权威指针；裁定全文见各篇 archive/ 归档。

1. **契约优先**（规则 1）：openapi 唯一接口来源，双侧生成物走各自门禁，破坏性变更 oasdiff 拦截。
2. **版本快照与三元锁定**（规则 3 / 表单域 §4.7）：发布快照锁定「表单版本 + 引用表结构版本集」；审批绑定表单再锁流程版本（三元）；运行中实例固定使用发起时快照，运行时数据不进快照。
3. **表结构先行**（R6 / 表单域 §4.10）：DDL 动态建表独立成步（内置表建模器 + 人工审核通道，白名单只增不删、类型只可无损放大）；表单配置强制全绑定字段↔列、一表单族一表组。
4. **组件类型注册表**（D20 / 规则 2）：widget 权威源 kx_form_widget 表，三来源 BUILTIN / CUSTOM / PLUGIN，dataType 封闭集不开放注册。
5. **工单状态机执行器**（R11 / 表单域 §4.11）：自研对象 = 状态机执行器非通用流程引擎，职责封闭四项（状态跃迁 / SLA 触发 / 派单规则执行 / 审计幂等记录）；扁平六态，基础字段主表权威。
6. **BPMN 子集 + IR**（FL0–FL9 / 流程引擎核心设计）：BPMN XML 作者/交换层（bpmn-js）→ 发布期编译紧凑 IR → 运行时零 XML 解析；内核 = 执行树 + 命令执行器 + 乐观锁单写者；Flowable 仅 test-scope 差分 oracle，等价性 = 差分 CI 门禁非声明。
7. **QuickJS 表达式单栈**（D2 / FL2）：表单三键（validateScript / computeScript / defaultValueScript）+ 写接管变更集 + 流程网关条件同栈，发布期 compile + 零值试算，E17 宿主函数库缝已随切片 A3 落。
8. **SLA 双时钟**（SLA域 §2）：TTR 工单级 / TTO 任务级口径快照锁定，arm/disarm + 扫描两口；conclusion 词表 NONE / ON_TIME / OVERDUE 为统计按时率权威。
9. **双层统计**（统计域 §2.5）：实时看板端口查询 + 缓存，月度报表离线日聚合批处理（幂等整窗重写）；四族事实端口零跨域表直读。
10. **事务发件箱事件驱动**（消息域 §2）：业务事务内只写事件记录，消息永不阻塞流程；规则独立资产（锚点 = 事件 × 工单类型），三层幂等 + 风暴抑制。
11. **幂等单域收口**（接入域 §2.4）：IdempotencyPort + 平台幂等表各域禁自建；(idem_key, actor_id) 复合唯一，命中重放不重复建单。
12. **机器主体与渠道溯源**（R5）：sys:\* 合成主体（审计 SYSTEM 档、人员聚合天然排除）+ source_channel / source_system 双列；六渠道一等枚举。

## 7 数据架构

- **单 PostgreSQL 单库**，无分库分表，tenant_id 仅预留；容量核对与压测定参归 M8。
- **schema 唯一权威源 = Kotlin Table 对象**（规则 7）：人工审核入库的 SQL 原文由 Liquibase 逐条登记执行（历史表 `kx_database_changelog` + 校验和，已应用脚本被改即 fail-fast）；迁移 SQL 全平台唯一落点 `kortex-app/src/main/resources/migrations/`，回滚 SQL 随迁移人工归档。
- **表设计纪律**：审计四件套混入平台自有表；时间列恒 timestamptz；乐观锁 CAS（version_no）；逻辑删除位读过滤；发布快照 / IR / seed_json 等 JSONB 载体收编各域 CarrierTypes；索引 init 显式命名。
- **动态业务表**（R6）：表单族经表建模器 DDL 白名单建表，kx_table_registry 登记，跨 form_key 禁共表；运行态按快照绑定投影读写（BusinessDataWritePort 六原语唯一落库通道）。
- **域表规模感**（提案口径）：平台三表（幂等 / 发件箱 / 数据变更）+ 表单域设计态表族 + 分派 9 表 + SLA 七表族 + 人员组织 9 表 + 排班 17 表 + 消息 9 表 + 统计 3 表 + 审计 4 表 + 流程域自有表全集（流程引擎核心设计 §2.6）。

## 8 运行与部署形态

- **部署单元 = kortex-app 单体**（Boot 4.1，虚拟线程启用；Hikari 池按 PG 会话预算独立设定）；多实例 / 水平扩展随 M8 压测族裁定。
- **本地 / CI**：后端 `./gradlew build`（podman + Testcontainers 真 PG IT）；前端 `pnpm gate`；文档站 `pnpm docs:build`（0 错 0 警）。
- **观测面**：actuator 暂缓（Jackson 全移除后不可用，落地实证），自研 /api/health 与 metrics / 日志规范随 M8 观测面落码（rewrite-plan 待裁定⑩）；JFR VirtualThreadPinned 纳入压测留证。
- **幂等与重试**：创建面幂等必选（§6.11）；机器通道去重窗口缺省 5min 随压测定参（I6）。

## 9 工程纪律与门禁

门禁 = 退出码语义，非零即红，无静默跳过；跳过门禁 = 未完成。

| 链     | 命令            | 口径                                                                                                                           |
| ------ | --------------- | ------------------------------------------------------------------------------------------------------------------------------ |
| 后端   | ./gradlew build | 编译 + ktlint + detekt（双硬门禁）+ 单测 / IT（Testcontainers 真 PG）                                                          |
| 前端   | pnpm gate       | typecheck → oxlint → oxfmt --check → vitest → contract:check（重生成 + git diff）→ contract:breaking → smoke:web（产物级冒烟） |
| 文档站 | pnpm docs:build | 前置 check-sidebar（漏登记 / 死条目拦）+ check-mermaid（语法错拦）；0 错 0 警                                                  |

横向纪律：新文档登记 sidebars.js + README 索引；新 .md 过 oxfmt；裁定 / 变更记录归档 archive/（正文只留指针）；重写既有代码须先论证很大收益（2026-11-05 裁定，默认增量）。

## 10 里程碑与排期

执行序权威 = rewrite-plan §4.7（M1–M8 依赖图重排，2026-11-07 裁定；批次 ID 不重命名锚点零破坏）。精简视图：

| 里程碑                  | 主体内容（批次）                                                                                        | 汇合判据                         |
| ----------------------- | ------------------------------------------------------------------------------------------------------- | -------------------------------- |
| M1 基线与契约切片       | P0 全部；P1 全部（契约三域切片 + 基线 tag）                                                             | 双链门禁绿                       |
| M2 后端主链+平台底座    | P2.1–P2.7；N0+N1；W0+D0；I1+I2；W1/W2                                                                   | 发件箱 / 幂等底座就绪            |
| M3 表达式栈+端口供给    | P3；W3+W4；D1；S0/S1/S3/S5；RS0+RS1；A1；N2+N3；R0+R1+R3                                                | W4 端口 IT + QuickJS 求值族绿    |
| M4 渲染器+设计器+域主体 | P4；P5.0–P5.5；D2 管道核心+D3；RS2–RS5；A2；S2 fake；R2；W5；WB3                                        | P5.5 真后端冒烟（搭→绑→存→发布） |
| M5 运行态汇合+R11+E2E   | P6.2→P6.4（全域接线汇合：S2 真实 / A2 接线 / I2·I3 开放面 / WB 读原语）；R11-a…e；P6.1 Playwright；P6.5 | E2E 主链路绿 + 全门禁绿          |
| M6 流程域全系列         | F0 spike → F1–F8（定义 / 内核 / 调度 / 任务面 / 差分 CI / 迁移 / bpmn 前端）                            | 差分 CI 门禁绿                   |
| M7 跨域汇流批           | D2 写回真实+D4+D5+D6；S4/S6–S8；RS6–RS8；R4–R6；A3/A5/A6；I4+I5；N4+N5；WB5+WB6；R11-f 审批桥真实化     | R11-f 全链 E2E 绿                |
| M8 治理深化+压测收口    | R7+；A7+；N 留存；I6 定参；多实例 / 压测族；观测面                                                      | 压测报告留证                     |

**当前实施 = 垂直切片**（2026-11-07 批准，rewrite-plan §4.7 垂直切片注记）：切片 A（写面先行，进行中）= Phase 0 工程与契约底座（已完成）→ A1 平台底座 → A2 表单设计态最小面 → A3 QuickJS 栈（含 E17 函数库缝）→ A4 运行态写面 + R11-a…c 最小 → A5 收口；切片 B = 分派域整段（D1+D2+geo/GRID）+ WorkOrderDispatchPort 真实 + 派单接线换真。对账：A ≈ M2 子集 + P3.1 + P6.4 + R11-a…c；B = D1/D2/D5 前移。

## 11 文档地图

读序 = 本文 → 平台级规范 → 主链域 → 支撑 / 主数据 / 横切域 → 测试用例 → 归档 → 计划。全部位于 `docs/design/`（测试用例与归档为子级）；引用一律写「文档名 §章节号」。

| 层         | 文档                                                                                                                                                                    |
| ---------- | ----------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| 入口       | **Kortex 概要设计（本文）**；[../rewrite-plan.md](../rewrite-plan.md) 重写计划（排期权威）                                                                              |
| 平台级规范 | 包结构规范；UI风格与布局规范（前端视觉与布局权威）；设计模式与架构模式应用（提案）；错误码占用表                                                                        |
| 主链域     | 表单域核心设计（权威）；表单设计器核心设计（提案）；流程域核心设计（权威，域装配面）；流程引擎核心设计（权威，2026-11-10 自流程域拆出）；工单工作台读面核心设计（提案） |
| 支撑域     | 分派域；SLA域（均提案）                                                                                                                                                 |
| 主数据域   | 人员组织域；排班值班域（均提案）                                                                                                                                        |
| 横切域     | 消息通知域；统计报表域；审计域；接入集成域（均提案）                                                                                                                    |
| UI 设计稿  | [ui/](ui/README.md)（HTML 单文件设计稿 × 12 · 9 域，浏览器直开，随域文档演进重出稿；接入集成域暂缓）                                                                    |
| 测试用例   | ../testcases/测试用例-〈域〉.md × 12（与核心设计同序镜像；2026-11-16 移出 docs/ 至仓库根 `testcases/`，不进文档站）                                                     |
| 裁定归档   | archive/〈篇名〉-归档.md × 13（裁定全文与变更流水，正文原位只留指针）                                                                                                   |
| 业务素材   | ../工单业务流程/（业务侧输入，非设计文档）；原证据档已归档至 ../工单业务流程/_archive/工单业务流程梳理/                                                                 |

维护约定：本文随域文档升降级（提案→权威）、模块登记、里程碑推进同步修订；不承载裁定与待裁定条目，新裁定落对应域文档并归档。
