# SLA 域核心设计 —— 原仓 M07 时限双时钟 + M08 催办/升级链的 Kortex2 重新设计

- 状态：**提案（评审稿）**；变更史与裁定记录 → [SLA域核心设计-归档.md](archive/SLA域核心设计-归档.md)（2026-11-08 归档）。
- 范围：原仓 `modules/kortex-runtime` 的 SLA 面 = workorder SLA 子域（M07 §3.4-3.7 表模型 / §4.8 截止扫描 / §4.9 延期 / §4.12 双时钟）+ runtime 催办/升级链子域（M08 §4.6 催办 / §4.12 节点超时 / §4.14 升级链）+ 契约（workorder.yaml SLA 段 + runtime.yaml 催办/升级链段）+ 前端（sla-policies / escalation-policies 两配置页 + 时限展示组件族 + i18n）。**不含**：流程编排（M08 编排器——表单域 §4.1 裁定 R1 已不迁移）、~~节点超时 8.2.5 与节点级配置~~（**2026-11-15 裁定已纳入范围**：节点停留超时 = kx_sla_node_binding 绑定 + 扫描⑤ 段，§2.4 修订行/§2.3.10；原「无节点本体不迁移」废止）、消息投递（M10 预置规则）、治理报表（M12 §4.10-4.11）、h5 端（Kortex2 前端无 h5 app）。
- 口径：**行为对齐原仓冻结基线（tech M07/M08 + 决策 D10/D16/D26/D27，另涉 D29/D39），结构按 Kortex2 技术栈与模块解耦裁定重组**。行为锚点 = 原仓 file:line + M07/M08/decisions 章节；每条优化标注原仓痛点证据（§6）。
- 与他文关系：表单域核心设计 §4（去流程化裁定 R1-R3）的 SLA 侧展开与时钟挂接承接；分派域 §3/§7-5（升级链联动、延期审批人）的落位方；人员组织域 §2.1（五端口）与 §7-3（排班族缺位期）的消费方。模式纪律（防过度清单、痛点证据门槛）同口径遵守。**2026-11-06 用户裁定 R4（表单域 §4.9）影响本文**：deadline_at 权威列上移 `kx_work_order` 主表、普适延期状态机归属表单运行态——本文 §2.2 extension/ 子域与 §2.3 kx_wo_deadline 行须随修订对齐（边界 = 表单域 §4.9.3），随本文评审一并定稿（§7-10）。

## 1 原仓基线摘要（冻结行为基线，重写取材面）

### 1.1 规模与结构

| 面       | 规模（掘取实测）                                                                                                                                                                                                      | 出处                                             |
| -------- | --------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- | ------------------------------------------------ |
| 后端     | workorder SLA 子域：core/sla 7 文件 987 + infra/sla 11 文件 1,258 + web 52；runtime 子域：core/task Urge 族 5 文件 330 + core/escalation 9 文件 1,077 + infra/escalation 13 文件 1,573 + web 67                       | modules/kortex-runtime（子域分布见 §8 覆盖矩阵） |
| domain   | SlaTables 231（三张 SLA 表）+ EscalationTables 75 + TaskTables 95（含催办频控）+ SlaRepositories 428 + DeadlineRepository 236 + EscalationRepositories 309（SLA 面归属，共享文件按面计）                              | 同上 domain/                                     |
| 契约     | workorder.yaml：/sla-policies CRUD + /work-orders/{bk}/deadline + /task-deadlines；runtime.yaml：op=URGE + /escalation-policies CRUD + /escalation-executions + 待办 deadlineFilter/sort=DEADLINE                     | openapi/{workorder,runtime}.yaml                 |
| 前端     | sla-policies 页 8 文件 ~1,099 行 + escalation-policies 页 7 文件 ~1,371 行 + 运行态展示组件族（deadline-view 纯函数 + sla-clock-card + DeadlineCell 等 ~10 文件）+ i18n sla.\* 66 / escalation.\* 91 条（双语言对称） | apps/web、packages/i18n                          |
| 测试     | SLA 专项 ~6,300 行 / 59+ @Test（SlaEscalationIT 830/14、ScanPaginationIT 473/6、UrgeServiceTest 311/6、EscalationSpecCodecTest 259/10、BusinessCalendarTest 178/8 等）                                                | kortex-app/runtime、kortex-runtime               |
| 权威文档 | tech M07 §3.4-3.6/§4.8/§4.9/§4.12 + tech M08 §4.6/§4.12/§4.14 + 决策 D10（截止时间=业务属性，不用引擎定时器）/ D16（urge-recipient、timeout-action SPI）/ D26（双时钟）/ D27（升级链）                                | docs/（随 S0 掘取入本仓 docs/ 存档）             |

表模型七张：`kx_wo_deadline`（TTR 工单截止，business_key UQ 单行复活制）、`kx_sla_policy`（策略资产）、`kx_task_deadline`（TTO 任务时钟，口径快照）、`kx_escalation_policy`（升级链，tiers_json ≤20 档）、`kx_escalation_execution`（档位执行记录，只追加）、`kx_task_urge_record`（催办频控，task+recipient UQ）、`kx_wo_extension`（延期申请，同单至多一条 PENDING = 部分唯一索引）。

### 1.2 核心行为（对齐锚点，Kortex2 逐条继承）

1. **双时钟（D26）**：TTR 解决时限 = 工单级 `kx_wo_deadline` 每单一行（绝对时点来自表单 `semanticRole=="deadline"` 字段提取 `WorkorderWriteService.kt:567-581`，过去时刻拒绝；DURATION 型自发起工作时长）；TTO 签收时限 = 任务级 `kx_task_deadline` 每任务一行，引擎事件驱动起算/止表（`TaskDeadlineClockConsumer.kt:37-293` 订阅 9 类事件；创建即指派/加签子任务不起算；**tto_type/tto_value 起算时口径快照锁定，策略后续变更不影响在途**，SlaRepositories.kt:171-194）。deadline_at 全链唯一两写入口 = 发起建行/复活 + 延期批准（M07 裁决 R3）。策略只挂流程级（flowConfig.sla_key 随发布快照 → 发起同事务 bindSlaKey），缺省无 SLA 退化（`SlaPolicyService.resolveEnabled` :205）；优先级不参与时限计算（grep 零命中，只是 CHANGE_PRIORITY 动作的写目标）。
2. **业务日历（`BusinessCalendar.kt`，190 行）**：工作日 = RosterViewApi.dateType ∈ {WORKDAY, ADJUSTED_WORKDAY}，契约缺席回落周一~五；工作窗口平台键 `sla.calendar`（HH:mm-HH:mm 多段，缺省 09:00-18:00，任一段非法整体回退）；`workingMillisBetween` 按日迭代求重叠毫秒，**截断上限 3660 自然日防死循环**；`advanceWorking` 沿日历前推达阈值时刻。**仅 DURATION 型走日历；AT 口径（起算日 HH:mm）、TTR 绝对时点、停留阈值、节点超时均自然时间**。
3. **检测 = 分钟级轮询 + CAS 落标 + 确定性 event_id**（无延时队列）：四个扫描器——① DeadlineScanner（催办/超期，Quartz cron 缺省每分钟 `DeadlineScanner.kt:48-249`）：催办谓词 `deadline_at ∈ [now, now+提前量]`（缺省 60min）∧ `urge_deadline_at IS NULL OR <> deadline_at`（**一次截止值只催一次，延期批准后随新值自然重新武装**），`markUrged` 列间赋值原子占用；超期 `deadline_at < now ∧ overdue_at IS NULL` → markOverdue 一次；② SlaScanScheduler（TTO/TTR 越限 + 止表兜底，530 行）：每轮三段独立 runCatching，RUNNING 行按 **id 游标分页推进防恒窗口头饿死**（ScanPaginationIT 专项），挂起行跳过不落标；止表兜底 = RUNNING 行 ∖ 活动任务集差集 + **止表前活体复查防快照窗口竞态误止表**（:409-412）；结论 `escalated_at 非空恒 OVERDUE`；③ EscalationScanScheduler（升级链，§1.2-5）；④ TimeoutScanScheduler（节点超时 8.2.5，@Scheduled 60s，自然时间，自动动作熔断：同实例同节点上限 3 次，流程变量计数，达限转人工 + AUTO_ACTION_FUSE 留痕）。event_id = sha256(业务键|口径|类型)（精确式 = §2.5.1 两族：① 催办/超期族 sha256(businessKey|deadlineAt|eventType) 全长〔DeadlineScanner.kt:193-202〕、③ TTO/TTR 越限族 sha256("sla|key|eventType").take(32)〔SlaScanScheduler.kt:483-491〕——本处为两式统称，精确口径以 §2.5.1 为准）入 outbox UQ 多实例防重。
4. **催办两条独立通道**：人工（实例操作 op=URGE，`UrgeService.kt:33-261`）——身份守卫（发起人 ∪ 流程管理员）、**逐接收人频控**（条件 UPDATE `last_urge_time < now-窗口` 先行、影响行数=放行、行不存在 INSERT、UQ 兜底，窗口缺省 240min，`RuntimeRepositories.kt:86-139`）、**全部接收人频控命中 → 40975 URGE_THROTTLED 显式拒绝不静默**；接收人 = `urge-recipient` SPI（D16）解析器并集，异常/空回退任务态语义（待签收=全体候选人 / 已签收=处理人 / 委托中=受托人+owner）。自动催办走扫描器（截止值防重），不经人工通道。
5. **逐级升级链（D27，`EscalationScanScheduler.kt:102-677` + `EscalationActionExecutor.kt`）**：档位 = 触发条件（TTO_BREACH/TTR_BREACH/TASK_DWELL/DOC_DWELL，停留阈值为自然时间）× 动作 × 目标（ROLE/ORG/SUPERVISOR〔N 级，相对 INITIATOR/CURRENT_HANDLER〕/REGION\|COMPANY_DISPATCH_CENTER）× threshold × actionParams × repeatIntervalMinutes，档位 ≤20；**链解析三级优先**（节点级 `kortex:timeout@escalationKey` → SLA 绑定链〔策略启用 ∧ ttoBreachAction=ESCALATION ∧ escalationKey 非空〕→ 流程级 flowConfig.escalationKey），轮内记忆化。**防风暴四件套**：同对象相邻档位间隔 < minGap（链级覆盖，平台键缺省 15min）→ 本轮停止**阶梯不跃迁**；REMIND/NOTIFY 按 repeat-interval 窗口重发（tier→链→平台键缺省 240min 三级）；单轮动作预算缺省 200；同（对象×档位）终态 SUCCESS/SKIPPED 消耗、FAILED 下轮重试。执行经 64 条带 ReentrantLock 串行化 + 锁内终态复查，动作+执行记录同事务，异常独立短事务落 FAILED 不阻塞其余对象。
6. **动作内置七键**（∪ 小写插件键 timeout-action SPI）：REMIND/NOTIFY（`escalation.tier.fired` 事件入箱，M10 预置规则投递）/ AUTO_ASSIGN（复用 M06 管道 `DispatchPipelineApi.resolve(triggerType=ESCALATION)`，未签收落 assignee、**已签收 SKIPPED 不自动改派**）/ RECALL_REDISPATCH（重走管道刷新候选不落 assignee）/ CHANGE_PRIORITY（工单 priority，缺省 URGENT）/ AUTO_APPROVE/AUTO_REJECT（CompleteOrchestrator SYSTEM 通道）/ MANUAL_QUEUE（ManualDecisionApi.record op=ESCALATION 入调度中心池）。TTO 越限直接动作经 `TtoBreachActionConsumer`（订阅 sla.tto.breach，仅 AUTO_ASSIGN/RECALL_REDISPATCH 走程序动作，M07 扫描器不持分派依赖）。目标解析：SUPERVISOR = 主体主属组织沿行政父链第 N 级负责人（**负责人=本人上溯一级防自批**，空位续上溯至根）；调度中心 = 组织 dispatch_center_actor（缺位回退组织负责人）。
7. **延期（`ExtensionService.kt:34-317`）**：状态机 PENDING→APPROVED/REJECTED/WITHDRAWN；同 business_key 至多一条 PENDING（部分唯一索引）；create 权威复核（新截止 > 原值；已超期须晚于 now）+ 审批人解析固化（规则键 flowConfig.extension_dispatch_rule_key，缺省=当前处置人直属上级防自批，失败透传 DSP_\* 阻断）；approve → updateDeadline（**deadline_at 第二写入口**，催办标记随新值重新武装）。
8. **SLA 策略资产（`SlaPolicyService.kt:34-269`）**：CRUD + 启停，乐观锁 CAS（0 行 40994）、键冲突 40993；口径校验 SlaSpecValidator（TTO: DURATION/AT；TTR: ABSOLUTE/DURATION）；`pause.suspended` 恒 true 构造期拒绝（实例挂起恒暂停守卫归一）；内容变更实时生效（不进版本三元组）；停用/缺位 = null 无 SLA 退化。
9. **暂停语义分层**：实例挂起恒暂停（TTO 精确累计暂停工作时长——resume 时 CAS paused_at=期望值 + workingMillisBetween 折算，`TaskDeadlineClockConsumer.kt:225-235`；TTR-ABSOLUTE 挂起跳过判定不落标）；委托/等待按策略 pause_config 计时或缺省计时。

### 1.3 邻域耦合度（实测）

- 引擎：经 `ProcessEngineFacade` 6 方法（activeTasks/getTask/allActiveTasks/setAssignee/setVariables，防 M07↔M08 循环依赖 R4/R5）；TTO 时钟事件源 = Flowable 9 类引擎事件（KEventSubscriber 持久化分发档，D39 游标 + 死信重试）。
- workforce：RosterViewApi（日历 dateType）、OrgQueryApi/PersonProfileApi（升级目标解析）。
- dispatch：DispatchPipelineApi（AUTO_ASSIGN/RECALL_REDISPATCH）、ManualDecisionApi（MANUAL_QUEUE）、ExtensionApproverApi（延期审批人）。
- process：ProcessPublishApi（发布快照 slaKey/escalationKey 载体）、NodeRuntimeConfigApi（节点超时配置，不回解析 XML）。
- message/M09/治理：OutboxPublisher（全部事件副作用）、AuditRecorder（配置/操作留痕）、M12 报表消费 EscalationReportStatsApi。**R18 登记违规在案**：CHANGE_PRIORITY 跨域直连 workorder 仓储（M08 §11 :636 待整改）。

## 2 Kortex2 域设计

**运行规模假设（口径出处 = AGENTS.md 项目定位）消费结论**：日增 1-2 万单、告警风暴突发为主——`kx_wo_deadline` 日增同量级、在途窗口（单据生命周期数日）内 5-10 万行；扫描候选集**不以在途总量为上界**：①② 段谓词走 `idx(status, doc_status, deadline_at)` 索引，③ 段 DURATION 分支经 `next_due_at` 反解预滤（§2.3.2/§2.5.1 段③）把候选集压回「本分钟真正可能越限」的行——**候选集 = 每分钟越限行数（非在途总量）**，批 200 + 游标 50 页上限（每轮复位）下分钟级轮询压力可承载；越限检测延迟 = 扫描周期（分钟级，原仓同口径，告警类时效场景接受度由业务验收）。`kx_escalation_execution` 只追加：风暴批量越限 × 档位数，年量级百万行——按月分区/归档后置，随量触发（分派域决策表同款口径）。升级链单轮预算 200 × 风暴积压逐轮消化，预算值可配并纳入压测（§7-8）。

### 2.1 模块与端口总图（核心结构裁定）

原仓 SLA 横跨 kortex-runtime 两包域（workorder sla + runtime urge/escalation）是演进遗迹；Kortex2 收口独立域模块 **`modules/kortex-sla`**（包基 `dev.yidafu.kortex.sla`），单向依赖 `{kortex-api, kortex-common, kortex-bom}`。原仓「SLA 是 M07 工单域的附属面 + M08 运行时的催办/升级面」在 Kortex2 升为**以 businessKey 单据为锚的独立时钟域**——无引擎、无实例、无任务面环境下可独立运行（端口缺位降级，与分派域「能力缺位即既有降级路径」同构）：

```mermaid
flowchart TD
  SLA["modules/kortex-sla"]

  subgraph ENTRY["入口两族"]
    direction TB
    E1["① 同事务直调（调用方事务内，表单运行态编排）<br/>SlaDocumentClockPort.onCreated(businessKey, deadlineAt, slaKey, documentStatus)<br/>——创建单据步序「截止时间提取」承接；.onConcluded(businessKey, conclusion)——终态止表（扫描兜底双保险）"]
    E2["② 扫描驱动（@Scheduled 自持节奏，CAS 落标幂等）<br/>DeadlineScanScheduler（单据时钟四段）/ EscalationScanScheduler（升级链）+ 人工催办端点"]
  end

  subgraph TAKE["消费端口（接口落 kortex-api，SLA 域只依赖接口）"]
    direction TB
    T1["RosterViewApi / OrgQueryApi / PersonProfileApi<br/>日历 dateType + 升级目标解析（人员组织域供给，同名同语义；<br/>RosterView 缺位供给期日历回落周一~五，§2.4）"]
    T2["DispatchPipelineApi：AUTO_ASSIGN / RECALL_REDISPATCH<br/>（TriggerType.ESCALATION，分派域端口）"]
    T3["ManualCorrectionService 同族端口<br/>MANUAL_QUEUE 决策行（MANUAL_*，分派域）"]
    T4["ExtensionApproverApi：延期审批人解析<br/>（分派域预留契约，本文 S5 消费——关闭分派域 §7-5 该条目）"]
    T5["DocumentPriorityPort：CHANGE_PRIORITY 写回<br/>（表单运行态实现——原仓 R18 违规直连的端口化整改）"]
    T6["TaskLifecycleEventPort + TaskQueryPort<br/>任务生命周期事件与活动任务集（实现 = 装配层任务面〔TaskAssignmentPort 的独立任务表实现〕供给；<br/>早期无任务面 → TTO 时钟缺位降级，§7-2——已裁定（2026-11-07 联裁）：供给方 = 流程域任务命令经平台 outbox<br/>发布任务生命周期事件（§7-12））"]
    T7["UrgeRecipientPort：催办接收人<br/>（缺省实现 = 分派决策行 final_assignee_keys 回查适配器，装配层供给；<br/>任务面落地后换真实供给；urge-recipient SPI 并集语义保留）"]
    T8["SlaEventPublisher：事件出站<br/>（默认 Spring 事件 afterCommit 尽力而为档，与 DispatchEventPublisher / WorkforceEventPublisher<br/>同批语义；outbox 档随消息需求）"]
    T1 ~~~ T2 ~~~ T3 ~~~ T4 ~~~ T5 ~~~ T6 ~~~ T7 ~~~ T8
  end

  OUT["产出：kx_wo_deadline / kx_task_deadline 时钟行 + kx_escalation_execution 留痕<br/>+ 事件族 + 时限投影"]
  DOWN["消费方：SlaProjectionPort（deadlineFilter UPCOMING / BREACHED / OVERDUE<br/>+ deadlineMark 投影，供给表单运行态单据列表 / 工作台查询；任务级投影段随任务面）"]
  KAPI["kortex-api（生成契约 + 跨域端口接口）"]
  COMMON["kortex-common"]
  BOM["kortex-bom"]

  SLA -.->|"依赖"| KAPI
  SLA -.-> COMMON
  SLA -.-> BOM
  SLA --> ENTRY
  ENTRY -.-> TAKE
  ENTRY --> OUT
  OUT --> DOWN
```

依赖方向合规：sla → {kortex-api, kortex-common} 单向；不依赖表单域/分派域/人员组织域实现；端口实现一律装配层或测试侧注入。

### 2.2 包结构（子域优先，承分派域/人员组织域形态）

```
dev.yidafu.kortex.sla
├── policy/      # core（SlaPolicyService CRUD/启停/口径校验/resolveEnabled + EscalationPolicyService
│                #   CRUD/档位校验 ≤20）、domain（kx_sla_policy / kx_escalation_policy 表+仓）、
│                #   web（两控制器 + mapper/）
├── clock/       # core（BusinessCalendar 纯函数〔缺位回落/窗口回退/3660 截断〕+ DeadlineService
│                #   〔TTR 建行/复活/止表〕+ TaskClockService〔TTO 起算/止表/暂停折算，随 S6〕）、
│                #   domain（kx_wo_deadline / kx_task_deadline 表+仓）
├── urge/        # core（UrgeService 频控/身份守卫 + UrgeRecipientResolver SPI 装配）、
│                #   domain（kx_urge_record 表+仓）、web（催办端点）
├── escalation/  # core（EscalationTargetResolver + EscalationActionExecutor + 执行查询）、
│                #   domain（kx_escalation_execution 表+仓，只追加）、web（执行记录查询）
├── extension/   # core（ExtensionService 状态机/审批人解析/updateDeadline）、
│                #   domain（kx_wo_extension 表+仓）、web（延期端点族）
├── core/        # SlaFacade / SlaEvents 常量对象 / SlaClockConfigCarrier 等 JSONB 载体 / 端口缺省实现
└── infra/       # DeadlineScanScheduler（四段）/ EscalationScanScheduler /
                 # TtoBreachActionListener（越限直接动作，事件监听换轨）/ SlaRegistrar（SPI 装配）
```

与原仓差异：无 db/ 包（Exposed Migrations，Table 对象即 schema 权威源，SQL 落 kortex-app/migrations/）；四扫描器收口为两扫描器（§6-2）；TtoBreachActionConsumer 的 KEventSubscriber 持久化分发档换轨为域内事件监听（§6-8）。R4 修订注记（§7-10）：extension/ 子域（状态机 + kx_wo_extension + 延期端点族）移交表单运行态 kortex-runtime（表单域 §4.9.2）——上方包树行保留示移交前形态，落码时本域侧不建该子域；本域转消费方（延期批准后催办重臂经 `SlaDocumentClockPort.onDeadlineExtended`，审批人解析端口消费随表单域 §4.9.2 归分派域供给）。

### 2.3 数据模型（8 张表 = 7 张对齐原仓 + 1 张 Kortex2 新增〔2026-11-15 节点级规则裁定〕，列集 1:1 对齐原仓，此处只记 Kortex2 差异）

审计四件套 + tenant_id 预留 + timestamptz（D42）；JSONB 载体一律 kotlinx @Serializable 强类型（SlaClockConfig/PauseConfig/EscalationTiers Carrier，禁 String/Map 裸承载）；迁移走 Exposed Migrations diff → 人工审核 → 薄 runner。

| 表                      | Kortex2 差异与要点                                                                                                                                                                                                                                                                                                                                                                   |
| ----------------------- | ------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------ |
| kx_wo_deadline          | 单行复活制（business_key UQ，重新发起复活）/ urge_deadline_at 截止值防重 / overdue_at / escalated_at / **next_due_at（新增——DURATION 预滤上界，2026-11-07 评审修复批已裁定）** / sla_key / suspended / conclusion + 四索引对齐原仓；**doc_status 值域去流程化**——原仓缺省「审批中」是流程态投影，Kortex2 对齐表单域 §4.11.4 六态（2026-11-07 R11 定值域，S2 落码直接引用，不再悬置） |
| kx_sla_policy           | sla_key UQ / tto_config / ttr_config / calendar_key / pause_config / tto_breach_action / **escalation_key 绑定**；停用/缺位 = resolveEnabled 返回 null 无 SLA 退化                                                                                                                                                                                                                   |
| kx_task_deadline        | task_id UQ / tto_type+tto_value 口径快照锁定 / remind_count / paused_total_ms / status RUNNING·STOPPED；**随 S6 落地**（无任务面不起表）                                                                                                                                                                                                                                             |
| kx_escalation_policy    | escalation_key UQ / tiers_json（有序档位 ≤20，强类型）/ min_gap_minutes / repeat_interval_minutes（空取配置键缺省）                                                                                                                                                                                                                                                                  |
| kx_escalation_execution | 只追加；idx(escalation_key, object_key, tier_index, status) + 时间索引；object_type 收窄 DOC/TASK；分区/归档后置                                                                                                                                                                                                                                                                     |
| kx_urge_record          | 原表名 kx_task_urge_record → **kx_urge_record**：频控键 task_id → **business_key**（催办对象换轨单据，§2.4）；UQ(business_key, recipient_actor_key) + last_urge_time/urge_count；频控 = 条件 UPDATE 先行语义不变                                                                                                                                                                     |
| kx_wo_extension         | PENDING 唯一 = **PG 部分唯一索引人工补段**（Exposed DSL 超表达面，人员组织域 §2.3 同款纪律）；approver 解析结果固化列对齐                                                                                                                                                                                                                                                            |
| **kx_sla_node_binding** | **Kortex2 新增（2026-11-15 裁定，非原仓表——原仓为 BPMN 节点扩展声明，无表）**：UQ(process_def_key, node_key) / dwell_duration ISO-8601 / escalation_key 可空引用 / 完整列集见 §2.3.10；停用/缺位 = 节点无停留规则零影响（扫描谓词不在场即跳过）                                                                                                                                      |

上表保留作差异速览；以下 2.3.1–2.3.9 内联**完整列集**（落码评审与迁移 SQL 人工审核的依据；列集对齐原仓实码 SlaTables.kt / EscalationTables.kt / TaskTables.kt / WorkorderTables.kt 与 Liquibase changelog WorkorderChangelog.kt:126-393 / RuntimeChangelog.kt:56-90 双源核对，Kortex2 差异以「删/改/新增」注记直接落在行上）。

