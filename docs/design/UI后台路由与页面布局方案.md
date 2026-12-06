# 后台路由与页面布局方案（提案）

- 状态：**已裁定落地**（2026-11-23 用户裁定按本方案优化页面，§10 八项按推荐档执行：①三分区+左栏 ②分区文案改工作台/设计中心/系统管理 ③默认落页 /workbench/orders 删占位首页 ④页签一律子路由 ⑤管理页迁 /admin/messages/* ⑥表结构编辑先 L1 表单（P3 画布二期）⑦M5 第一批=流程定义/分派规则/审计/死信，接入/区域/决策随下批并在导航显式登记 ⑧E2E 数据默认隐藏 dev 开关；2026-11-24 落码批 M1–M5 全量 + M6 收口，§3–§7 要点已回填 [UI 风格与布局规范](UI风格与布局规范.md) §3）
- 范围：`apps/web` 全部路由与页面骨架（执行 / 设计 / 管理三分区）；不含 `packages/form-designer`、`packages/form-runtime`、`packages/bpmn` 包内组件实现。
- 依据：本仓 UI 规范 §3–§6（AppShell / 五原型 / L1–L4 / 状态色）、表单设计器核心设计 §2-5/§2-11、流程表单设计核心设计 §11、工单工作台读面核心设计、todo-list 任务 1「先列表后详情」。
- 诊断方式：2026-11-21 对现网 18 条路由以真实后端截图走查（1440×900，HEAD + 工作树；截图存 `docs/design/ui/_proposal/shots/`，索引见附录 B）。
- 视觉提案：`docs/design/ui/_proposal/framework/`（四份独立页面，入口 `index.html`：`orders.html` / `detail.html` / `designer.html` / `table.html` = 工单列表 / 工单详情 / 表单设计器 / 数据表详情；共享 `assets/proposal.css`；截图见附录 C）。
- 关系：本文是**改造提案**，不覆盖既有权威；冲突处以既有域设计文档为准，经裁定后回填 UI 规范与各域设计。

## 0 结论（先看）

现状不是「页面少了几个」，而是**页面关系与后台操作逻辑没有对齐**：后端按「资源集合 → 资源实例 → 子资源 / 命令」组织，前端却按「功能模块 + 页签」组织，导航只能承载少量入口，详情大量留在同屏 state 里，页头/筛选/页签/操作位各自手写。结果是：能打开页面，但找不到入口、看不出层级、无法深链、无法复用。

一句话方案：

> **顶栏三分区保留，补左侧二级导航；路由按后端资源树重排（集合页 / 实例页 / 子资源页签），筛选与页签进 URL，命令只做按钮不做路由；全站统一页头 + 筛选卡 + 表格卡 + 页签 + 右侧信息栏五段骨架；旧路由保留重定向一个版本周期。**

六类根因（截图证据见 §1）：

1. **主入口缺位**：执行区「工单列表」「待办」在导航里是禁用项，登录落页是脚手架占位文案；后端 `/form-data` 列表、详情、`/flow/tasks/todo` 已就绪。
2. **导航承载不了路由规模**：48 条路由挤在三个顶部下拉里，无二级导航；管理区 7 项混合主数据、组织、SLA、分派、消息；标签含 `WB1`、`R14 · C6`、`R6 表结构先行`、`切片 D` 等内部编号。
3. **页面骨架不统一**：有无页头随机；面包屑每页手搓；筛选/工具行/表格/分页顺序不一；SLA 用四个主按钮当子导航。
4. **详情不可深链**：组织架构详情是右栏本地选中态，URL 不变；数据表把「建模 / 方案 / 台账」做成三个平级页，缺统一详情页头与页签。
5. **设计器偏离 P3**：表单设计器实际是「字段清单 + 属性栏」两栏，左侧组件面板缺失；流程表单工作台第②步布局破损（竖排「可选表」、主区空白）。
6. **列表数据与文案失守**：E2E 数据、重复表名、原始 ISO 时间、`CONSISTENT`/`MAIN`/`PT1H`/`DURATION` 直接上屏，同站一处本地化一处不。

## 1 现状诊断（截图走查）

### 1.1 入口与后端操作面脱节

| 页面/入口                   | 现状                               | 后端已就绪的操作面                                                   | 规范缺口                                                           |
| --------------------------- | ---------------------------------- | -------------------------------------------------------------------- | ------------------------------------------------------------------ |
| `/`                         | 「域实现待落码」占位文，无任务入口 | —                                                                    | 违反 UI 规范 §3「登录默认落页 = 工单列表」；登录后第一屏无工作可做 |
| 导航「工单列表（WB1）」     | 禁用                               | `GET /form-data`、`/form-data/summaries`、`/form-data/{businessKey}` | 有集合与实例，却没有集合页                                         |
| 导航「待办（切片 D 审批）」 | 禁用                               | `GET /flow/tasks/todo`、`/done`、`claim/complete/transfer/add-sign`  | 有任务面，却没有待办页                                             |
| 导航「流程画布」            | 禁用                               | `GET /process-definitions*`                                          | 有流程定义资产，却没有入口                                         |
| 管理区                      | 只有 7 项                          | 分派规则 / 决策 / 区域、接入凭证、审计日志、死信等端点均已在契约内   | 端点有、页面无                                                     |

见 `ui/_proposal/shots/01-home.jpg`。

### 1.2 导航层级与标签

- 顶部只有「执行 / 设计 / 管理」三个下拉，当前分区虽有下划线，但**没有二级导航常驻**；同一分区的兄弟页面只能重新打开下拉。管理区 7 项平铺，无「主数据 / 组织 / SLA / 分派 / 消息 / 接入审计」分组。
- 导航标签直接暴露内部批次号与决策号：`工单列表（WB1）`、`业务建模工作台（R14 · C6）`、`表单画布（工作台深链 · C6）`、`数据表建模器（R6 表结构先行）`、`待办（切片 D 审批）`。后台交付物不应出现实现代号。
- `/messages` 同时承载个人通知中心与管理页族（`/messages/rules|templates|channels|audit|stats|outbox`），管理区高亮靠正则；个人消息与系统配置混在一个前缀下。
- 设计区四个平级入口（业务建模 / 流程表单 / 表单画布 / 数据表）关系不清：表单画布是建模会话的深链，不是一级资产；流程画布禁用，流程定义无入口。

### 1.3 页面骨架不统一

| 页面         | 观察                                                                                                  | 违反                               |
| ------------ | ----------------------------------------------------------------------------------------------------- | ---------------------------------- |
| 表单清单     | 卡头「表单清单」当页题；无筛选、无搜索、无批量；时间显示 `2026-11-21T12:33:21.821Z`；行操作仅「设计」 | 无页头 H1、无筛选栏、日期未本地化  |
| 数据表清单   | 只有面包屑，无页题；「新建表」悬浮在页面左上；18 行无筛选；表名/显示名/owner 混排                     | 无页头、主操作位置错、枚举未映射   |
| 字典管理     | 只有面包屑与左上「新建字典」；列表仅 1 行仍占整页                                                     | 无页头、空态/密度无设计            |
| SLA 策略     | 四个主按钮（新建策略 / 升级链 / 档位执行记录 / 工单时限）当子导航                                     | 用按钮伪装页签，语义与键盘行为均错 |
| 组织架构     | 13px 卡头当页题；详情在右栏本地态；操作一排按钮                                                       | 无 H1、详情不可深链、主次操作不分  |
| 消息通知规则 | 两个筛选标签纵向堆叠、控件错位；无页题                                                                | 筛选栏布局失范                     |

见 `ui/_proposal/shots/03-forms.jpg`、`ui/_proposal/shots/04-tables.jpg`、`ui/_proposal/shots/08-sla.jpg`、`ui/_proposal/shots/07-org.jpg`、`ui/_proposal/shots/09-messages-rules.jpg`。

### 1.4 详情与页签

- 组织架构：`/admin/org` 左树右详情，详情选中态在组件 state；刷新/分享回到空态。详情内容含基本信息和动作区，但无页签、无页头、无 URL。与 todo-list 任务 1「列表 → 详情独立路由」的纪律自相矛盾。
- 数据表：`/design/tables/$tableKey`（建模）、`/plans`、`/ddl-logs` 三个平级页，各自手写面包屑；从表清单进入「方案」后没有表详情页头，切回结构要重新回清单。
- 字典详情、人员详情已是独立路由，但缺统一页头与页签；人员详情五面聚合目前靠纵向堆叠。
- 表单版本、发布结果是弹框/抽屉；后台常见做法是版本页签 + 可深链的版本对比。

### 1.5 设计器与画布

- 表单设计器（`ui/_proposal/shots/05-designer.jpg`）：工具条 40 与「字段清单 + 属性面板」两栏成立，但 **P3 左栏 216 组件面板缺失**；添加组件只能通过「添加字段」弹框；画布没有块/列的视觉分栏，字段行表格化后更像配置表而非表单设计器。
- 流程表单工作台（`ui/_proposal/shots/06-flow-workbench.jpg`）：第②步左栏「可选表」三个字竖排换行并溢出卡片；主区大片空白；状态条与「保存表组」被推到右侧基线；步骤条以下没有稳定的内容区骨架。
- 业务建模（`ui/_proposal/shots/02-modeling.jpg`）：左树只有类型名与编码，无搜索、无筛选、无页头；右侧空态只有一行「左侧选择工单类型进入建模会话」，没有「从哪开始」的引导。

### 1.6 列表数据卫生

- 列表混入 E2E 产物：`e2e-nr-1795264380381`、`R15-6 节点渲染表单`、`E2E 全链审批表`、`e2e-flow-sla-*`；数据表清单中同名「E2E 全链审批表」出现 4 次，只能靠 `k2_e2e_*` 表名区分。
- 建议：列表默认隐藏 `e2e-*` / `k2_e2e_*` 命名空间（开发档提供「显示测试数据」开关）；E2E 清理脚本纳入收口门禁。这是数据治理项，不在本方案路由改动内，但影响后台可用性。

## 2 目标信息架构

### 2.1 三分区 + 二级导航

顶栏保留「工作台 / 设计中心 / 系统管理」三分区（键名仍为 `exec` / `design` / `admin`，只改用户可见文案）；左侧常驻当前分区的二级导航，分组标题 + 菜单项；画布页（P3）自动收起左栏，内容全幅。

```
┌──────────────────────────────────────────────────────────────────────────────┐
│ K2 Kortex2      工作台    设计中心    系统管理            🔍   🔔  王伟 · 调度中心 │ 48
├──────────────┬───────────────────────────────────────────────────────────────┤
│ 工单          │ 系统管理 / 组织与人员 / 人员                                   │ 32 面包屑
│  我的待办  3  │ 人员                                             [导出] [新建]  │ 页头 19
│  工单列表     │ 共 1,024 人 · 在职 986                                        │
│  发起工单     ├───────────────────────────────────────────────────────────────┤
│  草稿箱       │ ┌ 筛选 ─────────────────────────────────────────────────────┐ │
│ 数据          │ │ 组织 [全部▾]  状态 [在职▾]  关键词 [        ] [查询] [重置] │ │
│  数据查询     │ └───────────────────────────────────────────────────────────┘ │
│              │ ┌ 表格 ─────────────────────────────────────────────────────┐ │
│              │ │ [全部] [在职] [离职]         [批量] [列设置] [导出]        │ │
│              │ │ 姓名   工号   组织   角色   状态   更新时间                │ │
│              │ │ ⋯                                                         │ │
│              │ │                                          共 1024 · 1/52  │ │
│              │ └───────────────────────────────────────────────────────────┘ │
└──────────────┴───────────────────────────────────────────────────────────────┘
```

尺寸：顶栏 48；左栏 216（折叠 48）；面包屑行 32；内容左右边距 24；页面宽度按原型（P1/P2 M=1560，P4 S=720 / M=960，P3 FULL，P5 L=1720）。折叠状态进 localStorage；1024–1279 默认折叠；<1024 整页桌面端提示（UI 规范 §10）。

### 2.2 导航树

| 分区     | 分组       | 菜单项                  | 目标路由                       |
| -------- | ---------- | ----------------------- | ------------------------------ |
| 工作台   | 工单       | 我的待办（角标=待办数） | `/workbench/todos`             |
| 工作台   | 工单       | 工单列表                | `/workbench/orders`            |
| 工作台   | 工单       | 发起工单                | `/workbench/orders/new`        |
| 工作台   | 工单       | 草稿箱                  | `/workbench/drafts`            |
| 工作台   | 数据       | 数据查询                | `/workbench/data-query`        |
| 设计中心 | 业务建模   | 业务建模                | `/design/modeling`             |
| 设计中心 | 表单       | 表单设计                | `/design/forms`                |
| 设计中心 | 表单       | 流程表单                | `/design/flow-forms`           |
| 设计中心 | 数据       | 数据表                  | `/design/tables`               |
| 设计中心 | 流程       | 流程定义                | `/design/processes`            |
| 系统管理 | 主数据     | 字典                    | `/admin/dicts`                 |
| 系统管理 | 主数据     | 工单类型                | `/admin/wo-types`              |
| 系统管理 | 主数据     | 组件库                  | `/admin/widgets`               |
| 系统管理 | 组织与人员 | 组织架构                | `/admin/org/units`             |
| 系统管理 | 组织与人员 | 班组                    | `/admin/org/crews`             |
| 系统管理 | 组织与人员 | 人员                    | `/admin/org/people`            |
| 系统管理 | 组织与人员 | 角色                    | `/admin/org/roles`             |
| 系统管理 | 组织与人员 | 代理                    | `/admin/org/proxies`           |
| 系统管理 | 组织与人员 | 负载                    | `/admin/org/workload`          |
| 系统管理 | SLA        | 策略                    | `/admin/sla/policies`          |
| 系统管理 | SLA        | 升级链                  | `/admin/sla/escalations`       |
| 系统管理 | SLA        | 执行记录                | `/admin/sla/executions`        |
| 系统管理 | SLA        | 工单时限                | `/admin/sla/deadlines`         |
| 系统管理 | 分派       | 分派规则                | `/admin/dispatch/rules`        |
| 系统管理 | 分派       | 分派器                  | `/admin/dispatch/dispatchers`  |
| 系统管理 | 分派       | 决策台账                | `/admin/dispatch/decisions`    |
| 系统管理 | 分派       | 区域与网格              | `/admin/dispatch/regions`      |
| 系统管理 | 消息       | 通知规则                | `/admin/messages/rules`        |
| 系统管理 | 消息       | 模板                    | `/admin/messages/templates`    |
| 系统管理 | 消息       | 渠道                    | `/admin/messages/channels`     |
| 系统管理 | 消息       | 投递审计                | `/admin/messages/audit`        |
| 系统管理 | 消息       | 消息统计                | `/admin/messages/stats`        |
| 系统管理 | 消息       | 死信                    | `/admin/messages/dead-letters` |
| 系统管理 | 接入与审计 | 接入凭证                | `/admin/intake/credentials`    |
| 系统管理 | 接入与审计 | 操作日志                | `/admin/audit/op-logs`         |

说明：

- **通知中心不进左侧导航**：个人消息是壳级入口（顶栏铃铛 → `/messages`），与管理面 `/admin/messages/*` 分开；`/messages` 保留个人中心语义，管理页族全部迁到 `/admin/messages/*`。
- **工单类型在系统管理，业务建模在设计中心**：前者是主数据 CRUD（全量类型），后者是「以类型为锚的配置会话」（只读类型树 + 建模动作）。类型详情提供「去建模」按钮，避免两处重复编辑。
- 一级分区名改为**工作台 / 设计中心 / 系统管理**；`nav.exec` 等 i18n 键不改，避免代码涟漪。

### 2.3 后端域 → 前端模块映射

| 后端域 / 契约                          | 前端模块                               | 说明                                   |
| -------------------------------------- | -------------------------------------- | -------------------------------------- |
| runtime（`/form-data*`）               | 工作台 · 工单列表 / 详情 / 发起 / 草稿 | 集合、实例、动作、版本、闸、扩展       |
| design · form                          | 设计中心 · 表单设计                    | 表单资产、字段、布局、绑定、版本、发布 |
| design · table / schema-plan / ddl-log | 设计中心 · 数据表                      | 表清单、结构、变更方案、DDL 台账       |
| design · flow-forms                    | 设计中心 · 流程表单                    | 七步工作台与按节点预览                 |
| design · process-definitions           | 设计中心 · 流程定义                    | BPMN 画布、版本、校验、发布            |
| design · dict / wo-type / form-widget  | 系统管理 · 主数据                      | 主数据 CRUD 与引用面                   |
| workforce                              | 系统管理 · 组织与人员                  | 组织树、班组、人员、角色、代理、负载   |
| sla                                    | 系统管理 · SLA                         | 策略、升级链、执行记录、工单时限       |
| dispatch                               | 系统管理 · 分派                        | 规则、分派器、决策台账、区域与网格     |
| message                                | 系统管理 · 消息 + 个人通知             | 管理面与个人面分前缀                   |
| intake                                 | 系统管理 · 接入凭证                    | 凭证签发 / 轮换 / 启停                 |
| audit                                  | 系统管理 · 操作日志                    | 操作日志、单据轨迹                     |

## 3 路由规范

### 3.1 结构与命名

```
/{分区}/{模块}/{资源}[/{资源键}][/{子资源或页签}]
```

| 规则           | 约定                                                            | 示例                                                                                                                                 |
| -------------- | --------------------------------------------------------------- | ------------------------------------------------------------------------------------------------------------------------------------ |
| 分区           | `workbench` / `design` / `admin`                                | `/admin/org/people`                                                                                                                  |
| 资源段         | 小写 kebab-case、复数                                           | `/design/forms`、`/admin/audit/op-logs`                                                                                              |
| 资源键         | 沿用后端主键名                                                  | `$formKey` `$tableKey` `$dictKey` `$typeCode` `$slaKey` `$businessKey` `$personId` `$ruleKey` `$templateKey` `$channelKey` `$defKey` |
| 新建           | 固定 `new`，不用 `create`/`add`                                 | `/design/tables/new`                                                                                                                 |
| 页签/子资源    | 路径段，不用 `?tab=`                                            | `/admin/sla/policies/{slaKey}/ttr`                                                                                                   |
| 筛选/分页/搜索 | query 参数，对齐契约名                                          | `?status=PROCESSING&page=2&size=20&keyword=漏`                                                                                       |
| 动作           | **不进 URL**：发布 / 启停 / 删除 / 转派 / 催办全部是按钮 + 请求 | `POST /forms/{formKey}/publish`                                                                                                      |
| 详情默认页     | 父路由渲染「概览」页签；子页签是独立路由                        | `/admin/sla/policies/{slaKey}` = 概览                                                                                                |
| 旧路径         | 重定向表见 §4.4，保留一个版本周期                               | `/admin/sla` → `/admin/sla/policies`                                                                                                 |

### 3.2 嵌套布局与路由元数据

路由从「全部平铺在 root」改为**分区布局路由 + 资源嵌套**，让面包屑、导航高亮、页面标题有唯一数据源：

```
root
├── workbench            (ZoneLayout, nav=exec)
│   ├── orders           (P1 列表)
│   ├── orders/new       (P4 向导)
│   ├── orders/$businessKey        (P2 详情)
│   │   ├── form | flow | approvals | versions   (页签子路由)
│   ├── todos / todos/$taskId
│   ├── drafts
│   └── data-query
├── design               (ZoneLayout, nav=design)
│   ├── modeling / modeling/$typeCode/(overview|form|flow|bindings|release|wizard)
│   ├── forms / forms/new / forms/$formKey / forms/$formKey/(preview|versions)
│   ├── flow-forms / flow-forms/$formKey / .../preview
│   ├── tables / tables/new / tables/$tableKey/(structure|plans|ddl-logs)
│   └── processes / processes/$defKey
└── admin                (ZoneLayout, nav=admin)
    ├── dicts / dicts/$dictKey
    ├── wo-types / wo-types/new / wo-types/$typeCode
    ├── widgets / widgets/$widgetKey
    ├── org/units[/$id] · org/crews[/$treeKey] · org/people[/new][/$personId]
    ├── org/roles · org/proxies · org/workload
    ├── sla/(policies|escalations|executions|deadlines)[/$key]
    ├── dispatch/(rules|dispatchers|decisions|regions)[/$id]
    ├── messages/(rules|templates|channels|audit|stats|dead-letters)[/$key]
    ├── intake/credentials（列表 + 行抽屉）
    └── audit/(op-logs[/$id]|traces/$traceId)
```

每个路由携带 `staticData`，AppShell / 面包屑 / 文档标题只读这一处：

```tsx
staticData: {
  nav: "admin.org.people",                 // 左栏高亮项
  breadcrumb: ["admin", "admin.org", "admin.org.people"], // 父级键，末级自动取页面标题
  titleKey: "people.title",
  layout: "list",                          // list | detail | form | designer | dashboard | wizard
}
```

**禁止**页面内手写 `crumb/crumbCurrent`（现状 20+ 处复制）；面包屑由 `useMatches()` 的 `staticData` 生成。

### 3.3 页面类型与原型对应

| `layout`    | 原型                            | 宽度                      | 用途                             |
| ----------- | ------------------------------- | ------------------------- | -------------------------------- |
| `list`      | P1 + L1（可叠 L2a 左树）        | M=1560（数据查询 L=1720） | 所有集合页                       |
| `detail`    | P2 + L2b（右栏）或 L1           | M=1560                    | 所有实例页                       |
| `form`      | P4 + L1                         | S=720；复杂 960           | 新建 / 编辑 / 配置单页           |
| `designer`  | P3（三栏，例外）                | FULL                      | 表单 / 流程 / 表结构画布         |
| `dashboard` | P5 + L1 内嵌 L4                 | L=1720                    | 负载 / 消息统计 / 二期首页       |
| `wizard`    | P4 向导（步骤头 + 内容 + 底栏） | S=720；类型选择步 960     | 发起工单、流程表单七步、搭建向导 |

### 3.4 URL 状态纪律

- **可分享**：页面主状态（资源键、页签、筛选、分页、步骤）必须进 URL；弹框只承载临时任务。
- **可回退**：浏览器后退应回到上一屏语义状态（筛选保留）。
- **可刷新**：任何列表页刷新后结果不变；详情页刷新后仍在同一实例/页签。
- **不重复**：同一资源只有一个详情 URL；页签是它的子路径，不再有「平级第三页」。

## 4 路由总表

标记说明：**改造** = 页面已存在，改挂载 + 补骨架；**新增** = 当前无页面；**保持** = 页面与路由基本可用，仅补壳/页头；**二期** = 本期只登记不落页。

### 4.1 工作台（workbench）

| 路由                                       | 页面                | 原型 / 布局   | 主要数据源                                                 | 现状                                                                  |
| ------------------------------------------ | ------------------- | ------------- | ---------------------------------------------------------- | --------------------------------------------------------------------- |
| `/workbench/orders`                        | 工单列表            | P1 / L1       | `GET /form-data`、`/form-data/summaries`                   | 新增（默认落点）                                                      |
| `/workbench/orders/new`                    | 发起工单 · 选择类型 | P4 向导 / L4  | `GET /wo-types/tree`、`GET /form-meta`                     | 改造（旧 `/workbench/launch`）                                        |
| `/workbench/orders/new/$formKey`           | 发起工单 · 填报     | P4 / L1       | `GET /form-meta`、`POST /form-data`、草稿族                | 改造（旧 `/workbench/launch/$formKey`）                               |
| `/workbench/orders/$businessKey`           | 工单详情 · 概览     | P2 / L2b      | `GET /form-data/{businessKey}` 六段                        | 改造                                                                  |
| `/workbench/orders/$businessKey/form`      | 表单数据页签        | P2 / L1       | 详情 `formData` 段                                         | 新增页签                                                              |
| `/workbench/orders/$businessKey/flow`      | 流程轨迹页签        | P2 / L2b      | 详情 `flow` 段、`/flow/instances/{businessKey}/timeline`   | 新增页签                                                              |
| `/workbench/orders/$businessKey/approvals` | 审批与闸页签        | P2 / L1       | 详情 `gates`、`transitions`、闸操作                        | 新增页签                                                              |
| `/workbench/orders/$businessKey/versions`  | 数据版本页签        | P2 / L1       | `GET /form-data/{businessKey}/versions`                    | 新增页签                                                              |
| `/workbench/todos`                         | 我的待办            | P1 / L1       | `GET /flow/tasks/todo`、`/done`                            | 新增                                                                  |
| `/workbench/todos/$taskId`                 | 审批任务处理        | P2 / L2b      | 任务行 + 关联工单 + claim / complete / transfer / add-sign | 新增（契约缺 `GET /flow/tasks/{taskId}`，落地前补端点或用列表行降级） |
| `/workbench/drafts`                        | 草稿箱              | P1 / L1       | `GET/DELETE /form-data/drafts`                             | 新增                                                                  |
| `/workbench/data-query`                    | 数据查询            | P1 / L2a + L1 | `GET /form-data/tables/{tableName}/schema`、`rows/query`   | 改造                                                                  |
| `/messages`                                | 通知中心（个人）    | P1 / L1       | `GET /notifications`、`/summary`、已读族                   | 保持（管理页族迁出）                                                  |

### 4.2 设计中心（design）

| 路由                                  | 页面            | 原型 / 布局 | 主要数据源                                             | 现状                                       |
| ------------------------------------- | --------------- | ----------- | ------------------------------------------------------ | ------------------------------------------ |
| `/design/modeling`                    | 业务建模入口    | P1 / L2a    | `GET /wo-types/tree`、`/forms`、`/process-definitions` | 改造                                       |
| `/design/modeling/$typeCode`          | 建模会话 · 概览 | P3 变体     | wo_type → form → 流程集解析链                          | 改造                                       |
| `/design/modeling/$typeCode/form`     | 表单画布页签    | P3          | 表单设计器 mount                                       | 改造（页签路由化）                         |
| `/design/modeling/$typeCode/flow`     | 流程画布页签    | P3          | BPMN 画布 mount                                        | 改造                                       |
| `/design/modeling/$typeCode/bindings` | 绑定总览页签    | P3          | 块 × 节点矩阵                                          | 改造                                       |
| `/design/modeling/$typeCode/release`  | 发布序列页签    | P2 / L1     | 发布校验结果、版本                                     | 改造                                       |
| `/design/modeling/$typeCode/wizard`   | 搭建向导页签    | P4 向导     | 当前就绪推导                                           | 改造                                       |
| `/design/forms`                       | 表单设计列表    | P1 / L1     | `GET /forms`                                           | 改造                                       |
| `/design/forms/new`                   | 新建表单        | P4 / S=720  | `POST /forms`                                          | 新增（弹框升页）                           |
| `/design/forms/$formKey`              | 表单设计器      | P3 / FULL   | `GET /forms/{formKey}`、`/form-meta`、`/tables`        | 改造（补左栏）                             |
| `/design/forms/$formKey/preview`      | 预览填报        | P4 / S=720  | 前端本地组装 + form-meta                               | 保持                                       |
| `/design/forms/$formKey/versions`     | 版本与快照      | P1 / L1     | `GET /versions`、`/versions/diff`                      | 新增（抽屉升页）                           |
| `/design/flow-forms`                  | 流程表单列表    | P1 / L1     | `GET /flow-forms`                                      | 改造                                       |
| `/design/flow-forms/$formKey`         | 七步工作台      | P3 变体     | flow-forms 族 14 端点                                  | 改造（布局修复）                           |
| `/design/flow-forms/$formKey/preview` | 按节点预览      | P4 / L1     | `GET /flow-forms/{formKey}/preview`                    | 保持                                       |
| `/design/tables`                      | 数据表列表      | P1 / L1     | `GET /tables`                                          | 改造                                       |
| `/design/tables/new`                  | 新建表          | P4 / M=960  | `POST /tables`                                         | 重做（2026-12-05，模板 C 四卡 + 索引编辑） |
| `/design/tables/$tableKey`            | 表详情 · 结构   | P2 / L1     | `GET /tables/{tableName}`、compat-matrix               | 改造（页签化）                             |
| `/design/tables/$tableKey/plans`      | 变更方案页签    | P2 / L3     | schema-plans 族                                        | 改造                                       |
| `/design/tables/$tableKey/ddl-logs`   | DDL 台账页签    | P2 / L1     | `GET /ddl-change-logs`                                 | 改造                                       |
| `/design/processes`                   | 流程定义列表    | P1 / L1     | `GET /process-definitions`                             | 新增（无创建端点；先只读列表 + 导入草稿）  |
| `/design/processes/$defKey`           | 流程设计器      | P3 / FULL   | draft / versions / validate / publish                  | 新增（一期画布占位）                       |

### 4.3 系统管理（admin）

| 路由                                     | 页面                | 原型 / 布局    | 主要数据源                                           | 现状                                      |
| ---------------------------------------- | ------------------- | -------------- | ---------------------------------------------------- | ----------------------------------------- |
| `/admin/dicts`                           | 字典列表            | P1 / L1        | `GET /dict-types`                                    | 改造                                      |
| `/admin/dicts/$dictKey`                  | 字典详情 · 基本信息 | P2 / L1        | `GET /dict-types/{dictKey}`                          | 改造                                      |
| `/admin/dicts/$dictKey/items`            | 字典项页签          | P2 / L1        | items 族、`move`                                     | 改造（现有双页签拆分）                    |
| `/admin/wo-types`                        | 工单类型树          | P1 / L2a       | `GET /wo-types/tree`                                 | 改造                                      |
| `/admin/wo-types/new`                    | 新建类型            | P4 / S=720     | `POST /wo-types`                                     | 新增（弹框升页）                          |
| `/admin/wo-types/$typeCode`              | 类型详情 · 基本信息 | P2 / L1        | `GET /wo-types/{typeCode}`                           | 改造                                      |
| `/admin/wo-types/$typeCode/form`         | 表单绑定页签        | P2 / L1        | `GET /wo-types/{typeCode}/form`                      | 新增页签                                  |
| `/admin/widgets`                         | 组件库              | P1 / L1        | `GET /form-widgets`                                  | 改造（旧 `/admin/form-widgets`）          |
| `/admin/widgets/$widgetKey`              | 组件详情 · 基本信息 | P2 / L1        | `GET /form-widgets/{widgetKey}`                      | 新增                                      |
| `/admin/widgets/$widgetKey/references`   | 引用详情页签        | P2 / L1        | detail 引用面                                        | 新增页签                                  |
| `/admin/org/units`                       | 组织架构            | P1 / L2a       | `GET /org-units/tree`                                | 改造（旧 `/admin/org`）                   |
| `/admin/org/units/$orgId`                | 组织详情 · 基本信息 | P2 / L2b       | `GET /org-units/{id}`、blocking-items                | 新增（右栏升路由）                        |
| `/admin/org/crews`                       | 班组列表            | P1 / L1        | `GET /crew-trees`                                    | 改造                                      |
| `/admin/org/crews/$treeKey`              | 班组详情 · 成员     | P2 / L1        | `GET /crew-trees/{treeKey}`                          | 新增                                      |
| `/admin/org/people`                      | 人员列表            | P1 / L1        | `GET /persons`                                       | 改造                                      |
| `/admin/org/people/new`                  | 新建人员            | P4 / M=960     | `POST /persons`、角色 / 组织归属                     | 新增                                      |
| `/admin/org/people/$personId`            | 人员详情 · 基本信息 | P2 / L2b       | `GET /persons/{id}`、profile、workloads              | 改造（五面改页签）                        |
| `/admin/org/roles`                       | 角色列表            | P1 / L1        | `GET /roles`                                         | 改造                                      |
| `/admin/org/proxies`                     | 代理配置            | P1 / L1        | `GET /proxy-configs`                                 | 改造                                      |
| `/admin/org/workload`                    | 人员负载            | P1 + L4 KPI    | `GET /workloads`                                     | 改造                                      |
| `/admin/sla/policies`                    | SLA 策略列表        | P1 / L1        | `GET /sla-policies`                                  | 改造（旧 `/admin/sla`）                   |
| `/admin/sla/policies/$slaKey`            | 策略详情 · 概览     | P2 / L1        | `GET /sla-policies/{slaKey}`                         | 新增（详情页）                            |
| `/admin/sla/policies/$slaKey/ttr`        | TTO / TTR 页签      | P2 / L1        | 策略字段                                             | 新增页签                                  |
| `/admin/sla/policies/$slaKey/escalation` | 升级链页签          | P2 / L1        | `GET /escalation-policies`                           | 新增页签                                  |
| `/admin/sla/escalations`                 | 升级链列表          | P1 / L1        | `GET /escalation-policies`                           | 改造                                      |
| `/admin/sla/escalations/$escalationKey`  | 档位编辑器          | P2 / L1        | `GET/PUT /escalation-policies/{key}`                 | 保持                                      |
| `/admin/sla/executions`                  | 执行记录            | P1 / L1        | `GET /escalation-executions`                         | 改造                                      |
| `/admin/sla/deadlines`                   | 工单时限            | P1 / L1        | `GET /documents/{businessKey}/deadline` 族           | 改造                                      |
| `/admin/dispatch/rules`                  | 分派规则列表        | P1 / L1        | `GET /dispatch-rules`                                | 新增                                      |
| `/admin/dispatch/rules/$id`              | 规则详情 · 概览     | P2 / L1        | `GET /dispatch-rules/{id}`                           | 新增                                      |
| `/admin/dispatch/rules/$id/versions`     | 规则版本页签        | P2 / L1        | versions 族                                          | 新增页签                                  |
| `/admin/dispatch/dispatchers`            | 分派器目录          | P1 / L2a       | `GET /dispatch-dispatchers`                          | 保持（补页头）                            |
| `/admin/dispatch/dispatchers/$typeKey`   | 分派器详情          | P2 / L2b       | `GET /dispatch-dispatchers/{typeKey}`                | 新增                                      |
| `/admin/dispatch/decisions`              | 决策台账            | P1 / L3        | `GET /dispatch-decisions`、stats                     | 新增                                      |
| `/admin/dispatch/decisions/$id`          | 决策详情            | P2 / L1        | `GET /dispatch-decisions/{id}`                       | 新增                                      |
| `/admin/dispatch/regions`                | 区域与网格          | P1 / L1 + 页签 | `region-lists`、`geo-regions`、`region-org-mappings` | 新增                                      |
| `/admin/messages/rules`                  | 通知规则列表        | P1 / L1        | `GET /message/rules`                                 | 改造（旧 `/messages/rules`）              |
| `/admin/messages/rules/$ruleKey`         | 规则编辑器          | P2 / L1        | 规则详情、publish / enable                           | 改造                                      |
| `/admin/messages/templates`              | 模板列表            | P1 / L1        | `GET /message/templates`                             | 改造                                      |
| `/admin/messages/templates/$templateKey` | 模板编辑器          | P2 / L1        | 模板详情、publish / test-send                        | 改造                                      |
| `/admin/messages/channels`               | 渠道列表            | P1 / L1        | `GET /message/channels`                              | 改造                                      |
| `/admin/messages/channels/$channelKey`   | 渠道详情            | P2 / L1        | 渠道详情、health / usage                             | 改造                                      |
| `/admin/messages/audit`                  | 投递审计            | P1 / L1        | `GET /message/audit/messages`                        | 改造                                      |
| `/admin/messages/audit/$id`              | 投递详情            | P2 / L1        | `GET /message/audit/messages/{id}`                   | 改造                                      |
| `/admin/messages/stats`                  | 消息统计            | P5 / L1 + L4   | `GET /message/stats/summary`                         | 改造                                      |
| `/admin/messages/dead-letters`           | 死信                | P1 / L1        | `dead-letters` 族                                    | 改造（旧 `/messages/outbox`）             |
| `/admin/intake/credentials`              | 接入凭证            | P1 / L1        | `GET /intake/credentials`                            | 新增（详情 = 列表行抽屉；无 detail 端点） |
| `/admin/audit/op-logs`                   | 操作日志            | P1 / L1        | `GET /audit/op-logs`                                 | 新增                                      |
| `/admin/audit/op-logs/$id`               | 日志详情            | P2 / L1        | `GET /audit/op-logs/{id}`                            | 新增                                      |
| `/admin/audit/traces/$traceId`           | 单据轨迹            | P2 / L2b       | `GET /audit/trace-logs/{traceId}`                    | 新增                                      |

### 4.4 旧路由重定向

| 旧路由                             | 新路由                                   | 处理                               |
| ---------------------------------- | ---------------------------------------- | ---------------------------------- |
| `/`                                | `/workbench/orders`                      | 重定向（登录默认落页）             |
| `/workbench/launch`                | `/workbench/orders/new`                  | 重定向                             |
| `/workbench/launch/$formKey`       | `/workbench/orders/new/$formKey`         | 重定向（保留 query）               |
| `/admin/form-widgets`              | `/admin/widgets`                         | 重定向                             |
| `/admin/org`                       | `/admin/org/units`                       | 重定向                             |
| `/admin/sla`                       | `/admin/sla/policies`                    | 重定向                             |
| `/messages/rules`                  | `/admin/messages/rules`                  | 重定向                             |
| `/messages/rules/$ruleKey`         | `/admin/messages/rules/$ruleKey`         | 重定向                             |
| `/messages/templates`              | `/admin/messages/templates`              | 重定向                             |
| `/messages/templates/$templateKey` | `/admin/messages/templates/$templateKey` | 重定向                             |
| `/messages/channels`               | `/admin/messages/channels`               | 重定向                             |
| `/messages/channels/$channelKey`   | `/admin/messages/channels/$channelKey`   | 重定向                             |
| `/messages/audit`                  | `/admin/messages/audit`                  | 重定向                             |
| `/messages/audit/$id`              | `/admin/messages/audit/$id`              | 重定向                             |
| `/messages/stats`                  | `/admin/messages/stats`                  | 重定向                             |
| `/messages/outbox`                 | `/admin/messages/dead-letters`           | 重定向                             |
| `/design/tables/$tableKey`         | `/design/tables/$tableKey/structure`     | 视裁定；若结构页为默认页签则重定向 |
| `/design/forms/$formKey/preview`   | 不变                                     | 保持                               |
| `/messages`                        | 不变                                     | 个人通知中心保留                   |

重定向在路由层实现（`beforeLoad` 抛 `redirect`），保留一个版本周期后删除；E2E 与 smoke 同步覆盖旧 URL → 新 URL。

## 5 页面布局模板

六套骨架覆盖全部路由；每页只选一套，禁止页面内另起骨架。原型与布局类型仍受 UI 规范 §4/§5 封闭集约束。

### 5.1 模板 A：列表页（P1 + L1）

```
面包屑（32）
┌ 页头 ────────────────────────────────────────────────────────────────┐
│ 工单列表                                         [导出]  [+ 发起工单] │ H1 19 + 主操作右
│ 共 1,284 单 · 今日新增 96 · 临期 12                                   │ 描述 12 muted
├ 筛选卡 ──────────────────────────────────────────────────────────────┤
│ 关键词 [            ]  类型 [全部▾]  状态 [全部▾]  时间 [近 7 天▾]    │
│ 处理人 [我相关▾]                                  [查询] [重置] [更多] │
├ 表格卡 ──────────────────────────────────────────────────────────────┤
│ [全部] [待我处理] [我发起] [超期]        [批量操作] [列设置] [导出]  │ 页签谓词 + 工具
│ 业务号 ▲   标题          类型      状态     处理人   截止时间   更新  │ 表头 36
│ ⋯                                                                    │ 行 44
│                                                  共 1284 · 1/65 ›    │ 分页右下
└──────────────────────────────────────────────────────────────────────┘
```

规则：

- 页头**恰一个主操作**（primary）；导出/批量/列设置为次操作；危险操作进「更多」并二次确认。
- 筛选字段 ≤5 个；超出收进「更多筛选」；查询与重置固定在行尾；筛选值进 URL。
- 表格卡内工具行左 = 页签谓词（全部/待我/我发起/超期），右 = 批量/列设置/导出；页签是筛选谓词，不是路由。
- 行点击进详情；行尾动作 ≤2 个 + 「更多」；业务号 mono + 可复制。
- 空态 = 图标 + 一句说明 + 主操作；加载 = 表头骨架行；错误 = danger soft 横幅 + 重试。
- 所有列表页共用同一 `ListPage` 组装件，页面只声明列、筛选、页签与主操作。

### 5.2 模板 B：详情页（P2 + L2b / L1）

```
面包屑：系统管理 / 人员 / 王伟
┌ 页头 ────────────────────────────────────────────────────────────────┐
│ ← 返回    王伟  [在职]  wang-wei                           [编辑] [更多]│ 19 + 状态 + 键
│ 调度中心 · 值班长 · 入职 2024-03-12                                   │ 元信息 12
├ 页签 ────────────────────────────────────────────────────────────────┤
│ 概览 │ 组织归属 │ 角色 │ 技能 │ 负载 │ 代理 │ 操作记录                 │ 页签 = 子路由
├───────────────────────────────────┬──────────────────────────────────┤
│ 主内容（minmax(0,1fr)）            │ 右栏 320（摘要 / 时间线 / 操作）  │
│ ┌ 基本信息 ─────────────────────┐ │ ┌ 当前状态 ───────────────────┐ │
│ │ 描述列表：字段 / 值（12.5）    │ │ │ 在职 · 主属 调度中心         │ │
│ └───────────────────────────────┘ │ │ 负载 7/12 · 代理 1 条        │ │
│ ┌ 关联信息 ─────────────────────┐ │ └─────────────────────────────┘ │
│ │ 子表 / 列表                    │ │ ┌ 时间线 ─────────────────────┐ │
│ └───────────────────────────────┘ │ │ 11-21 09:12 状态变更 ⋯      │ │
└───────────────────────────────────┴──────────────────────────────────┘
```

规则：

- 页头三件套：返回（仅详情）、标题 + 状态徽标 + 业务键（mono，12）、主操作 / 更多。
- 页签 = 子路由，切页签改 URL；页签数量 ≤7，超出收进「更多」。
- 右栏承载常驻摘要与时间线（L2b）；无右栏内容时退回 L1，不为了「有右栏」硬塞。
- 描述列表统一 2 列（宽屏）/ 1 列（窄屏）；字段名 muted 12.5，值 13；空值「—」。
- 子表/列表在页签内复用模板 A 的表格卡，只是去掉页头与筛选。
- 状态相关动作由状态机决定：主操作随状态变化（接单 / 处理 / 转派 / 关闭），不可用动作禁用并给原因。

### 5.3 模板 C：新建 / 编辑页（P4 + L1）

```
面包屑：设计中心 / 表单设计 / 新建表单
┌ 页头 ────────────────────────────────────────────────────────────────┐
│ ← 返回    新建表单                                                    │
│ 表单键创建后不可修改；发布前需完成字段与绑定                           │
├ 表单卡（720 / 960 居中）──────────────────────────────────────────────┤
│ ┌ 基本信息 ─────────────────────────────────────────────────────────┐ │
│ │ 表单键 * [                    ]  名称 * [                       ]  │ │
│ │ 描述     [                                                       ]  │ │
│ └───────────────────────────────────────────────────────────────────┘ │
│ ┌ 配置 ─────────────────────────────────────────────────────────────┐ │
│ │ ⋯                                                                 │ │
│ └───────────────────────────────────────────────────────────────────┘ │
├ 底部操作条（sticky 56）───────────────────────────────────────────────┤
│                                        [取消]  [保存草稿]  [保存]     │
└──────────────────────────────────────────────────────────────────────┘
```

规则：

- 简单实体（字典项、角色、代理、策略、消息规则/模板、组织单元）用抽屉/弹框；复杂实体（表单、表、流程、工单类型、人员）用独立页。新建入口的位置统一在列表页页头右侧。
- 表单分节卡片：区块标题 14/600，区块间距 12；标签 12，控件 32。
- 底部操作条 sticky，主操作最右；取消在左；有未保存变更时离开拦截（双通道：路由 blocker + beforeunload）。
- 校验：字段级 inline 12 danger；提交失败顶部 danger soft 横幅 + 字段定位；成功回列表或详情并 toast。
- 吸底操作条的生效前提（2026-12-05 落码实证）：sticky 相对最近的滚动祖先定位——内容层若自带 `overflowY: auto` 而真实滚动发生在文档层，吸底条永不触发。`layout: "form"`（模板 C 页）的内容层不设滚动盒，滚动权归文档。
- `/design/tables/new` 实装口径（2026-12-05，自「保持（补页头）」升重做）：基本信息 / 列定义 / 索引 / DDL 预览四卡；平台主键 `id` 以锁定行展示（重复定义即行内报错——后端不拦，建表语句执行期才失败）；主表 / 子表缺 `business_key` 给补全条；列模板快速插入；索引名留空按表名 + 索引列自动命名，DDL 预览与首建变更集同形。

### 5.4 模板 D：设计器（P3，FULL）

```
┌ 工具条 40 ────────────────────────────────────────────────────────────┐
│ ← 表单设计   device-change-apply  [草稿]          [保存] [预览] [发布] │
├──────────────┬───────────────────────────────────────┬────────────────┤
│ 组件 216     │ 画布 1fr（满高滚动）                   │ 属性 296        │
│ [搜索组件]   │ ┌ 块：申请信息 ──────────────────────┐ │ 字段属性        │
│ 基础         │ │ 申请标题 *   [单行文本]  未绑定     │ │ 键 / 名称 / 类型│
│  单行文本    │ │ 申请事由     [多行文本]  未绑定     │ │ 组件 / 绑定列   │
│  多行文本    │ └────────────────────────────────────┘ │ 校验 / 联动     │
│  数字 …      │ ┌ 块：审批意见 ──────────────────────┐ │ 计算 / 聚合     │
│ 选择         │ │ ⋯                                  │ │ 语义 / 存储     │
│  下拉 / 单选 │ └────────────────────────────────────┘ │                │
│ 高级         │ [+ 内容块]                             │                │
├──────────────┴───────────────────────────────────────┴────────────────┤
│ 状态条 28：3 字段 · 块 2 · 未绑定 2 · 已保存 12:33                     │
└───────────────────────────────────────────────────────────────────────┘
```

规则：

- 左栏 = 组件面板（按类别分组 + 搜索 + 点击/拖入添加）；中栏 = 唯一画布（块分节 + 字段行 + 块级操作）；右栏 = 属性面板（按选中字段/块切换）。
- 工具条 40 固定：返回、资源名 + 状态、保存/预览/版本/发布；不把页面导航放工具条。
- 高度链：`calc(100vh - 48px)`，页面级不出滚动条，画布区独立滚动（UI 规范 §4 P3 + 设计器 §2-10）。
- 流程表单七步工作台复用本骨架：左栏 = 当前步资产/步骤列表，中栏 = 步骤内容，右栏 = 校验/说明；**每步内容区必须占满中栏**，禁止左侧窄卡 + 大片空白。
- 数据表结构编辑若采用画布形态，同样三栏；若采用 L1 表单形态，则归模板 C（见 §10 裁定项 6）。

### 5.5 模板 E：看板（P5 + L1 内嵌 L4）

```
┌ 页头：人员负载                                    [刷新] [导出]        │
├ KPI 行（L4 × 4）─────────────────────────────────────────────────────┤
│ 在岗 986 │ 平均负载 62% │ 超载 12 人 │ 无快照 3 人                    │
├ 图表网格（2 栏）─────────────────────────────────────────────────────┤
│ 部门负载分布（占位块 / 图表）          负载趋势（占位块 / 图表）      │
├ 明细表（模板 A 精简）─────────────────────────────────────────────────┤
│ 人员 / 部门 / 在途 / 负载 / 更新时间                                   │
└──────────────────────────────────────────────────────────────────────┘
```

规则：

- 一期只用于人员负载、消息统计、二期首页；其余页面不套看板。
- KPI 卡数字 19/600 + tabular-nums；同比/环比用 12 muted；不使用装饰性大图。
- 图表未接入前用占位块，禁止空白。

### 5.6 模板 F：向导（P4 向导）

```
┌ 页头：发起工单                                                         │
├ 步骤头：① 选择类型 ─── ② 填写信息 ─── ③ 确认提交                       │
├ 内容区（720 / 960）                                                    │
│  当前步表单 / 类型卡片网格                                             │
├ 底部操作条：[上一步]                              [取消] [下一步]       │
└────────────────────────────────────────────────────────────────────────┘
```

规则：

- 步骤头显示序号、名称、完成/当前/未开始三态；硬锁序列（如搭建向导）未达标步禁点并给原因。
- 步骤进 URL（`?step=2` 或子路由），刷新/回退保持；离开拦截同模板 C。
- 类型选择步用 L4 卡片网格（2–3 列），每卡 = 名称 + 编码 + 描述 + 可选「最近使用」。
- 提交成功页/回执：业务号 + 下一步动作（查看详情 / 再发一单），不直接跳空白列表。

## 6 逐模块落点

### 6.1 工作台

**工单列表 `/workbench/orders`**

- 筛选：关键词（业务号 / 标题）、工单类型（树选择）、状态（六态多选）、处理人（我相关 / 指定人）、时间范围（创建 / 截止）。
- 谓词页签：全部 / 待我处理 / 我发起 / 超期；默认「全部」，页签值进 URL。
- 列：业务号（mono + 复制）、标题、类型、状态（§6 映射）、处理人、截止时间（含 deadlineMark）、更新时间。
- 行操作：查看；处理（仅当前处理人可见）。页头主操作：发起工单。
- KPI 行（可选，二期）：今日受理 / 在途 / 临期 / 超期；一期不阻塞列表落地。

**工单详情 `/workbench/orders/$businessKey`**

- 页头：返回、标题、业务号（mono）、状态徽标、SLA 标记；主操作随状态机变化（接单 / 处理 / 提交 / 关闭），其余进「更多」（转派 / 延期 / 取消）。
- 页签：概览 / 表单数据 / 流程轨迹 / 审批与闸 / 版本。
- 右栏：SLA 双钟（TTO/TTR 与 deadlineMark）、申请人、当前处理人、最近操作时间线。
- 动作弹框只承载确认与必填意见；处理表单在「表单数据」页签内只读/可编辑态切换，不在弹框里塞整张表单。

**我的待办 `/workbench/todos`**

- 页签：待办 / 已办；列：任务名、工单号、节点、发起人、到达时间、剩余时限；行点击进任务处理页。
- 任务处理 `/workbench/todos/$taskId`：左 = 节点表单视图（块渲染 + 只读/可编辑），右 = 审批操作与流程上下文；底部操作条固定「同意 / 驳回 / 转办 / 加签」。

**发起工单 `/workbench/orders/new`**

- 两步：① 选择类型（L4 卡片网格 + 搜索 + 最近使用）；② 填写并提交（P4 720，底部操作条）。
- 提交前确认摘要（类型 / 关键字段 / 附件）；成功页给业务号与「查看详情 / 再发一单」。
- 草稿自动暂存与恢复沿用现有 30s 逻辑；草稿箱独立页 `/workbench/drafts`。

**数据查询 `/workbench/data-query`**

- 左树 240：表名 + 显示名 + 编码，去重（同名表用表名区分）；树上搜索。
- 主区：筛选条（schema 驱动）、动态列、分页；行点击打开只读详情抽屉（全字段）。
- 页头给「导出当前结果」（权限允许时）。

**通知中心 `/messages`**

- 页签：全部 / 未读 / 已读；筛选：事件类型、时间；批量已读、全部已读。
- 列表行：事件类型图标、标题、摘要、时间、未读点；点击 → 标记已读 → 深链跳转（失败不阻断并提示）。
- 管理面入口不放这里；管理员从「系统管理 / 消息」进入。

### 6.2 设计中心

**业务建模 `/design/modeling` 与 `/$typeCode`**

- 左树 240：搜索 + 类型层级；每项显示名称 + 编码；默认隐藏 E2E 命名空间。
- 会话页页头：类型名 + 编码 + 状态 + 「去主数据编辑」；顶部 stepbar；页签：概览 / 表单 / 流程 / 绑定 / 发布 / 向导。
- 概览页：类型卡（基本信息、绑定表单、引用流程、就绪度）+ 下一步动作；空会话给「先建表 / 先建表单 / 先建流程」三条引导，而不是一行空文案。
- 表单 / 流程页签 = 画布 mount（全幅，会话上下文条保留）；绑定总览 = 矩阵；发布 = 校验与版本；向导 = 硬锁步骤。
- 右栏 296：就绪检查与阻断项（点击深链到对应页签）。

**表单设计 `/design/forms`**

- 筛选：状态、分类、绑定工单类型、关键词；列：表单键（mono）、名称、状态、当前版本、绑定类型、更新时间、操作。
- 行操作：设计（主）、预览；「更多」：复制 / 导出 / 停用 / 版本。
- 新建 = 独立页 `/design/forms/new`（表单键 + 名称 + 描述），创建后直接进设计器。

**表单设计器 `/design/forms/$formKey`**

- 模板 D 三栏；左栏组件面板必须常驻（可按类别折叠），搜索框置顶；中栏块分节 + 字段行；右栏属性卡按选中对象切换。
- 工具条：返回、表单名 + 状态、保存 / 预览 / 版本 / 发布；右侧固定。
- 绑定状态在字段行与状态条同时可见（未绑定红点 / 已绑定列名）；发布前校验结果用右侧抽屉或独立页，不用阻断式弹框。
- 版本页 `/versions`：版本表 + 快照查看 + 对比入口；发布结果从弹框改为可深链结果页/抽屉（至少保留 URL 状态）。

**流程表单 `/design/flow-forms`**

- 列表：表单、表组、流程、版本、状态、更新时间、进入工作台；新建 = 选表起手（复用表单创建后深链）。
- 七步工作台：修复第②步布局；左栏 = 步骤/资产，中栏 = 当前步内容（占满），右栏 = 校验/说明；步骤条固定在页头下。
- 步骤状态进 URL；离开拦截；按节点预览独立页。

**数据表 `/design/tables`**

- 列表：筛选状态 / 角色 / 漂移 / 关键词；列：表名（mono）、显示名、角色、状态、结构版本、owner、漂移、更新时间、操作（结构 / 方案 / 台账）。
- 表详情统一页头：表名（mono）+ 显示名 + 状态 + owner；页签：结构 / 变更方案 / DDL 台账。
- 结构页：列定义表（列名 / 类型 / 可空 / 默认 / 索引 / 注释）+ 新增列 + 索引卡 + 表组拓扑；变更意图即时 diff 预览；「生成方案」进方案页签。
- 方案页：L3 7:5（左方案列表、右审核单）；批准 / 驳回（意见必填）/ 执行；状态机时间线。
- DDL 台账：只追加流水表 + 筛选 + 导出。

**流程定义 `/design/processes`**

- 列表：defKey、名称、当前版本、状态、更新时间、操作（设计 / 版本）。
- 设计器：BPMN 画布全幅（P3）+ 右栏校验与发布；左栏节点大纲/调色板；版本与发布结果页签化。
- 一期可先落列表 + 只读画布 + 发布校验，编辑能力随流程域批次。

### 6.3 系统管理

**主数据**

- 字典：列表（名称 / key / 形态 / 状态 / 项数 / 更新时间）；详情页签「基本信息 / 字典项」；字典项支持平铺与树形、新增 / 编辑 / 移动 / 排序 / 停用。
- 工单类型：左树 + 类型详情页签「基本信息 / 表单绑定 / 流程 / 编号规则 / 操作记录」；操作：新建子类型、编辑、停用、删除、去建模。
- 组件库：列表（typeKey / 名称 / 来源 / dataType / 默认 / 状态 / 引用数）；详情页签「基本信息 / 配置 Schema / 引用表单」；BUILTIN 只读、CUSTOM/PLUGIN 可编辑，40921 回显在字段级。

**组织与人员**

- 组织架构：左树 240（搜索、层级、状态点）；组织详情独立路由，页签「基本信息 / 下级组织 / 人员 / 班组 / 配置」；动作：新建子组织、编辑、移动子树、停用、删除；停用前展示 blocking-items 清单。
- 班组：列表 + 详情页签「基本信息 / 成员 / 组织单元」。
- 人员：列表筛选组织 / 状态 / 角色 / 关键词；新建人员为独立页（组织归属 + 角色可一次录入）；详情页签「概览 / 组织归属 / 角色 / 技能 / 服务区域 / 代理 / 负载」；状态迁移（在职 / 休假 / 离职）带确认与原因。
- 角色 / 代理 / 负载：列表页；代理区间冲突 42201 行内回显；负载页 KPI + 明细表。
- 组织树 / 人员列表默认排除 E2E 测试人员（按命名前缀或 dev 标记）。

**SLA**

- 策略：列表（slaKey / 名称 / TTO / TTR / 升级链 / 状态 / 更新时间）；详情页签「概览 / TTO / TTR / 暂停规则 / 升级链 / 关联单据」；版本 CAS 冲突 40994 页内回显。
- 升级链：列表 + 档位编辑器（≤20 档，档位卡 + 动作 + 阈值）；启用 / 停用。
- 执行记录：筛选状态 / 时间 / 对象；列：对象、档位、动作、结果、时间、失败原因。
- 工单时限：筛选 deadlineMark / 类型 / 时间；列：业务号、标题、截止、剩余、标记、处理人；行点击进工单详情。
- **删除顶层按钮式导航**：四个子模块全部进左侧「SLA」分组。

**分派**

- 规则：列表（名称 / 状态 / 版本 / 描述 / 更新时间）+ 详情页签「概览 / 规则树 / 版本 / 发布校验」；发布 / 停用 / 复制。
- 分派器：L2a 左栏分组（12 类）+ 主区五块（概览 / 声明入参 / 配置参数 / 配置键对照 / 被引用规则）；详情可独立路由。
- 决策台账：P1 列表 + 页内预览或详情页（L3 7:5）；筛选结果 / 触发方式 / 时间。
- 区域与网格：页签「区域清单 / 地理图层 / 组织映射」。

**消息**

- 规则 / 模板 / 渠道 / 审计：统一列表 + 详情/编辑器；发布、启停、测试发送为行/页头动作。
- 渠道详情：健康状态、使用量、健康记录时间线。
- 消息统计：P5 看板（发送量 / 成功率 / 失败分布 / 渠道对比）。
- 死信：列表 + 重发 / 丢弃 / 导出；状态与失败原因列。
- 管理页全部在 `/admin/messages/*`；个人中心 `/messages` 不受影响。

**接入与审计**

- 接入凭证：列表（名称 / AK / 状态 / 最近使用 / 过期时间）；详情（状态机、rotate / revoke / enable / disable）；secret 仅签发时展示一次。
- 操作日志：筛选 logType / 操作人 / 时间 / 关键词；详情（字段级明细、数据变更 row 级四态、脱敏提示）。
- 单据轨迹：按 traceId 聚合时间线（操作日志 + 数据变更），T2 右栏时间线形态。

## 7 横切规范

### 7.1 页头（全站唯一版式）

- 结构：面包屑 → 标题行（H1 19/600 + 状态 Tag + 业务键 mono 12）→ 描述行（12 muted，可选）→ 操作区（右对齐）。
- 每页**恰一个 H1**；页头不使用卡片包裹；页头与内容区之间 16。
- 操作区：主操作 1 个（primary），次操作 ≤3 个（secondary / ghost），其余进「更多」菜单；危险操作永远不在第一排。
- 列表页描述行给集合统计（共 N 条）；详情页给关键元信息（所属组织 / 状态 / 时间）。

### 7.2 面包屑与导航高亮

- 面包屑由路由 `staticData` 自动生成：分区 → 分组 → 模块 → 当前页；末级用页面标题，不用键值。
- 例：`系统管理 / 组织与人员 / 人员 / 王伟`；`设计中心 / 表单设计 / device-change-apply`。
- 左栏高亮同源 `staticData.nav`；**禁止** AppShell 用 `pathname.startsWith` 正则推断（现状 `/messages/*` 双语义即由此产生）。
- 文档标题 = `${页面标题} · Kortex2`；面包屑可点击逐级返回。

### 7.3 按钮与操作位

- 四型：primary / secondary / danger / ghost；一屏一个 primary。
- 表格行操作：文字按钮 ≤2 + 「更多」；批量操作在工具行左/右固定位；危险动作二次确认并说明影响。
- 图标按钮必须有 `aria-label` 与 tooltip；导航项图标 + 文本，不做纯图标导航（折叠态除外）。
- 动作可用性由状态机 / 权限决定：禁用时给 `title` 原因，不隐藏（避免「为什么没有这个按钮」）。

### 7.4 文案与格式化

- 用户可见文案**禁止**出现内部编号与批次号：WB1、R14、C6、R6、R15、D20、切片 D、契约 path 等；这些只出现在设计文档与代码注释。
- 状态、来源、角色、漂移、表组角色等枚举一律中文映射；原始枚举只能在开发模式的 tooltip / 调试面板出现。
- 时间统一 `YYYY-MM-DD HH:mm`（当天可 `HH:mm`），数值列 tabular-nums；相对时间用于「剩余 / 超时」。
- 键名、业务号、SQL、表达式用 mono；长键可复制。
- 空值统一「—」；空字符串不渲染为空白格。
- 计数用千分位；百分比保留一位小数。

### 7.5 状态与颜色

- 一律走 UI 规范 §6 映射：六态、审批、deadlineMark、投递、启停、主体 / 通道、临期 / 超时。
- 一个状态只有一个颜色；不得页面局部自选；新增状态先登记 §6 再落码。
- 状态徽标 = soft 底 + 语义色 + 30% 描边 + 12px；纯文本状态（无徽标）只用于表格密集列。

### 7.6 空态 / 加载 / 错误 / 无权限

- 空态：16 图标 + 一句说明 + 可选主操作；区分「无数据」与「筛选无结果」（后者给「清空筛选」）。
- 加载：首屏骨架；表格加载保留表头；按钮提交态禁用 + spinner，防重复提交。
- 错误：页面级 danger soft 横幅 + 重试；字段级 inline；网络错误不吞。
- 无权限：403 整页说明 + 返回；不渲染空数据冒充无权限。

### 7.7 反馈

- 成功：toast（2.5s）+ 列表/详情失效刷新；破坏性动作成功后再关闭弹框。
- 失败：保留用户输入，错误信息定位到字段或操作区；409 / 422 冲突必须可读。
- 不使用 alert / confirm 原生弹窗；统一 Dialog。

### 7.8 表格

- 表头 surface-2、12 muted、上下边框；行高 36（单行）/ 44（双行）；行 hover surface-2。
- 数值 / 时间右对齐 + tabular-nums；首列可为业务标识，操作列固定最右。
- 排序、筛选、分页状态进 URL；分页默认 20，可选 20/50/100。
- 批量选择后工具行变为「已选 N 项 + 批量动作 + 取消」。
- 横向溢出表格内滚动，不折断列；关键列可 sticky。

### 7.9 响应式与可达性

- ≥1280 全量；1024–1279 左栏默认折叠、筛选折行、图表降 2 栏；<1024 整页「请使用桌面端」。
- focus-visible 不可移除；Tab 顺序符合视觉顺序；弹框焦点陷阱；图标不作唯一语义。
- 所有交互控件有可访问名；状态不只靠颜色（带文本）。

### 7.10 禁则（评审直接打回）

1. 用按钮当页签 / 子导航（SLA 现状）。
2. 页面内手写面包屑 / 手写导航高亮。
3. 详情留在本地 state、URL 不变。
4. 同一资源有多个平级详情 URL（表建模 / 方案 / 台账现状）。
5. 列表页无页头、无筛选、无分页、无空态。
6. 主操作在左上角、次操作比主操作更显眼。
7. 原始枚举、ISO 时间、内部批次号上屏。
8. 三栏并列或同屏双侧栏（P3 设计器例外）。
9. 弹框承载常驻主内容 / 整张表单。
10. 页面级滚动与画布内滚动同时出现（P3）。

## 8 迁移计划

按「先壳、后页、再画布、最后补缺」推进；每阶段独立可交付、可回滚。

| 阶段          | 内容                                                                                                                           | 交付物                                                  | 门禁                                                     |
| ------------- | ------------------------------------------------------------------------------------------------------------------------------ | ------------------------------------------------------- | -------------------------------------------------------- |
| M0 决策与冻结 | 裁定 §10 各项；冻结改造前截图（已存 `_proposal/shots`）                                                                        | 裁定记录 + before 截图                                  | 用户确认                                                 |
| M1 壳与路由   | 顶栏三分区改名 + 左栏 SideNav + 面包屑元数据 + 分区布局路由 + 重定向表 + 404                                                   | `AppShell` / `SideNav` / `Breadcrumbs` / route manifest | 48 条旧路由全部可达；新 URL 直达；导航高亮/面包屑正确    |
| M2 列表页     | 统一 PageHeader / FilterBar / DataTable / Pagination；新增工单列表、待办、草稿箱；改造表单/表/字典/类型/组件/人员/SLA/消息列表 | `@kortex/ui` 五个组装件 + 页面接入                      | 每列表有筛选/分页/空态/错误态；URL 状态可分享            |
| M3 详情页     | 组织详情升路由；表详情页签化；字典/人员/类型/策略/组件/规则/模板/渠道详情补页头与页签                                          | 详情页骨架 + 页签子路由                                 | 刷新/分享保持实例与页签；详情动作按状态机                |
| M4 画布       | 表单设计器补左栏组件面板；流程表单七步工作台布局修复；表结构编辑/流程画布统一 P3 骨架                                          | 设计器布局 + 高度链                                     | 1440×900 无页面级滚动；三栏可折叠；组件面板可用          |
| M5 补缺页     | 流程定义、分派规则/决策/区域、接入凭证、审计日志、消息死信（按 §10 裁定范围）                                                  | 新增列表/详情页                                         | 契约端点均有对应页面或显式「二期」标记                   |
| M6 收口       | 删除旧路由重定向、补充 E2E / smoke、截图 after、a11y 检查                                                                      | after 截图 + 路由覆盖报告                               | `pnpm gate` 八段绿 + `./gradlew build` + Playwright 主链 |

测试与验收资产：

- **路由清单测试**：从 route manifest 生成表，断言每个导航项有目标、每个路由有 `staticData`、无死链；旧 URL 302 到新 URL。
- **页面骨架测试**：每个 `layout` 渲染对应骨架（页头 / 面包屑 / 页签 / 操作位），防止新页面绕过。
- **E2E**：主链改为 `/workbench/orders/new/$formKey` 发起 → 详情 → 审批；旧路径重定向用例 1 条。
- **视觉回归**：M0/M6 各页截图对照；重点页 = 工单列表、工单详情、表单设计器、数据表详情、人员列表。
- **文档同步**：裁定后更新 UI 规范 §3/§4/§5/§7，以及表单设计器 §2-5 路由表、工作台读面 §5-3 路径。

风险与对策：

| 风险                               | 影响 | 对策                                                     |
| ---------------------------------- | ---- | -------------------------------------------------------- |
| 路由大改打断 E2E / 书签 / 文档链接 | 高   | 重定向 + 路由清单测试 + 文档链接扫描；一个版本周期后再删 |
| 一次性改页面骨架，回归面大         | 高   | M1 只换壳不动页面；M2/M3 逐模块替换，保留旧组件到 M6     |
| 左栏与画布高度冲突                 | 中   | P3 路由自动收起左栏；统一高度链与验收断言                |
| 管理页族迁移后个人消息入口失效     | 中   | `/messages` 保留；铃铛与深链回归用例                     |
| E2E 数据污染导致验收截图不可读     | 中   | dev 命名空间过滤 + 清理脚本（独立小批）                  |
| 范围蔓延到「补齐所有后端端点」     | 高   | §10 裁定 M5 范围；未纳入项在导航标记「二期」而非静默隐藏 |

## 9 验收清单

- [ ] 每个导航项可达，无禁用项（二期项显式标记并给说明）。
- [ ] 每条路由有唯一 H1、面包屑、`staticData.nav`；无手写 crumb。
- [ ] 每个集合页：筛选 + 工具行 + 表格 + 分页 + 空态 + 错误态；筛选/分页进 URL。
- [ ] 每个实例页：独立 URL + 页头 + 页签 + 动作区；刷新保持实例与页签。
- [ ] 主操作唯一且位于页头右侧；危险操作二次确认；行操作 ≤2 + 更多。
- [ ] 用户可见文案无内部编号；枚举中文化；时间本地化；空值「—」。
- [ ] P3 页面 1440×900 无页面级滚动；左/右栏可折叠；组件面板常驻。
- [ ] 旧路由重定向生效；E2E / smoke 覆盖新主链与至少 1 条重定向。
- [ ] `pnpm gate` 八段绿；`./gradlew build` 绿；Playwright 主链绿。
- [ ] before / after 截图归档（`docs/design/ui/_proposal/shots/` 与 after 目录）。

## 10 待裁定

| #   | 决策                                                                    | 推荐                           | 影响                                                                        |
| --- | ----------------------------------------------------------------------- | ------------------------------ | --------------------------------------------------------------------------- |
| 1   | 是否采用「顶栏三分区 + 左侧二级导航」（修订 UI 规范 §3）                | **采用**                       | 48+ 路由与 6 个管理分组无法靠顶部下拉承载；代价 = 全站骨架改造 + 设计稿重出 |
| 2   | 分区文案是否改为「工作台 / 设计中心 / 系统管理」                        | **改**                         | 去内部术语；`nav.*` i18n 键不变，仅改值                                     |
| 3   | 登录默认落页 `/workbench/orders`，删除占位首页                          | **改**                         | 登录即进入工单列表；二期看板另立 `/workbench/home`                          |
| 4   | 页签是否一律子路由（可深链）                                            | **是**                         | 表详情、人员详情、策略详情、工单详情统一；代价 = 路由数量增加               |
| 5   | 个人通知中心保留 `/messages`，管理页族迁 `/admin/messages/*`            | **是**                         | 分离个人与系统配置；旧管理 URL 重定向                                       |
| 6   | 数据表结构编辑用「详情页 + L1 表单」还是「P3 三栏画布」                 | **先 L1 表单，画布二期**       | 与后台操作逻辑更贴近、落地快；设计稿 P3 画布保留为增强                      |
| 7   | M5 补缺页范围（流程定义 / 分派规则 / 决策 / 区域 / 接入 / 审计 / 死信） | **按本表全量登记，分两批落页** | 先落流程定义、分派规则、审计、死信；接入/区域/决策随下批                    |
| 8   | E2E 数据是否从列表默认隐藏                                              | **是（dev 开关）**             | 验收截图可读；需数据治理小批配合                                            |

## 附录 A：后端端点 → 页面覆盖

| 契约组          | 主要端点                                                                                                                         | 页面                                      |
| --------------- | -------------------------------------------------------------------------------------------------------------------------------- | ----------------------------------------- |
| runtime 工单    | `/form-data`、`/form-data/{businessKey}`、actions、transitions、extensions、gates、versions、drafts                              | 工单列表 / 详情 / 发起 / 草稿箱           |
| flow 任务       | `/flow/tasks/todo`、`/done`、`claim`、`transfer`、`complete`、`add-sign`                                                         | 我的待办 / 任务处理                       |
| design 表单     | `/forms`、`/forms/{formKey}`、fields、layout、bindings、versions、publish、copy、export/import                                   | 表单列表 / 新建 / 设计器 / 版本 / 预览    |
| design 表       | `/tables`、`compat-matrix`、`/tables/{tableName}`、drift-check、`/schema-plans/*`、`/ddl-change-logs`                            | 数据表列表 / 详情三页签                   |
| design 流程表单 | `/flow-forms/*`（14 端点）                                                                                                       | 流程表单列表 / 七步工作台 / 按节点预览    |
| design 流程定义 | `/process-definitions/*`                                                                                                         | 流程定义列表 / 设计器                     |
| design 主数据   | `/dict-types*`、`/wo-types*`、`/form-widgets*`、`/form-meta`                                                                     | 字典 / 工单类型 / 组件库                  |
| workforce       | `/org-units*`、`/crew-trees*`、`/persons*`、`/roles*`、`/proxy-configs*`、`/workloads`                                           | 组织 / 班组 / 人员 / 角色 / 代理 / 负载   |
| SLA             | `/sla-policies*`、`/escalation-policies*`、`/escalation-executions`、`/documents/*`                                              | SLA 四页                                  |
| dispatch        | `/dispatch-rules*`、`/dispatch-dispatchers*`、`/dispatch-decisions*`、`/region-lists*`、`/geo-regions*`、`/region-org-mappings*` | 分派四页                                  |
| message         | `/message/rules*`、`/templates*`、`/channels*`、`/audit/*`、`/stats/*`、`/dead-letters*`、`/notifications*`                      | 消息六页 + 个人通知中心                   |
| intake          | `/intake/credentials*`、`/open/*`                                                                                                | 接入凭证（列表 + 行抽屉；无 detail 端点） |
| audit           | `/audit/op-logs*`、`/audit/trace-logs/*`                                                                                         | 操作日志 / 单据轨迹                       |

## 附录 B：走查截图索引

| 文件                                       | 页面                                     | 关键观察                           |
| ------------------------------------------ | ---------------------------------------- | ---------------------------------- |
| `ui/_proposal/shots/01-home.jpg`           | `/`                                      | 脚手架占位文；无任务入口           |
| `ui/_proposal/shots/02-modeling.jpg`       | `/design/modeling`                       | 裸类型树、无页头/搜索、E2E 数据    |
| `ui/_proposal/shots/03-forms.jpg`          | `/design/forms`                          | 无筛选；ISO 时间；E2E 数据         |
| `ui/_proposal/shots/04-tables.jpg`         | `/design/tables`                         | 无页题；主操作左上；枚举未映射     |
| `ui/_proposal/shots/05-designer.jpg`       | `/design/forms/seed-approval-sheet`      | 缺左栏组件面板；两栏而非 P3 三栏   |
| `ui/_proposal/shots/06-flow-workbench.jpg` | `/design/flow-forms/seed-approval-sheet` | 第②步竖排文字溢出、主区空白        |
| `ui/_proposal/shots/07-org.jpg`            | `/admin/org`                             | 详情本地态、不可深链；按钮主次不分 |
| `ui/_proposal/shots/08-sla.jpg`            | `/admin/sla`                             | 四个主按钮当子导航                 |
| `ui/_proposal/shots/09-messages-rules.jpg` | `/messages/rules`                        | 筛选标签错位；个人/管理面混用前缀  |
| `ui/_proposal/shots/10-data-query.jpg`     | `/workbench/data-query`                  | 左树重名、无搜索；主区空态无引导   |

## 附录 C：布局提案截图

`docs/design/ui/_proposal/framework/` 下四份独立页面（1440×900，浅色主题；入口 `index.html`，每页可直接深链）：

![工单列表提案](ui/_proposal/shots/proposal-orders.jpg)

![工单详情提案](ui/_proposal/shots/proposal-detail.jpg)

![表单设计器提案](ui/_proposal/shots/proposal-designer.jpg)

![数据表详情提案](ui/_proposal/shots/proposal-table.jpg)
