# 流程域分层重构提案：编程 API 先于 REST 面

**状态：** 提案（待裁定，见 §9）　**日期：** 2026-12-09　**基线：** `e48ea4e`（工作树的未提交改动全在 `uwoc-workforce` 测试与未跟踪文档，与本范围无交集）　**证据：** 源码静态审查，未运行测试　**性质：** `core change`（触 `dev.yidafu.kortex.flow..`，提交说明须标注 + 跑全量门禁）

## 1. 判断

流程域**只有写面有编程 API**（`CommandDispatcher` + `FlowCommand` 命令目录 + [FlowTaskService](../../modules/kortex-flow/src/main/kotlin/dev/yidafu/kortex/flow/core/task/FlowTaskService.kt#L54-L59) 薄编排），**读面与运维面没有**——仓库直连到 HTTP 层，于是过滤、分页、投影、守卫、事务全在 `web/`。这不是设计裁定，是 F1/F5 批次只给写面建了门面留下的债。

本仓自己的纪律已写死：「**web/**：一文件一控制器，纯协议适配（实现生成接口 + 调 mapper + 单行调服务）」（[包结构规范.md:82](../../docs/design/包结构规范.md#L82)），且「core 编排事务与入参钳制（page ≥ 1、size 1..200）」。**当前两个控制器都不满足。**

顺序问题值得单独说一句：**契约先行 ≠ 先写控制器**。`openapi/` 锁的是对外形状；落码次序仍是 core 门面 → web 薄层映射。REST 面已有前端消费（[workbench/todos/api.ts](../../apps/web/src/pages/workbench/todos/api.ts)）、E2E 覆盖与演练脚本消费，所以本批是**行为等价的位置下沉**，不是重设计接口。

为什么在**本项目**尤其硬：AGENTS 铁律规定 `uwoc-*` 不得 import `kortex-flow`，只能走 `kortex-api` 端口。编程 API 若不显式立在一处，UWOC 工单域接流程只有「在装配根再写一遍桥」或「违规直连」两条路。现状 `kortex-api` 的 `flow.api` 五个端口（发布 / 绑定 / 视图解析 / 模板闸 / 资产读）正是**按单个消费场景逐个补的缝**，没有运行面与任务面——因为业务逻辑长在 web，压根没东西可暴露。

## 2. 现状越界清单

| #   | 位置                                                                                                                                                                                                                                                                  | 现在长在 web 的事实                                                                                                                                                                                                                             | 应落点                        |
| --- | --------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- | ----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- | ----------------------------- |
| A   | [FlowTaskController:49-58](../../modules/kortex-flow/src/main/kotlin/dev/yidafu/kortex/flow/web/FlowTaskController.kt#L49-L58)                                                                                                                                        | 构造注入 `ExecutionStore` / `FlowTaskQueryRepository` / `FlowJobOpsRepository` / `ProcessDefinitionRepository` / `TransactionExecutor`（8 参 + `@Suppress("LongParameterList")`）                                                               | core 服务，web 只留门面       |
| B   | [FlowTaskController:188-201](../../modules/kortex-flow/src/main/kotlin/dev/yidafu/kortex/flow/web/FlowTaskController.kt#L188-L201)                                                                                                                                    | 发起实例由 web 直接 `dispatcher.dispatch(FlowCommand.Start)` —— 写面已有门面却不含发起                                                                                                                                                          | 任务/实例写面门面             |
| C   | [FlowTaskController:205-257](../../modules/kortex-flow/src/main/kotlin/dev/yidafu/kortex/flow/web/FlowTaskController.kt#L205-L257)                                                                                                                                    | 运维操作族：管理员判定 + `op` 分派 + **跳步源节点选择**（`ACTIVE` ∧ `miRole == null` 优先，引擎语义）全在 web                                                                                                                                   | core（源节点选择属引擎语义）  |
| D   | [FlowTaskController:102-125](../../modules/kortex-flow/src/main/kotlin/dev/yidafu/kortex/flow/web/FlowTaskController.kt#L102-L125)                                                                                                                                    | `rejectMode = TERMINATE` 臂在 web 反查 businessKey 并分派强终；同一条「驳回语义分派」规则的另一半在 [FlowTaskService.complete:118-154](../../modules/kortex-flow/src/main/kotlin/dev/yidafu/kortex/flow/core/task/FlowTaskService.kt#L118-L154) | 并回 core 同一处              |
| E   | [FlowTaskController:285-305](../../modules/kortex-flow/src/main/kotlin/dev/yidafu/kortex/flow/web/FlowTaskController.kt#L285-L305)                                                                                                                                    | 死信重放/丢弃：「仅 DEAD 可操作」守卫在 web + 直调仓 `replayDead` / `discard`，**绕过命令面**                                                                                                                                                   | core 运维面（或命令目录，Q1） |
| F   | [FlowTaskController:152-184](../../modules/kortex-flow/src/main/kotlin/dev/yidafu/kortex/flow/web/FlowTaskController.kt#L152-L184) + [FlowTaskWireMappers:22-65](../../modules/kortex-flow/src/main/kotlin/dev/yidafu/kortex/flow/web/FlowTaskWireMappers.kt#L22-L65) | web 开事务；`defKeys` 过滤逐条 `store.loadInstance()`（N+1）；keyword/sort/分页全内存；`page`/`size` 无钳制                                                                                                                                     | core 读面（查询形状改造另批） |
| G   | [FlowTaskController:259-281,330-365](../../modules/kortex-flow/src/main/kotlin/dev/yidafu/kortex/flow/web/FlowTaskController.kt#L259-L281)                                                                                                                            | 轨迹组装（活动 + 历史任务 + 在途任务合流、排序、`seq` 重排、分页）、实例态投影、`di` 直读版本表                                                                                                                                                 | core 读面                     |
| H   | [FlowDefinitionController:53-110,211-213](../../modules/kortex-flow/src/main/kotlin/dev/yidafu/kortex/flow/web/FlowDefinitionController.kt#L53-L110)                                                                                                                  | 定义清单「逐行再查最新版本」组合查询、版本内存分页、`40412` 存在性守卫在 web                                                                                                                                                                    | core 定义读面                 |
| I   | [FlowDefinitionController:151-171](../../modules/kortex-flow/src/main/kotlin/dev/yidafu/kortex/flow/web/FlowDefinitionController.kt#L151-L171)                                                                                                                        | `firstPublish = version == 1`、`hasInFlightInstances = false`、`compilerVersion = ""` 在 web 写死 —— **这三处现在对契约说谎**                                                                                                                   | core 如实投影                 |
| J   | [FlowDefinitionController:136-149](../../modules/kortex-flow/src/main/kotlin/dev/yidafu/kortex/flow/web/FlowDefinitionController.kt#L136-L149)                                                                                                                        | 校验管线（compile + `PublishBindingValidator`）在 web 手工拼装，与 [FlowFormReleaseService.validateForRelease:181](../../modules/kortex-flow/src/main/kotlin/dev/yidafu/kortex/flow/core/definition/FlowFormReleaseService.kt#L181) 各写一份    | core 单源                     |

依赖方向上还有**一个硬阻塞**：管理员判定端口 `FlowOperationsAccess` 现在住在 [`flow.web` 包](../../modules/kortex-flow/src/main/kotlin/dev/yidafu/kortex/flow/web/FlowOperationsAccess.kt#L11-L13)。读面/运维面一旦下沉到 core，就要由 core 注入 web 类型 —— 方向倒置。所以第 0 批必须先搬它（`requireHumanFlowActor` 是「HTTP 请求不得借用系统主体」，属协议面守卫，留 `web`）。

## 3. 目标形态

```
web/     FlowDefinitionController / FlowTaskController   ← 生成接口实现 + 单行调服务
         mapper/FlowWireMappers                          ← Domain ↔ Wire（现 FlowWireSupport + FlowTaskWireMappers 的 wire 半）
core/definition/  FlowDefinitionService（写，已有）
                  FlowDefinitionQueryService（读+校验单源，新）
core/task/        FlowTaskService（写面唯一入口：start/claim/transfer/addSign/complete〔含 TERMINATE〕/instanceOperation，扩）
                  FlowTaskQueryService（读面·任务聚合：todoPage/donePage）
                  FlowInstanceQueryService（读面·实例聚合：instanceView〔含 di〕/timeline）
                  FlowJobQueryService（读面·作业聚合：jobView）
core/kernel/command/ + ReplayDeadJob / DiscardDeadJob 两命令（死信运维走命令目录，见 §9-Q1）
core/kernel/ports/ FlowOperationsAccess（自 web 搬入，与 KernelPorts 同族）+ 进 KernelDeps 依赖束
domain/          不变（只有 core 触达）
```

读面按**聚合**拆三个而非一个门面（§9-Q3）：任务 / 实例 / 作业各有独立谓词形状与钉版语义，合在一个类里只会因为 500 行预算被迫再拆一次，且拆点比现在更差。

- **领域视图载体**落 core 各子域根（与既有 `TaskView` / `TaskActionCommand` 同处），字段形状按读面语义定，**不照抄 wire DTO**——照抄就是把 REST 形状永久固化成内部形状。`totalPages` / `enumOf` / `toWireInstant` 留 web（纯 wire 助手）。
- **门面签名带 `actor: String`**，不读 `ActorContext`：身份提取是协议面职责，core 只拿字符串判守卫。`page`/`size` 钳制与 `TransactionExecutor` 只出现在 core。
- **REST 端点最终形态**：每端点 ≤ 3 行（解析入参 → 调门面 → mapper 投影）。两个控制器构造参数从 8 / 6 降到 ≤ 3。

## 4. 分批实施序（每批独立可过门禁、可单独回滚）

| 批    | 内容                                                                                                                    | 影响面                                       |
| ----- | ----------------------------------------------------------------------------------------------------------------------- | -------------------------------------------- |
| **0** | `FlowOperationsAccess` → `core/kernel/ports/`（`requireHumanFlowActor` 留 web）；装配改 import                          | 纯包位置，行为零变更                         |
| **1** | 任务写面收口：门面增 `start` / `instanceOperation`（含跳步源节点选择）/ TERMINATE 臂并回 `complete`（返回领域结论载体） | web 减约 90 行                               |
| **2** | 死信运维改走命令：`ReplayDeadJob` / `DiscardDeadJob`（守卫 + 管理员闸进 `CommandGuard`/`KernelDeps`，见 §9-Q1）         | 绕过命令面的越权面收敛 + 作业 `rev` CAS 归位 |
| **3** | 读面下沉（任务 / 实例 / 作业三门面），补钳制与存在性守卫                                                                | F/G；**查询形状不动**（见 §6）               |
| **4** | 定义读面 + 校验单源 + `firstPublish`/`hasInFlightInstances`/`compilerVersion` 真值                                      | H/I/J；**返回值首次变真**，需产品确认可见性  |
| **5** | web 收口 + `mapper/` 目录就位 + 新 core 类补单测 + kover 复钉 + 新增 ArchUnit 分层规则                                  | 见 §5、§7                                    |

## 5. 覆盖率与门禁的既成后果（不可绕过）

`kortex-flow` 的 kover 现在**排除整个 web 包**，理由写在 [build.gradle.kts:90-92](../../modules/kortex-flow/build.gradle.kts#L90-L92)：「协议映射……**行为面在 core 服务层**」。把行为从 web 搬进 core，这段代码就**进入覆盖率分母**，而模块阈值钉在 **99/97**。

⇒ 本批必须**为新 core 类补单测**（Kotest 口径：`*Test.kt` 首行 `isolationMode = IsolationMode.InstancePerTest`，FunSpec/BehaviorSpec + `kotest-assertions-core`），**严禁**用扩大 `excludes` 或下调阈值消化。需补的最小用例族：todo/done 过滤与 tab 三态、timeline 合流与 `seq` 重排、instanceView 投影（含 mi 计数窄化）、死信「仅 DEAD」与授权拒绝、定义清单 latestVersion 组合、publish 三字段真值。`pnpm kover:ratchet` 的 `BASELINE` 若因阈值上调需同步，一并改。

其余随批：`./gradlew :kortex-flow:ktlintCheck :kortex-flow:detektMain :kortex-flow:test :fqnCheck`；500 物理行预算（`SourceFileLineBudgetTest`）；`pnpm contract:check` 须**零 diff**（本批不动 `openapi/`）。

**口径修正（批 0 实测）**：flow 的 99/97 钉版**含 IT 覆盖**——`test --tests "*Test"`（仅单测）在 pristine HEAD 上就只有 **56.98 / 55.58**，据此下「覆盖率掉了」的结论无效。复现真实口径须起容器后跑不带过滤的 `:kortex-flow:test`（Windows：`DOCKER_HOST=npipe:////./pipe/podman-machine-default` + `TESTCONTAINERS_RYUK_DISABLED=true`）。

## 6. 本批不做（显式挂账，另立条目）

1. **待办查询形状**：`defKeys` 过滤的 N+1 实例装载 + 全量内存扫后 `drop/take`，应改为仓侧谓词与分页。属可观测行为变更（分页边界、排序稳定性），需 IT 钉住。批 3 下沉后这两条退化口径已由 `FlowTaskQueryServiceTest` 逐条钉住（**值域全不命中 = 放行全量**、**空集合 = 不过滤**），改仓侧谓词时以该 spec 为改语义的落点，不得静默换语义。**定义清单同族（批 4）**：`FlowDefinitionQueryService.page` 逐定义补「最新已发布版本号」= 同一个 N+1，本批只把它与行装载合进同一条事务（旧实现两段各一条事务 = 翻页可见半新半旧的拼合），查询形状未动；补列语义由 `FlowDefinitionQueryIT` 钉住（无版本定义出 `null` 而非 0），改仓侧谓词时与待办清单同批落。
2. **待办富化缺列**：`businessTitle` / `businessDeptName` / `businessWoTypeCode` / `businessDeadlineAt` 恒 null、`DEADLINE` 排序降级——设计已要求 join 工单主表走 `WorkorderQueryPort` 单通道（[流程引擎核心设计:633](../../docs/design/流程引擎核心设计.md#L633)）。**这项恰好证明为什么要有编程 API**：跨域富化只能在 core 侧经端口做，web 层无处安放。
3. **按单据号查待办的假空象**（闸实例键 `G::{gateId}` 与 businessKey 不同源，见 `docs/工单业务流程/00-平台落地实测与配置硬约束.md` D11）：读面收口后才谈得上补联查。
4. **`kortex-api` 增 flow 运行/任务编程端口**：等 UWOC 工单域给出首个真实消费场景再定 DTO 边界，避免照 REST 形状预造一个没人用的大端口。

## 7. 验收口径（机器可核对）

1. 契约零变更：`pnpm contract:check` 零 diff、`pnpm contract:breaking` 绿（本仓 `contract-baseline` tag 缺位、按 `main` 回退的既有口径照旧）。
2. 行为等价：现有 E2E（4 spec / 24 用例，链上含 `/flow/tasks/todo`、`complete`、`/flow/instances/{bk}/timeline`）全绿；`FlowTaskFacadeIT`、`FlowSchedulerIT`、`FlowGateArmsIT`、`FlowPublishIT` 全绿。第 4 批的三字段真值是唯一有意可见的变化，须单列说明。
3. 红线：零删用例 / 零 skip / 零断言放宽；逐批以「HEAD 用例名集合全等」核对。
4. 复发防护（新增 ArchUnit 规则，落 `kortex-app/src/test/.../arch/` 与既有两条同处）：
   - `..flow.web..` 不得依赖 `..flow.domain..`、`..flow.core.kernel..`（只允许 core 服务 + 生成 api + kortex-common + wire mapper）；
   - `..flow.core..` 不得依赖 `..flow.web..`；
   - 附**vacuity 闸**（同 `CompanyDependencyBoundaryTest` 口径）：主动证明扫描面里确有 flow.web 类被求值，防规则空转。
5. 静态自检：`flow/web/` 下不再出现 `@Transactional`/`TransactionExecutor`、`*.dispatch(`、`repo.` 直调（可 grep 断言进同一条 arch 测试）。

## 8. 风险

- **kover 掉线**（最高概率）：批 3/4 提交时若单测未同步，`:kortex-flow:koverVerify` 直接红。缓解 = 批内先写测试再搬代码，或批 3/4 与补测同一提交。
- **投影等价性靠人眼比对**：`instanceStateOf` / `timelineOf` 搬迁是逐字段搬，错一个字段前端就静默降级。缓解 = 批 3 先在 core 侧写「同输入同输出」的黄金向量测（快照 → 视图），再删 web 侧实现。
- **第 4 批改的是对外可见值**：`hasInFlightInstances` 从恒 false 变真后，前端发布确认弹窗行为会变；须先确认 UI 是否已消费该字段，未消费则可保持 false 并挂账（**不许**悄悄换成真值）。
- ~~本机无容器运行时~~ **已作废（2026-12-09 批 0 实测）**：`podman-machine-default` 在跑 + `DOCKER_HOST=npipe:////./pipe/podman-machine-default` + `TESTCONTAINERS_RYUK_DISABLED=true`，`:kortex-flow:test` 的 `*IT` 族真跑通（48–60s）。后续批次的等价性证据可含真库 IT，不必再挂「待容器机」。
- **并发纪律（本批踩过，写给后续批次）**：同仓多 worktree **共享同一个 stash 栈与 refs**。在 worktree 里做「基线探针」时若工作树已干净，`git stash push` 是空操作，紧跟的 `git stash pop` 会把**别人留在栈里的旧 stash** 倒进本 worktree（本批即因此把一条 2026-12-07 的 `wip:` stash 倒进了工作树，5 文件冲突；因 untracked 恢复失败才没 drop，对方内容零损失）。正确做法 = **另开一个 worktree 跑基线**，永远不要用 stash 在同 worktree 里做对照实验；动手前先 `git stash list` 看栈里有没有别人的东西。

## 9. 裁定（2026-12-09 已定）

| #   | 裁定                       | 落码后果（核实过，不是推测）                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                 |
| --- | -------------------------- | -------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| Q1  | **走命令目录**             | 新增 `FlowCommand.ReplayDeadJob` / `DiscardDeadJob`。**代价与收益都实测过**：① dispatcher 管线无条件 `resolveBusinessKey → contextOf → CommandGuard.check → handler`（[CommandDispatcher:104-124](../../modules/kortex-flow/src/main/kotlin/dev/yidafu/kortex/flow/core/kernel/command/CommandDispatcher.kt#L104-L124)），故两命令须进 `resolveBusinessKey`（`kx_flow_job.business_key` 可解析）并在 `CommandGuard` 开一条**管理型命令**分支——作业 DEAD 常发生在实例已终态之后，实例终态守卫不得拦它；② 作业行本就在聚合里（[ExecutionAggregate:28,245,296](../../modules/kortex-flow/src/main/kotlin/dev/yidafu/kortex/flow/core/kernel/engine/ExecutionAggregate.kt#L321)——`job(id)` / `markDirty` / flush 期 `rev += 1`），改走命令后死信写回自动吃 `rev` CAS，**顺手补掉今天裸 `UPDATE` 不核 `rev` 的缺口**（与 TD-05 同源）；③ 管理员闸成为内核依赖 ⇒ 端口进 `KernelDeps`，与 Q2 自洽。 |
| Q2  | **先 `core/kernel/ports`** | `FlowOperationsAccess` 落 `core/kernel/ports/`，进 `KernelDeps` 依赖束（缺省 = 一律非管理员，fail-closed，与内核其余端口「缺省 noop」相反——授权不能默认放行）。第二个消费方（SLA / 消息域要同一管理员闸）出现时再升格进 `kortex-api`。                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                       |
| Q3  | **按聚合拆开**             | `FlowTaskQueryService`（todo/done）/ `FlowInstanceQueryService`（instanceView 含 di、timeline）/ `FlowJobQueryService`（jobView）三面；定义面另立 `FlowDefinitionQueryService`。命名与既有 `FlowTaskService`（写）成对，读写同前缀。                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                         |

## 10. 实施进度

| 批次 | 状态     | 门禁实录（worktree `flow-layering-refactor`，podman + Testcontainers 真跑；容器口径同批 0）                                                                                                                                                                                                                                                                                                                                                                                                                       |
| ---- | -------- | ----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| 批 0 | **已落** | `ktlintCheck` / `detektMain` / `detektTest` / `:fqnCheck` / `:kortex-flow:test`（含 IT）/ `:kortex-app:compileTestKotlin` 全绿                                                                                                                                                                                                                                                                                                                                                                                    |
| 批 1 | **已落** | 同批 0 全链 + `:kortex-flow:koverVerify` **由红转绿**（分支 97.061 / 指令 99.151）；`:kortex-flow:test` 385 用例 0 失败 0 错误，17 个 IT 文件真跑                                                                                                                                                                                                                                                                                                                                                                 |
| 批 2 | **已落** | 同批 1 全链 + `:kortex-app:compileTestKotlin` / `:kortex-app:test` 全绿；`koverVerify` 绿（分支 **97.066** / 指令 **99.096**，missed 分支 47 与批 1 同数、covered 1552→1555）；`:kortex-flow:test` **402 用例 0 失败 0 错误 0 skip**，**18 个 IT 文件真跑**（新增 `FlowDeadJobIT` 9 例 + `FlowDeadJobCommandTest` 7 例）                                                                                                                                                                                          |
| 批 3 | **已落** | 同批 2 全链 + `:kortex-app:test` 全绿；`koverVerify` 绿（分支 **97.192** / 指令 **99.118**，missed 分支 47 与批 2 **同数** ⇒ 本批搬进计水面的两条读面零残留）；`:kortex-flow:test` **431 用例 0 失败 0 错误**，**18 个 IT 文件真跑**（新增 `FlowTaskQueryServiceTest` 14 例 + `FlowInstanceQueryServiceTest` 14 例 + `FlowTaskFacadeIT` 实例读面端到端 1 例）                                                                                                                                                     |
| 批 4 | **已落** | 同批 3 全链 + `:kortex-app:test` 全绿；`koverVerify` 绿（分支 **97.226** / 指令 **99.042**，missed 分支 47 与批 2、批 3 **同数**，本批新面 `branchMissed = instrMissed = 0`）；`:kortex-flow:test` **445 用例 0 失败 0 错误 0 skip**，**19 个 IT 源文件真跑**（新增 `FlowDefinitionQueryServiceTest` 6 例 + `FlowDefinitionQueryIT` 7 例 + `FlowPublishIT` 发布真值 1 例）                                                                                                                                        |
| 批 5 | **已落** | 全链同批 4 全绿（`ktlintCheck` / `detektMain` / `detektTest` / `:fqnCheck` / `:kortex-flow:test` / `koverVerify` / `:kortex-app:test`，BUILD SUCCESSFUL 2m22s）；`koverVerify` 绿（指令 **99.087** / 分支 **97.170**——指令由 99.042 回升，分支为兜底防御臂 −0.056）；`:kortex-flow:test` **445 用例 0 失败 0 错误**、`:kortex-app:test` **56 用例 0 失败 0 错误**（`FlowLayeringDependencyTest` 由 2 例增至 **5 例**）；`pnpm contract:check` 零 diff、`pnpm kover:ratchet` 17 模块门槛与排除清单**零 loosening** |

批 2 覆盖率账：本批把死信处置从 web（不计入）搬成 `ReplayDeadJob` / `DiscardDeadJob` 两命令 + `DeadJobHandlers` + `core/scheduler/FlowDeadJobService`（计入），首跑分支 **97.004**（距 97 阈值仅 0.004pt，不可留）。按 §5 纪律只补用例：① 锚点劈叉 IT——`business_key` 与 `instance_id` 一旦不一致，反查得到锚而聚合装载看不到该行，管理动作必须落空 40950 而不是凭空造行（这条正是 `requireDeadJob` 那条防御臂的**真身**，补完即绿）；② 重放闭环 IT——重放后 `pollOnce` 真把该作业重新认领并跑到底（`claimed=2 / dead=0 / state=DONE`），钉住「重放不是改一个状态字段」。终值 **97.066 / 99.096**，相对批 1 的 97.061 严格不回退。
残差（本批新增，逐族）：`FlowDeadJobService.viewOf` 的 `?: 作业行已终结或不存在` 一臂——命令落定与回读之间无删除面可达，与批 1 记的 `FlowTaskService` 2 臂同族，随批 5 的构建脚本残差注释一并登记，不得用排除面消掉。

批 5 待办（本批就地记下，避免遗漏）：`CommandDispatcher.goneReceiptOf` 的兜底臂今天靠 `(command as FlowCommand.TimeoutAction)` 强转收口——今天安全（不变式：只有两条调度器命令允许 `resolveBusinessKey` 返回 null，新作业族命令一律抛 40950，已在方法 KDoc 里钉住），但它是一条**靠约定维持的 500 隐患**。批 5 把它改成显式 `is TimeoutAction` 臂 + `else -> throw KERNEL_DEFENSIVE`，那条新增不可达分支须由同批补的用例补偿后再动阈值。

批 2 的三处**有意**行为差异（非等价重构，逐条登记）：① 死信处置现在经聚合装载，**实例缺失时报 40413** 而不是像旧的裸 `UPDATE` 那样改写孤儿行；② `Trigger` 枚举**不扩值**——`REPLAY_DEAD_JOB` / `DISCARD_DEAD_JOB` 只作回执 trigger 字符串，转移日志词表保持「只描述真实状态迁移」的纯度（死信重放不写转移日志）；③ `KernelDeps.operationsAccess` 缺省 = `FlowOperationsAccess { false }`，装配缺位时管理命令一律 40965 **fail-closed**，绝不默认放行。

**同期分层守卫进展（main `b2b9478` 已落 `arch/FlowLayeringDependencyTest`）**：反向规则（core/domain/infra ↛ web）当场全量钉死；本批把 `FlowTaskController` 的仓持有从 2 个（`FlowJobOpsRepository` + `ProcessDefinitionRepository`）减到 1 个，`flow.web → flow.domain.repository` 的 import 由 5 条降到 4 条（仍在 2 文件：`FlowTaskController` 剩 1、`FlowDefinitionController` 3）。批 5 的 ArchUnit 条目据此改为**在既有类上开强规则**（不再新建文件），届时 `flow.web ↛ flow.domain..` 才可开，`↛ flow.core.kernel..` 仍差 `TransactionExecutor`（2 文件）/ `ExecutionStore`（2 文件）——随批 3、批 4 读面收口消化。

批 0 覆盖率账（含 IT 口径，非 §5 里假设的单测口径）：新增端口文件把 `requireAdministrator` 从**已排除的 `flow.web` 包**移进**计入的 `core.kernel.ports` 包**，初跑分支覆盖率 96.85 → 按 §5 纪律补 `FlowOperationsAccessTest`（钉 40965 / HTTP 409 / 文案 / `denyReason=IDENTITY` 四件，**未扩 excludes、未降阈值**）回到 **96.98**。

批 1 覆盖率账（§5 的预言在此兑现）：写面（`start` / `instanceOperation` / `complete` 强终臂 / 命令后回读）整体从**已排除的 `flow.web` 包**搬进**计入的 `core.task` 包**，分母变大，首跑跌到 **96.37 / 98.39**。按 §5 纪律**只补用例、不动阈值与 excludes**：真库 IT 补 7 例（发起正臂 / 强终正臂 / 强终任务缺位 40414 / 运维四操作落库 / 撤回不走管理闸 / 跳步实例缺位分码 / 幂等重放两臂——重放遇行已归档：claim 侧 40414、complete 侧完成态兜底）+ MI 会签加签正臂（真库，此前只测过非 MI 的 40950 拒）+ 门面单测补 4 例（空白意见归一 / 强终只认驳回票 / 结论载体按值可比 / 跳步源退化臂）。终值 **97.061 / 99.151**：不仅补回本批搬面进计水面造成的缺口，连带把批 0 记的 main 既有 96.98 红灯一并转正。
残差（本批新增，逐族）：`FlowTaskService` 剩 2 条不可达防御臂——`complete` 的 `comment.orEmpty()` 空臂（驳回意见必填闸在前，构造不出空值）与 `rejectTargetsOf` 谓词一臂；随批 5 的构建脚本残差注释一并登记，不得用排除面消掉。

**同期发现（非本批引入，需单独立账）**：pristine `267fd4b` 在同机同命令下分支覆盖率同为 **96.98 < 97** ⇒ **main 的 `:kortex-flow:koverVerify` 当前本来就是红的**，任何在 main 上跑 `./gradlew build` 的人都会撞。本批相对 HEAD 分支覆盖率**严格中性**，不得记在本批头上；main 上的红灯须由覆盖率归因另查（疑在近几批注释/契约收口与 Kotest 迁移）。

批 3 覆盖率账（读面下沉：本批是四批里唯一一次两条线同时红）：清单投影（`defKeys` 补列 + 关键字 + `LONGEST_STAY` + 钳制切页）与实例视图 / 轨迹合流整体从**已排除的 `flow.web`** 搬进**计入的 `core.task`**，首跑 **96.894 / 98.951**（分支与指令双双低于 97 / 99）。按 §5 纪律**只补用例、不动 `verify.bound` 与 `excludes`**：`FlowTaskQueryServiceTest` 14 例钉谓词本身（缺省谓词原序出数、两侧越界钳制、越界页出空页而 `total` 仍报过滤后全集、关键字四态与 `nodeName` 空列不误命中、`defKeys` 值域内补列 / 实例装载不到整行不出现 / **值域全不命中退化为放行全量**（当前口径，改语义须先动这条）、`LONGEST_STAY` 与 `DEADLINE` 在 flow 面降级为缺省序、`stayedSinceOf` 四级回落、tab 谓词三臂）+ `FlowInstanceQueryServiceTest` 14 例钉投影（mi 三列两臂 + 「MI 语义成立时计数 0 照出 0」不折成 null、IR 改版后查不到节点出 null、轨迹三族合流序与同时刻稳定序、`entryType` 越表词表值 = 空集、序号在过滤后重排、在办行时间回落发起时刻、**已办任务不以在办身份重复出现**、缺省分页 = 第 1 页每页 20）+ `FlowTaskFacadeIT` 1 例真库端到端钉 `view()`（`di` 取发起时钉版版本行**原文**、无版本行的存量实例 `di` 为 null——`ProcessDefinitionRepository` 是具体类，这条只能在真库面测）。终值 **97.192 / 99.118**：missed 分支 47 = 与批 2 同数，两条新读面 `branchMissed = 0`，余量由批 2 的 0.066pt 抬到 **0.192pt**。

批 3 的两处**有意**可见差异（非等价重构，逐条登记）：① **越界分页不再 500** —— 旧实现在控制器里直接 `drop((page - 1) * size)` 与 `totalPages(total, size)`，`page = 0` 退化成负 drop、`size = 0` 除零，现在钳制（`page ≥ 1`、`size 1..200`）第一次只出现在 core 侧，响应 `page` / `propertySize` 回**生效值**；前端实测安全（导航徽标 `size=1`、列表 `size=20`、`LOOKUP_SIZE` 100，全在带内）。② **`LONGEST_STAY` 排序键改用未截断的原始停留时刻** —— 旧实现按 wire 毫秒截断后的值排序，同毫秒内的两行退化为返回序；现在按原值判定（停留更久 = 更早，语义更准），`createdAt` 出数仍是毫秒截断，wire 载荷逐字节不变。

分层守卫账（本批）：`flow.web → flow.domain.repository` 的 import 由 4 条降到 **3 条**、涉及文件由 2 个降到 **1 个**（只剩 `FlowDefinitionController`）；`flow/web/` 下 `ExecutionStore` / `InstanceSnapshot` / `@Transactional` / `.dispatch(` 现为**零**，`TransactionExecutor` 只剩 `FlowDefinitionController` 一处 ⇒ 批 5 的 `flow.web ↛ flow.domain..` 与 `↛ flow.core.kernel..` 两条硬规则只差批 4 把定义面收口，无需再等新文件。

批 4 覆盖率账（定义面读面 + 写面两条真值下沉）：清单翻页 / 详情 / 版本清单 / 单版本明细整体从**已排除的 `flow.web`** 搬进**计入的 `core.definition`**（`FlowDefinitionQueryService` 385 指令 + 七个视图载体），首跑**指令线 98.81 < 99（分支线仍绿）**。按 §5 纪律**只补用例、不动 `verify.bound` 与 `excludes`**，且逐条按 kover 方法级残差补，不撒网：`page()` 与 `versions(defKey)` 的**缺省参桥**（18 + 16 指令）此前无人调用——缺省分页「第 1 页每页 20」是门面契约的一部分，不是端点替它补的，现各钉一条无参调用；`item()` 的「最新已发布版本号」**非空臂**（3 指令）补「发布过再回读」一断言；摘要行 `irHash` / `publishedAt` 两列（6）与详情 `name` / `description` / `categoryKey` 三列（9）逐列补断言（顺带把「定义没写说明就报 null，不编空串」钉住）。终值 **97.226 / 99.042**：分支线由批 3 的 97.192 再抬 0.034pt（missed 仍 47，一条未增），新面 `FlowDefinitionQueryService` 与其载体 `instrMissed = branchMissed = 0`。**指令线余量由批 3 的 0.118pt 收到 0.042pt**——分母变大所致（新面本身零残留），批 5 若要动计水面须先补真用例再动；首选真补目标 = 最大单族手写残差 `FlowDispatchBindingService$Companion`（91 指令 / 13 分支，与 §10 批 5 残差登记同源）。

批 4 的四处**有意**可见差异（非等价重构，逐条登记）：① **定义清单与版本清单越界分页不再打到 PG** —— 旧实现在控制器里直接 `listDefs(page, size)` 与 `drop((page - 1) * size)`，`page = 0` 变成负 OFFSET（PG 语句错 = 500）、`size` 无上界，现在钳制（`page ≥ 1`、`size 1..200`，上界单源取 `core.task.MAX_PAGE_SIZE`）且响应 `page` / `propertySize` 回**生效值**，与批 3 的 ① 同族；前端实测安全（清单 `size=20`、导航徽标 `size=1`、`LOOKUP_SIZE` 100，`page` 恒 ≥ 1）。② **发布回执 `firstPublish` / `hasInFlightInstances` 由假话改成事务内观测** —— 旧 web 里 `firstPublish = result.version == 1`（拿版本号反推分配规则）、`hasInFlightInstances = false`（**常量**：前端那句「新版本不影响在途实例」此前没有任何真身）。现在 `firstPublish` 数版本行（`ProcessDefinitionRepository.countVersions`，在落版本行**之前**观测，本事务自己写下的行不改写事实），`hasInFlightInstances` 直读执行树根行（`FlowInstanceUsageRepository` 按 `def_key` + `parent_execution_id IS NULL` + 非终值态，终值词表由 `ExecutionState.isFinal` 单源取反）；`FlowPublishIT` 真库钉三态（首发 → `true/false`；起实例后再发 → `false/true`；把实例办到终值后再发 → `false/false`）。③ **`compilerVersion` 不再由协议层自报** —— 旧 web 传空串字面量（写进 `kx_process_version.compiler_version` 的就是空串），现在真值取编译器自报的 `CompilationOutcome.compilerVersion`，形参留缺省，IT 钉落库列 = `BpmnCompiler.COMPILER_VERSION`。④ **校验端点与发布管线同吃一条校验源**（`FlowDefinitionService.validate`：编译本地族 + V2 跨域绑定族）—— 差异 = **定义不存在现在报 40412**（旧实现不查定义直接编译，对不存在的键回一份校验报告）；`outcome.ir` 为 null 时新路径过一遍空 IR 桩，issue 集与旧路径逐条同（无节点即无绑定 issue）；issue 的 `fieldKey = elementId` 保真——作者面连线卡按它把 V4 问题内联到具体连线，投影时丢不得。

分层守卫账（批 4）：`flow/web/` 下 `flow.domain..` 与 `flow.core.kernel..` 的 import 现为**零**（批 3 末剩 3 条 / 1 文件，全在 `FlowDefinitionController`：`ProcessDefRow` / `ProcessDefinitionRepository` / `ProcessVersionRow` + `FlowErrorCodes` / `TransactionExecutor`）。三条退出路：仓与事务依赖收进 `FlowDefinitionQueryService`，`ProcessDefRow.STATUS_*` 词表映射收进 `FlowDefinitionService.suspendDefinition` / `activateDefinition` 两意图方法（协议层只表达 SUSPEND / ACTIVATE 意图，不再持定义态字符串常量），`40412` 文案随判定进门面。⇒ 批 5 的 `flow.web ↛ flow.domain..` 与 `↛ flow.core.kernel..` 两条 ArchUnit 硬规则**当场可开**，`FlowLayeringDependencyTest` 只需在既有类上加规则 + 防空转闸，不再等新文件。本批无新增不可达防御臂。

批 5 守卫与目录账（收口批）：

- **目录就位**：`FlowWireSupport.kt` + `FlowTaskWireMappers.kt` 由 `flow/web/` 平移到 `flow/web/mapper/`，定义面投影从 `FlowDefinitionController` 私有方法抽出成 `web/mapper/FlowDefinitionWireMappers.kt`——分层落码定式「映射器收各层根 `mapper/`」补齐到 web 层。`FlowDefinitionController` 207 → **110 行**；`flow/web/` 只剩三件：两个控制器 + `FlowHttpActor`（身份提取，协议面守卫）。
- **四条 ArchUnit 规则**（`kortex-app/…/arch/FlowLayeringDependencyTest`，用例 2 → 5，全量无 baseline 无豁免）：① `core`/`domain`/`infra` ↛ `flow.web`（原有）；② `flow.web` ↛ `flow.domain..`；③ `flow.web` ↛ `flow.core.kernel..`；④ `flow.web` 不得自标 `@Transactional`。③ 顺带覆盖 §7 要的「web 不得 `.dispatch(` / 不得持 `TransactionExecutor` / 不得自取 `FlowErrorCodes`」——这三样类型都在内核包内，字节码依赖边一条规则全包，比 grep 文本强（改名或改别名即漏检的正是 grep）。④ 是预防性规则：它挡的是「改用 Spring 注解绕开 `TransactionExecutor` 端口」这条 ③ 看不见的路线。
- **防空转闸加了探针**：原闸只证「两侧有类 + web→内层边被解析」；新增两条被禁目标包非空断言（否则 ②③ 禁的是空包）+ 一条**反向探针规则**——禁一条今天必然存在的边（web → `flow.core..`）并断言它**报红**。探针红得起来，才证明「web 不依赖 domain / kernel」是扫描器真看见的零，而不是看不见。

批 5 kover 口径证明（目录移动的覆盖中性）：`build.gradle.kts` 排除面是 `packages("dev.yidafu.kortex.flow.web")`，而 `packages()` 是**前缀语义含子包**——证据 = 同一段里的 `packages("dev.yidafu.kortex.flow.domain")` 在 `report.xml` 里让 `flow/domain/…`（含子包 `repository` / `table`）类数归零。移动后复核：`report.xml` 里 `dev/yidafu/kortex/flow/web/` 类数仍为 **0**（`web/mapper/` 三个文件同样不进分母）。⇒ **`excludes` 一条未加、未改、未删**，`pnpm kover:ratchet` 绿（17 模块门槛与排除清单条目数零 loosening）。

批 5 覆盖率账（收口批两条线一升一降，都在计划内）：首跑即绿，**指令 99.042 → 99.087**、**分支 97.226 → 97.170**。指令回升 = 真补批 4 自己留下的两条尾巴：`FlowDefinitionService.suspendDefinition` / `activateDefinition`（各 6 指令，此前无人调——`FlowPublishIT` 的 M4 用例改用这两个意图方法，端点调什么就测什么，并新钉「ACTIVATE 落 `PUBLISHED` 而不是回 `EDITING`」这条词表映射真值）+ 清单行 `DefinitionListItem` 四个未读列（`source` / `status` / `categoryKey` / `description` 各 3 指令，`FlowDefinitionQueryIT` 逐列钉：分类未设出 null 不折空串、说明未写出 null 不编空串）。分支 −0.056 = 本批**新增一条登记在案的不可达防御臂**：`CommandDispatcher.goneReceiptOf` 的兜底臂（14 指令 / 1 分支）替掉了原来的 `(command as FlowCommand.TimeoutAction)` 强转——`resolveBusinessKey` 是穷举 when 且只有两条调度器命令返回 null，故此臂按构造不可达；它替代的是一条**靠约定维持的 500 隐患**（新作业族命令漏列名 → 运行期 `ClassCastException` → 幂等表把失败记成成功）。批 4 记的「本批无新增不可达防御臂」到本批作废，改口为「新增 1 条，同批以 24 指令真补买回」。逐族残差账（209 指令 / 48 分支 / 21 个类，含本批这条）已按口径写进 `modules/kortex-flow/build.gradle.kts` 的 INSTRUCTION bound 注释；两条线余量：指令 0.087pt、分支 0.170pt。

批 5 相对 §3 目标形态的三处落地差异（不是漏做，逐条给理由）：① `mapper/` 落**三文件**（`FlowWireSupport` / `FlowTaskWireMappers` / `FlowDefinitionWireMappers`）而非 §3 草图里的单个 `FlowWireMappers`——定义面与任务面投影各自跟各自端点族演进，合一个文件只是把行数预算压力从两处挪到一处；② §3 列的 `core/task/FlowJobQueryService`（作业读面）**未新开**——死信读形状今天由 `core/scheduler/FlowDeadJobService` 的 `DeadJobView` 供给（批 2 收编命令面时落的），再开一个同名门面 = 同一读面两个入口，端点仍是「调门面 → 投影」；③ §3 的「每端点 ≤ 3 行」按**语句数**核：八个定义端点里六个为单表达式，`validateProcessDefinition` 两条语句（取 issue 集 + 组报告，`valid` 由 ERROR 臂判定不能塞进投影），`changeProcessDefinitionStatus` 三条语句（取身份 / 意图派发 / 回读投影）——派发映射本身就是 `when` 两臂，再拆只会把「动作后回读同一行、不拿请求值冒充当前态」这条口径拆散。④ **构造依赖只达标一半，如实记**：定义控制器 6 → 3（达 §3 目标），任务控制器现 **4** 个（`FlowTaskService` 写面 + 任务清单读面 + 实例读面 + 死信运维面）——§3 写的「≤ 3」比 §9-Q3 的裁定更激进：读面按聚合拆三面正是本 spec 自己定的形状，合并到三面以内 = 把裁定否掉的「一个大门面装所有读面」请回来。取裁定不取草图数字。

§7 验收逐条对账：① 契约零变更 = `pnpm contract:check` 零 diff ✅（`openapi/` 全五批未动）；② 行为等价 = `:kortex-flow:test` 445 用例（含 19 个 IT 源文件真库跑）+ `:kortex-app:test` 56 用例全绿 ✅，**E2E 四 spec 未跑**（宿主需本地 PG + chromium，五批均未起该链）——对外可见的变化只有批 4 §10 记的四条，E2E 复跑属后续独立事项，不得冒称已验；③ 红线零删用例 / 零 skip / 零断言放宽 ✅（逐文件 `test(` 条数机器核对：`FlowPublishIT` 11→11、`FlowDefinitionQueryIT` 7→7、`FlowDefinitionQueryServiceTest` 6→6，只增断言与新增守卫用例）；④ ArchUnit 两条硬规则 + vacuity 闸 ✅（并多两条，见守卫账）；⑤ 静态自检 ✅ 以字节码规则替代 grep。

## 11 批 6：对外单一门面 `FlowFacade`（2026-12-10 已落）

**动机**：批 1–5 把行为从 `web/` 收进了 core 的**按聚合拆分**的编排服务（§9-Q3 的裁定），但对外没有
单一入口——两个控制器分别注入 3 / 4 个具体服务，装配根的 `FlowApprovalSeed` 也直取
`FlowDefinitionService`。于是「流程域的编程 API」实际上等于「七个 core 服务的并集」：新增一个消费面
就要挑一遍该注入哪几个，挑错不会编译失败（都能用），只会绕过门面自持的用例语义（动作后回读 /
管理闸前置 / 载荷缺项分码）。批 6 用 Facade 模式把这条面收成一个接口，**内部拆分不变**。

**落码**（`modules/kortex-flow/.../core/facade/`）：

- `FlowFacade`（接口，22 个用例方法）：定义资产写（创建 / 发布 / 校验 / 挂起 / 启用 / 草稿保存）、
  定义资产读（清单 / 详情 / 版本清单 / 版本明细）、运行面写（发起 / 签收 / 转派 / 加签 / 办理 /
  实例运维）、运行面读（待办 / 已办 / 实例 / 轨迹）、死信运维（重放 / 丢弃）。
- `FlowFacadeService`（唯一实现）：只做「用例 → 编排服务」翻译，零状态 / 零事务 / 零仓访问——
  事务边界仍在各写面服务的命令 / 发布事务里，门面若再包一层事务会把「写命令 + 回读」合成一个长事务，
  改变现有并发可见性语义。
- `TaskCompletion`：办理结论 + 办理后实例视图。`CompleteResult` 的两件事实由门面一次给出，
  协议层不再「先 complete 再 view」两步拼装。
- 用例语义进门面（原来在 web 或散在服务）：加签目标取 `assignees` 首元素、空集合分码 400；
  发起 / 运维 / 状态变更 / 死信处置的动作后回读；强终变体的结论 + 实例视图同一次返回。

**协议层收口**：`FlowTaskController` 4 → **1** 个构造依赖，`FlowDefinitionController` 3 → **1**；
两者都只注入 `FlowFacade`，`web/` 下不再出现任何 `core` 编排服务 import。装配根新增
`flowFacade` `@Bean`（七个服务按类型注入）；`FlowApprovalSeed` 改为消费门面（创建 + 发布同一条入口，
并顺带去掉手工传 `BpmnCompiler.COMPILER_VERSION` 的兼容位）。

**第五道 ArchUnit 规则**（`FlowLayeringDependencyTest`，用例 5 → 6）：`flow.web` 不得依赖
`flow.core..` 下任何 `*Service`（按**类名**判，不按包——core 的数据载体是门面签名的一部分，协议层
必须能 import；实现类 `FlowFacadeService` 同被拦下）。防空转闸同批补两项：core 三个子包
（task / definition / scheduler）非空断言 + **按名谓词探针**（禁一条今天必然存在的 web → `FlowFacade`
边，规则必须报红）；并加正向断言「每个 web 控制器都真的依赖 `FlowFacade`」——零直取不等于一个都没接。

**同期修掉一个真缺陷**：`FlowDefinitionService.validate` 原先直接 `requireDef(defKey)`，依赖调用方
已持 Exposed 事务；联合发布链（同事务）调用时无事，但 HTTP 校验端点没有既成事务 ⇒ `No transaction
in context`（500）。现方法内开只读事务（嵌套随外层传播，发布链单事务语义不变）。这是批 6 的
`FlowFacadeIT` 在真库上撞出来的，不是重构引入的回归。

**门禁实录**（podman + Testcontainers 真跑，`--offline`）：

- `:kortex-flow:cleanTest test koverXmlReport koverVerify`：**458 用例 0 失败 0 错误 0 skip**
  （新增 `FlowFacadeIT` 7 例 + `FlowFacadeTest` 3 例）；kover **指令 99.112 / 分支 97.175**
  （批 5 终值 99.087 / 97.170；`core.facade` 包指令 100%、分支 100%、类 2/2、方法 26/26）。
- `:kortex-app:cleanTest test`：**59 用例 0 失败**（1 skip 为存量）；`:kortex-app:ktlintCheck` /
  `detektMain` / `detektTest` / `:kortex-flow:ktlintCheck` / `detektMain` / `detektTest` / `:fqnCheck`
  全绿（772 文件，FQN 例外 1 条）。
- 契约零变更：`openapi/` 未动（门面是内部编程 API，不新增 REST 端点）。

**边界（不做什么，逐条给理由）**：

1. **不把门面塞进 `kortex-api`**：`flow.api` 是跨域契约（design / runtime / dispatch 经端口消费），
   本接口是本模块的编程 API（装配根 + 协议层消费）。§6.4 的「等首个真实跨域消费场景再定端口边界」
   仍然有效——现在把它搬进 `kortex-api` 等于照模块内部形状预造一个没人用的大端口。
2. **不合并 §9-Q3 的聚合拆分**：门面是**组合**不是**归并**；任务读 / 实例读 / 定义读各自的谓词与
   事务边界仍分开，合并只会把 500 行预算压力从三处挪到一处，并把「按聚合拆分」的裁定悄悄作废。
3. **draft / release / 视图解析的端口实现仍直连服务**：它们是 `kortex-api` 端口的**适配器**
   （装配根的组合职责），不是门面的用例调用方。门面只收「外部调用方要用的用例」；
   把端口实现也绕进门面会让接口同时承载协议适配与用例编排两种职责。