#### 2.3.1 通用列定式（下列各表不重复列示）

- `id` bigint PK 自增；`tenant_id` varchar(32) NOT NULL DEFAULT 'DEFAULT'（多租户预留位——AGENTS.md 运行规模假设单租户、分库分表不做）。
- 审计四件套 create_by varchar(64) / create_time timestamptz / update_by / update_time NOT NULL（kortex-common AuditColumns 混入；时间列恒 timestamptz，D42）。
- **只追加表不带 version_no**（kx_escalation_execution、kx_urge_record——原仓同口径：催办频控记录只追加豁免，窗口判定 = 条件 UPDATE 影响行数无乐观锁编辑语义，RuntimeChangelog.kt:75）；其余表 version_no bigint NOT NULL DEFAULT 0。
- 枚举列一律 varchar 无 CHECK（加值免 DDL，原仓同口径）；值域权威 = domain/table 就近 enum（表单域定式）。
- kx_wo_deadline.version_no 列在场但**更新不走版本 CAS**——扫描落标全走状态谓词 CAS（原仓实态 DeadlineRepository/SlaRepositories 全条件 UPDATE，零版本比较），列保留为对齐原仓结构。

#### 2.3.2 kx_wo_deadline 单据时钟投影行（changelog 0060-workorder-030 + D26 增列；SlaTables.kt:17-50）

| 列               | 类型        | 空  | 默认               | 语义 / Kortex2 差异                                                                                                                                                                                                                                                                                                                                                                                             |
| ---------------- | ----------- | --- | ------------------ | --------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| business_key     | varchar(64) | N   | —                  | uk_wo_deadline_business；单行复活制（重新发起 = UPDATE 原 INVALID 行复活 M-5，清上一轮催办/超期/结论/escalated 标记——DeadlineRepository.revive:104-127）                                                                                                                                                                                                                                                        |
| deadline_at      | timestamptz | Y   | NULL               | **改（R4）**：权威上移 `kx_work_order.deadline_at`（表单域 §4.9.1）；本列降位扫描投影副本——同步时点 = SlaDocumentClockPort.onCreated / onDeadlineExtended 端口同事务（表单域 §4.9.3），副本列 vs JOIN 下推物理形态随 §7-10 定；写入口两处语义不变（创建提取 / 延期批准，M07 裁决 R3）                                                                                                                           |
| doc_status       | varchar(16) | N   | 'PENDING_DISPATCH' | **改**：值域 = 表单域 §4.11.4 六态封闭集（PENDING_APPROVAL / PENDING_DISPATCH / PENDING_ACCEPT / PROCESSING / CLOSED / CANCELLED；2026-11-07 R11 定值域，取代「随 P6.4 定稿」悬置）；缺省 = PENDING_DISPATCH；「在途态」= 非 CLOSED ∧ 非 CANCELLED；扫描谓词随状态机取词，**到期超时不改工单状态**（overdue 仅投影/事件）                                                                                       |
| suspended        | int         | N   | 0                  | 挂起投影（状态回写同事务维护——原仓 StatusWritebackConsumer.kt:150-157 挂起/恢复回写；Kortex2 触发源随消费域引入，§2.4 换轨行：起步恒 0）                                                                                                                                                                                                                                                                        |
| urge_deadline_at | timestamptz | Y   | NULL               | 催办防重标记 = 已催办的截止值（markUrged 列间赋值原子占用——DeadlineRepository.kt:153-159；`urge_deadline_at <> deadline_at` 即未催/重臂，列间比较无时钟介入）                                                                                                                                                                                                                                                   |
| urged_at         | timestamptz | Y   | NULL               | 最近自动催办时刻（治理统计下推）                                                                                                                                                                                                                                                                                                                                                                                |
| overdue_at       | timestamptz | Y   | NULL               | 首次超期判定时刻（markOverdue CAS 一次——:161-174）                                                                                                                                                                                                                                                                                                                                                              |
| conclusion       | varchar(16) | Y   | NULL               | NONE / ON_TIME / OVERDUE（SlaConclusions 词表，SlaPolicyModels.kt:91-96；判定公式见 §2.4.1；统计域 SlaConclusionPort 消费行）                                                                                                                                                                                                                                                                                   |
| status           | varchar(16) | N   | 'ACTIVE'           | ACTIVE / INVALID（单据终态失效退出扫描；复活重置 ACTIVE）                                                                                                                                                                                                                                                                                                                                                       |
| sla_key          | varchar(64) | Y   | NULL               | D26 策略绑定（bindSlaKey 建行同事务落——SlaRepositories.kt:368-377；空 = 无 SLA 退化；绑定源 = §2.4 换轨行声明面）                                                                                                                                                                                                                                                                                               |
| escalated_at     | timestamptz | Y   | NULL               | TTR 越限「已升级」标记（markTtrEscalated CAS 一次——:353-366；复活复位；BREACHED 档位筛选 + 升级链 TTR_BREACH 档触发输入）                                                                                                                                                                                                                                                                                       |
| next_due_at      | timestamptz | Y   | NULL               | **新增（2026-11-07 评审修复批已裁定——预滤反解方案 a，否决持久游标表方案 b）**：DURATION 型预滤上界 = `advanceWorking(started_at, duration)` 反解的越限时刻（§2.5.1 段③）；仅 DURATION 行置值（ABSOLUTE/无 SLA 行恒 NULL——非 DURATION 行天然出窗，等价 `sla_mode='DURATION'` 模式预滤），建行绑定时落值、重臂/暂停恢复时重算；③ 段 DURATION 分支谓词 `next_due_at <= now` 走索引，候选集压回本分钟真正可能越限行 |
| version_no       | bigint      | N   | 0                  | 见 2.3.1（不走版本 CAS）                                                                                                                                                                                                                                                                                                                                                                                        |

索引（6 条，对齐 changelog :166-188）：uk_wo_deadline_business / idx_wo_deadline_scan(status, doc_status, deadline_at)〔催办 + 超期扫描主索引〕/ idx_wo_deadline_doc_overdue(doc_status, overdue_at) / idx_wo_deadline_conclusion_update(conclusion, update_time)〔治理统计下推——Kortex2 消费面 = 统计域 SlaConclusionPort〕/ idx_wo_deadline_urged_at(urged_at) / idx_wo_deadline_sla_scan(status, sla_key, escalated_at, next_due_at)〔TTR 越限扫描——尾列 next_due_at 为 2026-11-07 评审修复批新增（DURATION 分支上界预滤谓词承载，§2.5.1 段③）〕。**Kortex2 不另建 idx(deadline_at)**——R4 后主表 idx(deadline_at) 为列表到期筛选下推单源（表单域 §4.9.1 索引段），本表 deadline_at 仅作扫描谓词残余过滤（前缀索引已定位）。

#### 2.3.3 kx_sla_policy 策略资产（changelog 0060-workorder-055 + escalation_key 原 -062 补收口；SlaTables.kt:87-112）

| 列                | 类型         | 空  | 默认     | 语义 / Kortex2 差异                                                                                                                                               |
| ----------------- | ------------ | --- | -------- | ----------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| sla_key           | varchar(64)  | N   | —        | uk_sla_policy_key；格式 `^[A-Za-z0-9][A-Za-z0-9._-]{0,63}$`（SlaSpecValidator.validateKey，SlaPolicyModels.kt:128-136）；创建后不可改（PUT 路径与载荷一致性校验） |
| name              | varchar(128) | N   | —        | 显示名（非空校验 422 通用段）                                                                                                                                     |
| enabled           | int          | N   | 1        | 启停（停用 = resolveEnabled 返回 null 无 SLA 退化——SlaPolicyService.kt:203-205；在途时钟保留但不再推进越限）                                                      |
| tto_config        | jsonb        | N   | —        | TTO 口径（SlaClockSpecCarrier，§2.3.9；值域 DURATION/AT——validateTto 422，SlaPolicyModels.kt:100-114）                                                            |
| ttr_config        | jsonb        | N   | —        | TTR 口径（值域 ABSOLUTE〔缺省〕/DURATION——validateTtr :116-126）                                                                                                  |
| calendar_key      | varchar(64)  | Y   | NULL     | 日历引用（**无日历资产表**——原仓即无 kx_calendar 表；空 = 平台窗口键 + dateType 契约，§2.4.2；Kortex2 同形态不建资产表，防过度）                                  |
| pause_config      | jsonb        | N   | —        | 暂停规则（SlaPauseSpecCarrier；suspended 恒 true——服务层 pauseOf 归一在门口拒 false 422「资产毒化」修复语义保留，SlaPolicyService.kt:229-243）                    |
| tto_breach_action | varchar(32)  | N   | 'REMIND' | 四值域 REMIND/ESCALATION/AUTO_ASSIGN/RECALL_REDISPATCH（SlaTtoBreachActions.ALL，SlaPolicyModels.kt:67-89；ESCALATION 联动 escalationKey）                        |
| escalation_key    | varchar(64)  | Y   | NULL     | 绑定升级链键（空白归一 null——escalationKeyOf :250-254；存在性不在资产层强制：发布校验 + 运行期缺位跳过两级兜底，原仓同口径）                                      |
| description       | varchar(512) | Y   | NULL     | —                                                                                                                                                                 |
| version_no        | bigint       | N   | 0        | 乐观锁 CAS（update 按 id+version 条件，0 行 40994——SlaPolicyRepository.update:101-123；启停走先读后 CAS :126-141）                                                |

索引：uk_sla_policy_key。内容变更实时生效（不进版本三元组，D14 同口径）；删除 = 物理删（deleteWhere CAS——原仓同口径，无逻辑删列；删除后在途绑定退化为无 SLA 行为、引用不回溯改写）。

#### 2.3.4 kx_task_deadline 任务时钟行（changelog 0060-workorder-057；SlaTables.kt:151-185；**随 S6 落地——无任务面不起表**）

| 列                            | 类型                      | 空    | 默认           | 语义 / Kortex2 差异                                                                                                                                                            |
| ----------------------------- | ------------------------- | ----- | -------------- | ------------------------------------------------------------------------------------------------------------------------------------------------------------------------------ |
| task_id                       | varchar(64)               | N     | —              | uk_task_deadline_task（一任务一时钟生命周期）；insertStart 幂等 = 查空 + ON CONFLICT 回读（先查后插在事件并发重放下撞 UQ——集成门禁实证改形，SlaRepositories.kt:166-194）       |
| instance_id                   | varchar(64)               | N     | —              | 实例上下文（Kortex2 = 任务面上下文键，语义随 §7-12 联裁）                                                                                                                      |
| business_key                  | varchar(64)               | N     | —              | idx_task_deadline_business（按单据查时钟记录——task-deadlines 端点）                                                                                                            |
| node_key                      | varchar(64)               | Y     | NULL           | 节点锚（任务面批接入对齐）                                                                                                                                                     |
| sla_key                       | varchar(64)               | N     | —              | 起算时绑定策略键（NOT NULL——无 SLA 不起算）                                                                                                                                    |
| started_at                    | timestamptz               | N     | —              | 起算 = 任务创建进入待签收时刻（任务行创建真值）                                                                                                                                |
| signed_at / stopped_at        | timestamptz               | Y     | NULL           | 签收时点 / 止表时点（签收、完成、实例终结、兜底扫描观测时刻）                                                                                                                  |
| conclusion                    | varchar(16)               | Y     | NULL           | ON_TIME / OVERDUE / NONE（conclude 判定——escalated_at 非空恒 OVERDUE，TaskDeadlineClockConsumer.kt:237-258）                                                                   |
| escalated_at                  | timestamptz               | Y     | NULL           | TTO 越限标记（markEscalated CAS——status=RUNNING ∧ escalated_at IS NULL 双条件，SlaRepositories.kt:261-275）                                                                    |
| tto_type / tto_value          | varchar(16) / varchar(64) | N / N | 'DURATION' / — | **口径快照锁定**（DURATION=ISO-8601 工作时长 / AT=HH:mm）——起算时点落值，策略后续变更不影响在途时钟（D26④；TTO 缺省时长回落配置键 PT2H——TaskDeadlineClockConsumer.kt:260-262） |
| remind_count / last_remind_at | int / timestamptz         | N / Y | 0 / NULL       | REMIND 动作痕迹（markRemind 先读后写不参与幂等——幂等在事件/执行记录侧，:277-288）                                                                                              |
| paused_at / paused_total_ms   | timestamptz / bigint      | Y / N | NULL / 0       | 暂停投影（pause CAS paused_at IS NULL 置位；resume CAS paused_at=期望值 + 暂停工作时长累计归位——并发轮次防错账，:290-323）                                                     |
| status                        | varchar(16)               | N     | 'RUNNING'      | RUNNING / STOPPED（止表 CAS 条件）                                                                                                                                             |
| version_no                    | bigint                    | N     | 0              | 通用定式                                                                                                                                                                       |

索引（4 条）：uk_task_deadline_task / idx_task_deadline_scan(status, escalated_at)〔越限扫描〕/ idx_task_deadline_business(business_key) / idx_task_deadline_started(started_at)（D29 报表 TTO 起算窗口下推——Kortex2 消费面 = 统计域观测集 TTO 族，台账登记不落列）。

#### 2.3.5 kx_escalation_policy 升级链资产（changelog 0070-runtime-005；EscalationTables.kt:15-37）

| 列                      | 类型         | 空  | 默认 | 语义 / Kortex2 差异                                                                                                   |
| ----------------------- | ------------ | --- | ---- | --------------------------------------------------------------------------------------------------------------------- |
| escalation_key          | varchar(64)  | N   | —    | uk_escalation_policy_key；键格式同 §2.3.3（EscalationSpecCodec.validateKey）                                          |
| name                    | varchar(128) | N   | —    | 显示名                                                                                                                |
| enabled                 | int          | N   | 1    | 启停（停用 = 链不装载——扫描轮 listEnabledParsed 过滤）                                                                |
| tiers_json              | jsonb        | N   | —    | 有序档位 ≤20（EscalationTiersCarrier；数组序 = 执行序；空列表拒 / 超 20 拒 42278——EscalationPolicyModels.kt:151-164） |
| min_gap_minutes         | int          | Y   | NULL | 链级档位间隔下界覆盖（空 = 配置键缺省 15min）                                                                         |
| repeat_interval_minutes | int          | Y   | NULL | 链级重复提醒间隔缺省（空 = 配置键 240min；档位级 repeatIntervalMinutes 首选）                                         |
| description             | varchar(512) | Y   | NULL | —                                                                                                                     |
| version_no              | bigint       | N   | 0    | 乐观锁 CAS（40955）                                                                                                   |

索引：uk_escalation_policy_key。引用关系（策略绑定 / 表单组级声明）不落本表——引用随发布配置锁定（§2.4），删除后引用退化为不执行升级链（执行记录保留供查询）。

#### 2.3.6 kx_escalation_execution 档位执行记录（changelog 0070-runtime；EscalationTables.kt:40-75；只追加）

| 列             | 类型         | 空  | 默认 | 语义 / Kortex2 差异                                                                           |
| -------------- | ------------ | --- | ---- | --------------------------------------------------------------------------------------------- |
| escalation_key | varchar(64)  | N   | —    | 链锚（幂等谓词首列）                                                                          |
| object_type    | varchar(16)  | N   | —    | DOC / TASK（**Kortex2 差异**：任务面缺位期仅 DOC 落值；TTO 直接动作行 objectType=TASK 随 S6） |
| object_key     | varchar(128) | N   | —    | 对象键（businessKey 或 taskId）                                                               |
| business_key   | varchar(64)  | Y   | NULL | 工单维查询锚（TASK 行冗余——按单据查执行记录免 taskId 回查）                                   |
| tier_index     | int          | N   | —    | 档位序（0 起；TTO 越限直接动作恒 0——TtoBreachActionConsumer TTO_DIRECT_TIER_INDEX）           |
| trigger_type   | varchar(32)  | N   | —    | TTO_BREACH / TTR_BREACH / TASK_DWELL / DOC_DWELL                                              |
| action         | varchar(64)  | N   | —    | 内置七键 ∪ 插件键                                                                             |
| targets_json   | jsonb        | Y   | NULL | 目标解析结果（StringListCarrier；FAILED 行 null）                                             |
| status         | varchar(16)  | N   | —    | SUCCESS / FAILED / SKIPPED（终态 SUCCESS/SKIPPED 消耗幂等；FAILED 下轮重试）                  |
| detail         | varchar(512) | Y   | NULL | 结果注记（SKIPPED 原因 / 插件 detail / FAILED 异常消息截 500）                                |
| executed_at    | timestamptz  | N   | —    | 执行时刻（latestByObject / latestTerminal 排序与 min-gap 锚）                                 |

索引：idx_escalation_exec_lookup(escalation_key, object_key, tier_index, status)（幂等谓词 + 重发窗口查询——latestTerminal :166-190）+ idx_escalation_exec_time(executed_at)（latestByObject :192-204）。无 version_no。分区/归档后置随量触发（§2 容量注记）。object_type 收窄 DOC/TASK 为原仓即有值域（Kortex2 不扩）。

#### 2.3.7 kx_urge_record 催办频控行（原表名 kx_task_urge_record，changelog 0070-runtime-002；TaskTables.kt:13-24）

| 列                  | 类型        | 空  | 默认 | 语义 / Kortex2 差异                                                                                                                                                                  |
| ------------------- | ----------- | --- | ---- | ------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------ |
| business_key        | varchar(64) | N   | —    | **改**：频控键 task_id → business_key（催办对象换轨单据面，§2.4 换轨行；原列可空，Kortex2 NOT NULL 为 uk 半边）；**删** task_id 列（单据面催办无任务粒度——原仓逐任务催办语义不迁移） |
| recipient_actor_key | varchar(64) | N   | —    | 接收人键（UrgeRecipientPort 解析并集元素）                                                                                                                                           |
| last_urge_time      | timestamptz | N   | —    | 窗口判定锚（条件 UPDATE 谓词 `last_urge_time < now − 窗口`）                                                                                                                         |
| urge_count          | int         | N   | 0    | 累计催办次数（放行时 +1；urgeCountOf 按单取 max——催办事件载荷计数）                                                                                                                  |

索引：**改** uk_task_urge_task_recipient(task_id, recipient_actor_key) → **uk_urge_record_business_recipient(business_key, recipient_actor_key)**（新接收人 INSERT 天然防并发重复）；**删** idx_task_urge_business（uk 首列已覆盖按单查询——Kortex2 差异）。无 version_no（只追加豁免，见 2.3.1）。

#### 2.3.8 kx_wo_extension 延期申请（changelog 0060-workorder-040；WorkorderTables.kt:170-196）——**移交表单域（§7-10）**

R4 裁定普适延期落表单运行态（表单域 §4.9.2）：状态机 + 本表 + 延期端点族随移交，本域转消费方（延期批准后重臂经 onDeadlineExtended；审批人解析由分派域 ExtensionApproverApi 供表单运行态消费）。列集如下（行为基线随迁，落码权威 = 表单域 §4.9.2）：business_key varchar(64) N（idx_wo_extension_business_status(business_key, status)）/ applicant_actor varchar(64) N / orig_deadline_at timestamptz N（R4 后申请时点取主表 deadline_at 权威值）/ requested_deadline_at timestamptz N / reason varchar(1024) N / status varchar(16) N DEFAULT 'PENDING'（PENDING → APPROVED / REJECTED / WITHDRAWN）/ dispatch_rule_key varchar(64) Y（规则键声明面 = 表单组级发布配置，§2.4 同族）/ approver_source varchar(16) Y（RULE / DEFAULT_SUPERIOR）/ resolved_approvers jsonb Y（审批人键数组，申请创建时固化——规则后续变更不影响在途）/ approver_actor varchar(64) Y（须 ∈ resolved_approvers 防越权审批——ExtensionService.requireMembership:260-271）/ approved_at timestamptz Y / approve_comment varchar(512) Y / version_no + 审计四件套。**uk_wo_extension_pending 部分唯一索引**（`(business_key) WHERE status='PENDING'`——PG 人工补段，WorkorderChangelog.kt:229；服务层前置校验为友好防线，40991）。

#### 2.3.9 JSONB 载体（domain/table/CarrierTypes.kt，kotlinx @Serializable；KJson 单例共用）

| 载体                   | 承载列                            | 结构（Kotlin 形态）                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                            |
| ---------------------- | --------------------------------- | ---------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| SlaClockSpecCarrier    | tto_config / ttr_config           | `@Serializable data class SlaClockSpec(type: ClockType, duration: String? = null, at: String? = null)`；`enum ClockType { DURATION, AT, ABSOLUTE }`；值域分侧校验在服务层 SlaSpecValidator（TTO 拒 ABSOLUTE / TTR 拒 AT——SlaPolicyModels.kt:98-126）；运行期解析失败 = 调用方降级不计时（扫描器告警跳过，原仓同口径——SlaScanScheduler.kt:127-130）                                                                                                                                                                                                                                                                                                                                                                                                                                             |
| SlaPauseSpecCarrier    | pause_config                      | `@Serializable data class SlaPauseSpec(suspended: Boolean = true, delegate: Boolean = false, waiting: Boolean = false)`；`init { require(suspended) }` 第二道防御（服务层 pauseOf 归一在门口 422 拒 false——SlaPolicyService.kt:229-243「资产毒化」修复语义保留）                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                               |
| EscalationTiersCarrier | tiers_json                        | `List<EscalationTierSpec>`；`@Serializable data class EscalationTierSpec(triggerType: EscalationTrigger, action: String, target: EscalationTargetSpec, threshold: String? = null, actionParams: Map<String, String>? = null, repeatIntervalMinutes: Int? = null)`；`EscalationTargetSpec(type: TargetType, ref: String? = null, level: Int? = null, relativeTo: RelativeTo? = null)`；enum EscalationTrigger { TTO_BREACH, TTR_BREACH, TASK_DWELL, DOC_DWELL } / TargetType { ROLE, ORG, SUPERVISOR, REGION_DISPATCH_CENTER, COMPANY_DISPATCH_CENTER } / RelativeTo { INITIATOR, CURRENT_HANDLER }（枚举名即存储串，对齐原仓 EscalationPolicyModels.kt:21-70）；档位语义校验（Dwell 阈值必填 / 动作键值域 / 目标 ref·level / 间隔 ≥1 / 档位 1..20）在服务层 EscalationSpecCodec.validate 42278 |
| StringListCarrier      | targets_json / resolved_approvers | `List<String>` 通用载体（targets = 目标解析结果；resolved_approvers = 审批人键——原仓 ActorKeys 同构，非空元素约束保留）                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                        |

载体纪律：构造期 `init require` + KJson（ignoreUnknownKeys=true 全仓单例）；原仓 strict mapper 未知键拒绝在 Kortex2 统一收敛为宽容解析 + 服务层值域校验（spec 演进容错口径对齐 AGENTS.md 环境坑节）；`action` 为开放集（内置七键 ∪ 小写插件键）保留 String 形态（原仓同口径——EscalationPolicyModels.kt:59）；JSON 互转只发生在 jsonb 列边界（分派域 §2.3.7 同款纪律）。

#### 2.3.10 kx_sla_node_binding 节点停留规则绑定表（**Kortex2 新增，2026-11-15 用户裁定三项联裁**——范围/载体/执行归属见 §2.4 换轨表修订行；原仓无此表，行为锚 = 原仓 M02 kortex:timeout 节点扩展语义的换轨承接）

- **定位**：流程节点级 SLA 规则第二配置维度——按 `(process_def_key, node_key)` 为审批流程单个节点配停留时长阈值与越限升级链引用；与表单组级策略维度（§2.4.2 第一维度）正交，**不承载 slaKey**（节点级策略覆盖已裁定不做）。
- **绑定锚无 process_version 列**：跨流程版本生效——与 kx_sla_policy「内容变更实时生效不进版本三元组」同纪律（§2.3.3）；选独立绑定表即选实时生效语义（release 钉版形态随 BPMN 载体备选一并否决）；流程定义删除不级联（绑定行保留，定义缺位 = 扫描谓词不命中自然失效）。
- **完整列集**（通用列定式 §2.3.1 不重复）：

| 列              | 类型         | 约束/要点                                                                                                                                                                                      |
| --------------- | ------------ | ---------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| process_def_key | varchar(128) | NOT NULL；流程定义键（kx_process_def.def_key 同串）                                                                                                                                            |
| node_key        | varchar(128) | NOT NULL；BPMN 节点键；与 process_def_key 组 UQ `uk_sla_node_binding`                                                                                                                          |
| dwell_duration  | varchar(32)  | NOT NULL；ISO-8601 时长（PT2H 形）；服务层校验可解析（42282），**工作时长口径**（走 BusinessCalendar，与 TASK_DWELL 同）                                                                       |
| escalation_key  | varchar(64)  | NULL；越限升级链引用（缺位 = 基线动作 REMIND：`sla.node.dwell.breach` 事件 + 审计，无档位执行）；引用存在性不拦保存（停用行在场即合法——运行期 resolveEnabled null 退化同 §2.4.2 策略停用语义） |
| enabled         | integer      | NOT NULL DEFAULT 1（0 = 停用；扫描 map 缺行同策略停用口径）                                                                                                                                    |
| description     | varchar(512) | NULL                                                                                                                                                                                           |
| version_no      | bigint       | NOT NULL DEFAULT 0（PUT 乐观锁，CAS 0 行 = 40996）                                                                                                                                             |

