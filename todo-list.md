# TODO（执行序重排版，2026-11-16；每项 = 独立工作单，逐个派会话实现）

> 执行约定：每项由一个会话独立实现，完成判据 = 该项「验收」全过 + 双链门禁绿（后端 `./gradlew build`、前端 `pnpm gate`）；完成一项勾一项。全局纪律（契约优先、StyleX 字面量内联、token 唯一出处、路由代码式集中、spec-first）以 AGENTS.md 为准，各项不再重复。
>
> 执行序与并行建议：**1–4 = 基础 + 快赢批**（1 定结构 → 2 分页组件 → 3/4 两个独立批可并行派遣）→ **5 = 全站视觉收口** → **6/7 = 前端功能页**（可并行）→ **8–10 = 中大块**（通知 10a 后端不依赖前端，可任意时段提前并行）→ **11 = 压轴**。

---

## 1. 页面结构重构：先列表页，再详情 ✅

**目标**：按 Web 后台页面关系重组 `apps/web` 路由——每个功能模块 = 列表页（入口）+ 详情/编辑/新建页（独立路由）。现有「一个功能模块塞进一个 tab 页」的形态（UI 设计稿示意图布局，非实际页面关系）全部拆开。

**要点**：

- 先盘点 `apps/web` 单点路由表，产出「模块 → 列表页 / 详情页 / 新建页」映射清单（可放提交说明），再动代码。
- 已确认的拆分点：
  - `/design/tables` 表建模器：四页签单页拆为——表清单列表页（保留）；建模画布、方案与审核、DDL 台账按 tableKey 成独立子页；**新建表 = 独立新建页面**（不再是弹框/tab 内嵌）。
  - 流程表单工作台「按节点预览」：拆为独立页面（按节点渲染后端与 E2E 基础已就绪，R15-6 已收口）。
  - `/admin/dicts`：字典类型列表页 + 单类型项管理详情页（现为单页双页签）。
  - 其余模块（分派器目录、工单类型等）逐个对照「列表 → 详情」结构，不达标的并入改造清单。
- 布局与导航遵守 `docs/design/UI风格与布局规范.md` §4（页面五原型 / L1–L4 布局类型 / 禁三栏并列、同屏双侧栏）。

**验收**：路由表更新且全部页面可达；列表页均有入口 → 详情/新建跳转链路；`pnpm gate` 全绿（含 smoke 6 条关键路由直开）。

## 2. 表格分页（组件级横切） ✅

**目标**：`@kortex/ui` 一次实现分页表格（Pagination 组件或表格组合），全站列表页接入。

**要点**：

- 服务端分页口径对齐 `openapi/common.yaml` 分页参数；列表请求走 TanStack Query。
- 接入范围：表单清单、数据表清单、字典、工单类型、分派器目录、审计日志等全部表格页（含任务 1 新拆出的列表页）。
- 后端已支持分页的直接接；个别读端点无分页参数的**不改后端契约**，在组件上留「全量 + 前端分页」降级并注明挂账。

**验收**：全部列表表格有分页控件且翻页真实请求生效；组件带 vitest 测试；`pnpm gate` 全绿。

## 3. form-widgets 写面（D20 注册表三写端点换真）+ 组件管理页 ✅

**目标**：`/form-widgets` 三写端点 50101 stub 换真 + 前端组件管理页（C6 挂账「widgets 管理页〔元数据批次〕」清偿）。

**要点**：

- 现状：`FormWidgetsController` 读面 2 端点已全真（list / detail 含引用面）；写面三端点（registerFormWidget / updateFormWidget / changeFormWidgetStatus）50101 占位，注释指向随 C1 的 WidgetRegistrationService + WidgetSourcePolicy + DefaultDisableSpec（40921）；契约模型（FormWidgetRegister / FormWidgetUpdate / StatusChangeRequest）已在 kortex-api 生成——**无 spec 改动，纯实现批**。
- 后端：
  - WidgetRegistrationService + 三来源策略（WidgetSourcePolicy）：BUILTIN 不可注册/不可改，CUSTOM/PLUGIN 注册与更新分野；**dataType 封闭集不开放注册**（D20 硬约束）；默认组件全表唯一不可停用 → 40921。
  - 注册/停用 ≤1 分钟生效语义（FormMetaAggregate renderPackage 只读 ENABLED 条目，缓存 TTL 对齐 design.yaml 注释口径，不引入新缓存键则零改动）。
  - 写操作后 detail 引用面保持正确；kx_form_widget 表已就绪（WidgetSeedCatalog 24 BUILTIN 幂等种子，勿重复落种）。
  - kortex-design kover 现为 100/100 零钉版——新增代码同标达标（core 层单测 + IT 覆盖三来源策略矩阵 + 40921）。
