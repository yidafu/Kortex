# Kortex2 流程引擎：技术设计复审

**模式：** Full Review　**日期：** 2026-12-07　**基线：** `2355310`（审查开始时工作树干净）　**证据：** 设计、源码和现有测试的静态审查，未运行测试或生产探针。

## 总体判断

保留自建 BPMN 子集、发布期 XML → IR、单 PG 模块化单体，以及审批与工单六态分治。当前问题不是节点数量不足，而是**几个应当唯一的事实存在两套来源**：流程完成与作用域身份、审批结果与票记录、发布版本与生效配置、作业状态与认领权。建议先修这些不变量，不扩 BPMN 功能，不换引擎，不拆服务。自建选型仍有合理性，但“Flowable 等价”和“可无缝退回 Flowable”不是当前已经验证的能力。

## 范围与输入审计

- **已知：** FL0–FL9、R11、R15；源代码和已提交测试定义可查；单 PG、虚拟线程和告警风暴是设计约束。见[流程引擎设计](../../docs/design/流程引擎核心设计.md#L8-L21)、[域边界](../../docs/design/流程域核心设计.md#L127-L136)、[在途快照](../../docs/design/流程表单设计核心设计.md#L446-L468)。
- **缺失：** 本轮无真实负载曲线、峰值 SLO、作业积压预算、部署入口授权策略、运行中实例样本和恢复演练结果。
- **冲突：** 执行成功不等于审批通过；设计描述了作业心跳、快照钉版与差分门禁，当前代码或状态记录并不完全支持这些承诺。
- **过时或易误读：** 标题和形态描述将差分门禁写成等价性的兑现方式；[当前说明](../../AGENTS.md#L57-L60)却明确 oracle 尚未立项。T0/T1 文档命名是规划，不是发布能力清单。
- **范围外：** 全仓安全审计、生产授权拓扑、真实容量与故障演练、前端全量评估、实现改动。
- **假设：** 以当前已公开的发布/审批入口和源码中可达路径判断；并发推演以常规 PG `READ COMMITTED` 为基线，不假定生产实例已经触发问题。严重度按业务后果、可达面及条件定级，静态证据不是复现结果。

## 组件与数据流

| 阶段       | 职责与产物                                                    | 关键依赖                                                                                                                                                                                                                                                          |
| ---------- | ------------------------------------------------------------- | ----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| 作者与编译 | BPMN XML → 子集门禁 → 不可变 IR                               | 编译器是发布依赖，不是执行依赖；[分层契约](../../docs/design/流程引擎核心设计.md#L40-L50)                                                                                                                                                                         |
| 发布       | 工单类型/表单版本、节点绑定、分派规则、流程 IR → 联合 release | release 是组合版本权威，纯流程发布独立；[联合发布](../../docs/design/流程域核心设计.md#L149-L158)                                                                                                                                                                 |
| 内核       | 命令 → 重载执行聚合 → 守卫/推进 → CAS、历史、出箱             | 活动/任务/实例由 flow 持有；[Dispatcher](../../modules/kortex-flow/src/main/kotlin/dev/yidafu/kortex/flow/core/kernel/command/CommandDispatcher.kt#L102-L128)                                                                                                     |
| 作业与跨域 | PG 到期作业 → 调度器命令；流程终态 → 闸位结论 → 工单迁移      | 技术恢复与业务状态必须分别定责；[调度器](../../modules/kortex-flow/src/main/kotlin/dev/yidafu/kortex/flow/core/scheduler/FlowJobScheduler.kt#L47-L98)、[终态桥](../../kortex-app/src/main/kotlin/dev/yidafu/kortex/assembly/flow/FlowApprovalWiring.kt#L104-L149) |

覆盖检查：版本和数据所有权（TD-01/02/04）、并行和投票（TD-02/03/07/09）、作业恢复和外部依赖（TD-05/06）、授权（TD-08）、兼容及门禁（TD-10）；容量/可观测性只审结构和验证计划。现有 PG IT 有并发认领、锁回收与死信场景，但不能证明旧认领者恢复后的行为；并行测试亦有把错误根状态当预期的断言。按领域端口隔离、命令/事务收口、PG 持久作业、不可变发布快照均值得保留；应修复它们的边界，而不是另造一套基础设施。

## 发现与关闭条件

### TD-01 · P0 · 已有静态证据 — 发布失败可改变在途审批闸（表单发布 / 工单运行）

[闸位规则](../../docs/design/表单域核心设计.md#L1253-L1273)要求发布校验阻断错误配置；[发布实现](../../modules/kortex-design/src/main/kotlin/dev/yidafu/kortex/design/modeling/form/core/FormPublishService.kt#L79-L108)先更新定义头，再运行校验，遇 ERROR 正常返回。即便单据按历史 `formVersion` 查，[快照桥](../../modules/kortex-design/src/main/kotlin/dev/yidafu/kortex/design/modeling/form/infra/bridge/RuntimeApiBridge.kt#L115-L153)仍注入当前定义头的 `publishConfig`；[闸位决策](../../modules/kortex-runtime/src/main/kotlin/dev/yidafu/kortex/runtime/formdata/core/workorder/GateService.kt#L65-L97)读失败亦折叠为“无声明”。例如已有合法办结闸，后续可发布草稿提交删除办结闸并包含其他非法闸：即便返回发布失败，在途单仍可能直通办结。历史版本号、`@Transactional` 都挡不住：版本号没覆盖配置，[控制器](../../modules/kortex-design/src/main/kotlin/dev/yidafu/kortex/design/modeling/form/web/FormsController.kt#L144-L153)将失败结果也正常返回，服务事务不会因此回滚。

**改进/验收：** 提议配置在内存校验，成功事务才落不可变版本；区分“快照有效且无闸”与“快照缺失/损坏”；存量无配置快照先盘点、只做可追溯补齐，不把当前定义头回填给所有旧版。用真 PG 验证失败发布后定义头/版本/有效审批策略不变，成功发 v2 后 v1 与 v2 的 CLOSE 分别执行各自闸位；损坏快照不放行。

### TD-02 · P1 · 已有静态证据 — 通过的 M_OF_N 被工单判驳回（内核 / 审批闸）

[M_OF_N 双阈值](../../docs/design/流程引擎核心设计.md#L429-L431)下，3 人取 2，顺序为拒/同意/同意：[内核](../../modules/kortex-flow/src/main/kotlin/dev/yidafu/kortex/flow/core/kernel/engine/EngineOps.kt#L118-L165)会正常收敛并可走普通 end；[终态桥](../../kortex-app/src/main/kotlin/dev/yidafu/kortex/assembly/flow/FlowApprovalWiring.kt#L136-L165)只要找到一张拒票就调用驳回，同事务及事件去重只能保证这个错误被一致地执行。打回后重审亦不宜由旧任务反推新结论。此外，[产品规则](../../docs/product/审批任务处理.md#L84-L94)明定 ANY 首过；[引擎设计同一行](../../docs/design/流程引擎核心设计.md#L84-L89)的数学条件却把任一拒票也算作收敛，当前代码照公式，首拒会取消其他本能通过的任务。[闸位设计](../../docs/design/表单域核心设计.md#L1342-L1344)同段也同时写了阈值和任一拒票驳回。建议确认产品规则为优先，并明确全拒时的行为。

**改进/验收：** 明确流程生命周期 `COMPLETED/TERMINATED` 与业务审批结论 `APPROVED/REJECTED/WITHDRAWN` 两个维度；由内核/流程模型在有效决策轮次产出明确结论（含来源），桥按结论路由，不扫拒票。用真表验拒/同意/同意、阈值不可达、驳回重审、强终、撤回各自命中工单动作且只一次。

### TD-03 · P1 · 已有静态证据 — 并行汇聚可提前终结作用域（内核 / 编译器）

[设计](../../docs/design/流程引擎核心设计.md#L427-L450)把“最后抵达 token 续走”当不可见差异。实际上 [fork](../../modules/kortex-flow/src/main/kotlin/dev/yidafu/kortex/flow/core/kernel/engine/AdvanceEngine.kt#L56-L75)复用原执行走首边，[join](../../modules/kortex-flow/src/main/kotlin/dev/yidafu/kortex/flow/core/kernel/engine/NodeBehaviors.kt#L249-L284)终结其他抵达 token。顺序 A（首边）→ B → C 时，根可被置 `TERMINATED` 而 C 在途；在嵌入子流程中，后续 [作用域收尾](../../modules/kortex-flow/src/main/kotlin/dev/yidafu/kortex/flow/core/kernel/engine/ScopeResolver.kt#L53-L86)可因父执行锚活动被清除而失败。图合法配平，CAS 只能序列化写入；[原测试](../../modules/kortex-flow/src/test/kotlin/dev/yidafu/kortex/flow/core/KernelEngineTest.kt#L235-L249)甚至把根 `TERMINATED` 作为预期。

**改进/验收：** 作用域锚与分支 token 分离，只消费当前 fork 激活组，按 `scopeExecutionId + forkActivationId + joinNodeKey` 界定汇聚；近期若仅支持结构化 fork/join，就在发布做配对和作用域检查，不凭个数宣称任意拓扑可跑。真实 XML → PG：A/B 两种完成序、同一循环二次激活、嵌套子流程；只放行一次，父状态不提前终结，结果与完成顺序无关。

### TD-04 · P1 · 已有静态证据 — 实例出生即混合两个发布版本（发布 / 装配）

[发布台账](../../docs/design/流程表单设计核心设计.md#L412-L435)已有流程版本和 IR 摘要。联合发布 R1/v1 后走保留的[纯流程发布](../../docs/design/流程域核心设计.md#L149-L158)给同定义发布 v2；再次建单，[审批适配器](../../kortex-app/src/main/kotlin/dev/yidafu/kortex/assembly/flow/FlowApprovalWiring.kt#L49-L70)仍取 R1，[Dispatcher](../../modules/kortex-flow/src/main/kotlin/dev/yidafu/kortex/flow/core/kernel/command/CommandDispatcher.kt#L206-L225)取最新 IR，[START](../../modules/kortex-flow/src/main/kotlin/dev/yidafu/kortex/flow/core/kernel/command/handlers/StartHandler.kt#L15-L26)并存两者。复用节点名时可能执行 v2 图、读 v1 块/分派；更名时可能落入降级。见[视图](../../modules/kortex-flow/src/main/kotlin/dev/yidafu/kortex/flow/core/task/FlowViewResolutionService.kt#L106-L128)、[分派](../../modules/kortex-flow/src/main/kotlin/dev/yidafu/kortex/flow/core/definition/FlowDispatchBindingService.kt#L27-L41)。无需并发即可出现，联合发布的原子性不是反证。

**改进/验收：** 有 release 时，精确按它解析 `formVersion / processDefKey / processVersion / irHash / dispatchRefs`，核验一致性后启动；无 release 的独立模式显式选择一次最新快照，运行中不跟随。决定后置闸是跟随单据发布版，还是开闸时另选完整模板发布版；无论哪种，不能混搭。验纯发、联合重发和并发发起，并巡检已落库混版实例，不自动重绑在途。

### TD-05 · P1 · 已有静态证据 — 作业租约无法拒绝旧执行者，挂起也可耗尽重试（调度器 / 内核）

[设计](../../docs/design/流程引擎核心设计.md#L643-L649)含心跳、回收与挂起暂停；[实现](../../modules/kortex-flow/src/main/kotlin/dev/yidafu/kortex/flow/core/scheduler/FlowJobScheduler.kt#L47-L98)批量认领后串行派发，只传 job ID；[handler](../../modules/kortex-flow/src/main/kotlin/dev/yidafu/kortex/flow/core/kernel/command/handlers/SchedulerHandlers.kt#L27-L42)只认 `LOCKED`，而[失败写回](../../modules/kortex-flow/src/main/kotlin/dev/yidafu/kortex/flow/domain/repository/FlowJobOpsRepository.kt#L25-L96)只按 ID 更新，不核当前租约，亦不推进引擎所比对的 [job rev](../../modules/kortex-flow/src/main/kotlin/dev/yidafu/kortex/flow/infra/ExposedExecutionStore.kt#L341-L348)。旧工作者的失败写可覆盖新领取者的 DONE；`SKIP LOCKED` 只保护认领 SQL，不能保护后续独立事务。另一路：先领后挂起，[挂起](../../modules/kortex-flow/src/main/kotlin/dev/yidafu/kortex/flow/core/kernel/command/handlers/GovernanceHandlers.kt#L105-L156)只切 READY，[作业守卫](../../modules/kortex-flow/src/main/kotlin/dev/yidafu/kortex/flow/core/kernel/command/CommandGuard.kt#L69-L75)拒绝执行，调度器却累加失败直到 DEAD。

**改进/验收：** 每次认领使用唯一代次；执行、完成、重试、回收全部带状态＋代次条件，挂起竞争不扣重试。短批匹配真实处理并发，长作业再做有效心跳。复用[现有 PG IT](../../modules/kortex-flow/src/test/kotlin/dev/yidafu/kortex/flow/it/FlowSchedulerIT.kt#L92-L161)，补 A 过期、B 成功、A 迟到失败写，以及认领后挂起跨多个重试周期再恢复。断言状态、历史、事件一起正确，不只看认领集。

### TD-06 · P1 · 设计约束不足且代码证据明确 — 不可回滚 HTTP 在可重试事务中（内核 / 集成）

[FL3 重试前提](../../docs/design/流程引擎核心设计.md#L229-L229)是可重放编排；T1 又允许[命令事务内执行 SPI/HTTP](../../docs/design/流程引擎核心设计.md#L78-L78)。[服务节点](../../modules/kortex-flow/src/main/kotlin/dev/yidafu/kortex/flow/core/kernel/engine/NodeBehaviors.kt#L343-L380)先执行后续推，再由 [Dispatcher](../../modules/kortex-flow/src/main/kotlin/dev/yidafu/kortex/flow/core/kernel/command/CommandDispatcher.kt#L102-L128) flush 和可能重试；[HTTP 适配器](../../kortex-app/src/main/kotlin/dev/yidafu/kortex/assembly/flow/SpiHttpServiceTaskExecutor.kt#L24-L32)另有自己的尝试层，未发送每次逻辑激活的稳定去重键。远端成功后本地回滚或 CAS 重试，PG 回滚、请求的入站幂等键和同事务 outbox 都不能撤销远端调用。

**改进/验收：** 同步只留 noop、纯计算或经核实可重放的短操作；无回执通知用现有出箱，必须用结果续流的任务才增加持久等待 + 提交后 worker + 带回执的续推命令。持久化激活 ID，向下游透传同一去重键；不支持去重的远端必须有对账或人工处置，不能承诺恰好一次。以可控假下游验远端成功后本地冲突/断连、超时结果不明，以及重启重投。峰值验池等待、HTTP 时延、重试放大、最老作业等待时间；不以日均替代峰值。

### TD-07 · P1 · 已有静态证据 — 顺序会签会无待办地卡住（分派 / 内核）

[设计](../../docs/design/流程引擎核心设计.md#L429-L431)固定一次 MI 基数再逐个产生。[进入时](../../modules/kortex-flow/src/main/kotlin/dev/yidafu/kortex/flow/core/kernel/engine/NodeBehaviors.kt#L148-L191)若名单为 `[A,B]`，总数存 2；B 在 A 提交前退出角色，递产重查变 `[A]`，索引 1 不存在；[结算](../../modules/kortex-flow/src/main/kotlin/dev/yidafu/kortex/flow/core/kernel/engine/EngineOps.kt#L105-L120)仍正常返回未收敛，结果是父实例在途、活跃数为 0、无下一个待办。钉分派规则版本不等于钉人员结果。

**改进/验收：** 每次 MI 激活时持久化有序名单，逐个消费；人员失效走明确替补/转办/事件告警，不能偷偷跳过或重排。验缩减、重排、账号停用及新激活重新解析。

### TD-08 · 发布前必核 · 应用层缺口已见，生产可达性未核 — 运维操作授权（平台身份 / 流程域）

[设计](../../docs/design/流程引擎核心设计.md#L628-L639)要求管理员/发起人分权；[Controller](../../modules/kortex-flow/src/main/kotlin/dev/yidafu/kortex/flow/web/FlowTaskController.kt#L203-L250)在身份缺失时使用系统主体，直接分派运维命令；[Guard](../../modules/kortex-flow/src/main/kotlin/dev/yidafu/kortex/flow/core/kernel/command/CommandGuard.kt#L62-L95)在撤回检查发起人，但跳步、强终、挂起/恢复这些分支没有同类授权校验。外部网关可能另有防线，当前未验证；操作人解析不等于角色和资源授权。

**改进/验收：** 外部命令必须带可信身份，服务端逐操作核角色和实例范围，系统主体只从内部通道注入；验缺身份、普通办理人、非本实例发起人均不得改变状态，授权操作保留真实身份与审计。

### TD-09 · P1 · 已有静态证据 — 办结闸互斥只是查询，没有共同并发栅栏（工单运行）

[业务裁定](../../docs/design/表单域核心设计.md#L1265-L1273)规定办结审批在途不得取消。取消先在 [GateService](../../modules/kortex-runtime/src/main/kotlin/dev/yidafu/kortex/runtime/formdata/core/workorder/GateService.kt#L78-L97)查无闸，然后另一事务开办结闸并提交；[开闸分支](../../modules/kortex-runtime/src/main/kotlin/dev/yidafu/kortex/runtime/formdata/core/workorder/WorkOrderCommandService.kt#L154-L176)不递增工单主版本，取消随后仍能通过主表 CAS；同闸位唯一约束不保护跨命令互斥。

**改进/验收：** 开闸和冲突业务命令共享工单行锁或版本栅栏、在同一事务复核条件并确保结论重放不重复迁移。以数据库 barrier 固定“取消已查未写、办结闸先提交、取消再推进”的交错；两个赢家顺序分别合法，但不允许结果同时 `CANCELLED` 且刚开办结闸。

### TD-10 · P2 · 当前证据不足 — 差分门禁与升级/迁移承诺超前（流程域 / QA）

[FL0 与差分设计](../../docs/design/流程引擎核心设计.md#L670-L683)承诺差分门禁，[当前挂账](../../AGENTS.md#L57-L60)表明未立项；现有单测、IT、E2E不能替代跨引擎对照。另有 [F7 版本迁移目标](../../docs/design/流程引擎核心设计.md#L656-L666)，目前 [store 的迁移路径](../../modules/kortex-flow/src/main/kotlin/dev/yidafu/kortex/flow/infra/ExposedExecutionStore.kt#L125-L140)只换 IR，不能包装为在途迁移能力。也不能以 Flowable 能导入 XML 推断 Kortex 扩展与旧实例可迁。

**改进/验收：** 声明“已验证支持／明确拒绝／计划中”。PR 先跑 join、MI、定时与人工竞态、旧版实例跨升级继续运行；标准元素用小语料 Flowable 差分（仅测试依赖）比较任务集、取消与终态，Kortex 审批/分派规则用自身规范与 PG 真实事务断言。F7 先保持不开放；未来必须整体重绑流程/表单版本、任务及定时引用，做真实 dry-run 和换版后续办。TTO、事件字段缺口按已知挂账处理，不把它们算成本轮新发现。

## 整改进度（2026-12-07 批次）

| 编号  | 状态                     | 落点与证据                                                                                                                                                                                        |
| ----- | ------------------------ | ------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| TD-01 | 已修                     | 发布候选配置先校验、成功才随不可变版本落快照；缺配置的历史版本对写入/发起 fail-closed、结构只读仍可查；V32 仅为 dev 种子补录。回归：`FormRuntimeBridgeIT`、`FormModelingIT`、`WoGateIT`           |
| TD-02 | 已修                     | 内核按各节点最后一次有效活动实例与会签策略产出 `approvalConclusion`，闸位桥只消费结论；ANY 收敛改为「首过或全拒」。回归：`ApprovalConclusionTest`、`FlowInstanceEventBridgeTest`                  |
| TD-03 | 已修                     | 汇聚保留原分叉执行承接后续，只消费本次到达分支；根与子流程身份不再随完成顺序反转。回归：`ParallelScopeIdentityTest`、`FlowStoreIT`                                                                |
| TD-04 | 已修                     | 有 release 时按台账 `processVersion` 精确装载并核对 `irHash`，缺失即拒绝，不回落最新。回归：`FlowViewPinIT`                                                                                       |
| TD-05 | 已修（长心跳仍挂账）     | 认领代次随批随机并贯穿完成/重试/死信写回；挂起同事务吊销租约且不计失败。回归：`FlowSchedulerIT`                                                                                                   |
| TD-06 | 已收紧                   | 同步服务任务只接受声明可安全重放的 SPI；`carrier=HTTP` 发布期拦截、存量运行期明确报错。回归：`ServiceTaskExecutionIT`、`SpiHttpServiceTaskExecutorTest`、`PublishBindingValidatorServiceTaskTest` |
| TD-07 | 已修                     | 顺序会签持久化冻结名单（V33），递产不再重解析；顺序态暂拒加签。回归：`FlowStoreIT`                                                                                                                |
| TD-08 | 应用层已修，生产入口待核 | 运维/死信端点要求人工主体且角色校验，系统主体仅内部通道；死信契约补 401/409。回归：控制器层用例与契约生成                                                                                         |
| TD-09 | 已修                     | 闸位判定与命令共享工单行锁（`SELECT … FOR UPDATE`），锁后复核，取消与办结不再交叉。回归：`WoGateIT`                                                                                               |
| TD-10 | 未动（设计声明）         | 差分 oracle 仍未立项，维持「未验证」口径；本次未宣称等价或迁移能力                                                                                                                                |

## 建议实施顺序与待裁定

1. **先止错：** 已发布闸位不应由失败发布或坏快照改写；对外开放运维写入前验证授权；排查存量混版实例、根已终态但仍有活任务、顺序 MI 无待办、挂起后进入 DEAD 的作业。先只读盘点，不批量改状态。
2. **再收口正确性：** 明确审批结果所有权，修并行作用域身份、联合 release 单点选版和跨命令互斥；补基于业务结果、不基于内部状态快照的并发回归。
3. **再扩能力：** 关租约和副作用恢复缺口，落实小语料差分与跨版续办；暂缓新 BPMN 节点和在途迁移产品化。可追加重点用例：无默认边的排他网关全假、递归推进共享单命令步数预算、同节点多 token 的定时器归属。

需要业务/技术负责人明确：ANY 的通过/失败条件，后置闸的版本选择锚，运行中处理人失效的处置，以及哪些外部服务操作要求结果后续流。容量与观测待验：池等待、CAS 冲突、作业堆积/回收、审批卡死、版本不一致；阈值应从实际告警风暴负载与可接受恢复时间反推。本次不是生产上线验收。