- **索引**：`idx_sla_node_binding_def`（process_def_key, enabled）——扫描按 process_def_key 批取绑定 map；UQ 两列复合唯一。
- **快照锁定（D26④ 同款）**：任务起算（S6 TaskLifecycleEventPort created 事件）复核节点绑定落 **dwell 快照值**进 kx_task_deadline（node_key 投影列 + dwell 快照列 + dwell_breached_at CAS 标记列——随 S6 建表批增列），起算后绑定变更不影响在途任务判定。

### 2.4 去流程化换轨表（裁定 R1-R3 的 SLA 侧展开，本文核心）

| 原仓锚点                          | 流程耦合载体                                      | Kortex2 换轨                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                 |
| --------------------------------- | ------------------------------------------------- | -------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| slaKey/escalationKey 绑定声明     | 流程级 flowConfig → 发布快照 → 发起传参           | **表单组级发布配置**（与 dataWriteKey 同族声明面，表单域 §4.1）：随发布锁定，版本三元组语义自然成立；发布校验链（PublishCheck 家族）新增 SLA/升级链**键存在性校验**（对齐原仓 binding-check 形态）——**已裁定**（2026-11-07 联裁）：维持本行（SLA 现行胜）；流程域 flow_config_json 不承载 slaKey 声明、仅可引用（其 §7-13 提案否决）                                                                                                                                                                                                                                                                                                                                                                                                         |
| TTR 建行 + bindSlaKey             | StartOrchestrator 同命令事务                      | DocumentSubmitService 创建步序（表单域 §4.1 已列「截止时间提取」）经 **SlaDocumentClockPort.onCreated 同事务直调**；过去时刻拒绝回滚提交（行为对齐）；deadline 语义字段提取逻辑在表单运行态                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                  |
| TTO 时钟事件源                    | Flowable 9 类引擎事件（KEventSubscriber）         | **TaskLifecycleEventPort**（created/claimed/completed/…）：实现 = 装配层任务面供给；早期无任务面 → TTO 缺位降级（仅 TTR），策略 TTO 配置保留不失效——**已裁定**（2026-11-07 联裁）：实现修订 = 流程域任务命令经平台 outbox 发布任务生命周期事件，SLA 消费（§7-12）                                                                                                                                                                                                                                                                                                                                                                                                                                                                            |
| 实例挂起/恢复暂停                 | instance.suspended/resumed 事件                   | 无实例域 → **suspended 恒 false 起步**（列与 pause_config 载体保留，触发源随消费域引入）；pause.delegate/waiting 同理无源——配置面保留、行为面待任务面                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                        |
| 人工催办对象与接收人              | 实例操作 op=URGE 逐任务催办；接收人=任务态语义    | **单据面端点** `POST /sla/documents/{businessKey}/urge`（新增契约，§7-3）；接收人 = UrgeRecipientPort（缺省=分派决策行回查）∪ urge-recipient SPI；频控键换轨 business_key×recipient（窗口语义不变）                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                          |
| 节点超时 8.2.5 + 节点级升级链引用 | M02 kortex:timeout / kortex:timeout@escalationKey | ~~不迁移~~ → **换轨复活**（2026-11-15 用户裁定，三项联裁修订 2026-11-07 联裁本行）：范围 = **节点停留超时 + 越限动作**（每个流程节点可配 dwell 时长阈值 + 升级链引用；**不做节点级 slaKey 策略覆盖**——单据级策略绑定锚维持表单组级不变）；声明载体 = **本域独立绑定表 `kx_sla_node_binding`**（管理后台独立配置，流程定义零侵入——否决 BPMN 扩展/release 钉版形态，流程域 §2.15 kx_node_binding 只管表单块绑定，与 SLA 节点规则解耦）；扫描执行 = **本域任务时钟扫描器扩节点停留段**（修订前半句「流程域 kx_flow_job TIMER 承接」——节点停留越限归本域统一扫描，复用日历/CAS/事件管线）；D27 单档特例归并语义保留（无绑定节点零影响；链解析二级优先不变——节点绑定链引用即该行 escalation_key，无第三级）。详见 §2.3.10 / §2.4.2 / §2.5 / §5-S6 |
| AUTO_APPROVE/AUTO_REJECT 动作     | CompleteOrchestrator SYSTEM 通道                  | 动作键与执行记录语义保留，**执行器缺位供给恒 SKIPPED + detail 注记**（无流程域；流程域引入后启用）——§7-5 待裁定                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                              |
| CHANGE_PRIORITY                   | R18 登记违规：直连 workorder 仓储                 | **DocumentPriorityPort**（kortex-api 端口，表单运行态实现）——R18 整改在绿地兑现                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                              |
| MANUAL_QUEUE                      | ManualDecisionApi.record 入调度中心池             | 分派域 ManualCorrectionService 同族（MANUAL_\* 决策行）；「池」的消费面 = 分派域 §7-3 调度中心页待裁定                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                       |
| AUTO_ASSIGN / RECALL_REDISPATCH   | DispatchPipelineApi.resolve(ESCALATION)           | 同形：分派域端口直调；已签收 SKIPPED 不自动改派语义保留（分派域 §2.4-4 认领守卫）。**衔接核对项**：分派域 §1.2-8 TriggerType 有效集清单未列 ESCALATION（原仓有效值），随本文评审一并核对补齐                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                 |
| 日历 dateType                     | RosterViewApi（M01 节假日/调休）                  | 同名端口（缺位供给期 = 人员组织域 W4 null 班表实现）；缺位供给期回落周一~五（原仓契约缺席回落语义天然承接）；**真实供给方 = 排班值班域核心设计.md（2026-11-06 提案，人员组织域 §7-3 关闭提案）——dateType 随其 RS1 先行真实供给（仅需节假日日历），onDuty/dutySequence 随 RS6**                                                                                                                                                                                                                                                                                                                                                                                                                                                               |
| 通知落地                          | outbox + M10 预置规则（站内信 IMMEDIATE）         | SlaEventPublisher 事件端口（afterCommit 默认档）；事件常量与确定性 event_id 保留在载荷（消费方幂等）；通知落地**已由消息通知域核心设计.md（2026-11-06 提案）承接**（outbox 升档 N1 + 预置规则 SLA 族四条种子 N2，随该文评审一并裁定）                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                        |

#### 2.4.1 双时钟计算规则（起点 / 终点 / 暂停窗口 / 结论判定公式；行为锚 = 原仓实码，事件源 = 工单主表列集 R4）

事件源对齐表单域 §4.9.1 主表列集：deadline_at（截止权威）/ started_at（发起时刻）/ processing_started_at（开始处理）/ completed_at（完成时刻）——TTR 两口径的起止锚全部落主表列，本域零独立权威源。

**TTR（解决时限，工单级投影行）——两口径**：

| 口径                     | 起点                                                                                                                                                                           | 越限判定                                                                                                                                   | 暂停窗口扣减                                                                                                                                                             | 结论公式                                                                                                                                                                                              |
| ------------------------ | ------------------------------------------------------------------------------------------------------------------------------------------------------------------------------ | ------------------------------------------------------------------------------------------------------------------------------------------ | ------------------------------------------------------------------------------------------------------------------------------------------------------------------------ | ----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| TTR-ABSOLUTE（缺省口径） | deadline_at 值本身 = 创建步序提取（表单快照 `semantic_role='deadline'` 字段值 → 主表列，extractDeadlineAt 同构 WorkorderWriteService.kt:561-575；过去时刻 42264 拒——:199-206） | 越限 = `deadline_at < now`（SQL 索引预滤，自然时间不因日历漂移——SlaScanScheduler.kt:228）                                                  | 挂起行跳过判定不落标（suspended 行 continue——:235）；恢复后窗口已过未催办 → 补发一次并按超期处理（查询条件自然覆盖，M07 §4.8）                                           | `deadline_at IS NULL → NONE`；`overdue_at 非空 ∨ deadline_at < now → OVERDUE`；否则 ON_TIME（writeConclusionAuto SQL CASE——DeadlineRepository.kt:177-189；挂账口径 = DURATION-TTR 精确结论回补）      |
| TTR-DURATION（策略可选） | started_at = `kx_work_order.started_at`（发起时刻，D40 改源口径——SlaScanScheduler.kt:278-279）                                                                                 | elapsed = `workingMillisBetween(started_at, now)`；越限 = `elapsed − 暂停累计 ≥ duration`（breachedByDuration——BusinessCalendar.kt:84-96） | 委托中/等待按 pause_config 判定期跳过（区间不回补——delegatedInstances 批查 + pauseHolds 行级策略开关守卫，:273-330）；挂起恒暂停（起步 suspended 恒 false 无源，换轨行） | 办结时按同一日历口径判定（StatusWritebackConsumer.writeConclusion:155-188——escalated_at 非空恒 OVERDUE → 非 DURATION 口径回退 writeConclusionAuto 通道）；无 SLA / ABSOLUTE 沿用 deadline_at 通道不变 |

**TTO（签收时限，任务级时钟行，随 S6）**：

| 环节 | 语义                                                                                                                                                                                                                                                                                                                                                                                                                      | 锚                                                              |
| ---- | ------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- | --------------------------------------------------------------- |
| 起算 | task.created 事件 → 复核待签收态（**创建即指派 claimed=true 不起算**——从未进入待签收；**加签协作子任务不起算**）→ 绑定解析（slaKey 缺省空 = 不起算；声明面 = **表单组级发布配置**〔§2.4 换轨行 + §7-11 联裁裁定：流程域 flow_config_json 不承载声明、仅可引用——原仓「流程级 slaKey」措辞随联裁回填〕）→ 策略停用/口径解析失败不起算 → 口径快照落行（tto_type/tto_value）→ insertStart 幂等（started_at = 任务行创建真值） | TaskDeadlineClockConsumer.kt:92-156；SlaRepositories.kt:166-194 |
| 止表 | 签收（signed_at 置位）/ 完成 / 实例终结族（completed、terminated、终结型驳回撤回——该实例全部 RUNNING 行批量止表）；CAS status=RUNNING 0 行吸收重放                                                                                                                                                                                                                                                                        | :158-211                                                        |
| 暂停 | instance.suspended → pause（CAS paused_at IS NULL，重放幂等）；resumed → 暂停区间工作时长 `workingMillisBetween(paused_from, now)` 累计归位（CAS paused_at=期望值防并发错账）                                                                                                                                                                                                                                             | :213-235；SlaRepositories.kt:290-323                            |
| 越限 | DURATION = 工作时长 − 暂停累计 ≥ 阈值（口径快照值）；AT = 起算日 HH:mm 自然时刻（不因日历漂移——BusinessCalendar.breachedByAt :98-112）；**口径快照锁定——策略后续变更不影响在途**（D26④）                                                                                                                                                                                                                                  | BusinessCalendar.kt:84-126                                      |
| 结论 | escalated_at 非空恒 OVERDUE → 口径解析失败 NONE → breached ? OVERDUE : ON_TIME（conclude——TaskDeadlineClockConsumer.kt:237-258；兜底扫描 concludeSweep 同式，SlaScanScheduler.kt:430-444）                                                                                                                                                                                                                                | —                                                               |

**R11 工单首响（工单级 TTO）接线（2026-11-07 工单裁定，表单域 §4.11.5）**：工单表单没有 `kx_flow_task` 行，首响时钟由本域以**工单级**承载——`WorkOrderSlaBinding` 在审批通过（或无审批创建）时调 `onApproved` arm、接单时调 `onProcessingStarted` 停表；首响时点 = `kx_work_order.processing_started_at`。实现形态提案 = 复用 `kx_wo_deadline` 投影行增 `response_deadline_at` / `response_breached_at` 两列（不新建第三张时钟表），扫描器增一段「首响越限」；`expectedResponseAt` 由本域读端口投影给申请人（无 TTO 策略 = null）。工单到期超时**不改工单状态**（overdue 仅投影/事件），conclusion 仍由本域写。

**结论词表判定（工单级与任务级共用 SlaConclusions，SlaPolicyModels.kt:91-96）**：三值 NONE / ON_TIME / OVERDUE；`escalated_at 非空 → 恒 OVERDUE`（越限即败不再比对时点）；NONE = 无截止/无口径（不进统计分母——统计域 §2.4.1 按时率公式 `ON_TIME/(ON_TIME+OVERDUE)` 消费侧同口径）；词表判定权威在本域，消费方零复制（§3.1）。

#### 2.4.2 规则配置模型与业务日历（策略维度 / 日历窗口解析 / 停摆语义）

- **策略维度（对齐原仓 §3.6，Kortex2 不扩）**：`kx_sla_policy` 一行 = TTO 口径 + TTR 口径 + 日历引用 + 暂停规则 + TTO 越限动作 + 升级链绑定六面。**工单类型 / 优先级不参与策略维度**——绑定锚 = 表单组级发布配置（一表单族一键，§2.4 换轨行；优先级在原仓只是 CHANGE_PRIORITY 动作写目标，grep 时限计算零命中——§1.2-1，Kortex2 同口径不引入优先级维，防过度）。差异化时限 = 不同 sla_key 资产；多类型复用 = 同一 sla_key 被多表单组绑定（资产复用语义）。
- **节点维度（Kortex2 新增，2026-11-15 裁定——§2.4 换轨表修订行）**：`kx_sla_node_binding` 一行 = 流程节点停留阈值 + 越限升级链引用两面（§2.3.10）；与策略维度**正交双维**——策略维度管「单据整体」（TTO/TTR 双时钟），节点维度管「单节点停留多久」（任务级 dwell，TTO 的邻接面而非覆盖面）；节点维度**不引 slaKey**（节点级策略覆盖已裁定不做），节点停留越限动作 = 升级链档位承载（D27 语义统一——与 TTO 缺省 REMIND、动作由链承载同构）。在途钉版随任务时钟快照锁定（§2.3.10 快照锁定条），绑定变更不回溯在途。
- **日历模型（无资产表）**：`calendar_key` 为可空引用字符串——原仓即无 kx_calendar 资产表，日历 = RosterViewApi.dateType 实时契约 + 平台窗口键；Kortex2 同形态（排班值班域 §3.1 RS1 dateType 先行真实供给，缺位回落周一~五）。工作日判定 = `dateType ∈ {WORKDAY, ADJUSTED_WORKDAY}`，REST / HOLIDAY 非工作日；契约缺席或调用异常回落星期判定（isWorkday runCatching——BusinessCalendar.kt:39-47）。
- **工作窗口**：`kortex.sla.calendar`（`HH:mm-HH:mm` 多段逗号分隔，缺省 `09:00-18:00`）；**任一段非法整体回退缺省**（parseWindows 不部分生效——:172-186，段数 0 / 起 ≥ 止 / 格式不合法均触发）；多段并存按段独立求重叠毫秒。**跨天** = 按日迭代（LocalDate 逐日推进 × zone，每日窗口 [HH:mm, HH:mm) 本地时刻），跨日区间 = 各日重叠和；**不支持跨午夜单段**（段内校验 start < end 否则段非法——:180-183）。**节假日** = isWorkday false 整日零计时。计时区 = 构造注入 ZoneId（缺省系统时区——SLA 唯一时区语义载体，BusinessCalendar.kt:26；测试注入点，不设配置键）。`advanceWorking`（DURATION 口径截止时刻前推投影）沿日历累计达阈值时刻，超 3660 日 null 饱和不造远期假时刻（:135-164）。
- **停摆（暂停）语义分层**（§1.2-9 展开）：

| 层              | 触发源                                                                                        | TTO（任务时钟）                                                               | TTR-ABSOLUTE                                     | TTR-DURATION                                                                               |
| --------------- | --------------------------------------------------------------------------------------------- | ----------------------------------------------------------------------------- | ------------------------------------------------ | ------------------------------------------------------------------------------------------ |
| 实例挂起        | instance.suspended / resumed 事件（Kortex2 起步无源——suspended 恒 false，配置面与投影列保留） | paused_at 置位 + resume 折算 workingMillisBetween 精确累计（CAS 防错账）      | 挂起行跳过判定不落标（suspended 投影列）         | 同左（挂起跳过）                                                                           |
| 委托中 / 等待态 | 任务 owner 非空活动任务集（pause_config.delegate / waiting 启用行——缺省 false = 计时）        | 缺省计时（配置面保留，任务面批接入生效）                                      | 不适用（无任务语义）                             | 判定期跳过（**区间不回补**——delegatedInstances 批查一次取回，SlaScanScheduler.kt:273-330） |
| 催办重臂        | 延期批准（R4 后 = 表单运行态批准事务 → onDeadlineExtended 端口）                              | —（任务时钟无催办防重列）                                                     | urge_deadline_at ≠ 新 deadline_at → 自然重新武装 | 同左                                                                                       |
| 策略停用 / 删除 | resolveEnabled null                                                                           | 在途时钟保留但不再推进越限（策略 map 缺行 continue——SlaScanScheduler.kt:113） | 同左                                             | 同左                                                                                       |

### 2.5 扫描与执行模型

- **两扫描器收口**（原仓四 → 二，痛点证据 §6-2）：`DeadlineScanScheduler` 单据时钟四段——①催办（提前量窗口 + urge_deadline_at 防重）②超期（overdue_at CAS 一次）③TTR-DURATION 越限（工作时长；挂起行跳过不落标）④TTO 越限 + 止表兜底（随 S6，活体复查防误止表）；**⑤ 节点停留越限（随 S6，2026-11-15 裁定新增——kx_sla_node_binding × kx_task_deadline 快照列，谓词 = 任务行 RUNNING ∧ 绑定在场 ∧ `workingMillisBetween(task.created_at, now) ≥ dwell 快照值`，CAS dwell_breached_at 0→1 落标；escalation_key 在场 → 档位执行对象轮〔EscalationScanScheduler TASK 轮，TASK_DWELL 特例档语义〕，缺位 → `sla.node.dwell.breach` 事件 + 审计基线动作；节奏随单据时钟 deadline-cron 同扫描器同节奏，不另设键）**；段间独立 runCatching（原仓三段语义），单段失败不拖整轮。`EscalationScanScheduler` 升级链独立节奏（cron 分开可配）。游标分页防饿死（id 游标，批 200 / 50 页上限）语义不变。
- **幂等主闸 = CAS 落标**（markUrged 列间原子占用 / markOverdue / markEscalated / markTtrEscalated，条件 UPDATE 0 行即已处理）——DB 级原子，多实例天然安全；原仓确定性 event_id + outbox UQ 的**第二重**防重在 Kortex2 缺 outbox 期不依赖（单体部署假设 §7-8），event_id 生成语义保留在事件载荷供消费方幂等。
- **Quartz → Spring @Scheduled**（分派域 §6-9 同款）：fixedDelay 语义天然不重叠（替代 @DisallowConcurrentExecution）；cron 型自持互斥（单实例假设，多实例形态待裁定）。
- **升级链执行**：对象轮 DOC day-one / TASK 随任务面；档位序 + 二级链解析轮内记忆化 + min-gap 不跃迁 + repeat-interval 三级重发窗口 + 单轮预算 200 + （对象×档位）终态幂等——防风暴四件套逐条对齐 §1.2-5；条带锁（64 条带 ReentrantLock + 锁内终态复查）在单实例部署假设下语义不变。
- 命中行处理：逐条独立短事务 REQUIRES_NEW（单条失败不阻塞整轮）；扫描线程保持串行（顺序语义简单），VT 并行化随压测议（JFR pinning 留证并入 §7-8）。
- **虚拟线程**：域内无 per-task 执行器需求（非分派管道形态）；@Scheduled 轮询线程池按 Boot 缺省 + VT 全局启用口径。

以下 2.5.1–2.5.3 把上列口径展开为**自持级**机制（取材 = 原仓实码，file:line 随行标注；与上文段名冲突时以本节为准——本节为实码核对后形态，§2.5 既有「③TTR-DURATION」段名实为 TTR 越限段整段〔含绝对时点分支〕，见 2.5.1 段表）。

#### 2.5.1 扫描机制显式化（周期 / 谓词 / 索引支撑 / 计算步骤 / 并发防重 / 预警阈值带）

`DeadlineScanScheduler` 单据时钟四段（段间独立 runCatching，单段失败不拖整轮——原仓 DeadlineScanner.scanOnce:71-76 两段 + SlaScanScheduler.scanOnce:81-94 三段语义的合并保留）：

| 段                                         | SQL 谓词（原仓实码口径）                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                         | 索引支撑                                                                                      | 落标（CAS）                                                                                                  | 事件与副作用                                                                                                                                                                             |
| ------------------------------------------ | ---------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- | --------------------------------------------------------------------------------------------- | ------------------------------------------------------------------------------------------------------------ | ---------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| ① 催办                                     | `status='ACTIVE' ∧ doc_status=<在途> ∧ suspended=0 ∧ deadline_at ∈ [now, now+lead] ∧ (urge_deadline_at IS NULL ∨ urge_deadline_at <> deadline_at)`（scanDueUrges——DeadlineRepository.kt:209-222；lead = 配置键缺省 60min）                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                       | idx_wo_deadline_scan(status, doc_status, deadline_at)                                         | markUrged：`SET urge_deadline_at = deadline_at, urged_at = now()` 列间赋值原子占用（JdbcTemplate——:153-159） | workorder.deadline.urge 事件（event_id = sha256(businessKey\|deadlineAt\|eventType)，DeadlineScanner.kt:193-202）+ M09 TASK_OP + 接收人载荷（UrgeRecipientPort 解析，§1.2-4 三语义换轨） |
| ② 超期                                     | 同 ① 骨架 ∧ `deadline_at < now ∧ overdue_at IS NULL`（scanDueOverdues :224-235）                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                 | 同 ①                                                                                          | markOverdue：`SET overdue_at = ? WHERE … overdue_at IS NULL AND deadline_at < ?`（:161-174）                 | workorder.overdue 事件一次 + M09                                                                                                                                                         |
| ③ TTR 越限（SLA 绑定行 escalated_at 占用） | **绝对时点分支**：`status='ACTIVE' ∧ sla_key 非空 ∧ escalated_at IS NULL ∧ deadline_at < now`（SQL 预滤，scanTtrBreachCandidatesAfter——SlaRepositories.kt:335-350），页内 `ttr_config=ABSOLUTE` 行判定（非 ABSOLUTE 跳过）；**DURATION 分支**：求值时用 `advanceWorking(started_at, duration)` 反解越限时刻作 **SQL 上界预滤**——kx_wo_deadline 增 `next_due_at timestamptz` 列（§2.3.2：DURATION 行置反解 due 时刻、重臂/暂停恢复时重算、其他型恒 NULL），谓词 `status='ACTIVE' ∧ sla_key 非空 ∧ escalated_at IS NULL ∧ next_due_at IS NOT NULL ∧ next_due_at <= now`（模式预滤 `sla_mode='DURATION' AND next_due_at <= :now` 的落表形态——非 DURATION 行恒 NULL 天然出窗），候选集压回「本分钟真正可能越限」的行，页内仍按日历工作时长 + 挂起/暂停判定精确落标（预滤仅作候选上界，权威判定在页内）。两分支均 **id 游标分页 + 每轮复位**（afterId > 上一页最大 id；原仓实态 cursor 局部变量每轮归零——SlaScanScheduler.kt:229/254/389）：绝对时点分支候选 = 已越限未落标行、落标即出窗（任意行有限轮内必进窗——原仓 P2 修复 2026-10-20 语义成立）；DURATION 分支预滤后候选集有界（= 本分钟可能越限行数，非在途总量），复位式游标合法，不再有「单轮 1 万上限 vs 5–10 万在途」矛盾——**已裁定**（2026-11-07 评审修复批）：预滤反解（方案 a），否决持久游标表（方案 b） | idx_wo_deadline_sla_scan(status, sla_key, escalated_at, next_due_at)〔尾列 = 评审修复批新增〕 | markTtrEscalated（:353-366）                                                                                 | sla.ttr.breach 事件（event_id = sha256("sla\|key\|eventType").take(32)——SlaScanScheduler.kt:483-491）+ M09；DURATION 分支暂停判定见 §2.4.2 停摆分层                                      |
| ④ TTO 越限 + 止表兜底（随 S6）             | RUNNING ∧ `id > cursor`（listRunningAfter——SlaRepositories.kt:201-210）逐行按口径快照判定；兜底 = RUNNING 行集 ∖ TaskQueryPort 活动任务集（分页 200×50 上限）→ **止表前活体复查**（仅可疑行付费一次 getTask 单查，防快照窗口竞态误止表——SlaScanScheduler.kt:407-412 评审 G-R1）                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                  | idx_task_deadline_scan(status, escalated_at)                                                  | markEscalated（status=RUNNING ∧ escalated_at IS NULL 双条件）/ stopClock（status=RUNNING CAS）               | sla.tto.breach 事件 + TtoBreachActionListener（AUTO_ASSIGN/RECALL_REDISPATCH 程序动作，域内事件监听）+ M09                                                                               |

扫描参数与节奏：两扫描器 cron 分开可配（缺省每分钟 `0 * * * * ?`——DeadlineScanner.kt:229 / EscalationScanScheduler.kt:663）；批大小 200（scan-batch——DeadlineScanConfig.kt:27 / EscalationScanConfig.kt:24）；游标页上限 50 页常量（MAX_SCAN_PAGES——SlaScanScheduler.kt:481 / EscalationScanScheduler.kt:622）；就绪门 = ApplicationReadyEvent 置位后开扫（迁移完成后时序，原仓 Liquibase 竞态防护同构——DeadlineScanner.kt:61-68）；`scan-enabled` 关停键（测试直调 scanOnce 断言）。升级链单轮段序 = 装载启用链 → DOC 对象轮（scanEscalationDocsAfter：`status='ACTIVE' ∧ doc_status=<在途> ∧ suspended=0` 游标推进——SlaRepositories.kt:414-428）→ 预算未耗尽再 TASK 对象轮（活动任务分页页码推进）。