- 前端组件管理页：
  - 清单（source / status / category / keyword 过滤 + 分页，接任务 2 分页组件）+ 注册/编辑表单 + 启停（40921 报错回显）+ 引用详情（引用该组件的表单）。
  - designer widget-panel 的 CUSTOM 组件加载链路核验（GET /form-widgets 消费已在 form-designer widget-panel）。
- 参考：AGENTS.md 规则 2（D20 组件类型注册表）；`docs/design/表单域核心设计.md` 相关节。

**验收**：三写端点全真（IT 覆盖三来源策略矩阵 + 40921 + BUILTIN 负例）；管理页全链可操作；`pnpm gate` + `./gradlew build` 绿；kortex-design kover 双百保持。

## 4. 分派 D2 写回真实化（TaskAssignmentPort 替身换真） ✅

**目标**：分派结果真实写回流程域任务面——kortex-dispatch 的 `TaskAssignmentPort` 从 stub 换为 kx_flow_task 真实适配器。

**要点**：

- 现状：端口定义在 `kortex-api dispatch/api/DispatchPorts.kt`；kortex-dispatch `infra/DispatchPortDefaults.kt` 以 stub 落池（`@ConditionalOnMissingBean`）；流程域任务面（kx_flow_task + 任务命令）切片 D 已落码——真实适配器落 **kortex-flow**（任务面所有方），经 kortex-app 装配顶掉 stub（WorkOrderDispatchBridge 同款装配先例）。
- 七方法逐个真实化：setVariables / **addCandidatesIfUnclaimed**（管道唯一任务写回命令——原子「未签收校验 + 写回」，认领模型原语）/ addCandidateUser / addCandidateGroup / removeCandidateUser（转单/交接收口旧候选，幂等静默）/ setAssignee（指派模型例外通道——转单/交接班重派/AI 改派）/ getTask 复核。
- 写回四通道（D23）链路核验：①流程变量 ②候选人/候选组（上述②通道）③ `dispatch.completed` 出箱 ④ `dispatch.cc`——③④ N1 批已实发，本批断言四通道端到端完整。
- 守卫语义保持：TASK_CLAIMED（已签收拒写 → claimedSkip 注记 + 通道跳过）/ 写回失败 → WRITE_BACK_FAILED 注记不阻塞（未分配队列语义）。
- 可选增补（§2.7 已裁定采纳，随本批评估）：`POST /dispatch/tasks/{taskId}/assign` 转单/人工指派操作面契约（spec-first + oasdiff 基线重钉）+ MANUAL_TRANSFER/MANUAL_ASSIGN/MANUAL_REASSIGN 决策行 trigger_type。
- IT 换真：B-core 以端口替身先行的用例（写回失败 / TASK_CLAIMED 守卫）增 dispatch → kx_flow_task 真实链 IT。
- 参考：`docs/design/分派域核心设计.md` §2.1（七方法）、§2.4-4（指派/认领双模型）、§2.4.6（写回四通道）。

**验收**：真实链 IT 绿；kortex-dispatch kover 双百零钉版基线不降；`./gradlew build` 绿；若增契约端点则 oasdiff 零 ERR + contract-baseline 重钉。

## 5. 全局视觉修正（按钮/文字尺寸 + 块颜色/内边距） ✅

**目标**：全站视觉对齐 UI 规范；先截图分析，后批量修正。覆盖含任务 3 新落管理页在内的全部存量页面收口。

**要点**：

