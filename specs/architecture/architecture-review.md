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

## 追加发现（2026-12-10 第二轮复审核实 + 首次带容器运行时的全量 IT 实跑）

本轮两件事：① 对第一轮结论逐条回到代码复核（不改结论就只登记已证实部分）；② 本机首次具备可用容器运行时（podman 6.2 + `DOCKER_HOST=npipe:////./pipe/podman-machine-default` + PG19），`./gradlew build` **第一次真跑全量 IT**，暴露出一批「从未被执行过」的存量面。编号接续 TD-10；只登记**已用代码或实跑证实**的条目，推测不占号。

### TD-11 · P0 · 已实跑证实并已修复 — 仅任务变更的命令可整段重插实例历史（历史三表 / 存储层）

[装载](../../modules/kortex-flow/src/main/kotlin/dev/yidafu/kortex/flow/infra/ExposedExecutionStore.kt#L60-L80)本就把三张 hi 表整表载入，但截尾依据原先不在快照上：`loadInstance` 另发三条 `COUNT`，塞进 `ThreadLocal`，`apply` 时再用一条五级 elvis **从变更集反推实例锚**与 ThreadLocal 比对；比对落空即回落零计数 ⇒ `drop(0)`。链子里**没有 `updateTasks` 臂、也没有 `updateJobs` 臂**——于是变更集只含任务行或只含作业行的命令恒落空：签收、转办的任务侧、调度器命令的作业租约写，每次把该实例的全部历史重写一遍。hi 三表只有非唯一索引，且 hi 插入不在 `guardUnique` 覆盖内 ⇒ 数据库不报错，只在轨迹读面成倍出现。旁证：该链尾分支本就是 flow 未覆盖分支之一，而 `FlowGateArmsIT` 有一条用例把这个行为当契约钉（断言「链尽 ⇒ 再写一次」）。

**改进/验收：** 已按「装载即知前缀长度」收口——[`HiWatermark`](../../modules/kortex-flow/src/main/kotlin/dev/yidafu/kortex/flow/core/kernel/engine/ExecutionStore.kt#L43) 随聚合承载、随 [`AggregateChangeSet.hiWatermark`](../../modules/kortex-flow/src/main/kotlin/dev/yidafu/kortex/flow/core/kernel/engine/ExecutionStore.kt#L103) 交 store，[截尾直接用变更集自带水位](../../modules/kortex-flow/src/main/kotlin/dev/yidafu/kortex/flow/infra/ExposedExecutionStore.kt#L124-L126)；`ThreadLocal`、三条 `COUNT`、五级反推链整体退场，「load → apply 同事务成对」这条口头纪律不再需要。回归：[`FlowStoreIT` 仅任务变更零重插](../../modules/kortex-flow/src/test/kotlin/dev/yidafu/kortex/flow/it/FlowStoreIT.kt#L147)（真库钉三表行数不变 + 完成只增尾段）与 [`FlowGateArmsIT` 水位两臂](../../modules/kortex-flow/src/test/kotlin/dev/yidafu/kortex/flow/it/FlowGateArmsIT.kt#L205)。提交 `f18570b`。**仍未收口**：给 hi 三表补 `(instance_id, …)` 唯一索引，把「重插」从静默变 23505 硬失败——需迁移号段与逐表数据字典同步，另立批次。

### TD-12 · P0（模块级） · 已实跑证实并修复 — Kotlin 的 final 类**与** final 成员使 UWOC 开关一开即装配失败 / Advice 静默不生效（uwoc 网格 / 人力 / 构建链）

`GridPersistenceIT` 10 条与 `WorkforceProxyServiceIT` 6 条全部 `Failed to load ApplicationContext`，根因链一致：`Cannot subclass final class com.hzwaterit.uwoc.grid.core.GridService`。[`GridService` 是 final 类挂 13 个 `@Transactional`](../../modules/uwoc-grid/src/main/kotlin/com/hzwaterit/uwoc/grid/core/GridService.kt#L73)，而 Spring Boot 缺省 `proxyTargetClass=true` ⇒ **实现接口也逃不掉 CGLIB**：[`WorkforceProxyService : ProxyApi`](../../modules/uwoc-workforce/src/main/kotlin/com/hzwaterit/uwoc/workforce/rosterless/core/WorkforceProxyService.kt#L26) 同样报错即为反证。**含义超出测试**：`uwoc.grid.enabled` / `uwoc.workforce.enabled` 任一置真，应用启动即失败；此前不可见 = 缺省关闸 + 这两族 IT 从未在有容器的机器上执行过。

**根因比「类是 final」深一层**（本批首跑逐层实测，两步都可复现，缺一不可）：Spring 的 CGLIB 子类化对 Kotlin 有**两个独立前提**，缺哪一个的表现完全不同——

- **① 类 final** ⇒ 子类建不出来 ⇒ 装配期 `Cannot subclass final class`（即本条最初的形态）；
- **② 成员 final** ⇒ 子类建得出来、那个方法覆写不了 ⇒ Advice **静默不织入**。Spring 的 CGLIB 代理由 objenesis 绕过构造器创建，代理实例自己的字段全为 null；final 方法恰好在**代理自身**上执行 ⇒ 运行期第一次调用即 NPE 在「仓库字段为 null」。装配面门禁、启动自检、健康检查一概看不见。

实测轨迹正是这两步：先只给 4 个宿主类补 `open class`，上下文起来了、16 条 IT 第一次真跑，随后整片按 ② 的形态红（`Cannot invoke "GridVersionRepository.insert(String, String)" because "this.versions" is null`，栈里没有任何 AOP 帧）。用一次性探针钉住对象形状：注入对象 = `GridService$$SpringCGLIB$$0`、`AopUtils.isCglibProxy = true`、`getUltimateTargetObject` 拿到的 target 字段齐备，而**代理自身** `versions = null`——Advice 没跑，方法体跑在没被赋过值的代理上。

**开放机制的归属（抽样实测，不靠推断）**：`kotlin.spring` 早已随每个 Kotlin 模块应用，它把**带 stereotype 的类连成员一起**开放——`kortex-design` 抽样 106 个顶层类，无 stereotype 的 30 个**全 final**、带 stereotype 的 76 个 75 个非 final，`kortex-dispatch` 的类级 `@Transactional` 服务 13 个 public 成员零 final。这就是 kortex 侧 80 处方法级 `@Transactional` 宿主从没炸过、本批也不需为它们改任何东西的原因。出事的是 uwoc 的另一种形态：**全开关模块不进组件扫描**，服务由 `@Configuration` 的 `@Bean` 方法登记 ⇒ 类身上一个注解都没有，两个插件都无从触发。

**修法（用户裁定 = 引 allopen）**：`gradle/libs.versions.toml` 加 `kotlin-allopen`（版本随 kotlin），根构建按模块给编译选项，4 个宿主类补**类级** `@Transactional` 作触发点——插件只认类级注解（方法级不是触发点），而「类 + 其成员一起 open」正是手写 `open class` 补不齐的那一半。事务口径零漂移：这 4 个类里每个 `fun` 本来就各带方法级注解（实测 12/12、3/3、1/1 与三面 readOnly），Spring 里方法级恒覆盖类级。

**作用域是刻意的**：编译选项只给 `uwoc-grid` / `uwoc-workforce` / `uwoc-config`（根构建 `springProxyModules` 白名单 + `gradle.projectsEvaluated` 断言「白名单 == 实际命中」，模块改名即红）。KGP 会把 classpath 上的 allopen 当支持插件自动挂到**每一个** Kotlin 模块，所以「哪个模块拿到选项」才是有效收口口径（实测不加收口时 `:kortex-common` 也收到该选项）。不给 `kortex-*` 开 = 有意的范围决定：那侧没有任何启动失败证据，而开选项会把此前被 final 跳过的 `@Transactional` 方法一律变成真事务——运行期行为改动，须独立批次配全量门禁。

**修正原普查**：同形类是 **4 个**，不是 5 个。[`WorkforceProxyRepository`:26](../../modules/uwoc-workforce/src/main/kotlin/com/hzwaterit/uwoc/workforce/rosterless/domain/repository/WorkforceProxyRepository.kt#L26) 没有织入注解（仓不发起事务），final 是它的正确形态，原清单按「长得像」计入；[`GridRepository`:74](../../modules/uwoc-grid/src/main/kotlin/com/hzwaterit/uwoc/grid/domain/repository/GridRepository.kt#L74) 的 `open` 是无容器宿主的测试缝，与代理前提无关——4 处 KDoc 已把「装配前提」与「测试缝」分开写清。

**改进/验收（已闭合）**：4 个宿主类类级 `@Transactional` + allopen 三模块白名单；**防复发** = [`SpringProxyReadinessTest`](../../kortex-app/src/test/kotlin/dev/yidafu/kortex/arch/SpringProxyReadinessTest.kt) 两条规则按**全仓两包根**扫「有织入理由的类不得 final」「被织入方法不得 final」+ vacuity 闸逐名点出这 4 个 @Bean 宿主。它今天在全仓为绿（kortex 侧由 `kotlin.spring` 天然满足）⇒ 规则做成无例外全量，新模块漏配在第一次进类路径时即红，而不是等它的 IT 在无容器宿主上第一次跑通、以 NPE 形态出现。16 条 IT 首跑按真库校准，其中 5 处是夹具自证错误（详见本批进度行），真缺陷 1 处 = TD-13。kover 与 `pnpm kover:ratchet` 随真实覆盖上调。

### TD-13 · P2 · 首次真容器实跑证实 — 经纬度「成对」CHECK 因三值逻辑不成立（uwoc 运营配置 / 迁移）

[V202 约束](../../kortex-app/src/main/resources/migrations/V202__uwoc_config.sql)写作 `(longitude IS NULL AND latitude IS NULL) OR (longitude BETWEEN -180 AND 180 AND latitude BETWEEN -90 AND 90)`。只写经度、纬度取缺省 NULL 时：第一支 FALSE，第二支 `TRUE AND NULL = NULL`，整体 `FALSE OR NULL = **NULL**`；**PG 的 CHECK 只在结果为 FALSE 时拒绝** ⇒ 放行为。[该用例](../../modules/uwoc-config/src/test/kotlin/com/hzwaterit/uwoc/config/UwocConfigSchemaIT.kt)（含只写纬度的对称臂）期望被拒，实跑未拒。成对语义实际上从未被约束保护，而[表声明注释](../../modules/uwoc-config/src/main/kotlin/com/hzwaterit/uwoc/config/site/domain/table/RepairSiteTables.kt#L21-L22)写着 CHECK 是「绕过入口的写入也进不来」的最后一道。

**改进/验收（已闭合，2026-12-10）**：首版迁移已进历史表并按 sha256 校验（改动即启动失败）⇒ **不回改 V202**，改由 [`V205__uwoc_repair_site_lonlat_pairwise.sql`（现已并入 `V202__uwoc_config.sql` 建表段）](../../kortex-app/src/main/resources/migrations/V202__uwoc_config.sql) 以同名约束重定义：成对臂补显式 `IS NOT NULL` 合取，整支不再含 NULL 操作数。约束重定义会校验存量，而旧洞放进来的行正等着它 ⇒ 迁移先按 `(longitude IS NULL) <> (latitude IS NULL)` 把半对行**双双归一为 NULL**（= 回到「未填坐标」这一合法态；单侧值对下游地图定位 / 距离 / 站点匹配本就不可用，留着比清掉更坏），值域越界的成对行旧约束本就拦得住、库内不存在，故无需人工裁决。用例面按两件事分开钉：[原用例补四象限](../../modules/uwoc-config/src/test/kotlin/com/hzwaterit/uwoc/config/UwocConfigSchemaIT.kt)（只经 / 只纬 / 经越界 / 纬越界各拒 + 两列皆空与合法成对各放行），另加 `UwocRepairSiteLonlatPairwiseMigrationIT` 按序跑迁移——先把 schema 停在只有建表迁移的状态、**逐字复现旧洞**（只给经度落库成功），再应用 V205、断言脏行归一 + 两臂皆拦 + 合法成对仍放行。**后续按空库重建口径合并**：NULL-safe 约束已直接写进 [`V202__uwoc_config.sql`](../../kortex-app/src/main/resources/migrations/V202__uwoc_config.sql) 建表段，复现旧洞的两阶段迁移用例随之作废删除，四象限断言由 [`UwocConfigSchemaIT`](../../modules/uwoc-config/src/test/kotlin/com/hzwaterit/uwoc/config/UwocConfigSchemaIT.kt) 承。没有后者，「补洞」只是读一遍 SQL 的信念，也没东西能阻止有人把修复回退成原式（原式看着没错，破口在 CHECK 不拒 NULL）。同步面：逐列数据字典两行、V204/V205 进迁移登记表、[表声明注释](../../modules/uwoc-config/src/main/kotlin/com/hzwaterit/uwoc/config/site/domain/table/RepairSiteTables.kt#L21-L22) 的「最后一道」口径此前是空的承诺，现已名副其实。

### TD-14 · P2 · 已闭合 — 消息未读阳性对照写「本用例已把未读清零」之后（消息投递）

[`N3DeliveryPipelineIT`:976](../../modules/kortex-message/src/test/kotlin/dev/yidafu/kortex/message/delivery/N3DeliveryPipelineIT.kt#L976) 的自有阳性对照实跑为 0（隔离单跑同样红 ⇒ 非并发或串扰）。登记时留的两条候选，实跑后各归一位：**① `readAll` 作用域越界 = 排除**——`markAllRead` 与 `unreadCount` 两条 SQL 的谓词都是 `recipient_id ∧ read_status='UNREAD'`（`NotificationRepository.kt:127-133 / :181-191`），没有跨收件人面。**② 隔离边界缺失 = 命中，但位置不在用例之间，而在同一条用例内部**：第⑨条用例开头按「数据视角自清」调 `readAll()`（`:872`），投 3 条后在 `:894`–`:907` 依次单条已读 → 批量已读 → 再投 1 条后 `readAll()`，并**逐条断言 `unreadCount() == 0`**；随后 `:976` 的对照却写着「已投 ≥3 条且仅推进少量已读 ⇒ 未读非空」——前提被同用例上方推翻，故确定性红，被测的生产行为没有错。

**改进/验收（已闭合）：** 对照本身写得对，缺的是它所依赖的状态。在 wire 段之前经同一条 `matcher → pipeline` 投递链补投 1 条（不用裸 INSERT——裸插只测夹具，测不到消费面读的正是这条链写下的行），并把对照从 `count > 0` 加强为 **`count == 1`**：「> 0」放不住两路**同向**偏差（分组少算一档、flat 多算已读行，等式照样成立而值已错）。连带救活同段两处空转断言——`markAllNotificationsRead` 的前后对原为 `0 == 0` 与 `0 == 0`，现为「推进条数 == 调用前角标 1」与「置读后归零」。同族扫描（本模块测试面全部 `> 0` 写法）另见 `N4AdminRetentionIT:1118` 一处，但其前置刚插窗外行、后随逐段 `>= 1`，不空转 ⇒ 阴性。验收 = `:kortex-message:cleanTest test koverXmlReport koverVerify` 实测 20 类 149 用例 **0 失败 0 跳过**（`N3DeliveryPipelineIT` 19/19），模块 kover 仍 **100/100**。

### TD-15 · P2 · 已核实 · 余量收窄到 0.10 / 0.23pt — flow 覆盖率贴线仍未达 ≥1pt（流程域 / QA 门禁）

TD-11 修复后 flow 实测 [INSTRUCTION 99.14 / BRANCH **97.02**](../../modules/kortex-flow/build.gradle.kts#L143-L168)，门槛 99/97 ⇒ 分支余量 0.02pt。这不是新引入的（修前是反向 0.02pt，即 96.98 **红灯**），但门禁已事实上贴线，而红线明写「严禁贴着实测值钉门槛（留 ≥1pt 余量）」。未覆盖分支集中：`FlowDefinitionService` 13、`ApprovalConclusion` 7、`FlowJobScheduler` 4，其余散在 store 可选列非空臂族；构建脚本注释已按族登记哪些属结构性不可达。（任务写面收口批并入后复测 = 99.17 / 97.09；TD-16 批开工前再测 = **99.088 / 97.171**，与构建脚本登记的 99.087 / 97.170 差 ±0.001 ⇒ flow 这个数在 `cleanTest` 隔离跑下稳定，不属 TD-17 那种随负载翻转的数。）

**本批推进后的行级残差账（TD-16 批实测 99.105 / 97.230，缺 205 指令 / 47 分支）**——按 kover 行级明细逐条核到位，余下三族的可达性判断如下：

- [`ApprovalConclusion.kt`](../../modules/kortex-flow/src/main/kotlin/dev/yidafu/kortex/flow/core/kernel/engine/ApprovalConclusion.kt) 行 29 / 30 / 31 / 37 / 40 / 45 各缺 1–2 臂。**先更正本台账上一条误判**（写于本批同日）：行 37 的「9 条指令全未执行」当时被解读成「`M_OF_N` 父行臂从没被测到」——**错**。带输出的诊断跑实测（`miIr(approvalM(2))` + REJECT/APPROVE/APPROVE）给出父行 `state=COMPLETED miCompleted=2 miReject=1`，而完成事件载荷里的 `decidedBy=u3` 只可能来自父行的 `tasksByMultiInstance` 路线 ⇒ 该臂走得到、也被现有用例测到。行级那 9 条指令是 `requireNotNull(approval.m)` 的 **inline 抛出侧**记在本行（`m` 非空由发布面校验保证），属 ① 族防御残差。⇒ 口径教训：**kover 行级 `mi>0` ≠ 整臂未执行**——inline 展开（`requireNotNull`、`?.let` 的抛出与回落）都记在同一行；判可达性要看该行的分支计数并以实跑复核，不能只看指令数。同一条诊断路径顺带验掉另一候选：跳步后的活动实例状态是 `CANCELLED_BY_SKIP` 而非 `COMPLETED`，被行 20 过滤 ⇒ 行 31 的「非 PARENT 活动已完成但该活动无带票任务」臂**不可达**。⇒ 本类剩余残差经实测判定为结构性，不补。
- `FlowDefinitionService.kt` 行 197 / 208-209 / 289 / 310-319 / 339 / 350 / 354 / 377 / 388 = 构建脚本登记的 ① 族（定义面单事务 CAS 冲突抛臂 + `requireDef` 现读现传臂）。
- `FlowJobScheduler.kt` 行 68 / 103-106 / 145 / 153 / 160 = ④ 族（线程循环体、认领-装载微窗口）。
- 本批清掉一条**确认可达**的臂：`SchedulerHandlers.kt:144` 租约失配返回 `STALE_LEASE` 那半边（原缺 4 指令 / 1 臂）补测后归零——它是「持锁人被回收后旧 worker 的命令才到」这条真实竞态出口的守卫，一直没人测过。

**改进/验收：** 二选一，禁止降阈值或扩 `excludes` 消化——① 真补上述三族的分支覆盖（含 `ApprovalConclusion` 的收敛组合，属高价值行为面）；② 对逐条证实「现读现传/恒非空」等结构性不可达的臂，以最小单位登记并写理由，同步 `pnpm kover:ratchet`。目标 = 余量回到 ≥1pt。现状：指令余量 0.105pt、分支余量 0.230pt（本批 +0.017 / +0.059），距目标仍远；② 对本模块基本走不通——三族所在类都有大量真行为面，按类排除等于把行为面缺口一起藏掉，而 kover 没有臂级排除粒度。

### TD-16 · P2 · 已闭合 — 超时动作按裸串分派，词表外动作走「放行」兜底（内核 / 调度）

[超时动作分派（改前位置）](../../modules/kortex-flow/src/main/kotlin/dev/yidafu/kortex/flow/core/kernel/command/handlers/SchedulerHandlers.kt#L147-L174) `when (payload.action)` 按字符串匹配 `AUTO_APPROVE` / `AUTO_REJECT` 两个引擎突变臂，[`else` 分支把作业置 DONE 并只发一条事件（改前位置）](../../modules/kortex-flow/src/main/kotlin/dev/yidafu/kortex/flow/core/kernel/command/handlers/SchedulerHandlers.kt#L170-L173)。词表唯一出处是 [`TimeoutActionIr` 六值](../../modules/kortex-flow/src/main/kotlin/dev/yidafu/kortex/flow/core/definition/ir/ProcessIr.kt#L181)（REMIND / AUTO_APPROVE / AUTO_REJECT / URGE / ESCALATE / TRANSFER），二者之间无编译期联系：给枚举加第七个动作、或 payload 文案带空白/大小写漂移，都会**静默落入事件臂**——作业 DONE、留痕记成「已处理」、引擎零动作、无错误。同类问题在调度器认领分派处已按枚举收口，此处尚未。

**改进/验收（已闭合）：** 分派改走 `TimeoutActionIr` 本体——`TimeoutActionIr.entries.firstOrNull { it.name == payload.action }`，取不到即 `KERNEL_DEFENSIVE` 显式失败（随调度重试到死信），**不落事件臂**；`when` 对枚举穷尽，四个非引擎动作逐值列臂（动作同为 outbox 事件，但每值有自己那条臂）⇒ 新增第七个动作编译期即拦，未登记动作无处可落。匹配取**严格等值**，不 `trim` 不 `ignoreCase`：写方恒 `TimeoutActionIr.name`（[`NodeBehaviors.kt`:446](../../modules/kortex-flow/src/main/kotlin/dev/yidafu/kortex/flow/core/kernel/engine/NodeBehaviors.kt#L446)），宽容匹配只会把生产者缺陷咽进运行时。

三条新用例（[`KernelSchedulerHandlersTest`](../../modules/kortex-flow/src/test/kotlin/dev/yidafu/kortex/flow/core/KernelSchedulerHandlersTest.kt)）：① 四臂逐值走一遍，回执 / 作业终态 / 历史留痕 / outbox 事件四面同锚动作名（兜底位时代三处写的是同一条通配文本，词表外动作混进来看不出发生过什么）；② 词表外三形态（新词 / 大小写漂移 / 尾部空白）一律显式失败且**零副作用**——作业停在 LOCKED、历史表零行、事件零发；③ 顺带补上一直没人测的租约失配臂 `STALE_LEASE`。

验收实测：`:kortex-flow:cleanTest test koverXmlReport koverVerify`（含 IT，448 用例 0 失败 0 跳过）= 指令 **99.105** / 分支 **97.230**，`koverVerify` 绿。登记时预言「改法新增分支 ⇒ 不同批补覆盖即红」**没有成立**：新增臂全部被新用例覆盖，净 +25 指令 / +1 臂，余量反而由 0.088/0.171 涨到 0.105/0.230——所以本条与 TD-15 不必绑死，TD-15 仍是独立挂账（见上）。

### TD-17 · P2 · 部分闭合 — 分支轴余量已回到 ≥1pt，指令轴仍短（门禁可信度）

单模块隔离跑 `cleanTest test koverXmlReport koverVerify` 实测指令 **97.08%** / 分支 **89.19%**，对 97 / 89 的钉版各留 0.08pt / 0.19pt；同一次改动放进 `./gradlew build`（多模块并发 + 容器争抢 CPU）后指令掉到 **96.91%** —— **红线以下，构建红**。这不是测试失败而是**覆盖数本身随负载浮动**：SLA 域的双时钟、扫描器与催办链上有多条时间/竞态分支，宿主繁忙时某些臂被走到的次数变了，指令数随之抖动零点几个百分点。

根因是**钉版贴着实测值**：0.08pt 的余量小于该模块覆盖数的自然抖动幅度，等于把随机性写进了退出码。同一形态在流程域已挂账（TD-15，余量 0.09pt），两处都是「严禁贴着实测值钉门槛」这条纪律的欠账。

**本批推进（脏词表行三态，真语义而非补分母）：** 缺臂最集中的可补点在 `DeadlineService.deadlineFor`——TTR 三型口径此前**只有两型有测，AT 臂整段未执行过**。而写面校验禁 `TTR=AT`（[`SlaSpecValidator.validateTtr`](../../modules/kortex-sla/src/main/kotlin/dev/yidafu/kortex/sla/policy/core/SlaPolicyModels.kt) 「AT 为 TTO 专属」）⇒ 该臂的唯一入口是存量迁移 / 手工改库留下的脏词表行（`resolveEnabled` 是裸读、不复校）。新用例钉脏行三态：AT 有时刻 = 落起算当日该时点、AT 缺时刻 = null、DURATION 坏时长 = null（实测确认读面**降级不炸**，不猜时点也不抛穿）。`DeadlineService` 缺臂 13 → 4。

实测：`:kortex-sla:cleanTest test koverXmlReport koverVerify`（含 IT，151 用例 0 失败 0 跳过）= 指令 97.078 → **97.430**、分支 89.194 → **90.079** ⇒ 对 97 / 89 的余量 = **0.430pt / 1.079pt**。分支轴已达红线要求的 ≥1pt，指令轴仍差 0.57pt（≈57 条指令）。**阈值与 `excludes` 一字未动。**

**逐族判定（本批新立，后续批次不必重复排查）：**

- [`TtoBreachActionListener`:170](../../modules/kortex-sla/src/main/kotlin/dev/yidafu/kortex/sla/infra/TtoBreachActionListener.kt#L159-L172) 的 `else -> Skipped("非程序动作键")` = **可论证的死臂**：入口 `:60` 已有 `if (action !in DIRECT_ACTIONS) return`，而 `DIRECT_ACTIONS` 两值与 `when` 的两条实臂一一对应 ⇒ else 无入口。判定 = 结构性；不改生产码（动它 = 动守卫语义），只登记。
- `EscalationScanScheduler`:143 / :181 的「达游标页上限（50 页）本轮截断」warn ≈ 11 指令。可达，但要 51+ 行夹具（批 1 跑满 50 页）× DOC / TASK 两轮才触发——语义（本轮截断、下轮继续）值得钉，成本留作后续批次。
- `EscalationScanScheduler`:283-303 的 catch 兜底（档内动作抛错 ⇒ 落 `FAILED` 行留痕；落库再失败只 log 不吞）≈ 22 指令 + 4 臂，需要一个「动作执行抛错」的注入缝。
- 两个扫描器其余缺臂（合计 51 条）主要是 CAS 返回 0 的幂等臂、`logOnce` 二次调用臂与缺位端口组合臂——既有 3950 行 IT 已把这些族逐条扫过一遍，剩下的是**要注入缝、不是再加断言**的那一类。

**改进/验收：** 补覆盖把指令余量拉到 ≥1pt（优先双时钟与扫描器的时间臂，或按结构性不可达逐条登记残差并写进构建注释），验收 = 连续两次 `./gradlew build` 与一次隔离单跑三条路径同绿。**不得**以下调阈值或扩大 `excludes` 消红——那是把不确定性从退出码搬进盲区。现状：分支轴达标、指令轴差 0.57pt；且本批只在**隔离单跑**下验过（38s 全绿），全量并发下的翻转复核尚未做——本仓同 checkout 此刻有另一会话未提交的 `uwoc-workforce` 半成品改动，全树 `build` 的结果不可归因，故按纪律显式留口，不提前算作已过。

### TD-18 · P2 · 已复现（本批已修）— 收紧断言时把「唯一调用者」一起删掉，双 100 模块的钉版随即失守

`:kortex-dispatch` 钉的是双 100%。2026-12-10 首次「IT 真跑 + koverVerify 同跑」后指令覆盖掉到 **99.95**，漏的 6 条指令 = `SandboxRunReport.getHitChain()` 与 `getDurationMs()` 两个属性访问器（kover 报告逐方法可读）。根因不在被测代码，而在测试强化批：该批把两条**恒真**断言删成两条注释（`DispatchDomainIT` 里「report.hitChain 面无可断言可钉」「durationMs >=0 恒真已删、无可断面」），而这两次读取正是那两个 getter 在本模块测试面上的**唯一调用点**——断言删了，getter 就再没人调用。

该批当期跑的是 `test --tests "*Test"`（只单测面）且**不含 koverVerify**，所以这个连带损失当场看不见；它同时留下了「IT 面从未真跑」的空档（AGENTS 已记）。这不构成「不该删恒真断言」的理由——恒真断言是假信心，该删；缺的是**同位的替代**。

**改进/验收（已闭合）：** 保留删除的判断，把两条注释换成两条**有内容**的断言：① `report.hitChain` 大小恒 0（钉「沙箱 dry-run 不留命中链，命中链唯一留痕面 = 决策行 `ruleHitChain`」这套双留痕分叉点）；② `report.durationMs` 落在本次调用的挂钟窗口 `[0, wallMs+50]`（钉它是**内层管道**实测耗时，而不是外层墙钟 / 固定值 / 随机数——「>= 0」抓不到这类漂移）。阈值与 `excludes` 一字未动；验收 = `cleanTest test koverXmlReport koverVerify` 回到双 100。

### 本批进度（2026-12-10）

| 编号  | 状态                       | 落点与证据                                                                                                                                                                                                                                                                                                                                        |
| ----- | -------------------------- | ------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| TD-11 | **已修**（含回归）         | `f18570b`：水位随聚合承载，猜锚链退场。回归 `FlowStoreIT`（真库钉三表行数）+ `FlowGateArmsIT` 水位两臂；kover 96.98 红 → **97.02** 绿，阈值与排除未动                                                                                                                                                                                             |
| TD-12 | **已修**                   | 根插件 = allopen（选项落点见根 `build.gradle.kts`）。首跑炸类半（`Cannot subclass final class`）与成员半（Advice 静默缺席 → 运行期 NPE）各一次并留证；4 个 `@Bean` 宿主补**类级**注解作触发点，产物字节码 javap 复核（20 public 方法 0 final）。守卫 `SpringProxyReadinessTest` 3 条随 `:kortex-app:test` 进 check 链。详见 TD-12 节「改进/验收」 |
| TD-13 | **已修**                   | V205 重定义 `ck_uwoc_repair_site_lonlat_pairwise`（显式非空合取）并归一存量半对行；`UwocConfigSchemaIT` 四象限 + `UwocRepairSiteLonlatPairwiseMigrationIT` 在 V202-only 库上复现旧洞再证补钉（后续按空库重建口径合并：NULL-safe 约束已直接写进 `V202__uwoc_config.sql` 建表段，该两阶段迁移用例随之作废删除）。详见 TD-13 节                      |
| TD-14 | **已修**（本批闭合）       | 根因 = 同一条用例内部先把未读推到 0，再要求未读非空；`readAll` 越界候选经谓词实测排除。补投 1 条 + 对照钉 `== 1`，连带救活两处 `0 == 0` 空转。见 TD-14 节                                                                                                                                                                                         |
| TD-15 | **部分推进**（本批）       | 余量 0.088/0.171 → **0.105/0.230**；行级残差逐条定位并判定（`ApprovalConclusion` 属结构性）。同时更正本台账一条误读：inline 抛出侧记在本行 ≠ 整臂未测。见 TD-15 节                                                                                                                                                                                |
| TD-16 | **已修**（本批闭合）       | 分派改 `TimeoutActionIr` 穷尽 + 词表外动作显式失败（不落事件臂）；3 条新用例。原记「须与 TD-15 同批否则即红」实测未成立。见 TD-16 节                                                                                                                                                                                                              |
| TD-17 | **部分闭合**（本批）       | 分支余量 0.194 → **1.079pt**（达红线）、指令余量 0.078 → 0.430pt（未达标）；补脏词表行三态用例，扫描器残差逐族判定含一条可论证死臂。见 TD-17 节                                                                                                                                                                                                   |
| TD-18 | **已修**（本批新增并闭合） | dispatch 双 100 钉版被「删恒真断言」连带击穿（99.95，漏 `SandboxRunReport` 两个 getter）。两条注释换成两条有内容的断言，阈值 / 排除未动。见 TD-18 节                                                                                                                                                                                              |

不占 TD 号的机械面（已随本批 `ab59849` 修掉）：`FlowDefinitionService` 三处内联 `ErrorCode(40901, "STATE_CONFLICT")` 改回中心码表 `ErrorCodes.STATE_CONFLICT`；`FlowSchedulerConfig.commandRetryMax` 死字段删除（真读的那份在 `KernelConfig`，装配根把同一属性喂给两份配置）；`任务行缺失v2` 去探活残留串并与兄弟守卫文案同构；调度器作业类型分派由裸串改 `JobType` 枚举。

## 整改进度（2026-12-07 批次）

| 编号  | 状态                     | 落点与证据                                                                                                                                                                                          |
| ----- | ------------------------ | --------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| TD-01 | 已修                     | 发布候选配置先校验、成功才随不可变版本落快照；缺配置的历史版本对写入/发起 fail-closed、结构只读仍可查；V32（现随 V901）仅为 dev 种子补录。回归：`FormRuntimeBridgeIT`、`FormModelingIT`、`WoGateIT` |
| TD-02 | 已修                     | 内核按各节点最后一次有效活动实例与会签策略产出 `approvalConclusion`，闸位桥只消费结论；ANY 收敛改为「首过或全拒」。回归：`ApprovalConclusionTest`、`FlowInstanceEventBridgeTest`                    |
| TD-03 | 已修                     | 汇聚保留原分叉执行承接后续，只消费本次到达分支；根与子流程身份不再随完成顺序反转。回归：`ParallelScopeIdentityTest`、`FlowStoreIT`                                                                  |
| TD-04 | 已修                     | 有 release 时按台账 `processVersion` 精确装载并核对 `irHash`，缺失即拒绝，不回落最新。回归：`FlowViewPinIT`                                                                                         |
| TD-05 | 已修（长心跳仍挂账）     | 认领代次随批随机并贯穿完成/重试/死信写回；挂起同事务吊销租约且不计失败。回归：`FlowSchedulerIT`                                                                                                     |
| TD-06 | 已收紧                   | 同步服务任务只接受声明可安全重放的 SPI；`carrier=HTTP` 发布期拦截、存量运行期明确报错。回归：`ServiceTaskExecutionIT`、`SpiHttpServiceTaskExecutorTest`、`PublishBindingValidatorServiceTaskTest`   |
| TD-07 | 已修                     | 顺序会签持久化冻结名单（V33，现折进 V9），递产不再重解析；顺序态暂拒加签。回归：`FlowStoreIT`                                                                                                       |
| TD-08 | 应用层已修，生产入口待核 | 运维/死信端点要求人工主体且角色校验，系统主体仅内部通道；死信契约补 401/409。回归：控制器层用例与契约生成                                                                                           |
| TD-09 | 已修                     | 闸位判定与命令共享工单行锁（`SELECT … FOR UPDATE`），锁后复核，取消与办结不再交叉。回归：`WoGateIT`                                                                                                 |
| TD-10 | 未动（设计声明）         | 差分 oracle 仍未立项，维持「未验证」口径；本次未宣称等价或迁移能力                                                                                                                                  |

## 建议实施顺序与待裁定

1. **先止错：** 已发布闸位不应由失败发布或坏快照改写；对外开放运维写入前验证授权；排查存量混版实例、根已终态但仍有活任务、顺序 MI 无待办、挂起后进入 DEAD 的作业。先只读盘点，不批量改状态。
2. **再收口正确性：** 明确审批结果所有权，修并行作用域身份、联合 release 单点选版和跨命令互斥；补基于业务结果、不基于内部状态快照的并发回归。
3. **再扩能力：** 关租约和副作用恢复缺口，落实小语料差分与跨版续办；暂缓新 BPMN 节点和在途迁移产品化。可追加重点用例：无默认边的排他网关全假、递归推进共享单命令步数预算、同节点多 token 的定时器归属。

需要业务/技术负责人明确：ANY 的通过/失败条件，后置闸的版本选择锚，运行中处理人失效的处置，以及哪些外部服务操作要求结果后续流。容量与观测待验：池等待、CAS 冲突、作业堆积/回收、审批卡死、版本不一致；阈值应从实际告警风暴负载与可接受恢复时间反推。本次不是生产上线验收。