单行时钟计算步骤（TTR-DURATION 例）：策略装载（轮首全量启用策略 map——SlaScanScheduler.kt:84-90，资产数小免缓存）→ 口径解析（SlaClockSpec 解析失败行告警跳过）→ 暂停判定（pause_config + 委托实例集批查一次）→ `workingMillisBetween`（逐日 × 窗口重叠求和）→ 越限比较 → CAS 落标 → 事件 + M09。

并发防重分层：

1. **幂等主闸 = CAS 落标**（§2.5 既有）——条件 UPDATE 影响行数判定，DB 级原子，多实例部署天然安全。
2. **第二重 = 确定性 event_id**（sha256 业务键式——见 ① ③ 行）——Kortex2 缺 outbox 期不依赖（单体部署假设 §7-8），语义保留在事件载荷供消费方幂等。
3. **升级链对象 × 档位 = 条带锁 + 锁内终态复查**：64 条带 ReentrantLock（哈希取带，碰撞只致无害串行化）+ latestTerminal 谓词（`escalation_key + object_key + tier_index + status ∈ {SUCCESS, SKIPPED}` + repeat 窗口——EscalationRepositories.kt:166-190）与动作执行**同一短事务**（跨事务 check-then-act 竞态修复语义，EscalationScanScheduler.kt:377-425）；单实例 JVM 锁气密，多实例需库级互斥（PG advisory lock / ShedLock 类）→ §7-8。
4. **扫描 Job 互斥**：@Scheduled fixedDelay 天然不重叠（替代 Quartz @DisallowConcurrentExecution——EscalationScanJob:641 原注记语义）；cron 型自持互斥 = 单实例假设（§7-8）。
5. **催办频控** = 条件 UPDATE 先行 + UQ 兜底（2.5.2）。

临期预警阈值带（现状 + 预留）：单带 = 催办提前量窗口 `[now, now+60min)`（① 段谓词）；投影带 = UPCOMING `[now, now+24h)`（SlaProjectionPort 谓词 + 前端 UPCOMING_WINDOW_MS 同值硬编码契约，§4）；**多档提醒（截止前 N 分钟多档）= 原仓 P2 预留形态**（仅扫描查询条件按档位展开，无结构变更——M07 §4.8），Kortex2 不随 S2 携带，随业务验收议（§7-14）。

#### 2.5.2 催办状态机（自动扫描 + 人工通道双通道独立；对象级标记 + 频控行）

**kx_wo_deadline 催办标记（自动通道独占）**——状态集：未催办（`urge_deadline_at IS NULL ∨ urge_deadline_at <> deadline_at`）/ 已催办（`urge_deadline_at = deadline_at` 列间相等）；迁移：

| 迁移            | 触发者                | 副作用                                                                                                        |
| --------------- | --------------------- | ------------------------------------------------------------------------------------------------------------- |
| 未催办 → 已催办 | 扫描 ① 段命中（自动） | markUrged 列间原子占用 + workorder.deadline.urge 事件 + M09                                                   |
| 已催办 → 未催办 | 延期批准（重臂）      | updateDeadline 写新值 → 不等式自然成立，**无显式清列**（原仓语义——DeadlineRepository.updateDeadline:191-200） |
| 已催办 → 已催办 | 同截止值重复扫描      | markUrged 0 行 = 已处理，不发事件不记审计（scanEmit CAS 计数闸——DeadlineScanner.kt:110-152）                  |

**人工通道（独立，不写 urge_deadline_at）**：单据面催办端点（§7-3）→ 身份守卫（发起人 ∪ 管理员，原仓 UrgeService.kt:44-96 换轨）→ 接收人解析（UrgeRecipientPort 并集 ∪ SPI，异常/空回退内置语义——:138-184）→ 逐接收人频控（下表）→ `passed > 0` 时 task.urged 事件 + M09 留痕；**全部接收人频控命中 → 40975 显式拒绝不静默**（Q-TC04-10 语义保留）。

**kx_urge_record 频控行（per business_key × recipient）状态机**：

| 当前态                         | 触发     | 迁移 / 动作                                                                                                                | 触发者       |
| ------------------------------ | -------- | -------------------------------------------------------------------------------------------------------------------------- | ------------ |
| 行不存在                       | 催办请求 | INSERT（urge_count=1）——UQ 兜底并发双插，落败方 23505 → 40950 收口（PG 事务中止不可续语句，RuntimeRepositories.kt:85-136） | 人工催办端点 |
| 行存在 ∧ 窗口外                | 同上     | 条件 UPDATE（last_urge_time=now ∧ urge_count+1，影响行数 = 放行）                                                          | 同上         |
| 行存在 ∧ 窗口内（缺省 240min） | 同上     | 拦截（throttled++，不改行）                                                                                                | 同上         |

频控窗口 = 配置键 `kortex.sla.urge.min-interval-minutes`（240）；**自动催办不经频控行**（截止值防重为自动通道唯一防重——双通道独立，§1.2-4）。催办不改变单据状态机（原仓同口径）。

#### 2.5.3 升级链档位执行状态机（kx_escalation_execution 生命周期）

状态集：SUCCESS / FAILED / SKIPPED（FAILED 下轮重试不计幂等；SUCCESS/SKIPPED 为消耗终态——SKIPPED = 前置不满足或并发先至，契约枚举同义 runtime.yaml EscalationExecution.status）。迁移表：

| 当前态                 | 触发                                                                                    | 迁移                                                                                                                        | 副作用                                                                                                   | 触发者                                                                          |
| ---------------------- | --------------------------------------------------------------------------------------- | --------------------------------------------------------------------------------------------------------------------------- | -------------------------------------------------------------------------------------------------------- | ------------------------------------------------------------------------------- |
| （无行）               | 条件命中 ∧ 同对象相邻档位间隔 ≥ min-gap ∧ 预算未耗尽 ∧ 锁内终态复查空                   | 动作执行 + insert 同事务 → SUCCESS / SKIPPED                                                                                | 动作副作用（下表）+ M09 `ESCALATION_<action>` + 指标 `kortex.sla.escalation.action.total{action,result}` | EscalationScanScheduler 扫描轮（runObject——EscalationScanScheduler.kt:331-479） |
| （无行）               | 动作执行异常                                                                            | 动作 + 记录事务整体回滚 → **独立短事务** insert FAILED（异常消息截 500）                                                    | 告警 + 指标 result=FAILED；下轮重试；**不阻塞其余对象**                                                  | 同上                                                                            |
| SUCCESS（提醒/通知类） | repeat 窗口重发（latestTerminal 携 repeatWindowStart——tier 级 → 链级 → 平台键三级缺省） | 新 SUCCESS 行                                                                                                               | REMIND/NOTIFY 重发（escalation.tier.fired 事件）                                                         | 同上                                                                            |
| SUCCESS / SKIPPED      | 轮内重放 / 并发扫描（锁内复查命中 racedTerminal）                                       | **无新行**（不计预算不记动作指标）                                                                                          | 无                                                                                                       | 同上                                                                            |
| FAILED                 | 下轮重试                                                                                | 重新执行（同首行）                                                                                                          | 同首行                                                                                                   | 同上                                                                            |
| （无行）               | TTO 越限直接动作（sla.tto.breach 事件，action ∈ {AUTO_ASSIGN, RECALL_REDISPATCH}）      | 同首行（escalationKey = 时钟行 slaKey ∣ "sla-direct"，tier_index 恒 0，幂等终态同谓词——TtoBreachActionConsumer.kt:112-119） | 同首行                                                                                                   | TtoBreachActionListener 域内事件监听（换轨 KEventSubscriber，§6-8）             |

触发条件四型判定（conditionMet——:494-515）：TTO_BREACH = 时钟行 escalated_at 非空；TTR_BREACH = 投影行 escalated_at 非空；TASK_DWELL / DOC_DWELL = 停留锚（任务创建时刻 / 单据发起时刻）距 now ≥ threshold（ISO-8601，**自然时间口径不因日历漂移**）。目标解析仅 TARGETED_ACTIONS（REMIND/NOTIFY/AUTO_ASSIGN/MANUAL_QUEUE）付费读契约（:624-631），其余动作免解析。

动作副作用落点（内置七键 ∪ 插件键；与 §2.4 换轨表互为详略）：

| 动作                       | Kortex2 落点与守卫                                                                                                                                                                                                              |
| -------------------------- | ------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| REMIND / NOTIFY            | escalation.tier.fired 事件（SlaEventPublisher；payload 携 tierIndex/action/targets/CANDIDATES——消费方 = 消息域预置规则 default-escalation-fired，其 §7-13 种子）                                                                |
| AUTO_ASSIGN                | DispatchPipelineApi.resolve(ESCALATION) 直调 + TaskAssignmentPort.setAssignee；**已签收 SKIPPED 不自动改派**（认领守卫，分派域 §2.4-4）；管道空结果 = SUCCESS「未分配进池」不落 assignee（EscalationActionExecutor.kt:127-156） |
| RECALL_REDISPATCH          | resolve(ESCALATION) 重走管道刷新候选，不落 assignee（:158-182）                                                                                                                                                                 |
| CHANGE_PRIORITY            | DocumentPriorityPort 写回（R18 整改端口化）；actionParams.priority 缺省 URGENT、超长 ≤16 校验（:213-230）                                                                                                                       |
| MANUAL_QUEUE               | 分派域决策行（MANUAL_* 同族，targets 空 → C-03 兜底投影入池）；**已签收 SKIPPED 不入池**（:184-210）；池消费面 = 分派域 §7-3 待裁定                                                                                             |
| AUTO_APPROVE / AUTO_REJECT | 执行器缺位供给恒 SKIPPED + detail 注记（§7-5；流程域引入后启用——SYSTEM 通道语义保留）                                                                                                                                           |
| 插件键（小写连字符）       | kortex-common spi/ 注册表路由（SlaRegistrar 装配，§6-9）；未知/停用键按 REMIND 兜底 + 告警（D16 同口径——:253-271）                                                                                                              |

#### 2.5.4 SLA 组件分解与端口（落码评审粒度，2026-11-07 补充）

**§2.2 包树的文件级展开（文件名 = 落码评审对照锚；extension/ 随 §7-10 移交表单运行态，本域侧不建；单测树同包镜像——包结构规范 §2.5）**：

```
dev.yidafu.kortex.sla/
├── policy/                                       # 资产面（S1）
│   ├── core/
│   │   ├── SlaPolicyService.kt                   # 策略 CRUD/启停（先读后 CAS，0 行 40994）/键冲突 40993/
│   │   │                                         #   resolveEnabled 停用缺位 = null 无 SLA 退化（读经 DomainCache 键族，§2.7）
│   │   ├── SlaPolicyModels.kt                    # SlaSpecValidator 分侧值域（TTO: DURATION/AT；TTR: ABSOLUTE/DURATION；
│   │   │                                         #   pause.suspended 恒 true 门口拒）+ SlaTtoBreachActions 四值域 +
│   │   │                                         #   SlaConclusions 词表 + 键格式（SlaPolicyModels.kt:98-144 对齐）
│   │   ├── EscalationPolicyService.kt            # 链 CRUD/启停/乐观锁（40954/40955）+ 档位校验 ≤20（42278，§2.5.7-⑥）
│   │   └── EscalationPolicyModels.kt             # EscalationTierSpec/EscalationTrigger/EscalationTargetSpec/
│   │                                             #   EscalationActions（内置七键 ∪ 插件键，§2.3.9）
│   ├── domain/
│   │   ├── table/SlaPolicyTable.kt               # kx_sla_policy + SlaPolicyRow（列集 §2.3.3）
│   │   ├── table/EscalationPolicyTable.kt        # kx_escalation_policy + EscalationPolicyRow（§2.3.5）
│   │   ├── table/CarrierTypes.kt                 # SlaClockSpecCarrier/SlaPauseSpecCarrier/EscalationTiersCarrier
│   │   │                                         #   （§2.3.9；包结构规范 §2.3 domain/table 收编位）
│   │   └── repository/
│   │       ├── SlaPolicyRepository.kt            # CAS update/启停/findByKey/listEnabled（0 行 40994）
│   │       └── EscalationPolicyRepository.kt     # 同形（40954/40955）+ listEnabledParsed（停用链不装载）
│   └── web/
│       ├── SlaPolicyController.kt                # /sla-policies CRUD 5（§2.6.1 #1-5）
│       ├── EscalationPolicyController.kt         # /escalation-policies CRUD 5（#9-12）
│       └── mapper/PolicyMappers.kt               # Wire↔Domain 收口（Mdl*/Wire* ↔ Domain*，规则 6）
├── clock/                                        # 双时钟（S2 单据级主链 / S6 任务级）
│   ├── core/
│   │   ├── BusinessCalendar.kt                   # 纯函数日历：windows/isWorkday（缺位回落周一~五）/
│   │   │                                         #   workingMillisBetween/breachedByDuration/breachedByAt/advanceWorking
│   │   │                                         #   （§2.4.2；算法 §2.5.7-⑤）
│   │   ├── DeadlineService.kt                    # TTR 建行/复活/止表/conclusion 判定 + deadline 副本同步（R4）+
│   │   │                                         #   next_due_at 反解落值与重算（§2.5.7-⑦⑫）
│   │   └── TaskClockService.kt                   # TTO 起算（口径快照锁定）/止表/暂停折算（随 S6，§2.4.1 TTO 表）
│   ├── domain/
│   │   ├── table/WoDeadlineTable.kt              # kx_wo_deadline + WoDeadlineRow + DocStatus/SlaConclusion 就近 enum（§2.3.2）
│   │   ├── table/TaskDeadlineTable.kt            # kx_task_deadline + TaskDeadlineRow（§2.3.4，随 S6）
│   │   └── repository/
│   │       ├── WoDeadlineRepository.kt           # 落标 CAS 族（markUrged/markOverdue/markTtrEscalated/revive/
│   │       │                                     #   updateDeadline/writeConclusionAuto）+ 扫描谓词族（scanDueUrges/
│   │       │                                     #   scanDueOverdues/scanTtrBreachCandidatesAfter/scanTtrDurationCandidatesAfter）
│   │       │                                     #   + 投影谓词 businessKeysByFilter
│   │       └── TaskDeadlineRepository.kt         # insertStart 幂等（查空 + ON CONFLICT 回读）/markEscalated/pause·resume CAS/
│   │                                             #   stopClock/listRunningAfter（随 S6）
│   └── web/
│       └── DeadlineController.kt                 # GET documents/{businessKey}/deadline（#6）+ task-deadlines（#7，随 S6）
│           └── mapper/DeadlineMappers.kt         #   ——§2.2 clock/ 未列 web 层，时限详情两端点就近补位（子域可裁层）
├── urge/                                         # 人工催办（S3）
│   ├── core/
│   │   ├── UrgeService.kt                        # 身份守卫（发起人 ∪ 管理员）+ 逐接收人频控 +
│   │   │                                         #   全命中 40975 显式拒绝（§2.5.2；算法 §2.5.7-⑧）
│   │   └── UrgeRecipientResolver.kt              # UrgeRecipientPort 并集 ∪ SPI；异常/空回退内置语义（SlaRegistrar 注册）
│   ├── domain/
│   │   ├── table/UrgeRecordTable.kt              # kx_urge_record + UrgeRecordRow（§2.3.7；无 version_no 只追加豁免）
│   │   └── repository/UrgeRecordRepository.kt    # 条件 UPDATE 先行（影响行数 = 放行）+ INSERT UQ 兜底
│   └── web/
│       └── UrgeController.kt                     # POST documents/{businessKey}/urge（#8）+ mapper/UrgeMappers.kt
├── escalation/                                   # 升级链执行（S4）
│   ├── core/
│   │   ├── EscalationTargetResolver.kt           # 五型目标解析（§2.5.7-⑩；解析空/异常 = 空目标降级）
│   │   ├── EscalationActionExecutor.kt           # 动作路由：内置七键 ∪ 插件键（未知/停用按 REMIND 兜底 + 告警）；
│   │   │                                         #   已签收 SKIPPED 守卫族（§2.5.3 动作表）
│   │   └── EscalationQueryService.kt             # 执行记录分页（businessKey/escalationKey 至少其一；page ≥1/size 1..200 钳制）
│   ├── domain/
│   │   ├── table/EscalationExecutionTable.kt     # kx_escalation_execution 只追加（§2.3.6）
│   │   ├── table/CarrierTypes.kt                 # StringListCarrier（targets_json）
│   │   └── repository/EscalationExecutionRepository.kt # insert/latestByObject/latestTerminal
│   │                                             #   （幂等谓词 + repeat 窗口，§2.5.7-②③）
│   └── web/
│       └── EscalationExecutionController.kt      # GET /escalation-executions（#13）+ mapper/EscalationExecutionMappers.kt
├── core/                                         # 域收口（§2.2）
│   ├── SlaFacade.kt                              # SlaDocumentClockPort + SlaProjectionPort 实现：onCreated/onConcluded/
│   │                                             #   onDeadlineExtended/onApproved/onProcessingStarted 编排下沉
│   │                                             #   DeadlineService；投影/计数查询聚合（§2.5.5 直调管线）
│   ├── SlaEvents.kt                              # 事件常量族 + 确定性 event_id 两式单点（词表见下）
│   └── SlaEventPublisherAdapter.kt               # SlaEventPublisher 缺省实现（Spring 事件 afterCommit 尽力而为档；
│                                                 #   outbox 升档随消息域 N1）
└── infra/                                        # 扫描与事件消费（§2.5）
    ├── DeadlineScanScheduler.kt                  # 单据时钟扫描：①催办②超期③TTR 越限（绝对预滤/DURATION 反解预滤两分支）
    │                                             #   ④TTO 越限 + 止表兜底（随 S6）⑤首响越限（R11，§2.4.1/§7-16）；
    │                                             #   段间独立 runCatching
    ├── EscalationScanScheduler.kt                # 升级链：DOC 轮 →（预算接力）TASK 轮（随 S6）；档位序/min-gap/
    │                                             #   预算/条带锁（§2.5.7-①②③④）
    ├── TaskClockEventConsumer.kt                 # TaskLifecycleEventPort 消费 → TaskClockService 起算/止表/暂停
    │                                             #   （随 S6；供给 = 流程域任务命令 outbox 事件，§7-12 联裁）
    ├── TtoBreachActionListener.kt                # sla.tto.breach 域内事件监听 → AUTO_ASSIGN/RECALL_REDISPATCH
    │                                             #   程序动作（随 S6；§6-8 换轨）
    ├── SlaProperties.kt                          # @ConfigurationProperties(kortex.sla) 单点（§2.8 全键 + scan-enabled；
    │                                             #   就绪门状态载体）
    └── SlaRegistrar.kt                           # SPI 装配：urge-recipient / timeout-action 能力清单
                                                  #   （listCapabilities("sla-escalation-action")，§6-9）
```

组件协作定式：**web → core → domain 单向**（规则 5）；扫描器与事件监听（infra）直调 core 服务与 domain 仓，不经 web。全部组件无状态可并发复用；时钟单源 = 注入 `java.time.Clock` bean（生产系统钟 / 测试钉固定钟——扫描、端口、事件确定性共用）；`@Transactional` 只挂 core 服务，扫描器与监听器走 `TransactionTemplate` REQUIRES_NEW 逐行短事务（原仓同构——DeadlineScanner.kt:56-59）；仓不发起新事务。跨域端口实现一律装配层或邻域注入，域内零邻域实现依赖（§2.1）。

**端口表（跨域/技术面走端口；接口落 kortex-api 手写跨域契约包——表单域 FormDataWriteHandler 先例；域内聚合直连 domain/repository）**：

| 端口                                   | 方法面                                                                                                                                                                                                                           | 供给方 / 消费方                                                                                      | 说明                                                                                                                                      |
| -------------------------------------- | -------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- | ---------------------------------------------------------------------------------------------------- | ----------------------------------------------------------------------------------------------------------------------------------------- |
| SlaDocumentClockPort                   | onCreated(businessKey, deadlineAt, slaKey, docStatus) / onConcluded(businessKey, conclusion) / onDeadlineExtended(businessKey, newDeadlineAt) / onApproved(businessKey)〔R11 arm〕/ onProcessingStarted(businessKey)〔R11 停表〕 | 本域 SlaFacade 实现；消费 = 表单运行态创建步序/状态命令/WorkOrderSlaBinding（表单域 §4.9.3/§4.11.5） | §2.1 入口① 同事务直调族；deadlineAt = 主表权威值（R4 副本同事务同步）；conclusion 形参 = 调用方终态上下文，时限结论判定权威在本域（§3.1） |
| SlaProjectionPort                      | businessKeysByFilter(UPCOMING/BREACHED/OVERDUE) / deadlineMark(businessKeys) / expectedResponseAt(businessKey)〔R11〕                                                                                                            | 本域 SlaFacade 实现；消费 = 工作台读面 / 表单运行态单据列表（§3.1）                                  | UPCOMING = [now, now+24h) 未越限未超期谓词单源；BREACHED/OVERDUE 口径切面随 §7-18                                                         |
| SlaConclusionPort / DeadlineCountPort  | conclusion 行读 / UPCOMING 计数                                                                                                                                                                                                  | 本域实现；消费 = 统计报表域（§3）                                                                    | NONE 不进分母；谓词与投影单源不复制                                                                                                       |
| RosterViewApi                          | dateType(date)                                                                                                                                                                                                                   | 排班值班域 RS1 真实供给；缺位期回落周一~五（§2.4 换轨行）                                            | 日历工作日判定（§2.5.7-⑤）                                                                                                                |
| OrgQueryApi / PersonProfileApi         | 组织树 / 人员 / 负责人查询                                                                                                                                                                                                       | 人员组织域（W 批）                                                                                   | 升级目标解析（§2.5.7-⑩）；空/异常 = 空目标降级                                                                                            |
| DispatchPipelineApi                    | resolve(TriggerType.ESCALATION, …)                                                                                                                                                                                               | 分派域                                                                                               | AUTO_ASSIGN/RECALL_REDISPATCH；已签收 SKIPPED 不自动改派                                                                                  |
| ManualCorrectionService 同族端口       | 决策行 record（MANUAL_\*，trigger=ESCALATION）                                                                                                                                                                                   | 分派域                                                                                               | MANUAL_QUEUE 入池（§2.5.3 动作表）                                                                                                        |
| DocumentPriorityPort                   | changePriority(businessKey, priority)                                                                                                                                                                                            | 表单运行态实现                                                                                       | CHANGE_PRIORITY 写回（R18 整改端口化）                                                                                                    |
| TaskLifecycleEventPort / TaskQueryPort | onEvent(TaskLifecycleEvent) / activeTasks(page, size) / getTask(taskId)                                                                                                                                                          | 事件 = 流程域任务命令经平台 outbox 发布（§7-12 联裁）；查询 = 装配层任务面                           | 随 S6；缺位 = TTO 时钟缺位降级（仅 TTR）                                                                                                  |
| UrgeRecipientPort                      | `resolve(businessKey): List<String>`                                                                                                                                                                                             | 缺省实现 = 分派决策行 final_assignee_keys 回查适配器（装配层）；∪ SPI（SlaRegistrar）                | 催办接收人（自动催办事件载荷与人工通道共用）                                                                                              |
| SlaEventPublisher                      | publish(event)                                                                                                                                                                                                                   | 缺省 = SlaEventPublisherAdapter（afterCommit）；outbox 档随消息域 N1                                 | 事件出站单点（§2.7）                                                                                                                      |

注记：ExtensionApproverApi 随 §7-10 移交表单运行态消费（供给仍归分派域），本域消费端口表不再列（§2.1 旧表述注记）；扫描页内**单据维度读**（③B 分支 DURATION 起算锚 startedAt / DOC_DWELL 锚 / 升级目标相对人 startedBy·handler / 催办载荷 title）与**表单组级声明读**（DOC 轮 escalationKey 解析）通道未定形——kx_work_order 主表与发布配置权威均在表单域侧、域间零依赖禁直读，随 §7-15 裁定（下文伪代码以 `documentRead` 占位名示意）。

**sla.\* 事件词表（发射面 / 发射点 / 幂等锚；登记随消息域 MessageEvents 并集 §7-12、预置规则种子其 §7-13）**：

| 事件族     | 事件                                 | 发射点（事务语义）                                                         | event_id / 幂等锚                                                                                                     |
| ---------- | ------------------------------------ | -------------------------------------------------------------------------- | --------------------------------------------------------------------------------------------------------------------- |
| deadline   | workorder.deadline.urge              | 扫描①段 markUrged 命中（CAS >0）逐行短事务内                               | sha256("${businessKey}\|${deadlineAt.toEpochMilli()}\|${eventType}") 全长（§2.5.1 ①行式；DeadlineScanner.kt:193-202） |
| deadline   | workorder.overdue                    | 扫描②段 markOverdue 命中，同上                                             | 同族全长式（eventType 区分）                                                                                          |
| breach     | sla.ttr.breach                       | 扫描③段 markTtrEscalated 命中，同上                                        | sha256("sla\|${businessKey}\|${eventType}").take(32)（§2.5.1 ③行式；SlaScanScheduler.kt:483-491）                     |
| breach     | sla.tto.breach                       | 扫描④段 markEscalated 命中（随 S6）                                        | 同族 take(32) 式（key = taskId）                                                                                      |
| breach     | sla.response.breach（提案名，§7-16） | 扫描⑤段 markResponseBreached 命中（R11，随 P6.6）                          | 同族 take(32) 式（key = businessKey，eventType 区分口径）                                                             |
| escalation | escalation.tier.fired                | EscalationActionExecutor REMIND/NOTIFY（含 repeat 窗口重发新行）动作事务内 | 幂等锚 = 执行记录行（同对象×档位终态谓词 + executedAt）——防重不在事件侧（§2.5.3）                                     |
| urge       | task.urged                           | 人工催办端点事务内（passed > 0 时）                                        | 幂等锚 = 频控行窗口（business_key × recipient）——频控即防重（§2.5.2）                                                 |