- 第一步：对主要页面截图存档（修前/修后对照是交付物之一），对照 `docs/design/UI风格与布局规范.md` §1 token 值表列偏差清单（字号、色值、内边距、圆角）。
- 修正面：按钮/文字普遍偏小 → 回归 token 正常档；块颜色与内边距错乱 → 按 §1 值表 + §7 组件基线修正。
- StyleX 纪律：样式一律 `stylex.create` 字面量内联（跨文件常量导入只认 `*.stylex` 主题文件）；token 取值唯一出处 = §1 值表。

**验收**：偏差清单逐条闭环；前后截图对照齐全；`pnpm gate` 全绿。

## 6. WB5 工单详情页（前端） ✅

**目标**：工单详情页落地，消费既有后端详情聚合（纯前端任务）。

**要点**：

- 数据源 = `openapi/runtime.yaml` `GET /form-data` 详情聚合（FormDataDetail 六段：order / formData / renderPackage / deadline / operations / flow），类型走 `packages/api-client/src/gen/runtime.d.ts`。
- renderPackage 段复用 `@kortex/form-runtime` DynamicForm 渲染；只读/可操作形态按 operations 三键决定。
- deadline 段呈现 deadlineMark 四态（含 slaDegraded 降级态）；flow 段端口缺位 null 要有空态呈现。
- 路由落位遵守任务 1 的「列表 → 详情」结构；入口从数据查询列表、我发起等列表页接入。
- 参考 `docs/design/工单工作台读面核心设计.md` §5-3。

**验收**：详情页六段完整呈现；vitest + stubFetch 组件测试；`pnpm gate` 全绿。

## 7. 组织与人员模块前端（排班暂不实现） ✅

**目标**：人员组织域管理面前端全量（后端 W0–W3 已就绪，纯前端消费）。

**要点**：

- 契约 = `openapi/workforce.yaml`（36 path），类型 `packages/api-client/src/gen/workforce.d.ts`。
- 页面族：组织树管理（含 move 子树守卫 40910 报错回显）、班组管理、人员清单 + 详情（五面聚合/画像/roleNames）、角色管理、代理配置（区间互斥 42201 报错回显）、负载快照查询。
- 排班 / 值班（RosterView）页面不做；详情缺排班数据时按 RosterViewStub 语义呈现空态。
- 参考 `docs/design/人员组织域核心设计.md`；路由遵守任务 1 结构。

**验收**：页面族全量可操作（CRUD + 树操作）；错误信封字段级回显；vitest 覆盖核心组件；`pnpm gate` 全绿。

> 注：任务 6 / 7 互不依赖，可并行派遣。

## 8. SLA 功能（拆两条，8b 范围待裁定） ✅（8a）

**8a SLA 前端管理页**（后端 S0–S2 已就绪，纯前端）：

- 策略 CRUD（CAS 乐观锁，40994/40955 冲突回显）、升级链 CRUD（≤20 档编辑器）、执行记录查询、工单时限详情（404 口径挂账项随本批联裁）。
- 契约 = `openapi/sla.yaml`（14 path）；designer 存储卡 PublishConfigView 的 slaKey/escalationKey 下拉数据源接本管理页资产。
- 验收：策略/链全 CRUD 可用；`pnpm gate` 全绿。

**8b SLA 后端 S3/S4/S6** ✅（2026-11-21——范围勾稽后按设计权威落码：S3 全量 / S4 DOC+TASK 轮全量 / S6 SLA 侧〔流程域事件发射缺口挂账〕+ ⑤ 首响越限段清偿，详见 SLA域核心设计 §11）：

- S3 人工催办（kx_urge_record + UrgeRecipientPort + 40975/40950）/ S4 升级链执行（kx_escalation_execution + 防风暴四件套）/ S6 TTO。
- 实现前先在 SLA 域文档勾稽范围，契约先行 + oasdiff 门禁。

## 9. 通知功能（N2–N5；N1 出箱已就绪） ✅

> 建议拆两个会话：9a 后端（N2–N4）先行，9b 前端（N5）随后；9b 深链依赖任务 6（WB5 详情页）。9a 为大后端批但不依赖任何前端项，可在任意时段提前并行派遣。

**9a 后端（N2–N4，kortex-message 增量）**：