载荷统一携 businessKey + 时限值/口径字段；extension.request.\* 族随 §7-10 归表单域（§2.7 注记同）；词表只增不改，事件丢失按表聚合自愈（§2.7 权威口径）。

#### 2.5.5 扫描与执行管线（伪代码级）

**同事务直调管线（§2.4 换轨表执行器侧——触发源自流程事件/引擎面换轨为工单状态机命令与创建步序，表单域 §4.9.3/§4.11.5；调用方事务内，本域不自起事务）**：

```kotlin
// SlaFacade——onCreated（创建步序「截止时间提取」后同事务；deadline 无值也建空行——原仓同口径）
fun onCreated(businessKey: String, deadlineAt: Instant?, slaKey: String?, docStatus: DocStatus) {
    if (deadlineAt != null && !deadlineAt.isAfter(now())) throw SlaConflict(42264)  // 过去时刻拒绝，回滚提交（M07 行为对齐）
    val policy = slaKey?.let { policyService.resolveEnabled(it) }                   // 停用/缺位 = null 无 SLA 退化
    woDeadlineRepo.upsertRevive(businessKey, deadlineAt, slaKey, docStatus)         // 建行；INVALID 行复活 = 清 urged/overdue/
                                                                                    //   conclusion/escalated 四标记 + status=ACTIVE（M-5）
    val startedAt = documentRead.startedAt(businessKey)                             // 单据维度读——通道随 §7-15（提案：形参固化或读端口）
    if (policy?.ttr?.type == ClockType.DURATION)
        woDeadlineRepo.setNextDueAt(businessKey, calendar.advanceWorking(startedAt, policy.ttr.duration))
}                                                                                   // DURATION 预滤上界落值；ABSOLUTE/无 SLA 恒 NULL（§2.5.7-⑦）

fun onConcluded(businessKey: String, conclusion: DocConclusion) {                   // 办结同事务；② 段扫描兜底双保险（§3.1）
    woDeadlineRepo.writeConclusionAuto(businessKey, now())                          // 三分支 CASE（§2.5.7-⑫）；escalated_at 非空恒 OVERDUE
    woDeadlineRepo.invalidate(businessKey)                                          // status → INVALID 退出扫描
}

fun onDeadlineExtended(businessKey: String, newDeadlineAt: Instant) {               // 延期批准同事务（表单域 §4.9.3）
    woDeadlineRepo.updateDeadline(businessKey, newDeadlineAt)                       // 副本同步 + DURATION 行 next_due_at 重算；
}                                                                                   //   urge_deadline_at ≠ 新值 → 防重自然重臂，无显式清列（§2.5.2）

// R11 工单首响 arm/disarm（表单域 §4.11.5 WorkOrderSlaBinding 触发；形态提案 §2.4.1，增补批 §7-16）
fun onApproved(businessKey: String) {                                               // 审批通过（或无审批创建）时点 arm
    val tto = boundPolicyOf(businessKey)?.tto ?: return                             // 无 SLA/无 TTO 口径 → response_deadline_at 恒 null
    woDeadlineRepo.armResponse(businessKey, when (tto.type) {
        ClockType.DURATION -> calendar.advanceWorking(now(), tto.duration)          // 工作时长前推（§2.5.7-⑤）
        ClockType.AT -> tto.atOnDate(now())                                         // 审批日 HH:mm 自然时刻（不因日历漂移）
        else -> return                                                              // ABSOLUTE 不适用首响（TTO 分侧值域已拦，防御位）
    })
}

fun onProcessingStarted(businessKey: String) {                                      // 接单（processing_started_at 首写）同事务停表
    woDeadlineRepo.stopResponse(businessKey, now())                                 // processing_started_at > response_deadline_at →
}                                                                                   //   response_breached_at 补判落值；⑤ 段兜底未停表行
```

**DeadlineScanScheduler 管线（段间独立 runCatching，单段失败不拖整轮；批 = SlaProperties.scan.batchSize 200，页上限 = 50 页常量）**：

```kotlin
fun scanOnce() {
    if (!props.scan.enabled || !ready) return                       // 就绪门 = ApplicationReadyEvent（迁移完成后时序）
    val now = clock.instant()
    runCatching { scanUrges(now) }.onFailure { log.warn(it) }       // ① 催办
    runCatching { scanOverdues(now) }.onFailure { log.warn(it) }    // ② 超期（与①同骨架：scanDueOverdues + markOverdue 一次 CAS）
    runCatching { scanTtrBreaches(now) }.onFailure { log.warn(it) } // ③ TTR 越限（两分支）
    runCatching { scanResponseBreaches(now) }.onFailure { log.warn(it) }  // ⑤ 首响越限（R11，随 P6.6）
    if (taskFacePresent) {                                          // ④ 段随 S6（TaskQueryPort 缺位不执行 = TTO 缺位降级）
        runCatching { scanTtoBreaches(now) }.onFailure { log.warn(it) }
        runCatching { sweepStopped(now) }.onFailure { log.warn(it) }
    }
}

fun scanUrges(now: Instant) {                                       // ① 催办：提前量窗口 + 截止值防重（idx_wo_deadline_scan）
    val due = readTx { woDeadlineRepo.scanDueUrges(now, now + props.urge.leadMinutes.minutes, batch) }
    for (row in due) shortTx {                                      // 逐行独立短事务——单行失败不阻塞整轮
        if (woDeadlineRepo.markUrged(row.businessKey, now) > 0) {   // SET urge_deadline_at = deadline_at, urged_at = now
            publish(SlaEvents.woDeadlineUrge(row, urgeRecipientResolver.resolve(row.businessKey)))
            audit.taskOp(SlaEvents.woDeadlineUrge, row.businessKey) // 0 行 = 已处理：不发事件不记审计（CAS 计数闸）
        } }                                                         //   ——scanEmit 骨架，DeadlineScanner.kt:110-152 行为锚
}

fun scanTtrBreaches(now: Instant) {                                 // ③ 两分支：绝对时点 SQL 预滤 / DURATION 反解预滤（§2.5.1 段表）
    val policies = readTx { slaPolicyRepo.listEnabled() }.associateBy { it.slaKey }  // 轮首全量启用策略 map（资产数小免缓存）
    var cursor = 0L                                                 // 游标每轮复位（局部变量）——复位合法性 = 候选集有界（§2.5.7-④）
    while (pages++ < MAX_SCAN_PAGES) {                              // 分支 A 绝对时点：deadline_at < now 索引预滤，落标即出窗
        val page = readTx { woDeadlineRepo.scanTtrBreachCandidatesAfter(now, cursor, batch) }
        if (page.isEmpty()) break
        for (row in page) {
            if (row.suspended) continue                             // 挂起行跳过不落标
            val spec = specOf(policies[row.slaKey] ?: continue) ?: continue
            if (spec.type == ClockType.ABSOLUTE) markTtrBreach(row, now)
        }                                                           // 非 ABSOLUTE 行跳过（分支 B 承载）
        cursor = page.last().id; if (page.size < batch) break
    }
    cursor = 0L; pages = 0
    while (pages++ < MAX_SCAN_PAGES) {                              // 分支 B DURATION：next_due_at 反解预滤
        val page = readTx { woDeadlineRepo.scanTtrDurationCandidatesAfter(now, cursor, batch) }
        if (page.isEmpty()) break                                   //   谓词 …∧ next_due_at IS NOT NULL ∧ next_due_at <= now
        val dims = documentRead.byBusinessKeys(page.map { it.businessKey })  // 页内单据维度批装一次（读通道 §7-15）
        for (row in page) {
            if (row.suspended) continue
            val policy = policies[row.slaKey] ?: continue           // 策略停用/删除：在途保留不推进越限
            val spec = specOf(policy) ?: continue                   // 口径解析失败告警跳过（调用方降级不计时）
            if (pauseHolds(policy, row)) continue                   // 委托/等待判定期跳过（区间不回补；day-one 无源恒 false）
            if (calendar.breachedByDuration(spec, dims.startedAt(row.businessKey), pausedTotalMs = 0L, pausedFrom = null, now))
                markTtrBreach(row, now)                             // 权威判定在页内——预滤仅候选上界（§2.5.1 ③）
        }
        cursor = page.last().id; if (page.size < batch) break
    }                                                               // 达 50 页上限：warn 留痕本轮截断下轮继续（§2.5.7-④）
}

fun markTtrBreach(row: WoDeadlineRow, now: Instant) = shortTx {
    if (woDeadlineRepo.markTtrEscalated(row.businessKey, now) > 0)  // CAS：escalated_at IS NULL 条件
        publish(SlaEvents.slaTtrBreach(row), eventId = sha256Hex("sla|${row.businessKey}|sla.ttr.breach").take(32))
}

fun scanResponseBreaches(now: Instant) {                            // ⑤ 首响越限（R11 增设段，§2.4.1 提案 / §7-16）
    var cursor = 0L                                                 // 谓词：ACTIVE ∧ 在途 ∧ suspended=0 ∧
    while (pages++ < MAX_SCAN_PAGES) {                              //   response_deadline_at <= now ∧ response_breached_at IS NULL
        val page = readTx { woDeadlineRepo.scanResponseBreachesAfter(now, cursor, batch) }
        if (page.isEmpty()) break                                   //   （未 arm/无 TTO 行天然出窗）；索引复用 idx_wo_deadline_scan
        for (row in page) shortTx {
            if (woDeadlineRepo.markResponseBreached(row.businessKey, now) > 0)
                publish(SlaEvents.slaResponseBreach(row))           // 事件名提案 §7-16；take(32) 式 event_id
        }
        cursor = page.last().id; if (page.size < batch) break
    }
}
```

段② 超期 = markOverdue `SET overdue_at = now WHERE overdue_at IS NULL AND deadline_at < now` 一次 CAS（scanEmit 共用形，不重复展开）；段④ TTO 越限 + 止表兜底随 S6（RUNNING 行 id 游标 + 口径快照判定 + 活体复查，§2.5.7-⑨；SlaScanScheduler.kt:102-138/378-428 行为锚）。

**EscalationScanScheduler 管线（升级链独立节奏；RoundBudget 单轮预算 200 + DOC 轮 → TASK 轮预算接力）**：

```kotlin
fun scanOnce() {
    if (!props.scan.enabled || !ready) return
    val chains = escalationPolicyService.listEnabledParsed()        // 停用链不装载；装载失败本轮跳过
    if (chains.isEmpty()) return
    val st = ScanState(now = clock.instant(), chains = chains,
        budget = RoundBudget(props.escalation.batchBudget),         // 200
        minGap = props.escalation.minGapMinutes.minutes,            // 15（链级覆盖在 runObject 内解析）
        repeatDefault = props.escalation.repeatIntervalMinutes)     // 240
    runCatching { scanDocs(st) }.onFailure { log.warn(it) }
    if (!st.budget.exhausted()) runCatching { scanTasks(st) }.onFailure { log.warn(it) }  // TASK 轮随 S6
}

fun scanDocs(st: ScanState) {                                       // DOC 对象轮：在途单据 id 游标推进（scanEscalationDocsAfter）
    var cursor = 0L
    while (pages++ < MAX_SCAN_PAGES) {
        val docs = readTx { woDeadlineRepo.scanEscalationDocsAfter(cursor, batch) }  // ACTIVE ∧ 在途 ∧ suspended=0
        if (docs.isEmpty()) return
        val dims = documentRead.byBusinessKeys(docs.map { it.businessKey })  // 页内批装（startedBy/startedAt，§7-15）
        for (doc in docs) {
            if (st.budget.exhausted()) return
            val chainKey = resolveDocChain(doc) ?: continue         // 表单组级声明（通道 §7-15；解析失败按缺位跳过）
            runObject(st, ref = docRef(chainKey, doc), breach = EscalationBreach(
                ttrBreach = doc.escalatedAt != null,                // TTR_BREACH 档触发输入
                docDwellAnchor = dims.startedAt(doc.businessKey)),  // DOC_DWELL 锚（自然时间口径）
                ctx = escalationCtx(doc, dims))                     // subject/initiator 相对人上下文
        }
        cursor = docs.last().id; if (docs.size < batch) return
    }
    log.warn("DOC 轮达游标页上限（本轮截断，下轮继续）")
}

fun runObject(st: ScanState, ref: ChainRef, breach: EscalationBreach, ctx: EscalationCtx) {
    var lastExec = readTx { executionRepo.latestByObject(ref.key, ref.objectKey) }?.executedAt
    val chainMinGap = ref.chain.minGapMinutes?.minutes ?: st.minGap // 链级覆盖 > 平台键缺省
    for ((idx, tier) in ref.tiers.withIndex()) {                    // 档位序执行（数组序 = 执行序）
        if (st.budget.exhausted()) return
        if (!conditionMet(tier, st.now, breach, ctx)) continue      // 四型判定（§2.5.3；Dwell = 自然时间）
        if (lastExec != null && Duration.between(lastExec, st.now) < chainMinGap)
            return                                                  // min-gap：本轮该对象停止，阶梯不跃迁（§2.5.7-②）
        val repeatMin = tier.repeatIntervalMinutes                   // repeat 三级缺省：档位级 → 链级（提醒类）→ 平台键 240
            ?: (ref.chain.repeatIntervalMinutes ?: st.repeatDefault).takeIf { tier.action in REMINDER_LIKE }
        val windowStart = repeatMin?.let { st.now - it.minutes }
        val targets = if (tier.action in TARGETED_ACTIONS) targetResolver.resolve(tier.target, ctx) else emptyList()
        val outcome = try {
            tierLockOf(ref.key, ref.objectType, ref.objectKey, idx).withLock {  // 64 条带 ReentrantLock（§2.5.7-③）
                shortTx {                                          // 幂等终态检查并入动作事务（跨事务 check-then-act 竞态修复）
                    if (executionRepo.latestTerminal(ref.key, ref.objectKey, idx, windowStart) != null)
                        return@shortTx null                        // 竞态败者：不计预算不记动作指标
                    val result = actionExecutor.execute(tier, ctx.withTargets(targets))  // 动作 + 执行记录同事务
                    executionRepo.insert(result.toRow(executedAt = st.now))
                    result
                } }
        } catch (ex: Exception) {
            st.budget.consume()
            runCatching { shortTx { executionRepo.insert(failedRow(tier, ref, ex)) } }  // 独立短事务落 FAILED（消息截 500）
            continue                                               // 不阻塞其余对象，下轮重试
        }
        outcome ?: continue
        st.budget.consume()
        if (outcome is Success) lastExec = st.now                   // 仅 SUCCESS 推进 min-gap 锚
    }
}
```

**纪律要点（事务 / 幂等 / 并发 / 重试）**：

1. **事务边界**：直调族 = 调用方事务内（本域不自起事务）；扫描命中行与档位动作 = 逐条/逐档独立短事务 REQUIRES_NEW；FAILED 行 = 动作事务整体回滚后另起独立短事务；`@Transactional` 只挂 core 服务，仓不发起新事务。
2. **幂等主闸 = CAS 落标（标记类四族）**：markUrged / markOverdue / markTtrEscalated / markResponseBreached（任务级另加 markEscalated / stopClock）——条件 UPDATE 影响行数判定，0 行即已处理不发事件不记审计；DB 级原子，多实例天然安全（d03 #6 收窄口径：该性质**仅覆盖标记类落标**）。升级链动作面互斥 = 条带锁 + 锁内终态复查（单实例 JVM 锁气密；多实例库级互斥随 §7-8）。
3. **确定性 event_id 两式**（词表 §2.5.4）：催办/超期族全长 / 越限族 take(32)——缺 outbox 期不依赖（第二重），语义保留在载荷供消费方幂等。
4. **游标分页**：id 游标每轮复位 + 批 200 × 50 页上限；复位合法性前提 = 预滤反解压回候选集（§2.5.7-④）；达上限 warn 留痕下轮继续（不静默丢）。
5. **无版本 CAS**：kx_wo_deadline 更新全走状态谓词 CAS（§2.3.1——version_no 列在场不用）；策略/链资产面 = 乐观锁 version_no（40994/40955）。
6. **调度**：@Scheduled cron 两键独立节奏（§2.8）；cron 型同轮不重叠 = 单实例假设（§7-8）；`scan-enabled=false` + 测试直调 scanOnce 断言（关停口径）。
7. **幂等键端点**（策略/链 CRUD、urge）复用平台幂等底座（接入集成域 §2-4；域内不建幂等表——流程域 START 幂等同款先例）。
8. **虚拟线程**：扫描线程串行、命中行顺序处理（§2.5 既有）；VT 并行化与 JFR pinning 留证随 §7-8 压测。

#### 2.5.6 时钟状态机与域契约（2026-11-07 补充）

**域契约（关键 sealed interface；行为对齐原仓、结构按 Kortex2 收口）**：

```kotlin
sealed interface TaskLifecycleEvent {              // §7-12 联裁：供给 = 流程域任务命令 outbox 事件（随 S6）
    data class Created(val taskId: String, val businessKey: String, val claimed: Boolean) : TaskLifecycleEvent
    data class Claimed(val taskId: String, val signedAt: Instant) : TaskLifecycleEvent
    data class Completed(val taskId: String) : TaskLifecycleEvent
    data class InstanceSuspended(val instanceId: String) : TaskLifecycleEvent
    data class InstanceResumed(val instanceId: String) : TaskLifecycleEvent
}                                                  // 消费 = TaskClockEventConsumer；事件族对齐流程域 flow.* 任务面词表（流程引擎核心设计 §2.5.5）

sealed interface TierOutcome {                     // 档位动作执行结果（存储态 SUCCESS/FAILED/SKIPPED，§2.5.3）
    data class Success(val targets: List<String>, val detail: String? = null) : TierOutcome
    data class Skipped(val reason: String) : TierOutcome
    data class Failed(val message: String) : TierOutcome
}                                                  // toRow() 落 targets_json（FAILED 行 null）+ status 串（原仓 TierActionOutcome 同语义收口）

sealed interface UrgePass {                        // 人工催办通道结果（§2.5.2）
    data class Passed(val passed: Int, val throttled: Int) : UrgePass   // passed > 0 → task.urged 事件 + 留痕
    object ThrottledAll : UrgePass                                     // 全接收人频控命中 → 40975 显式拒绝不静默
}
```

**kx_wo_deadline 行生命周期（arm/disarm/消费状态机——R11 边界：arm/disarm 由工单状态机执行器触发，本域只持计时与落标，不算策略、不跑状态机——表单域 §4.11.2 职责封闭②）**：

| from ↓ \ 触发 → | onCreated（建行/复活）                                                                   | 扫描段（①②③⑤）                           | R11 arm / 停表                                                 | onDeadlineExtended                         | onConcluded                          |
| --------------- | ---------------------------------------------------------------------------------------- | ---------------------------------------- | -------------------------------------------------------------- | ------------------------------------------ | ------------------------------------ |
| （不存在）      | INSERT ACTIVE（deadline 副本 / sla_key / next_due_at 落值；过去时刻 42264 拒——回滚提交） | —                                        | —                                                              | —                                          | —                                    |
| ACTIVE          | 同键 UQ 拒（单行生命周期；复活仅走 INVALID 行）                                          | 标记位条件落标（下表；CAS 0 行吸收重放） | response_deadline_at 落值 / response_breached_at 补判（§7-16） | 副本同步 + 防重自然重臂 + next_due_at 重算 | conclusion 判定（§2.5.7-⑫）→ INVALID |
| INVALID         | revive：清四标记 + → ACTIVE（重新发起，M-5）                                             | 谓词出窗                                 | —                                                              | —                                          | —（终态幂等）                        |

标记位迁移（正交位，随 revive 复位）：

| 标记位                                      | 置位（一次 CAS）                               | 复位 / 重臂                                        | 判定语义                                                                           |
| ------------------------------------------- | ---------------------------------------------- | -------------------------------------------------- | ---------------------------------------------------------------------------------- |
| urge_deadline_at                            | ①段 markUrged 列间赋值原子占用                 | 延期批准自然重臂（不等式成立，无显式清列——§2.5.2） | 截止值防重：同截止值只催一次                                                       |
| overdue_at                                  | ②段 markOverdue                                | revive 复位                                        | deadline_at < now ∧ 在途                                                           |
| escalated_at                                | ③段 markTtrEscalated                           | revive 复位                                        | 分支 A/B 命中（TTR 越限）                                                          |
| response_deadline_at / response_breached_at | arm 落值 / 停表补判 ∧ ⑤段 markResponseBreached | revive 复位（R11 提案，§7-16）                     | 首响 = processing_started_at 对 arm 时点口径（§2.5.7-⑪）                           |
| conclusion                                  | onConcluded 同事务（②段兜底双保险，§3.1）      | revive 复位                                        | 三分支 CASE；escalated_at 非空恒 OVERDUE；挂起行跳过判定不落标（suspended 投影列） |

**kx_task_deadline 行状态机（随 S6；口径快照锁定——D26④）**：

| from ↓ \ 事件 → | task.created（复核通过）                                                                                                | claimed / completed / 实例终结族                                                                          | instance.suspended / resumed                                                                   | ④段越限                                                                                  | 兜底差集 + 活体复查                       |
| --------------- | ----------------------------------------------------------------------------------------------------------------------- | --------------------------------------------------------------------------------------------------------- | ---------------------------------------------------------------------------------------------- | ---------------------------------------------------------------------------------------- | ----------------------------------------- |
| （不存在）      | → RUNNING（tto_type/tto_value 口径快照落行；创建即指派 / 加签子任务不起算；insertStart 幂等 = 查空 + ON CONFLICT 回读） | —                                                                                                         | —                                                                                              | —                                                                                        | —                                         |
| RUNNING         | —（幂等命中）                                                                                                           | → STOPPED（CAS status=RUNNING；conclusion = escalated ∨ breached ? OVERDUE : ON_TIME；口径解析失败 NONE） | paused_at 置位（CAS IS NULL）/ 复位 CAS = 期望值 + workingMillisBetween 折算累计（防并发错账） | escalated_at IS NULL → 落值（双条件 CAS）+ sla.tto.breach + REMIND 计痕 / 程序动作走监听 | → STOPPED（concludeSweep 同式，§2.5.7-⑨） |
| STOPPED         | —                                                                                                                       | —（CAS 0 行吸收重放）                                                                                     | —                                                                                              | —（出窗）                                                                                | —（出窗）                                 |

催办标记与频控行状态机见 §2.5.2、升级链档位执行状态机见 §2.5.3（既有，不重复展开）。

#### 2.5.7 关键算法展开（评审对照锚）

**① 升级链二级链解析与轮内记忆化**：DOC 轮单级 = 表单组级 escalationKey 声明（读取通道随 §7-15；解析失败按缺位跳过本轮对象）；TASK 轮（随 S6）二级 = SLA 绑定链（策略启用 ∧ tto_breach_action=ESCALATION ∧ escalation_key 非空）> 表单组级——原仓三级（节点级 > SLA 绑定 > 流程级）收窄为二级，节点级随无节点本体裁（§2.4 换轨行，§7-13 联裁）；各级轮内记忆化（键空间 slaKey / 表单组配置键互不同构，EscalationScanScheduler.kt:517-594 行为锚）；停用链 = 装载期过滤（listEnabledParsed）。

**② min-gap 阶梯不跃迁 + repeat-interval 三级窗口**：同对象相邻档位间隔 = latestByObject(...).executedAt（仅 SUCCESS 推进）距 now < minGap → 本轮该对象停止（不跃迁到更高档）；重发窗口 = latestTerminal 谓词携 windowStart（档位级 repeatIntervalMinutes → 链级 → 平台键 240 三级缺省，仅 REMIND/NOTIFY 适用，其余动作恒幂等一次）——EscalationScanScheduler.kt:337-354 行为锚。

**③ 条带锁 + 锁内终态复查**：64 条带 ReentrantLock（哈希取带，碰撞只致无害串行化）；锁内短事务 = latestTerminal 谓词 → 动作执行 → 执行记录 insert 三步原子（跨事务 check-then-act 竞态修复，:377-425）；竞态败者不计预算不记动作指标；单实例 JVM 锁气密，多实例 = PG advisory lock / ShedLock 随 §7-8——并发防重第 1 条 CAS 主闸仅覆盖标记类落标四族，动作面互斥独由此锁承载（d03 #6 收窄口径）。

**④ 游标分页与预滤反解（d03 P0 复核口径）**：全部扫描面（③两分支 / DOC 轮 / ④RUNNING 轮 / 兜底轮）= id 游标 `afterId > 上一页最大 id` + 批 200 + 50 页上限；**游标为每轮复位局部变量**（原仓实态 cursor 归零——SlaScanScheduler.kt:229/254/389，非跨轮持久）；复位合法的前提 = 候选集有界：分支 A 已越限未落标行落标即出窗（任意行有限轮内必进窗）、分支 B next_due_at 预滤把候选压回「本分钟真正可能越限」行（≠ 在途总量）；达 50 页上限 warn 留痕本轮截断下轮继续。

**⑤ 业务日历计算（BusinessCalendarTest 8 用例对照）**：窗口解析 = `HH:mm-HH:mm` 多段逗号分隔，任一段非法（段数 0 / 起 ≥ 止 / 格式不合法）**整体回退缺省** 09:00-18:00（parseWindows 不部分生效——BusinessCalendar.kt:172-186）；工作日 = dateType ∈ {WORKDAY, ADJUSTED_WORKDAY}，契约缺席或调用异常回落星期判定（isWorkday runCatching——:39-47）；`workingMillisBetween` = [from, to) 逐日迭代 × 每日各窗口本地时刻重叠毫秒求和（from ≥ to = 0；窗口未配置 = 自然时间全长——:59），截断上限 3660 自然日（越限判定饱和防死循环）；`advanceWorking` = 自 from 沿日历累计达阈值时刻（非工作时段顺延；病态大阈值超 3660 日 → null 饱和不造远期假时刻——:135-164）；暂停代数移项 = 调用方以 `threshold + pausedTotalMs` 作 duration 传入（与 breachedByDuration 同一代数式——:129-133 注记）；计时区 = 构造注入 ZoneId（缺省系统时区——原仓同口径 :26，SLA 唯一时区语义载体；容器部署无 TZ 保证的风险面见评审 d03 #4，处置随评审批）。

**⑥ EscalationSpec 编解码（EscalationSpecCodecTest 10 用例对照）**：解析 = EscalationTiersCarrier 宽容反序列化（KJson 单例 ignoreUnknownKeys——Kortex2 差异：原仓 strict mapper 未知键拒绝收敛为宽容 + 服务层值域校验，§2.3.9 载体纪律）；校验 42278：档位数 1..20 / Dwell 触发阈值必填且 ISO-8601 可解析 / 动作键 ∈ 内置七键 ∪ 插件正则 `^[a-z0-9][a-z0-9-]{0,63}$` / 目标 ref·level（ROLE/ORG 缺 ref 拒、SUPERVISOR level ≥ 1、调度中心 ref 可选）/ repeatIntervalMinutes ≥ 1（EscalationPolicyModels.kt:151-199 行为锚）；序列化 = 枚举名同串直映（存储形态与原仓逐字节一致）。

**⑦ next_due_at 反解与重算**：建行绑定时 DURATION-TTR 行落值 `advanceWorking(startedAt, ttr.duration)`（startedAt = 主表发起时刻——D40 改源锚，读通道随 §7-15）；重算时点 = 延期批准（onDeadlineExtended）与暂停恢复（触发源引入后，§7-17）；ABSOLUTE/无 SLA 行恒 NULL（天然出窗，等价 `sla_mode='DURATION'` 模式预滤）；扫描谓词 `next_due_at <= now` 承载于 idx_wo_deadline_sla_scan 尾列——预滤仅作候选上界，页内仍按日历工作时长 + 挂起/暂停精确判定（权威判定在页内，§2.5.1 ③）。

**⑧ 催办频控（UrgeServiceTest 6 用例对照）**：逐接收人条件 UPDATE 先行——`SET last_urge_time = now, urge_count = urge_count + 1 WHERE business_key = ? AND recipient = ? AND last_urge_time < now − 窗口`，影响行数 = 放行；行不存在 → INSERT（urge_count=1），UQ 兜底并发双插、落败方 PG 事务中止 → 40950 收口（RuntimeRepositories.kt:85-139）；窗口 = kortex.sla.urge.min-interval-minutes 缺省 240；全部接收人命中（passed=0）→ 40975 显式拒绝不静默；自动通道不经频控行（截止值防重为自动通道唯一防重——双通道独立，§1.2-4）。

**⑨ 止表兜底活体复查**：④段兜底 = RUNNING 行集（id 游标）∖ TaskQueryPort 活动任务集（分页 200×50）差集；仅对可疑行（不在快照集内）付费一次 getTask 单查——防「快照采集与时钟行读取两无关联时点」竞态误止表（快照窗口内 task.created 插入的存活新行；SlaScanScheduler.kt:407-412 评审 G-R1）；复查在场 → 跳过；缺席 → stopClock CAS + concludeSweep（escalated_at 非空恒 OVERDUE → 口径解析失败 NONE → breached ? OVERDUE : ON_TIME——:430-444）。

**⑩ SUPERVISOR 防自批上溯与调度中心回退**：SUPERVISOR(N, relativeTo) = 相对人（INITIATOR 缺省 / CURRENT_HANDLER）主属组织沿行政父链上溯第 N 级组织的**负责人**；「负责人 = 本人时上溯一级」（防自批）；空位续上溯至根、无解 = 空目标降级（提醒类仅留痕）；REGION|COMPANY_DISPATCH_CENTER = 主体归属链上调度中心组织 dispatch_center_actor，缺位回退该组织负责人（§1.2-6 行为锚；域内自持与分派域 OrgSuperiorResolver 同算法不同实例——§6-10，对照测试双域各自覆盖）。目标解析仅 TARGETED_ACTIONS 付费读契约，其余动作免解析。

**⑪ 首响 arm/disarm（R11 接线，提案形态 §2.4.1 / 增补批 §7-16）**：arm = onApproved 时点按绑定策略 tto 口径前推（DURATION → advanceWorking(审批时点, duration) 工作时长；AT → 审批日 HH:mm 自然时刻，不因日历漂移）；停表 = onProcessingStarted 同事务直判 `processing_started_at > response_deadline_at` → response_breached_at 落值，⑤段兜底未停表在途行；无 SLA / 无 TTO 口径 = 恒 null（expectedResponseAt 投影 null——前端「无时限不渲染」口径同源，§4）；工单到期超时不改工单状态（overdue / 首响越限均仅投影 + 事件——§2.3.2/§2.4.1）。

**⑫ 结论判定公式（writeConclusionAuto）**：`deadline_at IS NULL → NONE`（不进统计分母——统计域 §2.4.1 按时率公式）；`escalated_at 非空 ∨ overdue_at 非空 ∨ deadline_at < now → OVERDUE`；否则 `ON_TIME`（SQL CASE 单语句——DeadlineRepository.kt:177-189）；escalated_at 非空恒 OVERDUE（越限即败不再比对时点）；DURATION-TTR 办结回算 = 同日历口径 breachedByDuration（day-one pausedTotalMs 恒 0、委托/等待区间不回补——StatusWritebackConsumer.kt:155-188 行为自洽，d03 #2 ⚠️ 收窄口径；精确暂停累计承载随 §7-17）。

### 2.6 契约面（spec-first）

- 新 `openapi/sla.yaml` 聚合原仓两段（contract-gen 脚本扩展支持从 workorder.yaml/runtime.yaml 提取 SLA 面路径；双侧生成：kortex-api `openApiGenerateSla` + api-client gen/sla.d.ts 入库走 diff 门禁）。
- **携带面 ~20 path**：sla-policies CRUD 5 + escalation-policies CRUD 5 + **sla-node-bindings CRUD 5（2026-11-15 节点级规则裁定，§2.3.10）** + escalation-executions 1（只读分页，businessKey/escalationKey 过滤）+ documents/{businessKey}/deadline 1 + documents/{businessKey}/task-deadlines 1（随 S6）+ **新增**：documents/{businessKey}/urge 1（催办操作，§7-3）+ extensions 族 ~2-3（创建/清单/审批，§7-4）。
- 时限档位筛选（原仓待办 deadlineFilter=UPCOMING\|BREACHED\|OVERDUE + deadlineMark）形态待裁定：提案 = SlaProjectionPort 供给表单运行态单据列表嵌入（参数下推谓词，UPCOMING 24h 窗口服务端单源），前端不重复计算。
- 错误码：码名继承（WO_DEADLINE_PAST / URGE_THROTTLED 40975 / SLA 策略 40993/40994 / 升级链 40453/40954/40955 等），**码值随 S0 从原仓掘取核对入 docs/ 存档，不凭印象落值**（人员组织域 W0 同款纪律）。权限归栏面（原仓升级链端点 DESIGNER 归栏、不挂 /runtime 前缀）随 D24 平台守卫裁定（人员组织域 §7-2 同批）。

#### 2.6.1 端点明细表（入参/出参要点掘取自原仓 workorder.yaml:110-296 / runtime.yaml:772-885 实文；路径形以 S0 提取产物为准）

| #     | 方法 路径                                                                                                    | operationId                                   | 用途                                                                                                     | 入参要点                                                                                                                             | 出参要点                                                                        | 错误码                                                                    |
| ----- | ------------------------------------------------------------------------------------------------------------ | --------------------------------------------- | -------------------------------------------------------------------------------------------------------- | ------------------------------------------------------------------------------------------------------------------------------------ | ------------------------------------------------------------------------------- | ------------------------------------------------------------------------- |
| 1     | GET /sla-policies                                                                                            | listSlaPolicies                               | 策略列表（含停用；资产数小全量返回——绑定引用选择与管理页消费）                                           | —                                                                                                                                    | SlaPolicy[]（SlaPolicyUpsert 载荷结构：tto/ttr 两口径 + pause + 动作 + 绑定键） | 401 / 500                                                                 |
| 2     | POST /sla-policies                                                                                           | createSlaPolicy                               | 新建（sla_key 唯一不可改）                                                                               | IdempotencyKey 必填；SlaPolicyUpsert                                                                                                 | SlaPolicy                                                                       | 40993 / 422 / 500                                                         |
| 3     | GET /sla-policies/{slaKey}                                                                                   | getSlaPolicy                                  | 详情                                                                                                     | slaKey                                                                                                                               | SlaPolicy                                                                       | 404 / 500                                                                 |
| 4     | PUT /sla-policies/{slaKey}                                                                                   | updateSlaPolicy                               | 更新（键不可改；内容实时生效不进版本三元组）                                                             | IdempotencyKey；SlaPolicyUpsert（PUT 时 slaKey 与路径一致；version 必填乐观锁）                                                      | SlaPolicy                                                                       | 404 / 40994 / 422 / 500                                                   |
| 5     | DELETE /sla-policies/{slaKey}                                                                                | deleteSlaPolicy                               | 删除（在途绑定退化无 SLA，引用不回溯改写；时钟行保留供查询）                                             | IdempotencyKey；version（冲突 40994）                                                                                                | object                                                                          | 404 / 409 / 500                                                           |
| 6     | GET documents/{businessKey}/deadline                                                                         | getDocumentDeadline                           | 时限详情（倒计时 / 超期 / 延期审批中标记 / 申请历史）                                                    | businessKey                                                                                                                          | 时限详情对象（deadlineAt / 倒计时投影 / deadlineMark / 在途延期摘要）           | 40490 / 500（2026-11-14 WB 批联裁定案——行缺席 = WO_NOT_FOUND 同码防枚举） |
| 7     | GET documents/{businessKey}/task-deadlines                                                                   | listTaskDeadlines                             | 任务级 TTO 时钟记录（该单全部任务起算/签收/止表/结论/已升级——随 S6）                                     | businessKey                                                                                                                          | TaskDeadlineRecord[]（startedAt 起 sort）                                       | 404 / 500                                                                 |
| 8     | POST documents/{businessKey}/urge                                                                            | urgeDocument                                  | 人工催办（**新增契约，§7-3**；原仓挂实例操作 op=URGE 无独立端点）                                        | IdempotencyKey；{comment?}（可省）                                                                                                   | {passed, throttled}（频控计数回显）                                             | 404 / 40975 / 40950 / 422 / 500                                           |
| 9-12  | GET/POST /escalation-policies；GET/PUT/DELETE /escalation-policies/{escalationKey}                           | list/get/create/update/deleteEscalationPolicy | 升级链 CRUD（同 1-5 同形；tiers minItems=1 maxItems=20，minGap/repeatInterval ≥1）                       | 同上；EscalationPolicyUpsert（tiers 档位数组 + 链级防风暴参数）                                                                      | EscalationPolicy（tiers 回显）                                                  | 40453 / 40954 / 40955 / 42278 / 422                                       |
| 13    | GET /escalation-executions                                                                                   | listEscalationExecutions                      | 档位执行记录分页（幂等查询 + 报表聚合面）                                                                | businessKey / escalationKey（至少其一——原仓口径）+ page/size                                                                         | EscalationExecutionPage（status 三值 + targets + detail）                       | 401 / 500                                                                 |
| 14-18 | GET /sla-node-bindings；POST /sla-node-bindings；GET/PUT/DELETE /sla-node-bindings/{processDefKey}/{nodeKey} | list·create·get·update·deleteSlaNodeBindings  | 节点停留规则 CRUD（**2026-11-15 裁定新增，非原仓契约**；list 支持 processDefKey 过滤——按流程批取绑定面） | IdempotencyKey（写）；PUT 路径两键 + version 乐观锁；Upsert 载荷 = dwellDuration（ISO-8601）+ escalationKey? + enabled + description | SlaNodeBinding（含 versionNo/审计四件套）                                       | 40493 / 40995 / 40996 / 42282 / 422 / 500                                 |

路径注记：#6/#7 原仓挂 workorder.yaml（/work-orders/{businessKey}/deadline、/work-orders/{businessKey}/task-deadlines）——Kortex2 换轨单据面 documents 形（单据读面归工作台读面域，本域携时限语义两端点；前缀归属随 S0 提取定）；#9-12 原仓不挂 /runtime 前缀（DESIGNER 归栏，M08 §4.14 表尾）——Kortex2 承接该归栏形态（D24 守卫裁定后落位）；**extensions 族（原 /runtime/instances/{bk}/extension-requests ×2 + /extension-requests/{id}/operations）随 §7-10 移交表单运行态契约族 `/form-data/{businessKey}/extensions`（表单域 §4.9.2），本文携带面相应减 ~3 path**（~20 path 对账注记：12 + urge 1 + node-bindings 5〔2026-11-15 裁定〕+ 延期移交前预留 ≈ 对账，S0 以实提 path 清单对账）。

#### 2.6.2 错误码逐码清单（码值掘取自原仓 WorkorderErrorCodes.kt / RuntimeErrorCodes.kt 实码常量——S0 掘取存档核对项就此消账；段位 = 五位〔三位 HTTP + 段内序号〕AGENTS.md 定式）

| 码    | HTTP | 常量                                | 语义                                                   | 抛出点                                                                                                                 | Kortex2 归属 |
| ----- | ---- | ----------------------------------- | ------------------------------------------------------ | ---------------------------------------------------------------------------------------------------------------------- | ------------ |
| 40492 | 404  | SLA_POLICY_NOT_FOUND                | SLA 策略不存在                                         | 详情 / 更新 / 删除 / resolveEnabled 前置                                                                               | S1           |
| 40993 | 409  | SLA_POLICY_KEY_CONFLICT             | sla_key 已存在                                         | 策略创建（服务层先查 + UQ 兜底）                                                                                       | S1           |
| 40994 | 409  | SLA_POLICY_VERSION_CONFLICT         | 策略已被他人修改（乐观锁 CAS 0 行）                    | 更新 / 删除 / 启停                                                                                                     | S1           |
| 42264 | 422  | WO_DEADLINE_PAST                    | 截止时间早于当前时刻                                   | 创建提取（onCreated 同事务拒，回滚提交——WorkorderWriteService.kt:199-206 行为对齐）                                    | S2           |
| 40490 | 404  | WO_NOT_FOUND                        | 单据不存在                                             | task-deadlines / deadline 详情（单据锚校验）                                                                           | S2 / S6      |
| 422   | 422  | VALIDATION_FAILED（通用段）         | 口径 / 暂停规则 / 键格式校验（FieldError 明细）        | TTO DURATION·AT、TTR ABSOLUTE·DURATION、pause.suspended 恒 true、键格式（SlaSpecValidator——SlaPolicyModels.kt:98-144） | S1           |
| 40453 | 404  | RUNTIME_ESCALATION_POLICY_NOT_FOUND | 升级链不存在                                           | 详情 / 更新 / 删除                                                                                                     | S4           |
| 40954 | 409  | ESCALATION_POLICY_KEY_CONFLICT      | escalation_key 已存在                                  | 创建                                                                                                                   | S4           |
| 40955 | 409  | ESCALATION_POLICY_VERSION_CONFLICT  | 升级链已被他人修改                                     | 更新 / 删除                                                                                                            | S4           |
| 42278 | 422  | ESCALATION_TIER_INVALID             | 档位校验失败（触发/动作/目标值域、阈值、档位数 1..20） | 创建 / 更新（EscalationSpecCodec.validate——EscalationPolicyModels.kt:151-164）                                         | S4           |
| 40975 | 409  | URGE_THROTTLED                      | 催办过于频繁                                           | 人工催办全部接收人频控命中（显式拒绝不静默——UrgeService.kt:89-94/125-130）                                             | S3           |
| 40950 | 409  | OPERATION_NOT_ALLOWED               | 操作不被允许（detail 携细分）                          | 催办身份守卫拒绝 / 无在途对象可催办 / 频控行并发双插收口（RuntimeRepositories.kt:127-134）                             | S3           |
| 40991 | 409  | WO_EXTENSION_STATE_CONFLICT         | 延期状态冲突（PENDING 唯一/撤回人非申请人/审批资格）   | ——**移交表单域**（§7-10；列此供对照，本域不再抛）                                                                      | 表单域 P6.4  |
| 42265 | 422  | WO_EXTENSION_TIME_INVALID           | 延期时间无效（新截止 > 原值；已超期须晚于当前时刻）    | ——**移交表单域**（同上；超期判定去扫描化 = deadline_at 与当前时刻直接比较，表单域 §4.9.2）                             | 表单域 P6.4  |
| 40493 | 404  | SLA_NODE_BINDING_NOT_FOUND          | 节点停留规则不存在                                     | 详情 / 更新 / 删除（**2026-11-15 裁定新增**——§2.3.10/端点 #14-18）                                                     | S1 扩批      |
| 40995 | 409  | SLA_NODE_BINDING_KEY_CONFLICT       | (process_def_key, node_key) 已存在                     | 创建（服务层先查 + UQ 兜底）                                                                                           | S1 扩批      |
| 40996 | 409  | SLA_NODE_BINDING_VERSION_CONFLICT   | 绑定已被他人修改（乐观锁 CAS 0 行）                    | 更新 / 删除                                                                                                            | S1 扩批      |
| 42282 | 422  | SLA_NODE_BINDING_INVALID            | 节点规则校验失败（dwell 不可解析 / 键空白）            | 创建 / 更新（服务层校验——42279/42280 为原仓对照引用位避让、42281 已占，占用表回查后顺延取 42282）                      | S1 扩批      |

新增端点（#8 urge）若需独立码（如单据无在途对象细分）顺延 4097x 段空闲尾，随 S3 评审定，不另开段。

### 2.7 缓存 / 事件 / 可观测

- **缓存**：kortex-common DomainCache 键族 `sla:policy:{slaKey}`（预解析 config + NULL 标记防穿透，resolveEnabled 缺位退化即 NULL 缓存语义）/ `sla:escalation:{escalationKey}`；TTL≤60s 硬顶（原仓 §11 同款）。
- **事件**：SlaEvents 常量对象保留（workorder.deadline.urge / workorder.overdue / sla.tto.breach / sla.ttr.breach / **sla.node.dwell.breach〔2026-11-15 裁定新增——节点停留越限基线动作，词表只增不改纪律〕** / escalation.tier.fired / task.urged / extension.request.\*）；发布经 SlaEventPublisher（afterCommit 默认档）；`sla.*.breach` 的权威口径 = 时钟行/执行表聚合（事件丢失按表自愈，分派域 §2.6 同义）。
- **指标**：Micrometer `kortex.sla.*`（scan.segment.duration / breach.count / urge.throttled.count / escalation.tier.fired / execution.failed…）随域落码注册；exposition 面随观测批（actuator 无 Jackson 不可用，AGENTS.md 实证）。

### 2.8 配置键（application.yaml；@ConfigurationProperties(kortex.sla) 单点 = §6-11 已裁；缺省值内置常量，低频配置重启生效——分派域 §2.8 同款先例）

| 键                                            | 默认          | 语义                                                                                                  | 出处（原仓键名 → Kortex2 收口）                                                     |
| --------------------------------------------- | ------------- | ----------------------------------------------------------------------------------------------------- | ----------------------------------------------------------------------------------- |
| kortex.sla.urge.lead-minutes                  | 60            | 截止催办提前量（分钟）——① 段扫描窗口 `[now, now+lead)`                                                | workorder.deadline.urge.lead-minutes（WorkorderConfigKeys.kt:7-11）                 |
| kortex.sla.calendar                           | "09:00-18:00" | 工作窗口（HH:mm-HH:mm 多段逗号分隔；任一段非法整体回退缺省——§2.4.2）                                  | sla.calendar（:51-56）                                                              |
| kortex.sla.tto.default                        | "PT2H"        | TTO 缺省时长（策略 DURATION 缺 duration 时回落——TaskDeadlineClockConsumer.kt:260-262）                | sla.tto.default（:32-37）                                                           |
| kortex.sla.pause.delegate                     | false         | 委托中是否计时（false = 计时）——TTR-DURATION 判定期跳过开关                                           | sla.pause.delegate（:59-64）                                                        |
| kortex.sla.pause.waiting                      | false         | 等待态是否计时（false = 计时；与委托判定同源）                                                        | sla.pause.waiting（:67-72）                                                         |
| kortex.sla.urge.min-interval-minutes          | 240           | 人工催办频控窗口（分钟，同单据同接收人）                                                              | runtime.urge.min-interval-minutes（RuntimeConfigKeys.kt:6-11）                      |
| kortex.sla.escalation.min-gap-minutes         | 15            | 档位间隔下界（分钟）——链级 min_gap_minutes 覆盖                                                       | escalation.min-gap（:14-19）                                                        |
| kortex.sla.escalation.repeat-interval-minutes | 240           | 重复提醒间隔（分钟）——提醒/通知类三级缺省末级                                                         | escalation.repeat-interval（:31-36）                                                |
| kortex.sla.escalation.batch-budget            | 200           | 升级链单轮动作预算（超出停止本轮下轮继续）                                                            | escalation.batch-budget（:22-27）                                                   |
| kortex.sla.scan.deadline-cron                 | "0 * * * * ?" | 单据时钟扫描周期（五段同节奏——④ TTO 与 ⑤ 节点停留均随 S6；节点停留段不另设 cron 键，2026-11-15 裁定） | kortex.workorder.deadline.cron（DeadlineScanner.kt:229 @Value 缺省）                |
| kortex.sla.scan.escalation-cron               | "0 * * * * ?" | 升级链扫描周期（独立节奏，§2.5 既有）                                                                 | kortex.runtime.escalation.cron（EscalationScanScheduler.kt:663）                    |
| kortex.sla.scan.batch-size                    | 200           | 扫描批大小（两扫描器共用；游标页上限 = 50 页常量非配置键——2.5.1）                                     | scan-batch @Value 缺省 200（DeadlineScanConfig.kt:27 / EscalationScanConfig.kt:24） |
| kortex.sla.scan.enabled                       | true          | 扫描总开关（false = Job 不注册/直调断言——测试关停口径）                                               | scan-enabled @Value（同上）                                                         |

注记：① 键名收口 `kortex.sla.*` 前缀为 Kortex2 差异（原仓散布 workorder. / runtime. / sla. / escalation. 四前缀——§6-11 已裁收口），**参数值与缺省逐条不变**；② 原仓 `sla.ttr.source`（FORM_DATETIME）**不迁**——TTR 来源已由策略 ttr_config 口径 + semanticRole 提取承载（D26 落地后键无消费面，演进遗迹）；③ 缓存 TTL 不设域级键（kortex-common DomainCache TTL≤60s 硬顶 + NULL 标记防穿透，§2.7 既有）；④ M12 平台配置表不建——@ConfigurationProperties 静态承载 + 重启生效（§6-11 代价面）；⑤ 虚拟线程无池参数键（分派域 §2.8 同口径）；JFR `jdk.VirtualThreadPinned` 留证随 §7-8 压测。

## 3 供给衔接（消费对照 + 双向指针）