- N2 规则/模板 + 匹配：kx_msg_rule / kx_msg_template CRUD + 发布锁版本 + 启停；RuleMatcher（condition_script 走 QuickJS 100ms，异常 = fail-closed 不匹配 + WARN，kortex-script 已就绪）；RecipientResolver 六类接收人；TemplateRenderer（renderStrict → 渠道默认模板 → 原文三级兜底）；**预置种子 17 规则 + 17 模板全量一次落齐**（业务键幂等 ON CONFLICT DO NOTHING；事件源缺位 = 零触发休眠；催办/超时族缺省 MERGE 5min）；DomainCache 缓存。
- N3 投递管道 + 站内信：kx_outbox_message 状态机 + SKIP LOCKED 双投递器拾取 + 认领租约心跳/悬挂回收 + 退避/死信（人工重发 UPSERT 不撞唯一键）+ MERGE 合并窗口 + InSiteChannelAdapter + kx_notification + 消费面端点族（列表/未读数/已读/批量 ≤200/read-all/深链 jump-target）+ send_log。
- N4 管理端 + 留存：审计三段查询、死信重发/丢弃/导出 CSV、stats 11 字段摘要、渠道健康检查 + test-send、MessageRetentionScheduler（审计三段同批时间窗清理）。
- 契约：`openapi/message.yaml` 当前不存在——管理面 + 消费面端点 spec-first 新增（oasdiff 基线重钉）。
- IT 对照消息域文档 §5 展开表：N2 匹配矩阵/发布锁回退/渲染兜底/**注册表 ↔ 实发对账断言**（§11-10 清偿）/种子幂等；N3 并发竞态/MERGE/幂等/越权 40406 同码/不阻塞业务流程；N4 死信重发保留 unique_id/清理批次边界。

**9b 前端（N5）**：

- 六页（规则/模板/渠道/审计/统计/死信）+ 通知中心 `/messages` + AppShell 未读角标（unread-count refetchInterval 轮询）+ 深链跳转（jump-target → 工单详情路由）。
- vitest 组件测试（规则编辑器判别渲染/状态机视图/深链解析）+ `pnpm gate` 全绿。
- 参考：`docs/design/消息通知域核心设计.md` §4（页面清单）/ §5（N 批次表 + IT 展开表）。

## 10. BPMN 画布移植（自原 Kortex） ✅

**目标**：流程画布可用——从原仓移植 bpmn-js 画布，接入业务建模工作台。

**要点**：

- 源 = `/Users/yidafu/github/Kortex`（**只读取材，勿改动原仓**）；取其 bpmn-js 封装，建模器/属性面板按需裁剪。
- 技术形态：bpmn-js 为命令式组件 → React 19 桥接组件（mount/dispose 生命周期、外部 XML 进、变更回调出）；落位 `packages/bpmn`（包结构规范 §3.3 已登记）作 mount 边界，apps/web 消费。
- 接入点 = `/design/modeling/$typeCode` 流程画布区（现占位）+ 流程设计器画布页；会话上下文条遵守 R14-i（返回工作台 + 迷你步骤条）。
- 数据链：画布产出 BPMN XML → 流程定义端点（design.yaml 19 flow path）保存/发布；发布侧 IR 编译链（kortex-flow-compiler）已就绪不改动。
- V17 dev 门控审批种子（std-approval 模板）作画布加载验证样本。

**验收**：画布加载 / 编辑 / 保存 std-approval 模板 BPMN XML 往返成功；`pnpm gate` 全绿；产物冒烟不破。

## 11. 中后置审批 P0-1（办结/终止/报备审核、会签） ✅

**目标**：补中后置审批闸 + 会签能力（分期裁定挂二期项，全单最重，压轴）。

**要点**：

- **先设计后落码**：审批闸迁移路径（工单办结/终止/报备动作 → 审批实例承载）+ 会签执行语义（流程引擎并行网关/多实例；内核已有执行树 + join 记账基础），产出设计补全稿评审通过再动码。
- 参考：`docs/design/流程域核心设计.md`、`表单域核心设计.md` §4.11、工单中心配置文档 P0 缺口节、`testcases/`。
- 后端契约新增走 spec-first + oasdiff 门禁；迁移版本号顺延现有 V 序列。

**验收**：设计补全稿评审通过；全链 E2E 扩含中后置审批 / 会签支路并绿；双链门禁全绿。