| 衔接点（原仓出处）                                             | Kortex2 落位                                                                                                                                                                                                                                  |
| -------------------------------------------------------------- | --------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| 发起建行/复活 + bindSlaKey（WorkorderWriteService.kt:189-205） | 表单运行态 DocumentSubmitService 创建步序经 SlaDocumentClockPort 同事务直调（表单域 §4.1「截止时间提取」步序的本域承接方）                                                                                                                    |
| slaKey/escalationKey 声明（flowConfig 随发布快照）             | 表单组级发布配置扩展列（与 dataWriteKey 同族）；发布校验链增键存在性校验——表单域 kortex-design 侧随 S2 联动增补                                                                                                                               |
| 单据终态止表（M07 完结链）                                     | SlaDocumentClockPort.onConcluded 同事务 + 扫描兜底双保险                                                                                                                                                                                      |
| AUTO_ASSIGN / RECALL_REDISPATCH（escalation → dispatch）       | DispatchPipelineApi 端口直调（ESCALATION 触发；TriggerType 清单核对项见 §2.4）                                                                                                                                                                |
| MANUAL_QUEUE 决策行（ManualDecisionApi）                       | 分派域 ManualCorrectionService 同族——**关闭分派域 §7-5「升级链」条目**（联动面已本文承接，随评审一并裁定）                                                                                                                                    |
| 延期审批人 ExtensionApproverApi                                | 分派域预留契约，本文 S5 消费（规则键自表单组配置；缺省=当前处置人直属上级防自批不变）——**关闭分派域 §7-5「延期审批人」条目**                                                                                                                  |
| 日历 dateType / 升级目标（workforce 三 API）                   | 人员组织域五端口供给；SUPERVISOR 上溯算法域内自持（与分派域 OrgSuperiorResolver 同算法不同实例——域间零依赖代价，§6-10）                                                                                                                       |
| CHANGE_PRIORITY（R18 违规直连）                                | DocumentPriorityPort 端口化（表单运行态实现）                                                                                                                                                                                                 |
| 时限投影 businessKeysByFilter（DeadlineRepository.kt:56-84）   | SlaProjectionPort 供给单据列表/工作台（UPCOMING=[now,now+24h) 未越限未超期 / BREACHED=escalated_at 在场 / OVERDUE=overdue_at 在场，谓词单源）；计数形态 DeadlineCountPort 另供统计报表域看板临期卡（统计报表域核心设计 §2.1——谓词单源不复制） |
| 事件下游（M10 预置规则/通知分组）                              | SlaEventPublisher；通知落地已由消息通知域核心设计.md（2026-11-06 提案）承接（事件常量占位 → 其 MessageEvents 并集登记）                                                                                                                       |
| 治理报表（M12 §4.10-4.11 升级链台账）                          | **统计报表域核心设计（2026-11-06 提案）观测集承接**：升级触发/档位分布延后落码（其 §2.4 台账登记 + §7-2 批次；EscalationReportStats 同构查询随 R7+）——本文 §8 该行承接方由「治理批」改指该文                                                  |

### 3.1 消费时点矩阵（谁在什么时点消费本域什么端口/事件；S 系列步进号 = §5）

| 消费方                                    | 消费面                                                                                                                                                          | 时点（步进 / 触发）                                                            | 语义与边界                                                                                                                                                            |
| ----------------------------------------- | --------------------------------------------------------------------------------------------------------------------------------------------------------------- | ------------------------------------------------------------------------------ | --------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| 表单运行态 DocumentSubmitService          | SlaDocumentClockPort.onCreated（建投影行 + bindSlaKey + deadline 副本同步）                                                                                     | 创建步序「截止时间提取」后**同事务**（P6.4 接线；S2 端口 fake 先行，§7-1）     | deadline 无值也建空行（原仓同口径——WorkorderWriteService.kt:199-206 建行/复活链）；slaKey 空不写绑定（无 SLA 退化）；过去时刻 42264 回滚提交                          |
| 表单运行态（单据终态沉淀）                | SlaDocumentClockPort.onConcluded（conclusion 判定 + status→INVALID 投影）                                                                                       | 办结（completed_at 一次写入，表单域 §4.9.1）同事务 + ② 段扫描兜底双保险        | 结论判定权威在本域（§2.4.1 公式）；status=INVALID 退出扫描                                                                                                            |
| 表单运行态 ExtensionService（延期批准）   | onDeadlineExtended（deadline 副本同步 + 催办标记重臂）                                                                                                          | 延期批准同事务（表单域 §4.9.3 端口口径）                                       | urge_deadline_at ≠ 新值自然重新武装（§2.5.2 迁移行）；审批人解析消费随表单域归分派域供给（§7-10 移交推论）                                                            |
| 工单工作台读面（列表/摘要）               | SlaProjectionPort.businessKeysByFilter / deadlineMark 富化                                                                                                      | 列表 / summaries 查询时（WB 批，其 §2-2/§2-3）                                 | deadlineFilter 主表 idx(deadline_at) 谓词下推单源 + 投影标记补位——窗口计算零复制（其 §2-3 已声明消费面落位）                                                          |
| 分派域 DispatchPipelineApi                | ESCALATION 触发直调（AUTO_ASSIGN / RECALL_REDISPATCH 档位）                                                                                                     | 升级档位执行事务内（S4 起；分派域 §3.1 触发源清单已登记）                      | 已签收 SKIPPED 认领守卫；决策行 trigger=ESCALATION + parent_decision_id 回指（分派域 §1.2-8）                                                                         |
| 分派域 ManualCorrectionService 同族       | MANUAL_QUEUE 决策行（targets 空 → C-03 兜底投影入池）                                                                                                           | MANUAL_QUEUE 档位执行事务内（S4）                                              | 池消费面 = 分派域 §7-3 待裁定（§7-6）                                                                                                                                 |
| 消息通知域                                | SlaEvents 全族：workorder.deadline.urge / overdue、sla.tto.breach / ttr.breach、escalation.tier.fired、task.urged、extension.request.*（后族随 §7-10 归表单域） | afterCommit 默认档；S2/S3/S4 后即发                                            | 预置规则 SLA 族四条 + 越限族三条种子（default-tto-breach / default-ttr-breach / default-escalation-fired——其 §7-13）；催办/超时族缺省 MERGE 5min（其 §6-11 风暴抑制） |
| 统计报表域                                | SlaConclusionPort（conclusion 行读）+ DeadlineCountPort（UPCOMING 计数）                                                                                        | 看板实时（R4 临期卡）+ 月报批处理昨日窗（R5）；真实供给 = S2（R2 起端口 fake） | NONE 不计分母；UPCOMING 谓词单源 `[now, now+24h)` 零复制（其 §2.4.1/§3）；TTO 观测族随 S6（其 §2.4 观测集台账）                                                       |
| 排班值班域 RosterViewApi                  | dateType（本域为**消费方**）                                                                                                                                    | DURATION 口径日历判定时（S1 起；RS1 先行真实供给，缺位回落周一~五）            | 其 §3.1 分批供给表已登记本域消费行（RS1 IT 含 SLA 日历联调用例）                                                                                                      |
| 人员组织域 OrgQueryApi / PersonProfileApi | 升级目标解析（ROLE/ORG/SUPERVISOR/调度中心）                                                                                                                    | 档位目标解析时（S4 起；W 批供给）                                              | SUPERVISOR 上溯算法域内自持（§6-10）；解析空/异常 = 空目标降级（提醒类仅留痕）                                                                                        |
| 审计域 AuditRecorder                      | CONFIG_DDL（策略/链 CRUD）+ TASK_OP（扫描落标 / 档位执行 / 时钟起止）留痕                                                                                       | 写路径同事务（NoOp 缺席降级——kortex-common api.audit）                         | 其 §3 已登记本域 CONFIG 消费行（原仓 SlaPolicyService ConfigAuditEntries 形态承接）                                                                                   |
| 流程域（联裁中）                          | slaKey / escalationKey 声明面 × TaskLifecycleEventPort 供给                                                                                                     | §7-11 / §7-12 / §7-13 联裁                                                     | 双向指针见三新条目——联裁前本文换轨行与流程域提案各行其是；**已裁定**（2026-11-07 联裁）：三项均已裁定（§7-11/12/13 注记），换轨行维持、事件供给方随 §7-12 修订        |

## 4 前端面（裁剪，随 S7）

| 原仓页面/组件（行数）                                                 | Kortex2                                                                                                                                                                                                                       |
| --------------------------------------------------------------------- | ----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| sla-policies 页 8 文件 ~1,099（主从 + TTO/TTR clockbox + 值域校验）   | **携带**（apps/web/src/pages/sla-policies/**；TTO_BREACH_ACTIONS 四值域 + ESCALATION 联动必填）                                                                                                                               |
| escalation-policies 页 7 文件 ~1,371（档位阶梯编辑器 + 执行记录列表） | **携带**（动作值域取能力清单 listCapabilities("sla-escalation-action")——Kortex2 内置键即全集）                                                                                                                                |
| deadline-view 纯函数 + 测试（129+88）                                 | **携带**（三档判定 + 倒计时；**UPCOMING 24h 窗口与服务端谓词同值硬编码契约**保留——双端同源注记）                                                                                                                              |
| sla-clock-card（94，30s 轮询）+ doc-header 进度条插槽                 | **携带**（挂单据详情；**无 SLA 双缺整卡不渲染**口径保留——不造无时限占位噪音）                                                                                                                                                 |
| 待办 DeadlineCell / 时限档位筛选 / deadlineMark 徽标                  | 携带（换轨单据列表/工作台；deadlineFilter 参数透传 SlaProjectionPort）                                                                                                                                                        |
| 催办入口（任务/实例操作栏 URGE + 频控 toast）                         | 换轨**单据详情操作栏**（availableOperations 守卫置灰语义保留）                                                                                                                                                                |
| 设计向导 SLA 绑定/节点行为卡/边界面板（design wizard）                | 单据级绑定声明面 = 表单组配置表单（designer 批轻量 UI，随表单域 P5 联动另议）；**节点级规则改由本域独立配置页承接**（/sla-node-bindings，2026-11-15 裁定——不依赖流程设计器，管理后台独立配置与 kx_sla_node_binding 载体一致） |
| i18n sla.\* 66 + escalation.\* 91 条（双语言）                        | 对齐携带（含催办/越限/升级通知分组键、治理指标键占位）                                                                                                                                                                        |
| h5 sla-strip / todo URGED·OVERDUE 标记                                | 不携带（Kortex2 前端范围无 h5 app）                                                                                                                                                                                           |

技术栈对齐 Kortex2 前端（React 19 / TS7 / StyleX / TanStack）；gen/sla.d.ts 随契约分批再生成。

### 4.1 页面与路由展开（路由 = 代码式集中路由表，AGENTS.md 规则 8；S7 携带集）

| 路由（Kortex2）                    | 页面 / 组件树要点                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                  | TanStack Query 消费（api-client gen/sla.d.ts + openapi-fetch）                                                            | 原仓参照                                                                          |
| ---------------------------------- | -------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- | ------------------------------------------------------------------------------------------------------------------------- | --------------------------------------------------------------------------------- |
| /sla-policies                      | 策略列表 + 编辑器一体页：PolicyList（全量清单含停用 + 行操作启停/删除 + versionNo 乐观锁冲突提示）→ PolicyEditForm（name/description/启停）→ PolicyClockboxes（TTO/TTR 双 clockbox：type 下拉分侧值域〔TTO: DURATION/AT、TTR: ABSOLUTE/DURATION——SlaSpecValidator 值域前端同构〕+ duration/at 输入与格式校验）+ PauseConfig（suspended 恒 true 只读、delegate/waiting 开关）+ ttoBreachAction 四值域下拉（**ESCALATION 联动 escalationKey 必填**——值域取 §2.6.2 校验口径）                                                                         | listSlaPolicies / getSlaPolicy / create·update·delete mutations（40993 键冲突 / 40994 版本冲突提示映射）                  | pages/sla-policies 8 文件 ~1,099 行（policy-clockboxes 复用形）                   |
| /escalation-policies               | 链列表 + 档位阶梯编辑器：PolicyList → ChainForm（minGap/repeatInterval 链级覆盖输入，空 = 平台键缺省）→ TierEditor（有序档位卡：triggerType 四值下拉 + threshold〔Dwell 必填 ISO-8601 输入校验〕+ action 下拉〔取能力清单 listCapabilities("sla-escalation-action")——Kortex2 内置七键即全集，SlaRegistrar 承接原 TimeoutActionCapabilityContributor〕+ target 五型条件编辑〔ROLE/ORG ref 输入 / SUPERVISOR level+relativeTo / 双调度中心可选 ref〕+ repeatIntervalMinutes）+ 执行记录子列表（businessKey/escalationKey 过滤分页，status 三值徽标） | list·get·create·update·delete mutations（40453/40954/40955/42278 提示映射）+ listEscalationExecutions + capabilities 查询 | pages/escalation-policies 7 文件 ~1,371 行（tier-editor 复用形）                  |
| 单据详情挂载（工作台读面 WB 批内） | SlaClockCard（TTR 倒计时 + TTO 任务时钟行，30s refetchInterval；**无 SLA 双缺整卡不渲染**口径保留——不造无时限占位噪音）+ DocHeader 进度条插槽 + 催办操作按钮（availableOperations 守卫置灰语义保留；单据操作栏挂载点 = 工作台读面 §2-4 operations 段「SLA 域动作组件挂载」）+ deadline-view 三档徽标（URGED 单独「已催办」标记不属三档——deadline-view.ts:12-16 注记保留）                                                                                                                                                                          | getDocumentDeadline / listTaskDeadlines（S6 后）/ urgeDocument mutation（40975 频控 toast——「稍后再试」文案 i18n sla.*）  | runtime/shared/components/sla-clock-card.tsx（94 行）+ deadline-view.ts（129 行） |
| 单据列表 / 工作台（WB 批内）       | DeadlineCell + deadlineFilter 筛选（UPCOMING/BREACHED/OVERDUE 三档）+ deadlineMark 徽标（EXTENSION_PENDING / OVERDUE / URGED / NONE 四态投影）——投影消费端，参数透传 SlaProjectionPort 不前端复算                                                                                                                                                                                                                                                                                                                                                  | 列表/摘要端点 deadlineFilter 参数（工作台读面 §2-2 契约）                                                                 | runtime 待办 DeadlineCell + 筛选族                                                |
| /sla-node-bindings                 | 节点停留规则配置页（**2026-11-15 裁定新增，非原仓页**）：BindingList（processDefKey 过滤 + 全量清单含停用 + 行操作启停/删除）→ BindingEditForm（processDefKey/nodeKey 输入 + dwellDuration ISO-8601 输入校验〔服务层 42282 同构〕+ escalationKey 下拉取 listEscalationPolicies 联动可选 + description）——流程定义/节点键**零存在性校验**（运行期缺位自然失效，§2.3.10；流程定义键只做格式校验）                                                                                                                                                    | list·create·get·update·delete mutations（40493/40995/40996/42282 提示映射）                                               | ——（原仓为 BPMN 节点扩展声明，无独立页）                                          |
| i18n                               | sla.* 66 + escalation.* 91 条（双语言对称）对齐携带（含催办/越限/升级通知分组键；治理指标键占位）＋ sla-node-binding 面新增键随 S7 批补                                                                                                                                                                                                                                                                                                                                                                                                            | —                                                                                                                         | packages/i18n                                                                     |

测试与挂载注记：deadline-view 纯函数测试对齐携带（三档判定 / 倒计时文案 / **UPCOMING_WINDOW_MS=24h 与服务端谓词同值双端契约注记**——deadline-view.test.ts 88 行形）；两配置页组件测试 vitest + Testing Library（test-utils stubFetch 请求桩，不引 MSW）；手动链路 = 策略页 ↔ 升级链页 ↔ 单据详情时钟卡（§5 S7 门禁）。

## 5 步进计划（S 系列，格式承 rewrite-plan：目标/取材/落点/门禁）

| #   | 步骤            | 取材 / 说明                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                   | 验证门禁                                                                                                                                   |
| --- | --------------- | --------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- | ------------------------------------------------------------------------------------------------------------------------------------------ |
| S0  | 契约与基线      | sla.yaml 自原仓两 yaml 提取聚合（~12 path 起）；contract-gen 脚本扩展；双侧生成链路；错误码段掘取核对入 docs/ 存档；M07/M08 SLA 章节掘取存档；contract-baseline 重钉裁定                                                                                                                                                                                                                                                                                                                                                                      | `:kortex-api:openApiGenerateSla` + `pnpm contract:check/breaking` 绿                                                                       |
| S1  | 策略资产 + 日历 | kx_sla_policy / kx_escalation_policy / **kx_sla_node_binding（2026-11-15 裁定扩入）** Table + 首迁移；CRUD/启停/乐观锁/口径校验（SlaSpecValidator 两时钟值域 + 节点绑定 dwell 校验 42282）；BusinessCalendar 纯函数（缺位回落/窗口回退/3660 截断/advanceWorking）                                                                                                                                                                                                                                                                             | 纯 JVM 单测（日历矩阵全覆盖/校验逐码）+ Testcontainers IT（40993/40994 + 40493/40995/40996/42282 等错误码逐个对齐）                        |
| S2  | 单据时钟（TTR） | kx_wo_deadline + SlaDocumentClockPort + 表单运行态接线（创建建行/过去时刻拒绝/终态止表/doc_status 值域对齐单据状态机）+ DeadlineScanScheduler 前三段（催办防重/超期/越限，游标分页）+ 事件族                                                                                                                                                                                                                                                                                                                                                  | IT 对齐原仓（防重/延期重新武装/单行复活/CAS 幂等/挂起跳过；依赖 P6.4 或端口 fake 先行，§7-1）                                              |
| S3  | 人工催办        | kx_urge_record 频控（条件 UPDATE 先行/UQ 兜底）+ UrgeRecipientPort（决策行回查适配器，装配层）+ urge-recipient SPI + 催办端点（40975 显式拒绝）                                                                                                                                                                                                                                                                                                                                                                                               | IT（频控并发窗口/全命中 40975/接收人解析并集与回退）                                                                                       |
| S4  | 升级链          | EscalationScanScheduler（DOC 轮/档位序/二级链解析/min-gap 不跃迁/repeat-interval/预算/幂等条带锁）+ 目标解析（五端口 + SUPERVISOR 防自批上溯）+ 动作执行（事件/AUTO_ASSIGN 分派直调/CHANGE_PRIORITY 端口/MANUAL_QUEUE 决策行/AUTO_APPROVE·REJECT 缺位 SKIPPED）+ TtoBreachActionListener                                                                                                                                                                                                                                                      | IT 对齐原仓验收（档位序执行/防风暴四件套/失败重试独立短事务/并发互斥/绑定链优先级）                                                        |
| S5  | 延期            | kx_wo_extension（PENDING 部分唯一索引人工补段）+ 状态机 + 审批人解析（ExtensionApproverApi 分派端口）+ updateDeadline 第二写入口 + 催办标记重新武装验证                                                                                                                                                                                                                                                                                                                                                                                       | IT（同单唯一 PENDING/权威复核/审批通过链路/重新武装）                                                                                      |
| S6  | TTO 任务时钟    | **随任务面供给批（待裁定 §7-2）**：kx_task_deadline + TaskLifecycleEventPort 消费（起算复核/口径快照/止表/暂停折算）+ 扫描第四段 + 止表兜底（活体复查）+ **⑤ 节点停留段（2026-11-15 裁定）**：起算复核时按 (process_def_key, node_key) 解析绑定落 dwell 快照列 + node_key 投影列 + dwell_breached_at CAS 列（随建表批增列），扫描判定 = 工作时长 ≥ 快照值，escalation_key 在场走 EscalationScanScheduler TASK 轮——**已裁定**（2026-11-07 联裁）：事件供给 = 流程域任务命令经平台 outbox 发布（§7-12），S6 时点随流程域任务面落地批次（其 F5） | IT（起算排除项/快照锁定在途不受策略变更影响/暂停工作时长折算/游标推进 + 节点停留：绑定快照锁定/越限 CAS 一次/链引用档位执行/无链基线事件） |
| S7  | 前端            | 两配置页 + deadline-view/sla-clock-card + 单据列表投影/徽标 + 催办入口 + i18n                                                                                                                                                                                                                                                                                                                                                                                                                                                                 | vitest + typecheck + 产物冒烟；策略页↔升级链页↔单据详情时钟卡手动链路                                                                      |
| S8+ | 待裁定批        | 通知落地（**已由消息通知域核心设计.md 2026-11-06 提案承接，关闭**）/ 治理报表 / TTO 任务面联动 / 多实例部署形态（§7）                                                                                                                                                                                                                                                                                                                                                                                                                         | 随裁定另列                                                                                                                                 |

S 系列与 P/D/W 系列次序 = 待裁定 §7-1；硬依赖仅三处：S2 接线依赖表单运行态 P6.4（可端口 fake 先行）、S4 动作面依赖 D2（分派管道）与 W4（workforce 供给），S1/S3/S5 可先行。

### 5.1 逐步测试要点（单测 / IT 明细；IT = Testcontainers PostgreSQL 真库，断言写明；对照清单 = 原仓 SlaEscalationIT 14 用例 / ScanPaginationIT 6 / UrgeServiceTest 6 / EscalationSpecCodecTest 10 / BusinessCalendarTest 8——§8 矩阵测试行）

| 步  | 单测（纯 JVM）                                                                                                                                                                                                                                                                                                                                                                                                      | IT（Testcontainers PG + 断言）                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                       |
| --- | ------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- | -------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| S0  | ——                                                                                                                                                                                                                                                                                                                                                                                                                  | 契约生成双链绿（`:kortex-api:openApiGenerateSla` + pnpm contract:check/breaking）；oasdiff 对 contract-baseline 零 ERR；错误码逐码核对清单存档（2.6.2 与原仓常量 diff 为空）                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                         |
| S1  | BusinessCalendar 矩阵全覆盖：窗口解析（非法段整体回退 / 多段 / 空串）/ workingMillisBetween（跨日重叠 / 节假日零计时 / 3660 截断饱和 / from≥to=0）/ breachedByAt（自然时刻）/ advanceWorking（窗口顺延 / 超 3660 null）；SlaSpecValidator 逐码（TTO DURATION 缺时长 / AT 非 HH:mm / TTR 拒 AT / 键格式 / pause.suspended=false 422）；EscalationSpecCodec（档位空 / 超 20 / Dwell 缺阈值 / 动作键值域 / repeat ≥1） | 策略/链 CRUD·启停·乐观锁全链：同键二建 40993；CAS 0 行 40994（并发 update 注入）；删除后 resolveEnabled null（无 SLA 退化）；启停先读后 CAS 竞态吸收；**节点绑定 CRUD 全链（2026-11-15 裁定）**：同 (process_def_key, node_key) 二建 40995；CAS 0 行 40996；dwell 不可解析/键空白 42282；escalation_key 引用停用行保存放行（存在性闸不拦保存——运行期退化）；审计 CONFIG_DDL 断言（create/update/delete/enable/disable 五型）                                                                                                                                                                                                                                                                                         |
| S2  | 防重不等式 / 重臂 / 复活清标记 / 挂起跳过谓词单测；结论 CASE 式（writeConclusionAuto 三分支）单测（H2 或查询构造断言）                                                                                                                                                                                                                                                                                              | **单据时钟全链 IT**：创建建行（deadline 无值空行）/ 过去时刻 42264 回滚提交（提交整体失败断言）；**催办防重**（markUrged 后同截止值二扫 0 行不发事件；updateDeadline 重臂后再扫命中——urge_deadline_at ≠ 新值断言）；**单行复活**（INVALID 行 revive 清 urged/overdue/conclusion/escalated 四标记 + status=ACTIVE）；超期 markOverdue 一次 CAS；**TTR-DURATION 跨日历边界**（窗口外区间不计时长：18:00 后发起 + PT2H 阈值 → 次日 09:00 起算达阈——日历矩阵 IT）；跨暂停窗口（suspended 置位轮跳过 / 复位轮补判）；**游标推进**（>批窗口在途行全量必评估——ScanPaginationIT 对齐：造 2×batch 行断言尾部行同轮处理）；结论三值落库对齐；事件 event_id 确定性（同输入同 id 断言）；M09 TASK_OP 留痕行断言                  |
| S3  | 频控谓词 / 接收人解析并集与回退矩阵 / 窗口边界（now−240min±1s）单测                                                                                                                                                                                                                                                                                                                                                 | **频控 IT**：N 线程并发同人同窗仅 1 放行（行数 + urge_count 断言）；行不存在 INSERT + UQ 兜底（并发双插落败方 40950）；窗口过窗放行（last_urge_time 推进 + count+1）；**全命中 40975**（passed=0 显式拒绝）；部分命中放行（passed>0 事件发出）；SPI 异常/空回退内置语义（UrgeRecipientPort fake 注入）                                                                                                                                                                                                                                                                                                                                                                                                               |
| S4  | 档位序 / conditionMet 四型 / min-gap 不跃迁 / 预算 RoundBudget / repeat 窗口三级缺省解析纯函数矩阵；EscalationTargetResolver 五型 + SUPERVISOR 防自批上溯（负责人=本人上溯一级 / 空位续上溯至根 / 无解空）+ 调度中心回退组织负责人（workforce fake 注入）                                                                                                                                                           | **升级链 IT（SlaEscalationIT 14 用例对照）**：档位序执行（阶梯不跃迁——min-gap 不足本轮该对象停止断言）；防风暴四件套（同对象×档位终态幂等 / REMIND 重发窗口外才重发 / 预算 200 耗尽即止下轮续 / DOC 轮→TASK 轮预算接力）；**条带锁并发互斥**（并发 scanOnce 同对象×档位单动作——执行行数=1 断言）；FAILED 独立短事务下轮重试（注入抛错 → FAILED 行 → 次轮 SUCCESS）；绑定链优先级（SLA 绑定链 > 表单组级声明——二级解析断言）；AUTO_ASSIGN 已签收 SKIPPED（分派端口 fake）；CHANGE_PRIORITY 端口写回 + 缺省 URGENT；MANUAL_QUEUE 决策行 + 已签收 SKIPPED；escalated_at 非空 TTR_BREACH 档命中                                                                                                                          |
| S5  | （延期状态机随 §7-10 移交表单域——状态机/权威复核/PENDING 唯一 IT 归表单域 P6.4；本域仅消费侧重臂验证）重臂不等式单测已并入 S2                                                                                                                                                                                                                                                                                       | onDeadlineExtended 端口联调（fake 调用方：副本同步 + 催办标记重臂断言——并入 S2 IT）                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                  |
| S6  | 起算排除项（创建即指派 / 加签子任务）/ 口径快照锁定 / 暂停折算纯函数单测（TaskLifecycleEventPort fake 事件注入）/ 节点停留 dwell 快照解析与工作时长判定纯函数单测（绑定缺位·停用·不可解析三降级）                                                                                                                                                                                                                   | **TTO IT**：起算幂等（同 taskId 重投单行）；止表 CAS 重放吸收（0 行）；挂起-恢复精确折算（paused_total_ms = workingMillisBetween 断言——跨窗口区间）；口径快照锁定（起算后策略变更 → 在途按旧值判定）；**止表兜底活体复查**（快照窗口竞态注入：getTask fake 返回在场 → 不误止表）；第四段游标推进；escalated_at 非空止表恒 OVERDUE；**节点停留 IT（2026-11-15 裁定）**：起算复核落 dwell 快照（绑定在场）→ 起算后绑定变更/删除在途按快照判定；越限 CAS dwell_breached_at 一次（重扫 0 行不发事件）；跨日历边界同 S2 TTR-DURATION 矩阵（窗口外不计时长）；escalation_key 在场 → 档位执行记录落 kx_escalation_execution（TASK 对象轮）；无链 → sla.node.dwell.breach 事件 + 审计；绑定停用/缺位任务零影响（谓词不命中） |
| S7  | deadline-view 纯函数（三档判定 / 倒计时文案 / UPCOMING_WINDOW_MS=24h 同值）；两页渲染单测（configSchema 词表 / 档位卡增删移）                                                                                                                                                                                                                                                                                       | 策略页↔升级链页↔单据详情时钟卡手动链路（apps/web 真后端冒烟）+ 产物冒烟（pnpm smoke:web）                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                            |

## 6 优化清单（相对原仓的已定改良；每条 = 痛点证据 → 方案 → 收益/代价）

| #   | 面           | 原仓痛点 / 证据                                                                                                | Kortex2 方案                                                                                                                                                                                                 | 收益 / 代价                                                                                                                  |
| --- | ------------ | -------------------------------------------------------------------------------------------------------------- | ------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------ | ---------------------------------------------------------------------------------------------------------------------------- |
| 1   | 模块收口     | SLA 同域分裂两包域：workorder sla 2,297 行 + runtime urge/escalation 3,047 行（演进遗迹，非设计）              | 独立 modules/kortex-sla 单域收口（§2.1）；表单数据面（kortex-runtime formdata）不再夹带 SLA                                                                                                                  | 域内聚、整体替换面独立；代价 = 与原仓模块图不同（对照矩阵 §8 显式对账）                                                      |
| 2   | 扫描器合并   | DeadlineScanner（D10 时代，249 行）与 SlaScanScheduler（D26 新增，530 行）**两 Job 并存、同写 kx_wo_deadline** | 单据时钟四段单扫描器（§2.5），段间独立 runCatching；谓词/落标/事件逐条对齐不并语义                                                                                                                           | 单表单写者、可读性；代价 = 单 Job 段间顺序执行（批预算语义保留，压测核对）                                                   |
| 3   | 调度栈       | Quartz Job ×3（cron 装配 + @DisallowConcurrentExecution）                                                      | Spring @Scheduled 同语义（fixedDelay 天然不重叠；分派域 §6-9、人员组织域 §6-6 先例）                                                                                                                         | 去 Quartz 依赖；语义不变                                                                                                     |
| 4   | 引擎解耦     | TTO 事件源 = Flowable 9 类事件；止表兜底直查 ProcessEngineFacade.allActiveTasks（域不可脱离引擎运行）          | TaskLifecycleEventPort + TaskQueryPort 端口化（实现 = 装配层任务面）；无任务面 → TTO 缺位降级（TTR 主时钟不受影响）——**已裁定**（2026-11-07 联裁）：实现修订 = 流程域任务命令经平台 outbox 发布事件（§7-12） | 去流程化结构保证（表单域 R1 同族）；代价 = TTO 落地期后移（§7-2）、afterCommit 档事件丢失容忍（丢失=该任务无 TTO，缺位不炸） |
| 5   | 绑定载体     | slaKey 挂流程级 flowConfig → 引擎发布快照 → 发起传参（三跳链路）                                               | 表单组级发布配置直挂（与 dataWriteKey 同族，§2.4）；发布校验链键存在性校验                                                                                                                                   | 链路一跳、版本三元组语义自然成立；代价 = 表单域发布配置面增列（S2 联动增补）                                                 |
| 6   | R18 整改     | CHANGE_PRIORITY 跨域直连 workorder 仓储（M08 §11 R18 违规登记待整改 :636）                                     | DocumentPriorityPort 端口（kortex-api，表单运行态实现）                                                                                                                                                      | 违规登记在绿地清偿；代价 = 端口晚绑定                                                                                        |
| 7   | 序列化       | Jackson JsonNode 载体（tto_config/ttr_config/pause_config/tiers_json）                                         | kotlinx 强类型 Carrier（KJson；分派域 §6-2 同款）                                                                                                                                                            | 与信封 converter 同栈、day-one 强类型；代价 = 无                                                                             |
| 8   | 事件栈       | KEventBus 持久化分发档 + outbox UQ 防重 + M10 预置规则强耦合                                                   | SlaEventPublisher 端口（afterCommit 默认档）；CAS 落标为唯一幂等闸；event_id 保留载荷供消费方幂等；outbox/通知档随消息需求                                                                                   | 零消息域可运行（breach 权威口径 = 表聚合自愈）；代价 = 事件尽力而为（不补发），多实例期升档待裁定（§7-8）                    |
| 9   | SPI 通道     | urge-recipient / timeout-action SPI（D16，kortex-platform SpiRegistry 插件生态前置）                           | kortex-common spi/ Spring bean 注册表（表单域 §4.3-26 同款）；接口签名不动，插件通道引入时零改执行器                                                                                                         | 消插件生态前置；代价 = 动态注册延后（无插件域，无实际损失）                                                                  |
| 10  | 目标解析重复 | EscalationTargetResolver 与分派域 OrgSuperiorResolver 同算法两处实现（域分裂的连带）                           | 维持域内自持（域间零依赖优先）；算法以本文 §1.2-6 锚点为共同行为基准，对照测试双域各自覆盖                                                                                                                   | 结构保证优先；代价 = ~50 行上溯算法重复（对照清单把关行为一致）                                                              |
| 11  | 配置面       | 平台配置键散布 M12（sla.calendar / escalation.min-gap / repeat-interval / urge.min-interval / 扫描 cron 与批） | @ConfigurationProperties `kortex.sla.*` 单点（先例分派域 §6-10）；缺省值内置常量（对齐原仓缺省：60min 提前量/240min 频控/15min min-gap/200 预算）                                                            | 零 M12 依赖；代价 = 运行时编辑面后置（低频配置，重启生效可接受）                                                             |

**保留的原仓优点（显式声明，防重组误删）**：CAS 落标幂等族（markUrged 列间原子占用语义）；确定性 event_id 生成；口径快照锁定（策略变更不影响在途）；kx_wo_deadline 单行复活制；催办频控条件 UPDATE 先行 + UQ 兜底；升级链防风暴四件套（min-gap 不跃迁 / repeat-interval 三级 / 预算 200 / 对象×档位终态幂等）+ 锁内终态复查；止表前活体复查防竞态误止表；id 游标分页防饿死；BusinessCalendar 纯函数化（可单测）+ 3660 天截断 + 窗口非法整体回退；urge_deadline_at 截止值防重 + 延期批准自然重新武装；催办全频控命中显式 40975 不静默；「无 SLA 不渲染」前端口径。

## 7 待裁定

> 已裁定条目 1–18 整条归档（1/16/18 = 2026-11-07 排期联裁；2–9/14/15/17 = 2026-11-07 批量默认批；10 = 2026-11-06 R4 对齐修订、2026-11-07 批量默认批收口；11–13 = 2026-11-07 联裁）→ [SLA域核心设计-归档.md §2.1](archive/SLA域核心设计-归档.md)；**19 = 2026-11-15 节点级 SLA 规则三项联裁**（范围 = 节点停留超时+越限动作〔不做节点级策略覆盖〕/ 声明载体 = 本域独立绑定表 kx_sla_node_binding〔否决 BPMN 扩展/release 钉版〕/ 扫描执行 = 本域任务时钟扫描器扩段〔修订 2026-11-07 联裁「流程域 kx_flow_job TIMER 承接」〕——落点 = §2.4 换轨表修订行 + §2.3.10 + §2.4.2 节点维度 + §2.5⑤ 段 + §2.6 端点 #14-18 + §5 S1/S6，当场裁定无悬置）；无在档待裁定条目。

## 8 覆盖矩阵（原仓子域 → Kortex2 落点；零遗漏声明）

| 原仓子域（main 行数）                  | Kortex2 落点                                                                                             | 不携带项 → 承接                                                                                                                                                                                                                                                                                                                                                 |
| -------------------------------------- | -------------------------------------------------------------------------------------------------------- | --------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| workorder/core/sla 987                 | policy/ + clock/ + extension/ core（S1/S2/S5）                                                           | SlaPolicyDirectoryApiImpl（MCP 出口）→ 不携带（extension 域需求）                                                                                                                                                                                                                                                                                               |
| workorder/infra/sla 1,258              | infra/DeadlineScanScheduler 合并承载（S2）                                                               | Quartz → @Scheduled（§6-3）；TaskDeadlineClockConsumer + 第四段 → S6 随任务面                                                                                                                                                                                                                                                                                   |
| workorder/web/sla 52                   | policy/web（S1）                                                                                         | —                                                                                                                                                                                                                                                                                                                                                               |
| runtime/core/task Urge 族 330          | urge/（S3）                                                                                              | UrgeEngineGateway → UrgeRecipientPort 端口化                                                                                                                                                                                                                                                                                                                    |
| runtime/core/escalation 1,077          | escalation/ core（S4）                                                                                   | EscalationReportStatsService（M12 报表）→ 治理批；EscalationPolicyDirectoryApiImpl（MCP）→ 不携带                                                                                                                                                                                                                                                               |
| runtime/infra/escalation 1,573         | escalation/infra（S4）                                                                                   | **TimeoutScanScheduler 节点超时 8.2.5 → 换轨复活**（2026-11-15 裁定修订 2026-11-07 联裁「不迁移/流程域 kx_flow_job 承接」：节点停留超时 = 本域 kx_sla_node_binding 绑定 + 任务时钟扫描器⑤ 段承接，§2.3.10/§2.5；BPMN 节点扩展声明形态不迁——独立绑定表替代）；TtoBreachActionConsumer → 事件监听换轨；TimeoutActionCapabilityContributor → SlaRegistrar 能力清单 |
| runtime/web/escalation 67              | escalation/web（S4）                                                                                     | —                                                                                                                                                                                                                                                                                                                                                               |
| domain 表/仓（SLA 面 ~1,374）          | 各子域 domain（8 表 = 原 7 + kx_sla_node_binding，S1-S6 分批）                                           | —                                                                                                                                                                                                                                                                                                                                                               |
| 契约两段（workorder + runtime）        | openapi/sla.yaml（S0，~15 path）                                                                         | deadlineFilter 嵌入形态 → §7-3；h5 端点 → 不携带                                                                                                                                                                                                                                                                                                                |
| 前端配置页 15 文件 ~2,470 + 展示组件族 | pages/sla-policies + escalation-policies + **sla-node-bindings（2026-11-15 裁定新增）** + 共享组件（S7） | 设计向导绑定面/节点行为卡 → 单据级 = 表单组配置批（表单域 P5 联动）；节点级 = 本域独立配置页承接（不再依赖流程设计器）；h5 → 不携带；治理大盘指标键 → 治理批占位                                                                                                                                                                                                |
| 测试 ~6,300 行 / 59+ 用例              | S1-S6 IT/单测对照                                                                                        | TimeoutAutoActionFuseTest（熔断）→ 不迁（节点超时自动动作熔断语义随 ⑤ 段落地评估——原为 Flowable 边界定时器熔断）；SlaEscalationIT 全量场景为对照清单（原仓 14 用例逐条）                                                                                                                                                                                        |

零遗漏口径：原仓 SLA 面全部子域、七表、契约段、前端面在「携带 / 不建（含承接）/ 待裁定」三类中均有归属；节点超时原为最大显式不迁移项——**2026-11-15 裁定改换轨复活**（承接方式 = kx_sla_node_binding 绑定 + 本域扫描⑤ 段；BPMN 声明形态与 kx_flow_job TIMER 承接形态废止，§2.4 修订行）；Kortex2 新增面（kx_sla_node_binding / 端点 #14-18 / sla.node.dwell.breach / 40493·40995·40996·42282）为裁定增量，不属原仓对账范围。

## 9 验证与维护

- **本文验证门禁**：① §8 覆盖矩阵对原仓 SLA 面（两包域 7 子域 + 7 表 + 契约两段 + 前端两页与组件族）零遗漏、不携带项均有承接；② §6 每条优化有原仓 file:line/章节痛点证据；③ 与 AGENTS.md 九条规则、模块解耦裁定、kortex-common 定式、表单域 §4（R1-R5）/分派域/人员组织域核心设计零冲突；④ 分派域 §7-5 升级链/延期审批人两条目的关闭指针（§3）显式记录，随本文评审一并裁定。
- **落码期回归**：S 系列每步 IT 对齐原仓行为样例（错误码逐码/防重与重新武装/防风暴四件套/频控并发/游标推进/快照锁定）；tech M07 §4.8/§4.12 与 M08 §4.6/§4.14 的验收映射为对照清单；S6 前每步以「TTR 主链路 + 缺位降级」为最小可运行面；全仓门禁（`./gradlew build` + `pnpm gate`）绿。
- **维护纪律**：随裁定演进同步修订本文；AGENTS.md 范围节扩展（+SLA 域）与 rewrite-plan 回填随本文评审通过一并执行；任务面/消息域/治理批裁定后 §7 相应条目转已裁定并同步 §8 矩阵。
- 测试用例设计全文见 `testcases/测试用例-SLA域.md`（2026-11-07 提案——本文各面用例级展开与原仓测试基线实测映射；2026-11-16 移出 docs/ 至仓库根）。

## 10 落码定案（2026-11-13 切片 C4 = S0+S1+S2，主会话单兵）

① **契约**：`openapi/sla.yaml` 14 path（策略/链 CRUD 10 + escalation-executions 1 + documents 时限三端点 3——urge/task-deadlines 契约先行实现随 S3/S6；extensions 族未入本文件随 §7-10 移交）+ 双侧生成链（`openApiGenerateSla` + `gen/sla.d.ts`）；DELETE 携 version 查询参数（乐观锁位显式化，原仓同口径）。② **端口面**：`SlaDocumentClockPort` 落定 §7-15 裁定形——onCreated(businessKey, deadlineAt, startedAt, slaKey, docStatus)/onClosed(businessKey, docStatus 终态)；接口本体承 A4 既有 runtime.api 手写包（非本文 §2.5.4 的 sla.api 新接口位——A4 先立，域真实现 SlaFacade 经 RuntimePortDefaults @ConditionalOnMissingBean 让位替换）；doc_status = 在途/终态判定投影（六态值域对齐 §4.11.4；中间态〔DISPATCH 无钩点〕以主表为权威——偏离注记）；CANCELLED 终态 conclusion 恒 NONE（不进统计分母，§2.4.1 词表注记兑现）；R11 首响族（onApproved arm/onProcessingStarted 停表/expectedResponseAt）恒 null 随 C9 P6.6（§7-16 批次位）。③ **SlaDocumentReadPort** 落 sla.api 手写包（§7-15 裁定②——页内批装 live 现值）；缺位期 ③B 分支降级跳过（挂账 C9）。④ **kx_wo_deadline 落码定案**：upsertRevive 三态（建行/INVALID 复活清四标记/ACTIVE 同键 = 副本同步不重置标记——单行生命周期）；结论写 = SQL CASE 单语句（并发扫描与止表竞态原子消解）；next_due_at 恰达阈值当轮入候选（谓词 next_due_at <= now）。⑤ **发布配置声明面**：PublishConfigView 并入 slaKey/escalationKey（表单域 §4.11.11-2 同族并入兑现；~~发布校验键存在性随表单域发布校验链批~~ **✅ 已落 #15 Check15SlaPolicyKeys**——2026-11-14 评审收口批：SlaPolicyExistencePort〔sla.api 手写端口〕+ SlaPolicyExistenceAdapter 生产臂，存在性闸非可用性闸——停用行在场即过）。⑥ **kover**：sla 模块 97/89 钉版（残差四族注记于 build 脚本——insertOf UQ race 臂/validatePause 载体 init 先拒/advanceWorking 饱和 micro/actorKey 归因；S3/S4/S6 扩域复核收窄）。⑦ ~~deadline 详情端点行缺席 = 404 NOT_FOUND（40490 单据锚校验随 WB 批联裁——SLA 域禁直读 kx_work_order）~~ **✅ 定案落码（2026-11-14 WB 批联裁同日收口）**：getDocumentDeadline 行缺席改抛 **40490 WO_NOT_FOUND**（businessKey 查无投影行同码防枚举——ErrorCodes.WO_NOT_FOUND「同码同义」语义承接，建单即建行使投影行缺席 ≈ 单据缺席；SlaCoreIT 端点面独立用例同批）；服务层幽灵行防御臂〔rowOf——extendDeadline 调用前单据已过 40490〕维持 40401，语义为投影行缺非单据缺；SLA 域禁直读 kx_work_order 不变。

## 11 落码定案（2026-11-21 8b 批 = S3 人工催办 + S4 升级链执行 + S6 TTO SLA 侧 + ⑤ 首响越限段，todo-list 工作单 8b）

① **契约**：sla.yaml 零增补（C4 契约先行三端点 urge / escalation-executions / task-deadlines 后端换真——纯实现批）；gen/sla.d.ts 零漂移、contract-baseline 零破坏。② **S3 人工催办**：kx_urge_record（V25——business_key × recipient_actor_key UQ + last_urge_time/urge_count，只追加豁免无 version_no）+ urge/ 子域（UrgeService 身份守卫〔发起人臂——管理员臂随平台 ADMIN 角色闸批挂账〕+ 逐接收人条件 UPDATE 先行频控 + UQ 兜底 23505 → 40950 收口 + 全命中 40975 显式拒绝〔doUrge 返回 ThrottledAll 域载体的边界抛出形〕）+ UrgeRecipientResolver（UrgeRecipientPort ∪ urge-recipient SPI〔SpiRegistry〕并集、异常吞噬回退）；**UrgeRecipientPort 缺省实现 = app 装配 UrgeRecipientAdapter**（分派决策行 final_assignee_keys 回查〔近 5 行〕→ 内置回退工单 handler_actor）；幂等键复用平台幂等底座（IdempotencyPort——FirstTime/Replay/Conflict 三面 + 快照损坏 50001）；事件 task.urged（passed > 0 事务内 + M09 留痕）。③ **S4 升级链执行**：kx_escalation_execution（V25——只追加 + idx_escalation_exec_lookup/time）+ escalation/ 子域（EscalationTargetResolver 五型〔SUPERVISOR 防自批上溯/空位续上溯/调度中心 dispatch_center_actor 缺位回退组织负责人——与分派域同算法不同实例〕+ EscalationActionExecutor 八键路由〔REMIND/NOTIFY/MANUAL_QUEUE → escalation.tier.fired 事件；AUTO_ASSIGN/RECALL_REDISPATCH/CHANGE_PRIORITY → SlaDocumentActionPort；AUTO_APPROVE/REJECT 缺位恒 SKIPPED；插件键 REMIND 兜底 + 告警〕）+ **EscalationScanScheduler**（DOC 轮 day-one〔表单组级 escalationKey 声明单级解析——FormSnapshotApi.snapshotsOf〕+ TASK 轮〔kx_task_deadline RUNNING 行驱动，二级链解析 = SLA 绑定链 > 表单组级〕）——防风暴四件套逐条对齐：min-gap 阶梯不跃迁（**latestSuccessByObject 仅 SUCCESS 锚——FAILED 行不锚定下轮重试**，§2.5.7-② 表述收口）、repeat-interval 三级窗口（档位级 → 链级 → 平台键 240 仅提醒类）、单轮预算 200（DOC→TASK 接力）、（对象×档位）终态幂等（latestTerminal + 64 条带 ReentrantLock + 锁内终态复查）；FAILED = 动作事务回滚后独立短事务落行（异常截 500）下轮重试。**SlaDocumentActionPort**（sla.api 新端口——工单族 WO_ESCALATION 执行器命令面收敛单端口：autoAssign〔管道解析 + 执行器 DISPATCH 命令应用，已签收 SKIPPED 守卫在桥内前置〕/ recallRedispatch〔决策行留痕不落 assignee〕/ changePriority〔执行器非迁移动作直调〕）= §2.5.4 端口表 DocumentPriorityPort 行并入注记；实现 = app 装配 SlaActionBridge（WorkOrderDispatchPort + WorkOrderCommandService 直调）。④ **S6 TTO SLA 侧**：kx_task_deadline（V25——task_id UQ 单行 + tto_type/tto_value 口径快照锁定 + pause 折算列 + dwell 快照两列〔dwell_threshold_ms/dwell_breached_at——⑤ 节点停留段挂账节点绑定批，列先落位免后置 ALTER〕）+ clock/core/TaskClockService（起算复核〔创建即指派 claimed=true / 无 SLA / 策略停用 / 口径不适用不起算〕+ 口径快照落行〔DURATION 缺时长回落 PT2H / AT 缺时刻不起算〕+ 止表 conclude〔escalated 恒 OVERDUE → 口径解析失败 NONE → breached ? OVERDUE : ON_TIME〕+ 暂停折算〔pause CAS IS NULL / resume CAS 期望值 + workingMillisBetween 累计〕）+ **TaskLifecycleEventPort / TaskQueryPort**（sla.api 新端口）+ infra/TaskClockEventConsumer（事件消费缝——单事件失败吞噬不拖供给桥）+ 扫描④ 段（TTO 越限：口径快照判定 → markEscalated 双条件 CAS → sla.tto.breach 事件携策略 action → REMIND 计痕；**策略停用/缺位行在途保留不推进越限**）+ ④ 止表兜底（RUNNING ∖ TaskQueryPort 活动任务集差集 + 止表前 getTask 活体复查〔G-R1〕+ concludeSweep）+ TtoBreachActionListener（sla.tto.breach 域内监听——AUTO_ASSIGN/RECALL_REDISPATCH 程序动作经 DispatchPipelineApi/TaskAssignmentPort〔缺位 SKIPPED 降级〕；escalationKey = 时钟行 slaKey ∣ "sla-direct"、tier_index 恒 0、终态行幂等重放吸收）。⑤ **⑤ 首响越限段（C9 挂账清偿）**：kx_wo_deadline 增 response_breached_at（V25——armed 位 + 越限双谓词 CAS）+ 扫描⑤ 段（scanResponseBreachesAfter / markResponseBreached）+ sla.response.breach 事件（take(32) 式；**MessageEvents 登记挂账消息域批**——词表只增不改纪律）。⑥ **SlaDocumentReadPort 生产实现（C4 挂账「③B 分支降级跳过」清偿）**：app 装配 SlaDocumentReadAdapter（kx_work_order 主表批查——startedAt/startedBy/handlerActor/title 四维），③B DURATION 分支页内权威判定生效 + 升级链 DOC 轮 dims / 催办守卫锚供给。⑦ **端口面**：sla.api 增 UrgeRecipientPort / SlaDocumentActionPort / TaskLifecycleEventPort + TaskQueryPort + TaskLifecycleEvent sealed（Created/Claimed/Completed/Cancelled）+ TaskRef。⑧ **迁移 V25**（kx_urge_record / kx_escalation_execution / kx_task_deadline 三表 + response_breached_at 增列——DevSeedBootIT 历史数 23→24）。⑨ **挂账**：S6 供给面 = 流程域 flow.task.created 不发射（任务行经分派写回通道创建，非内核命令）+ claimed/completed 载荷缺 taskId（§7-12 联裁缺口——流程域批补发射后 TaskClockEventConsumer 缝即通；缺位期 = TTO 时钟缺位降级，仅 TTR 主时钟不受影响）；⑤ 节点停留段 = kx_sla_node_binding CRUD（S1 扩批端点 #14-18）+ 扫描⑤ 段随节点绑定批；流程→SLA 事件桥（app 装配 outbox 消费）随流程域发射批。⑩ **测试与门禁**：kortex-sla 148 测全绿（+84——SlaUrgeEscalationTaskIT 29 用例真 PG 全链：S3 频控并发/全命中/守卫矩阵/SPI 并集/幂等三面、S4 DOC 轮四件套/条带锁并发/FAILED 重试/动作矩阵/预算接力/端点映射、S6 起算排除/快照锁定/暂停折算/止表兜底活体复查/TASK 轮/监听矩阵/⑤ 段——§5.1 逐步测试要点逐条对照）+ 纯 JVM 四件（PlanPure/TargetResolver/ActionExecutor/RecipientResolver 矩阵）；**kover 实测 97.43/89.83 达钉版 97/89**（残差 = 50 页游标上限臂〔需 1 万行级数据集〕/ CAS 竞态败者臂〔单线程不可达〕/ 幂等 complete-abandon 端口缺位臂〔同 provider 不可变〕——build 脚本注记同步）；错误码 40975/40950 落码（占用表既有行兑现）+ 零新码占用。
