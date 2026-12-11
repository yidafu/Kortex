# AGENTS.md — Kortex 核心（表单域全栈重实现，含上游 UWOC 扩展口径）

> **当前检出说明**：本仓为 Kortex 核心侧，`modules/uwoc-*` / `com.hzwaterit.uwoc.*` / `openapi/uwoc-*.yaml` 与 UWOC 迁移段**不在本检出**（2026-12-10 上游同步包已整体剔除）。下文 UWOC 相关章节保留为上游扩展口径与未来批次参考；落地 UWOC 模块前，其中列出的模块 / 命令 / 覆盖率登记尚不存在，不得按「已落」理解。
>
> 本文件只保留**长期有效**的工程事实、裁定与当前状态指针。批次流水与过程记录归档在 `docs/design/archive/AGENTS-批次历史.md`（本地归档，沿用该目录不入库的现状；原文亦可从旧版 `AGENTS.md` 的 git 历史取得）；新增批次写归档，不在本文件堆叠。

## 项目定位（先读）

本项目（仓 `Kortex`，Gradle `rootProject.name = Kortex`）是**大工单中心（Unified Work Order Center，UWOC）产品的后端工程**：Gradle 多模块、单库模块化单体。产品分三层，动代码前先确认落点：

| 层              | 落点                                          | 包根 / 仓                      | 职责                                                                                                     |
| --------------- | --------------------------------------------- | ------------------------------ | -------------------------------------------------------------------------------------------------------- |
| **Kortex 核心** | `kortex-app` + `modules/kortex-*`（现有模块） | `dev.yidafu.kortex.*`（本仓）  | 工单平台内核：表单 / 表建模 / 流程引擎 / 工单状态机 / 分派 / SLA / 组织 / 消息 / 审计 / 接入             |
| **UWOC 业务层** | `modules/uwoc-*`（新增模块）                  | `com.hzwaterit.uwoc.*`（本仓） | 大工单中心业务：按 grid-service 老项目行为承接的工单中心业务逻辑与业务数据，只做业务编排，不复制平台内核 |
| **UWOC 前端**   | `uwoc-frontend` 独立仓                        | Vue 3（不在本仓）              | 大工单中心产品前端；与 Kortex 自带的 `apps/web`（React）严格区分                                         |

**UWOC（uwoc）是基于 Kortex 核心的业务系统。** Kortex 是核心项目，保持独立、可整体替换；UWOC 业务层建在其上，不反向污染核心。

**隔离铁律（当前阶段，硬约束）**：

1. **现有 `dev.yidafu.kortex` 包和 `kortex-*` 模块先不动**。业务代码一律新增到 `com.hzwaterit.uwoc` / `uwoc-*`，不得为放业务代码去改 Kortex 模块的职责或包结构。唯一例外 = `kortex-app` 作为组装根，允许以最小增量登记 UWOC 模块依赖与装配，且不得夹带业务逻辑。
2. **依赖单向**：`uwoc-*` 可以依赖 `kortex-api` / `kortex-common`；需要 Kortex 领域能力时由 `kortex-app` 注入端口实现。`kortex-*` **域模块**永远不得 import `com.hzwaterit.uwoc`；唯一例外 = `kortex-app` 组装根的启动配置，且仅允许包扫描 / 装配入口，不写业务逻辑。核心不感知业务。
3. **先扩展、后改动**：核心缺能力时，优先在 `kortex-api` 增端口、在 `kortex-app` 增装配；确需改核心实现时，改动最小化、行为向后兼容、提交说明显式标注 `core change` 并跑全量门禁。
4. **数据与迁移分域**：UWOC 自有表独立命名空间与迁移号段，禁止改写已应用的 Kortex 迁移脚本；读写 Kortex 表只经 Kortex 端口 / 服务，不直连其 `domain/table` / `domain/repository`。

**Kortex 核心的由来**：源自原 Kortex 仓（只读参考，勿改动）中**表单子系统及其直接依赖面**的全栈重实现（绿地，2026-11 起）。范围 = 表单子系统及其直接依赖面（后端 + 前端），不复制整个平台。原仓 2026-11-05 起废弃冻结，角色 = 行为基线 + 文档存档；Kortex 核心为表单域唯一存续实现。

**Kortex 核心的原始范围**（对照取材时按此）：

| 层         | 落点                                       | 内容                                                                                                                                                                      |
| ---------- | ------------------------------------------ | ------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| 前端设计器 | `packages/form-designer`                   | canvas / widget-panel / property-panel（basic/options/validation/linkage/compute/agg/semantic/storage/default）/ schema / sql-keywords / agg-rules                        |
| 前端渲染器 | `packages/form-runtime`                    | renderer / fields / registry / condition / subtable / validate / json-schema / dict / mask / sanitize / pipeline / normalize                                              |
| 后端表单域 | `modules/kortex-design`（+ dict / wotype） | FormDef / FormField / FormLayout / FormVersion / FormPublish / WidgetRegistry；dict（FLAT/TREE：`kx_dict_type`/`kx_dict_item`）；wotype（三级树 + 业务号前缀 + 表单绑定） |
| 契约       | `openapi/*.yaml`                           | spec-first；前后端唯一接口来源                                                                                                                                            |
| 依赖包     | `packages/{api-client,ui,i18n,test-utils}` | 契约客户端 / StyleX 组件层 / 文案 / 测试装配                                                                                                                              |

**UWOC 业务层的业务基线**：老项目 **grid-service**（`D:\gitlab\grid-service`，Java / Spring Cloud / MyBatis-Flex / Liquibase / Nacos，**只读参考仓**）。该仓四模块：`grid-service`（主体：热线 / 投诉 / 工单 / 网格 GIS / 一网统管 / 原水监测 / 计漏）、`grid-sync-service`（外部同步 + 全部定时任务）、`grid-meter`（抄表域）、`grid-common`（共享内核）。业务行为、状态语义、派单与人员解析、删除链路、编号规则等以 `grid-service/docs/工单核心业务逻辑/**` 与 `grid-service/agents/**` 为准；本仓只承接行为，不搬其技术栈与构建方式。业务需求与验收口径以本仓 `docs/工单业务流程/**` 为准（见下节）。

**前端边界**：`apps/web` 是 **Kortex 核心自带的 React 平台 UI**（表单设计器 / 工作台 / 后台），**不是**大工单中心产品前端。UWOC 产品前端是独立仓 **`uwoc-frontend`**（Vue 3 + TypeScript + Vite + `@hzsw/fountain` + Pinia + Tailwind/SCSS + Qiankun 子应用 `UWOC`），**不放进本仓库**：本仓不新增 Vue 代码、不把 `uwoc-frontend` 作为子目录 / submodule 引入，也不在 `apps/web` 里实现 UWOC 产品页面。前后端唯一协作面 = `openapi/` 契约。

**运行规模假设**（容量与裁剪的统一设计输入）：集团 1 万人、30+ 工单类型、活跃用户约 1,000；渠道多源（电话 / APP / API / IoT 告警 / 热线 / 轮询）。统计口径 = 部门（人员）× 日 × 工单类型；指标族 = 受理量、按时率、超时率、满意度、人员绩效（按时/超时权威 = SLA `conclusion` 词表）；双层实现 = 实时看板（聚合表/缓存）+ 月度离线批处理。

容量结论：日增 1–2 万单，告警风暴为峰值主源 → **创建面幂等必选**、告警去重窗口随压测定参；单 PG 单库 + `kortex-app` 模块化单体充裕，不做分库分表 / 多租户展开（`tenant_id` 仅预留）；看板聚合基数 = 部门 × 30+ 类型，日增低几百组，量级可控。

## 权威文档（改敏感区前必读）

**UWOC 业务层**（先读）：

- `docs/工单业务流程/**` — 大工单中心业务需求 + 测试基线：总入口 `INDEX.md`，公共口径 `00-公共约定.md`，逐类型档与 `_模板与口径.md`（含「在新工单中心的使用方式」）。配置 / 验收以这些文档为准。
- `grid-service/docs/工单核心业务逻辑/**` — 老项目实现逻辑：01 主数据与生命周期 / 02 派单与人员解析 / 03 流程引擎接线 / 04 删除链路 / 05–08 各业务域 / 工单状态全景映射表。
- `grid-service/AGENTS.md` + `grid-service/agents/**` — 老项目红线与边界（数据库变更、删除链路、配置审计、参与行、网络红线等）；整个 `grid-service` 仓只读参考。
- `D:\gitlab\uwoc-frontend\AGENTS.md` + `D:\gitlab\uwoc-frontend\docs\架构规范.md` — 产品前端约定与接口消费方式（仓外，联调时读）。

**Kortex 核心 — 原仓**（只读）：

- `docs/design/tech/M03-表单设计器.md`、`M04-元数据与表结构治理.md`、`M05-节点表单绑定.md`、`M07-业务单据.md`（§12 自由表组）。
- `docs/decisions.md` — 表单相关关键决策：**D20**（组件类型注册表）、D34、D35、D40、D44。
- 原仓根 `AGENTS.md` 45KB，勿通读，按需 grep。

**Kortex 核心 — 本仓**（`docs/design/`）：

- `表单域核心设计.md` — 后端表单域 + form-runtime 设计权威：R1–R6 写接管、R11 工单状态机、R12 二开预留、R13 块模型、§5 dict/wotype。
- `流程引擎核心设计.md` — 自建 BPMN 引擎（FL0–FL9、T0/T1、差分门禁）；`流程域核心设计.md` — 域装配/契约/边界/二开。
- `表单设计器核心设计.md`（R14）；`流程表单设计核心设计.md`（R15，七步工作台）；`工单工作台读面核心设计.md`。
- 其余域：`分派域` / `SLA域` / `人员组织域` / `排班值班域` / `消息通知域` / `审计域` / `接入集成域` / `统计报表域` 核心设计。
- `包结构规范.md` — 模块 / 包 / 四层 / 命名 / 新结构准入；`UI风格与布局规范.md` — token 与布局唯一权威；`UI后台路由与页面布局方案.md`；`错误码占用表.md`。
- `数据模型与ER图.md` — 数据面横切权威：73 张平台自有表的分域 ER 图（Mermaid）+ 逻辑关系字典 + 链路数据契约 + 逐表逐列数据字典 + 迁移/未落表面；表结构变更须同步。
- `docs/rewrite-plan.md` — 里程碑与分期执行序权威（§4.8）；`docs/design/Kortex概要设计.md` — 汇编态读序入口。
- `docs/design/ui/**` — HTML 设计稿；站内引用一律 `pathname:///design-ui/...`。

## 技术栈

- **后端（Kortex 核心）**：Kotlin 2.4.10 + JDK 25（LTS）+ Spring Boot 4.1（WebMVC）+ Exposed 1.6.1 + Liquibase（`spring-boot-starter-liquibase`，版本随 boot BOM = liquibase-core 5.0.4；执行器 / 历史表 / 校验和 / 锁 / contexts 全交它，DDL 仍是人工审核的 `migrations/*.sql`；2026-12-11 裁定取代 Exposed Migrations + 自建薄 runner）+ PostgreSQL 19 + Gradle 9.8.2。JSON = kotlinx.serialization 1.12.0（Jackson 从 app 全配置面排除；单例 `Json { ignoreUnknownKeys = true }`；`encodeDefaults`/`explicitNulls` 与 OpenAPI required/optional 对齐）。虚拟线程默认启用（`jvmToolchain(25)` 显式钉版 + `spring.threads.virtual.enabled=true`，禁 `--enable-preview`）。ktlint + detekt 双硬门禁，kover 按模块钉版。
- **UWOC 业务层**：沿用上述 Kotlin / Spring Boot / Exposed / kotlinx / Gradle 多模块栈，新增 `uwoc-*` 模块与现有模块同构建、同门禁。**不引入** grid-service 的 Java / MyBatis-Flex / Liquibase / Undertow·TongWeb 技术栈——老项目只提供业务行为基线。**唯一例外 = 公司内网接入面**（2026-12-08 起 = 专属模块 `modules/uwoc-intranet`，包根 `com.hzwaterit.uwoc.intranet`）：base-service Feign 客户端（OpenFeign + LoadBalancer）、两个公司 jar 与其运行时补件、公司登录态解析全部只装这一个模块；Nacos 服务注册与配置获取属**部署形态**，仍只装装配根 `kortex-app` 的 `nacos` profile。除 `uwoc-intranet` 外的域模块与 `uwoc-*` 一律不引 Spring Cloud、不引公司 SDK。
- **前端（Kortex 核心 `apps/web`）**：React 19 + TypeScript 7 + Vite 8（rolldown/oxc）+ StyleX + Radix Primitives + TanStack Query/Router/Form/Table。React Compiler 启用（`oxc-transform-react` + `logDiagnostics`）；**禁手写 rolldown 分组**（原仓白屏事故），产物冒烟为唯一可信产物门禁。ArchUnitTS 9 条架构规则（radix 单点消费 / openapi-fetch 单门 / 包依赖方向白名单 / 页面边界 / 双面无环 / 基础组件单源三条）随 vitest 进 `pnpm gate`；react-doctor + codopsy 为评估位不拦 gate。
- **UWOC 前端**：独立仓 `uwoc-frontend`（Vue 3 + TypeScript + Vite + `@hzsw/fountain` + Pinia + Tailwind/SCSS + Qiankun 子应用 `UWOC`），不在本仓库构建链与门禁内；本仓不新增 Vue 代码。
- **契约**：spec-first OpenAPI → openapi-generator（Kotlin 接口 + kotlinx DTO，生成物不入库）+ openapi-typescript（d.ts 入库走 diff 门禁）；oasdiff vs tag `contract-baseline`（ERR 拦 / WARN 放行）。
- **测试**：JUnit 5 Platform 为唯一执行面（Jupiter 引擎保留）+ Kotest 6.2.7（`kotest-runner-junit6` 以引擎身份接入 JUnit Platform；单测写法 = FunSpec / BehaviorSpec / StringSpec + `kotest-assertions-core`）+ Testcontainers（真 PG）；`@SpringBootTest` 装配面仍写 JUnit（`kotest-extensions-spring` 按 spring 5.3.39 编译，与本仓 spring 7 不同源，不可用）；Vitest + Testing Library + 自研 `stubFetch`（不引 MSW）；Playwright 全链 E2E（真后端 + 真 PG，双 webServer 自动拉起）。

## 当前状态（2026-12-08）

**Kortex 核心**：一期已闭环（切片 A→B→C→D）：设计 / 建表 / 发布 → 建单 → 审批 → 分派 → 接单 / 办结全链贯通，全链 E2E 已覆盖取消、超期与轨迹支路。规模见根 `README.md`：后端 15 个 Gradle 工程 / 1804 用例（一期口径），前端 109 个 vitest 文件 / 928 用例，E2E 4 个 spec / 24 用例。首包预算 = **≤160KB gzip**（当前 ~156KB）。

**一期后已落**（详见归档）：S3 人工催办 / S4 升级链 / S6 TTO 与首响越限；N2–N5 通知全量；服务任务 T1（仅可重放 SPI 同步直执；事务内 HTTP 关闭）；中后置审批闸 P0-1；后台路由与页面布局重构；流程绑定解绑；流程表单七步工作台视觉收口；新建表页重做；步⑥ 分派参数表单化；基础组件单源收编（form-runtime 直接依赖 `@kortex/ui`）。

**复审整改已提交**：2026-12-07 架构复审 TD-01–TD-09（TD-10 差分 oracle 仍挂账）；证据与关闭条件见 `specs/architecture/architecture-review.md`。

**流程域分层重构已并入 main（2026-12-10，批 1–6）**：口径 = 先封装核心编程 API，再暴露 REST 面——`flow/web` 只剩身份提取与 wire 投影，翻页钳制 / 事务边界 / 错误码判定 / 词表映射全在 `core` 门面，分层方向由 `kortex-app` 的 `FlowLayeringDependencyTest` 五条 ArchUnit 规则机器钉住（内核 ↛ web、web ↛ domain、web ↛ 内核、web 不自标 `@Transactional`、web ↛ core 任何 `*Service`）。批 6 起对外单一编程接口 = `core/facade/FlowFacade`（Facade 模式，22 个用例方法；内部仍按聚合拆分，门面只组合不归并）——两个控制器各只注入它，装配根的 `FlowApprovalSeed` 也改走它。分批实施序、逐批门禁数据、**有意可见差异**与两处挂账读面退化口径（清单族 N+1 / 内存分页）见 `specs/architecture/flow-layering-refactor.md`。

**内网接入面批已提交（2026-12-08 拆分提交）**：原先堆在一个 `wip:` 大提交里的四批工作按范围拆成九个
（`build(env)` 编码/忽略 → `feat(common,api)` 端口下沉 → `build(deps)` Nexus+改名 → `feat(uwoc-intranet)`
→ `feat(kortex-app)` 装配根接线与守卫 → `build(tools)` FQN 工具+例外清单 → `refactor(all)` 248 文件去 FQN
→ `build(gate)` `:fqnCheck` 挂 check 链 → `docs` 同步）；拆分是**内容等价的重排**，校验 =
`git diff <原 WIP 提交> HEAD` 为空。原批次的 **core change** 属性逐条写在各提交说明里：
`kortex-common` actor 横切面扩容（`LoginUser` + `CurrentUserPort`，kover 排除 +1）、
`uwoc-intranet` 承接公司依赖（`CompanyDependencyBoundaryTest` 双向守卫、`DeploymentGateDefaultsTest` 缺省态）、
装配根 `scanBasePackages` 常量 + Nacos 注册与配置（含**默认 profile 被 nacos 自动注册打死启动的回归修复**）、
根 `build.gradle.kts` 新门禁 `:fqnCheck`（`tools/fix-kotlin-fqn.py` + `config/fqn/allowlist.txt`，
249 个 .kt / 2327 处去 FQN、28 处待人工逐条收口）、开关键名保持 `kortex.*` 前缀不改（改名将动运维口径）。

**测试强化批已并入（2026-12-08）**：同仓另一 worktree 遗留的 74 个未提交测试面文件按
单测 37 / IT 29 / 行数预算门禁 1 / 前端 7 拆成四个提交后并入（merge `93b2984`，净 73 文件 +1495 −489）。
这批的口径 = **把「抛异常 / 调用不炸」收紧为「抛哪个错、错在哪」**（捕获异常体再钉错误码与文案、
IT 面钉约束真身与值保真），不改生产代码。并入后实测：后端
`ktlintCheck detektMain detektTest test --tests "*Test" :fqnCheck`（284 任务）全绿、
前端 `pnpm test` **109 文件 / 929 用例**全绿（一期口径 928 + 本批新增 1）。
**该批 29 个 IT 文件的新钉真库值已于 2026-12-10 在 podman 宿主实跑收口**——除 `AuditRecorderIT` 在全量并发下
撞容器启动超时（整类 `ExceptionInInitializerError`，见下「IT 稳定性」③）因而**仍未验**之外，其余 IT 未见真库值偏差；
当期红点全部落在本文件已另记的三类：TD-14 消息未读正例（**2026-12-10 已判定并闭合** = 同一条用例内部先把未读推到 0
再要求未读非空，`readAll` 越界候选经谓词实测排除，非生产缺陷）、`DispatchDomainIT` 区划码等长并列、并发下的容器启动超时。
冲突 14 处的解决口径（13 取分支侧 + 机械重刷规则 6、1 取 main 侧）见
`docs/design/archive/AGENTS-批次历史.md`。

**UWOC 业务层（上游扩展口径，本检出未引入）**：上游已落五模块——`:uwoc-intranet`（公司内网接入面，包根 `com.hzwaterit.uwoc.intranet`，
两子包 `base`（base-service 请求通道：`BaseServiceDictAdapter` / `BaseServiceDictWiring` /
`BaseServiceUserClientWiring` / `BaseServiceWorkforceAdapter` / `BaseServiceWorkforceWiring` /
`JacksonFeignDecoderConfig`）+ `auth`（登录态：`CompanyLoginUserResolver` /
`CompanyAuthFilter` / `CurrentUserAdapter` / `CompanyAuthWiring` / `AuthRuntimeReadinessCheck` /
`AuthGateDisabledNotice`））+ `:uwoc-common`（geo / contract 内核）+ `:uwoc-workforce`（人力实时代理）

- `:uwoc-grid`（版本化网格）+ `:uwoc-config`（抢修站点 / 审核人配置）；**工单 / 热线 / 抄表 等业务域模块
  仍未落地**，业务域首批模块清单、迁移号段与 UWOC 契约文件随首个落地批次登记，不预列。**其余已落的接入前置**在装配层与端口面：profile `nacos` 的注册与配置获取（实证可用）、`kortex-api` `intake.api.ExternalDictPort`（base-service 字典读端口，业务侧只依赖它）、`hzwaterit-common` / `hzwaterit-base-client` 依赖登记与环境门控探针。

**主要挂账**：

- 二期：WB6 home；无分页参数读端点的前端分页降级；api-client message 导出面；Flowable 8 差分 oracle 未立项（当前证据 = 单测 + Testcontainers IT + E2E）。
- 流程域兼容：存量 `carrier=HTTP` 服务任务与无发布配置快照的历史表单版本均被 fail-closed 拒绝，需人工核验后改配置/补录；dev 种子固化（现随 V901；2026-12-07 复审批次）。
- **流程运维面准入（2026-12-11 切换批）**：`FlowOperationsAccessWiring` 只注入 `kortex-api` 的中立端口 `flow.api.FlowOperationsAdmins`，判据不在装配根（读者 = 业务授权轴；公司角色字面量 `admin` / `sysadmin` / `process-admin` 已整套删除——本产品从未做过「公司角色 = 工单管理员」的决定）。**本检出没有该端口的实现 ⇒ 一律判「非管理员」+ 一次性 WARN（fail-closed，刻意不炸启动）**：流程运维面因此对所有人 403，直到业务层实现端口；恢复门禁只能实现端口，不得把角色字面量塞回装配根（`CompanyDependencyBoundaryTest` 仍双向钉死）。缺省态探针 `DeploymentGateDefaultsTest` 同时排掉数据源与 Liquibase 自动配置，且排除串用 boot 4 的真身包名（`org.springframework.boot.jdbc.autoconfigure.*` / `…liquibase.autoconfigure.*`——旧串在 boot 4 等于没写，会让探针连上本机真库跑整条 DDL 链）。
- 流程域：`flow.task.created` 未发射 + `claimed/completed` 载荷缺 taskId（TTO 时钟暂降级仅 TTR）；`kx_sla_node_binding` CRUD 与节点停留段；`receiveTask` 未收编；`failureMode=ROUTE` + 错误边界事件；`BpmnParser` 按节点族拆分（现 569 行，唯一行数例外）。
- 分派（2026-12-06 S1 批 + 同日补批）：已绑定 BPMN 的表单可在步骤⑥配置工单族派单；步骤⑦固化 `wo_dispatch_ref`，建单钉 `dispatch_release_id`，在途单不读新版本；无流程表单作者面仍待补；`dispatch_refs` 四项已全接（ruleKey/ruleVersion 钉版 + `fallbackChain` 声明序 + 条目级 `multiPersonStrategy`），节点表单投影按 `form` 段**扁平**直带（DSL 变量 = 裸字段键；整段 `{form,task,env}` 直传是恒假条件事故根因）；candidateOnly 决策行同事务**直插**——写失败如实上抛（PG 语句错即事务中止，吞掉会在 commit 期变 UnexpectedRollbackException），非 candidate 路径仍 shortTx 隔离；决策行完整出箱化留 S2；RR 计数器仍 REQUIRES_NEW（RR 策略规则在任务族命令事务内仍取第二连接）；`kortex.flow.assignment.mode` 三态闭集启动期校验；`WO_TRANSFER` 无生产触发方（G7 后半）；`KORTEX_HIKARI_MAX_POOL` 须 ≥ 2× 峰值命令并发（部署口径，README 待标注）。
- **IT 稳定性（2026-12-08 首次跑通 podman 全量 IT 暴露，均为存量问题）**：① `AdminCodeGeoMatcher.matchByAdminCode` 在区划码**等长并列**时的裁决 = 仓查询返回序（`listAdminCodeRegions` 无 `ORDER BY`）→ 跨列表同码命中哪一行不确定，`DispatchDomainIT`「geo 三资产…」在多模块并发容器负载下翻（单 worker 稳定绿）；修法候选 = 等长时按 `priority DESC, region_key ASC` 显式定序（**core change**，改分派裁决语义）。② `FlowConcurrencyIT` fork-join 用例计时敏感，同场景翻。③ **容器启动本身**在并发下超时（2026-12-10 全量 `build` 实测）：`AuditRecorderIT` 12 条整类 `ExceptionInInitializerError` ← `ContainerLaunchException: Container startup failed for image postgres:19-alpine` ← `RetryCountExceededException`，即静态块里的 `GenericContainer.start()` 争不过同机并发的其它容器——**整类一条没跑**，不是用例断言问题（`--max-workers=1` 复跑口径可豁免，但不得据此冒称该批真库行为已验）。④ **IT 清场期的 PG 死锁**（2026-12-10 全量并发 `build` 实测）：`FlowGateArmsIT`「调度器生命周期——禁用门与重复启动与停止幂等」红在 **`@AfterEach` 清场**——`PSQLException: deadlock detected`（一方等 `AccessExclusiveLock`、另一方等 `AccessShareLock`，两个关系互等）⇒ 用例体已跑完，红的是清场期跨类争锁；同轮日志伴 `Failed on expanding args for SELECT/UPDATE`（连接池/容器争抢的连带症状）。四条都不得靠重跑碰运气当绿灯，也不得算到当期批次头上（根因与被测模块均早于本批）。
- E2E：宿主缺口须同时设 `E2E_BACKEND_URL`；本地库 `e2e-flow-17` / `e2e-flow-37` 残留按 `e2e/README.md` 清理。
- UI：契约扩列前部分列占位（`DictType.itemCount` / `TaskSummary` 发起人 / `DraftRow` 业务号等）；死信分页 hook 形参化。
- UWOC 人力管理层（2026-12-08 批次0，**已并入 main**）：`uwoc.workforce.enabled` 缺省 false（关闸零 bean）。
  base-service 的 `ExternalWorkforcePort` **适配器已落**（同日人资上游批）= `:uwoc-intranet` 的
  `intranet.base.BaseServiceWorkforceAdapter` + `BaseServiceWorkforceWiring`（同第二道闸
  `kortex.base-service.enabled=true`，**不再声明第二个 `@EnableFeignClients`**——`UserClient` 由
  `BaseServiceUserClientWiring` 登记，同 `contextId` 重复登记会撞 Feign 的 bean 定义）⇒
  **开 `uwoc.workforce.enabled` 必须叠 `kortex.base-service.enabled`（真调用还要叠 profile `nacos`）**，
  否则启动期 fail-fast（刻意：宁可在启动期说清「上游通道没开」，不在运行期把人资读面静默降级成空数据）。
  **上游能力矩阵（`hzwaterit-base-client 1.3.0.2-SNAPSHOT` + 参考仓全部 base-service 调用点实测，勿凭端口签名反推上游）**：
  `userById` / `userByUsername` / `userByEmployeeNo`（上游字段名 `jobNumber`）/ `usersByRole` 四面已接真端点；
  `listDepartments` **已接**（2026-12-09）= `GET /feign/department-tree`，**无 `Token`、无
  `x-client-code` / `x-parent-client-code`** ⇒ 参考仓 `DepartmentTreeManager` 那条「部门树面向登录用户、
  定时任务取不到」的边界在本仓作废；但公司同名 `DepartmentClient` **装不出 Feign 代理**（其
  `page(@SpringQueryMap DepartmentQuery)` 参数经公司 `BaseQuery` 引 MyBatis-Flex `QueryChain`，
  `isTransitive = false` 切断该传递面后建 bean 即 `NoClassDefFoundError`），故走**本仓自写窄接口**
  `UwocDepartmentTreeClient`（只声明读树这一面、无 `fallbackFactory`、编译面上没有部门 CRUD）；
  上游部门节点只有 `id/parentId/name/type/sort/children` ⇒ 无 `status`（恒 ENABLED，消费侧「含停用」过滤
  因此恒真）、无 `leaderUserId`（恒 null，`OrgSuperiorResolver` 的 DEPT 负责人路线仍无上游供给，挂账）、
  `type`（1 公司 / 2 部门 / 3 班组）在端口里无对应字段 ⇒ 忽略（要分种类先 additive 扩端口）；
  `pageUsersByDepartment` / `listRoles` / `searchUsers`（上游无端点；`treeWithUserQuantity` 只给部门人数
  不给人员、通讯录微服务是另一套 id 空间，都不冒充）三面**抛 50101 占位**（2026-12-08 裁定：失败显式，
  不做空集降级）⇒ 开闸后部门成员读面、ROLE 分派器与关键字搜索是**硬失败**（501），不是「无人 / 无角色」；
  接真身须先确认基础平台是否开放这些端点。**缺面的下游读面按语义分档（2026-12-10 级联收口）**：附属翻译面
  （画像 `roleKeys` 只是 `roleIds` 的名字投影）缺位 ⇒ 空集且 `roleIds` 保真；裸池键的角色回落档缺位 ⇒ 判 false
  （与 `SKILL:` 档同形），但键是部门树里真实存在的节点时组织档即权威、**不回落**；功能判定面（部门成员展开 /
  按角色圈人 / 关键字搜索 / **显式 `ROLE:` 前缀**池键）一律仍 501。50101 = 上游没有这一面 ⇒ 带 `read.ttl-millis`
  宽退避（窗口内零外呼、到期重试 ⇒ 上游中途开面自愈不重启）；50301 = 这次取不到 ⇒ 不退避，每次真重试。
  **版本取的是快照**（Nexus 实测 `1.3.0.2-20261209.071358-1`，
  metadata 的 `<release>` 仍是 1.3.0.1）⇒ 官方 `1.3.0.2` 一发版，`libs.versions.toml` 该行必须回改正式号。
  上游状态词表（`accountStatus` 优先、回落 `status`）本机无内网无法实跑 ⇒ **fail-closed**：词表外与缺值一律
  `UNKNOWN`（消费侧 `WorkforceViews` 折成 LEAVE = 不可派单），实跑后按上游真词表校准适配器一侧而不是改消费侧。
  `:kortex-workforce` 未摘除（人力 web 写面即人员/组织 CRUD 无上游对应面，`/api/persons/**` 三个 app IT 与后台页面仍依赖它），两模块并存、uwoc 侧全 `@Primary`；
  班组树 / 人员负载 / 排班 / 技能面不装配（`listCrewMembers` 等返回空 + 一次性 WARN），承原 workforce 语义待上游能力到位再补；
  代理表 Testcontainers IT（`WorkforceProxyServiceIT`）2026-12-10 在 podman 宿主首跑 6 条全绿（同批暴露
  `create_time` NOT NULL 的口径：绕过写入口的裸 INSERT 须自带审计四列，见该 IT「排他约束真身拦截并发窗口」）。
  **收口第 1、2 步已落（2026-12-10）**：附属面缺位不再升级为主链失败；对外面 = `openapi/uwoc-workforce.yaml`
  （11 op / 3 tag，已进 `:kortex-api` 生成链与 d.ts diff 门禁，零新错误码）= 只读组织树与人员画像 +
  **登录名轴**的请假代理配置读写 + 上游能力申报 + 池键配置期判定；三者同受 `uwoc.workforce.enabled` 管（关闸零 bean 零端点）。
  口径 = **答不了的东西不进契约**（无部门成员展开、无按角色圈人、无关键字搜索、组织节点不出 `status`/`leaderId`/`type`、
  画像不出技能/区域/在途负载），缺面改由 `GET …/upstream/capabilities` 真探测申报三态（MISSING ≠ UNKNOWN）；
  **代理人双主表已收**（Q2「先收」）= 开闸态旧面 `/api/proxy-configs` 三操作一律 501 指向
  `/api/uwoc/workforce/proxy-configs`（`core change`，两轴 id 无映射 ⇒ 不双写不搬迁），关闸态逐字不变。
  **仍挂账**：`apps/web` 后台代理页 `/admin/org/proxies` 是旧面唯一活跃消费方 ⇒ **开闸即 501（50101）**，须改指新面（另批前端）；
  `leaderUserId` / 部门 `status` 无上游供给、`type` 被丢弃（CREW 层级塌；additive 扩 `ExternalDept.nodeType` = 待裁定 Q4）；
  无缓存失效端点（只能等 TTL 或重启）与无上游计数器（能力申报面是其只读前身）；
  状态词表未校准（fail-closed ⇒ 全员不可派单）= 开闸前硬前置。
  **逐步验收、已裁定的 Q1–Q3 与仍未决的 Q4·Q5 = `specs/architecture/uwoc-workforce-gaps.md`。**
  单测替身可用 `FakeWorkforcePort.withProductionUpstreamFaces()` 压成生产上游形态——**替身比真上游强，
  只跑理想替身的绿灯不代表开闸可用**。
- UWOC 网格与运营配置（2026-12-08 批次1，**已并入 main**）：`uwoc.grid.enabled` / `uwoc.config.enabled`
  缺省 false（关闸零 bean 零端点）；**无 PostGIS 裁定** ⇒ 几何 = GeoJSON(EPSG:4326) 落 jsonb + 应用侧 JTS
  （自交 `buffer(0)` 修复，修复后仍非法回 42284），参考仓 4549 平面米坐标 / hex-EWKB / `ST_*` 方言 SQL 整套未迁移；
  Testcontainers IT 族 `GridPersistenceIT`（V201 partial unique / 两个唯一键真身、jsonb 往返、CAS 真 UPDATE、
  命中判定读真库行）与 `UwocConfigSchemaIT`（V202/V203 唯一键、经纬度与档位 CHECK、四张名单 JSONB 默认、
  19 位雪花 id 字符串保真）**2026-12-10 在 podman 宿主首跑**——网格 10 条 + 运营配置 6 条 + 补的
  `UwocRepairSiteLonlatPairwiseMigrationIT` 1 条全绿，两模块 kover 随真实覆盖上调；首跑按真库校准了 5 处
  夹具自证错误（grid_id 唯一性用例插的是全新 id、差集保存第二次提交不带 gridId 被正确判为新增而撞同名键、
  直调仓未包事务、裸 INSERT 漏审计四列），并查出**一个真缺陷**：经纬度「成对」CHECK 因三值逻辑不成立
  ⇒ V205 重定义该约束并归一存量半对行（根因与验收见 `specs/architecture/architecture-review.md` TD-13）；迁移已按空库重建口径合并（V204 名单列并 V201、V205 的 NULL-safe 约束并 V202 建表段）；
  uwoc-config 的**仓 SQL 语句面**（`applyOverwrite` 整行覆盖、CAS 谓词、三档匹配 SQL）本批无 IT，仍挂账待容器机补写；编排面单测走内存替身仓（`FakeGridRepositories` 等，真仓类标 `open`
  = 无容器宿主的测试缝），替身不复刻数据库约束，不得冒称真库行为已验；
  参考仓的 Excel 导入面以 JSON `POST …/batch?dryRun=` 替代（本仓无文件上传面）；租户维度未建模（`tenant_id` 仅预留）、
  平台操作审计面未移植；`uwoc_*` 表无删除端点故**无逻辑删除位**（读面无 `data_status` 过滤）；
  `:uwoc-config` 不依赖 `:uwoc-grid`（GRID 档范围解析经 `uwoc-common` 的 `UwocGridDirectory` 端口，装配根注入）；
  两域**前端页面未落**（`apps/web` 无 uwoc 网格/站点/审核人配置页面，契约已进 `openapi/uwoc-*.yaml`）。
- UWOC 网格人员面（2026-12-08 批次1 续批）：`uwoc_grid` 补四张名单列（现并 V201 建表段：`grid_admins`/`grid_members`/`meter_readers`/`other_members`，
  承参考仓 `tb_grid_maintain` 的网格长 / 网格员 / 抄表员 / 其他人员）⇒ **角色即列**，条目 `{username,name}`：`username` 是唯一匹配 / 派单 /
  反查轴，`name` 是写入快照（同 `dept_name`）；参考仓条目上的 `id`/`userId`/`jobNumber` 与旧版 `humanType` 不迁移。写面两条路同口径 =
  **整组替换**（整版保存随 `GridUpsert` 全量覆盖；`PUT /uwoc/grids/{gridId}/rosters` 只换名单，均走 `version_no` CAS，
  形状违例一律公共 42201，不占网格段位）；读面 `GET /uwoc/grid-memberships?username=` 按人反查所属网格 + 档位。**挂账**：
  账号存在性本批不校验（人力上游真身受第二道闸 `kortex.base-service.enabled` + profile `nacos` 门控，缺省态与上游故障同样只能报「查不到」，据此判「账号不存在」= 把运维问题指到人身上，同 uwoc-config 42289 两条文案防的错）；按人反查 = 应用侧扫单版本
  全量名单，**未建 jsonb GIN / `@>` 索引**（单版本网格数远超千级再补）；名单变更无操作审计面；`GridPersistenceIT` 的 V201 名单列真 SQL 面（四张名单列的 `DEFAULT '[]'::jsonb`、数组形态 CHECK、保序保名往返）2026-12-10 已随该 IT 首跑。
- 批次历史与逐批门禁数据：`docs/design/archive/AGENTS-批次历史.md`。

## 关键裁定（长期有效）

- **产品分层**（2026-12-07）：大工单中心（UWOC）= Kortex 核心 + UWOC 业务层 + `uwoc-frontend`（独立仓）。Kortex 是核心项目；UWOC 业务代码只落 `com.hzwaterit.uwoc` / `modules/uwoc-*`；现有 `dev.yidafu.kortex` / `kortex-*` 先不动，改动影响隔离。业务行为基线 = `grid-service`（只读参考）。
- **内网接入面**（2026-12-07 建立，**2026-12-08 落点修订**）：公司接入代码**不入装配根**——专属模块 `modules/uwoc-intranet`（Gradle `:uwoc-intranet`，包根 `com.hzwaterit.uwoc.intranet`，两子包 `base` = base-service 请求通道 / `auth` = 公司登录态）是**全工程唯一**允许出现 `com.hzwaterit.base` / `com.hzwaterit.common` 公司类型与 OpenFeign·LoadBalancer 的模块；`kortex-app` 只剩「登记 `implementation(project(":uwoc-intranet"))` + `scanBasePackages` 扫 `com.hzwaterit.uwoc`」，零公司 import（由 `kortex-app` 的 `arch/CompanyDependencyBoundaryTest` 双向机器钉住：公司类型只出现在 `com.hzwaterit.uwoc.intranet..` + `dev.yidafu.kortex..` 不得依赖 `com.hzwaterit.uwoc..`）。**Nacos 服务注册与配置获取仍装装配根**——那是部署形态（profile `nacos`），不是公司协议。开关 = profile `nacos`（`application-nacos.yaml`），缺省 profile 零 Nacos 行为（本地 / CI / IT / E2E 零扰动）。固定坐标：namespace `hzwaterit`，注册服务名 `uwoc-service`（与 `spring.application.name=Kortex2` 解耦），配置 dataId `uwoc-service.yaml`@`UWOC_GROUP`（**配置组 2026-12-08 起从公司 `GMS2_GROUP` 迁出**，UWOC 自有配置不与 grid-* 同组；**服务组仍是 `DEFAULT_GROUP`**——公司网关与既有服务全在 DEFAULT_GROUP 互相发现，给服务换组 = 既有消费方发现不到，不得改），配置为可选导入（拉不到只 WARN）。实例 IP 由部署侧 `KORTEX_NACOS_IP` 显式注入（缺省走客户端网卡自选——本机实测会选到非服务网段地址）。凭据只经环境注入 `NACOS_USERNAME` / `NACOS_PASSWORD`，**严禁**像 grid-service 那样把口令写进 `bootstrap.yml` / 配置文件。JSON 边界：Jackson 2 允许作为 nacos-client 与 Feign 解码的**传递依赖**存在，但 Boot 的 Jackson MVC 模块继续排除 → 转换器面仍 kotlinx-only。公司 `hzwaterit-common` / `hzwaterit-base-client` 一律 `isTransitive = false` 引入（切断 Undertow·TongWeb / MyBatis-Flex 传递面）且**公司 jar 的包根 `com.hzwaterit.base` / `com.hzwaterit.common` 永不进组件扫描面**（装配根 `scanBasePackages` 只列本仓 `dev.yidafu.kortex` 与 `com.hzwaterit.uwoc`，`@EnableFeignClients` 只显式列 `clients`）。**base-service 出站通道**另受第二道闸 `kortex.base-service.enabled=true` 管（缺省关，且真用须叠 `nacos` profile——`base-service` 是 Nacos 服务名）：端口 = `kortex-api` `intake.api.ExternalDictPort`（公司 `Result` / `DictVO` 止步于适配器，不外溢进端口签名），实现 = `uwoc-intranet` `intranet.base.BaseServiceDictAdapter`（上游不可达 / 业务码非成功一律 50301 `UPSTREAM_UNAVAILABLE`，不用空集合冒充成功），Jackson 解码器经 `@EnableFeignClients(defaultConfiguration = ...)` 只进 Feign 子上下文（公司 `DictClient` 注解不可改，这是唯一挂法）。**公司登录态**（2026-12-08 接入）：第三道闸 = `kortex.auth.enabled=true`（env `KORTEX_AUTH_ENABLED`，**缺省关**）管「要不要认登录态」，与 `kortex.base-service.enabled`（能不能出站）互不牵连。口径 = grid-service 的 `UserUtils.getUser(false)` 语义，**不在本仓另造 mode 开关**：`spring.profiles.active=dev` → 令牌路线（只有 `token` 头时问 base-service `/feign/login-user`），其余 profile → 网关头路线（`x-user-key` 是 SM4 密钥的 **hex 文本**，本地解 `x-user`，零出站）。解析只发生在 `uwoc-intranet` `intranet.auth.CompanyLoginUserResolver` 一处（同请求单次解析），公司 `UserLoginVO`（含 `password`）止步该类；中立面 = `kortex-common` `actor.LoginUser` + `actor.CurrentUserPort`（业务侧 `currentUserPort.require()` 直接拿人；**40101 = 无登录态，50301 = 上游不可得**，两者严格区分）。`CompanyAuthFilter`（order `HIGHEST_PRECEDENCE + 102`，只挂 `/api` 前缀，机器通道 `/api/open/`·`/api/intake/push` 让行，**从不拒绝**）把登录用户回填 `ActorContext`（覆盖 `X-Actor-Id` 自报值）→ 审计 / 写接管 / 守卫零改动。公司 `EnvironmentUtils` 必须**显式 `@Bean` 登记**（`UserUtils` 靠它的静态实例判路线，禁包扫描下不登记 = 全站静默匿名）；依赖面与路线能力不齐由 `intranet.auth.AuthRuntimeReadinessCheck` 变成**启动失败**，不放行到运行期变匿名。非请求线程（调度 / 出箱 / 分派）`current()` 恒 null，取操作人仍走 `ActorContext`。
- **流程域**（2026-11-07，FL0–FL9）：自建引擎；流程规范 = **BPMN 2.0 子集**；BPMN XML 为作者/交换层，发布期编译 IR，运行时只执行 IR（引擎零 XML 解析）；不另设 DSL / 流程规范设计议题。
- **R11 工单表单**：工单表单 = **工单工作台**，不是审批附属品；自研对象 = 工单状态机执行器（状态跃迁 / SLA 计时触发 / 派单规则执行 / 审计幂等记录）；审批与工单分流，工单六态扁平（PENDING_APPROVAL / PENDING_DISPATCH / PENDING_ACCEPT / PROCESSING / CLOSED / CANCELLED），不建流程实例。
- **R14 业务建模工作台**：以 `wo_type` 为锚的建模会话（表单画布 + 流程画布 + 块×节点绑定矩阵 + 类型卡同台）；零新资产 / 零新版本轴 / 零持久化会话；搭建向导 = 硬锁序列引导（当前就绪口径，非资产地图口径）。
- **R1–R6 摘要**：发布快照锁定「表单版本 + 表结构版本集」；表结构先行独立成步（DDL 白名单只增不删）；字段强制全绑定、一表单族一表组；工单主表字段上移（deadline 等）；机器主体 `sys:*` + `source_channel`/`source_system`。

## 代码地图

```
kortex-app/            # 装配根：Boot 启动类 + application.yaml + migrations/（Liquibase 唯一落点：本检出 12 个合并脚本
                       #   + db.changelog-master.yaml 逐条登记——Kortex 段 V1–V10 + dev 种子段 V900/V901；上游同步包的
                       #   UWOC 段 V200–V202 / V206 不在本检出；旧库接管钩子见 assembly/migration/）
modules/
  kortex-bom           # java-platform 版本约束（exposed 全家 / kotlinx-serialization / kotlinx-datetime）
  kortex-common        # 横切内核：KJson / ApiEnvelope + ErrorCodes / 信封 converter / 全局异常 / ActorFilter /
                       #   AuditColumns / CryptoBox（无领域类型；旧 MigrationRunner 已随 Liquibase 裁定退役）
  kortex-api           # 契约生成收口 + 手写端口包（runtime.api / intake.api / message.api / workforce.api /
                       #   sla.api / flow.api / handWrittenSchemas）
  kortex-design        # 表单设计域：modeling.form（表单/版本/发布/绑定/widget）+ modeling.table（表建模/审核/DDL）
                       #   + dict / wotype
  kortex-runtime       # 运行态：六态工单命令 / 写接管 / 十一规则校验链 / 动态表网关 / 工作台读面 / 草稿 / 审批闸
  kortex-dispatch      # 分派域：六阶段管道 / 12 类分派器 / geo·GRID / 决策·沙箱·纠偏
  kortex-flow          # 流程引擎内核：执行树 / 命令面 / 调度器 / 任务面 / 历史
  kortex-flow-compiler # BPMN XML → IR 编译器（自写 DOM 解析 + 确定性 ir_hash；仅发布路径装配）
  kortex-script        # QuickJS 沙箱 + 宿主函数 SPI（E17）
  kortex-sla           # SLA：策略 / 升级链 / 双时钟 / 扫描器 / 催办 / TTO·TTR
  kortex-workforce     # 人员组织：组织 / 班组 / 人员 / 角色 / 代理 / 负载 + 五端口供给
  kortex-audit         # 审计：操作日志双表 + 明细 + 掩码
  kortex-intake        # 接入：凭证 / AK 验签 / 开放建单 / 幂等
  kortex-message       # 消息：出箱 / 规则 / 模板 / 投递 / 通知 / 死信
                       # ↑ 以上为 Kortex 核心（包根 dev.yidafu.kortex），当前阶段先不动
  uwoc-intranet        # 已落：公司内网接入面（包根 com.hzwaterit.uwoc.intranet）——base = base-service Feign 通道
                       #   与 ExternalDictPort / ExternalWorkforcePort 适配器，auth = 公司登录态解析 / 回填过滤器 /
                       #   端口适配器 / 启动自检；全工程唯一允许出现公司 SDK 类型与 OpenFeign 的模块
                       #   （kortex-app 只以 scanBasePackages 装配）
  uwoc-workforce      # UWOC 人力管理层（包根 com.hzwaterit.uwoc.*）：公司 base-service 人力实时代理
                      #   （组织树 / 人员 / 角色，TTL 缓存 + 负缓存）供给 workforce.api / dispatch.api /
                      #   runtime.api / actor 四组端口；唯一本地表 uwoc_workforce_proxy_config（迁移 V200 段）。
                      #   整模块单开关 uwoc.workforce.enabled（关闸零 bean 零端点）
  uwoc-common         # UWOC 层 shared kernel：geo（GeoJSON(EPSG:4326) ⇄ JTS 编解码 + 自交修复 + 点面 PreparedGeometry
                      #   索引，JTS 以 api 出口）+ contract（UWOC 域间端口 UwocGridDirectory 三态解析）；零 Spring 零业务类型
  uwoc-grid           # UWOC 网格模块：版本化网格（版本 = 一次划分的整体快照，至多一行生效）+ 坐标点命中 +
                      #   网格人员名册（网格长/网格员/抄表员/其他人员，四张 jsonb 列，角色即列）；
                      #   无 PostGIS 裁定 ⇒ 几何 GeoJSON jsonb + 应用侧 JTS；唯一开关 uwoc.grid.enabled；迁移 V201
  uwoc-config         # UWOC 运营配置模块：抢修站点（site_code 唯一匹配轴）+ 工单处置人/A+1~A+3 审核人配置
                      #   （(工单类型, 档位, 范围键) 唯一轴，EXACT→DEFAULT 兜底→无 三级匹配）；
                      #   唯一开关 uwoc.config.enabled；迁移 V202；不依赖 uwoc-grid（走 uwoc-common 端口）
  uwoc-<域>            # 待落：其余大工单中心业务域（热线 / 抄表 / 巡检 / 计漏 / 一网统管…，按 grid-service 域切分；
                       #   网格与运营配置两域已落；无业务模块依赖 Spring Cloud / 公司 SDK）
openapi/               # Kortex：design / dispatch / runtime / audit / intake / workforce / sla / message / common
                       # UWOC：uwoc-grid.yaml / uwoc-config.yaml（按业务域拆，spec-first；d.ts 入库走 diff 门禁）
apps/web/              # Kortex 平台 React SPA：routes.tsx 单点路由 + workbench / design / admin / messages 四区
                       # （不是 UWOC 产品前端；uwoc 网格 / 站点 / 审核人配置页面尚未落）
packages/              # api-client / ui / form-designer / form-runtime / bpmn / flow-canvas / table-designer / i18n / test-utils
tools/                 # contract-gen（gen / check-breaking / extract）/ verify-web-build / kover-ratchet / codopsy
e2e/                   # Playwright specs + helpers + README
specs/                 # 技术复审与提案（architecture-review）
testcases/             # 设计提案用例（不是已落地测试清单）
website/               # Docusaurus 文档站（npm 独立链，不进 pnpm workspace）
```

**仓外**：`uwoc-frontend` = 大工单中心产品前端（Vue 3，独立仓，不纳入本仓构建与门禁）；`grid-service` = 业务行为基线（只读参考仓）。

## 命令基线

```bash
# 前端（pnpm 10.x）
pnpm install
pnpm dev              # apps/web 开发服（/api → localhost:8080，KORTEX_API_TARGET 可覆写）
pnpm build            # vite build（React Compiler 启用）
pnpm smoke:web        # build + 产物冒烟（唯一可信产物门禁）
pnpm typecheck        # 各包 tsc --noEmit
pnpm lint             # oxlint -c oxlint.json .
pnpm fmt              # oxfmt .
pnpm test             # vitest run（workspace projects）
pnpm e2e              # Playwright 全链（前置：本地 PG kortex2 + npx playwright install chromium）
pnpm contract:gen     # openapi/*.yaml → packages/api-client/src/gen/*.d.ts（入库走 diff 门禁）
pnpm contract:check   # contract:gen + git diff --exit-code
pnpm contract:breaking  # oasdiff vs tag contract-baseline（--fail-on ERR）

# 后端（Gradle 9.8.2 wrapper；JDK 25 经 gradle.properties 直采，CI 由 foojay 供给）
podman machine start  # 先决
# Linux/macOS：socket 由 machine inspect 给出
export DOCKER_HOST=unix://$(podman machine inspect --format '{{.ConnectionInfo.PodmanSocket.Path}}')
# Windows（2026-12-08 本机实证可用组合）：inspect 给的 PodmanSocket.Path 是 %TEMP% 下的 .sock，Testcontainers 用不了 → 走命名管道
#   $env:Path += ";$env:LOCALAPPDATA\Programs\Podman"        # podman.exe 默认不在 PATH
#   $env:DOCKER_HOST = "npipe:////./pipe/podman-machine-default"
export TESTCONTAINERS_RYUK_DISABLED=true
./gradlew build       # 门禁全链：编译 + ktlint + detekt + 单测/IT
./gradlew fqnCheck    # 架构规则 6（禁止全限定类名）卡门；批量改写 = python tools/fix-kotlin-fqn.py --apply（改完跑 ktlintFormat）
                      # 解释器缺省 Windows python / 其余 python3，-Pfqn.python=<可执行文件> 可覆盖；例外清单 = config/fqn/allowlist.txt
./gradlew :kortex-api:openApiGenerateDesign   # 后端契约生成单跑检查
./gradlew bootRun     # 本地起服（KORTEX_DATASOURCE_*，缺省 127.0.0.1:5432/kortex2）

# 公司内网接入面（profile `nacos`；缺省 profile 完全不碰 Nacos，本地 / CI / IT / E2E 无需任何变量）
# 凭据只经环境注入（严禁写进仓库）；注册 IP 由部署侧显式给定，缺省走客户端网卡自选
export SPRING_PROFILES_ACTIVE=nacos
export KORTEX_NACOS_SERVER_ADDR=192.168.90.223:28848 KORTEX_NACOS_NAMESPACE=hzwaterit
export KORTEX_NACOS_DATA_ID=uwoc-service.yaml KORTEX_NACOS_CONFIG_GROUP=UWOC_GROUP
export KORTEX_NACOS_IP=<本实例对网关可达的地址>
export NACOS_USERNAME=<运维下发> NACOS_PASSWORD=<运维下发>
./gradlew bootRun     # 起服即注册 uwoc-service + 可选拉取上述 dataId（拉不到只 WARN）
# 需要调 base-service 字典（ExternalDictPort）时再加第二道闸：
./gradlew bootRun -Dkortex.base-service.enabled=true   # 或环境变量 KORTEX_BASESERVICE_ENABLED=true

# 公司登录态（第三道闸 kortex.auth.enabled，缺省关；与上面第二道闸互不牵连）
export KORTEX_AUTH_ENABLED=true
./gradlew bootRun    # profile=dev → 令牌路线（须叠 kortex.base-service.enabled=true，否则启动自检直接失败）
                     # 其余 profile → 网关头路线（x-user / x-user-key 本地 SM4 解密，零出站）
# 业务侧取当前登录用户（任意 kortex-*/uwoc-* 服务类，注入 kortex-common 的端口即可）：
#   class XxxService(private val currentUserPort: CurrentUserPort) { val user = currentUserPort.require() }
# 语义：无登录态 40101（HTTP 401）；上游不可达 / 业务码非成功 50301（HTTP 503）；非请求线程 current() 恒 null

# 文档站（website/，npm 独立链；serve 缺省绑 IPv6 localhost，curl 用 localhost）
pnpm docs:dev         # 前置 check-sidebar + check-mermaid
pnpm docs:build       # 0 错误 0 警告为过；config/依赖变更后先 docusaurus clear
pnpm docs:serve       # 跨构建须重启进程
```

## 门禁

**原则（承原仓）：门禁是退出码语义——非零即红，无静默跳过；跳过门禁 = 未完成。**

| 门禁     | 命令                         | 口径                                                                                                                                        |
| -------- | ---------------------------- | ------------------------------------------------------------------------------------------------------------------------------------------- |
| 后端全链 | `./gradlew build`            | 编译 + ktlint（`.editorconfig` 口径）+ detekt（默认规则集 + `config/detekt/detekt.yml` 逐条理由偏差，不留 baseline）+ 单测/IT               |
| 前端全链 | `pnpm gate`                  | typecheck → oxlint → oxfmt --check → vitest → kover:ratchet → contract:check → contract:breaking → smoke:web                                |
| E2E 全链 | `pnpm e2e`                   | 真后端 + 真 PG；`KORTEX_CRYPTO_KEY` 由 `playwright.config.ts` 注入；一键全链 = `pnpm gate:full`                                             |
| CI 强制  | `.github/workflows/gate.yml` | 三独立 job（FE / BE / E2E）归档 JUnit / kover / trace；JDK 钉 21、oasdiff 钉 1.32.1；**远端为 GitLab，GitHub Actions 未接入，尚未真机跑过** |

- 生成物 `packages/api-client/src/gen/**` 排除 oxfmt（否则 contract:gen 与 fmt:check 互相打架）；`website/**` 不进门禁。
- `contract-baseline` 随变更重钉：`git tag -f contract-baseline <commit>`；破坏性变更须随变更说明。**本仓该 tag 尚不存在**（`git tag -l` 为空），脚本按 `main` 回退取基线（本检出 9 份核心契约；上游同步包实跑口径为 `compared 9/11`，两份 `uwoc-*.yaml` 按新增文件 skip）；要打基线须先补 tag，否则门禁永远在比 `main`。
- **`testcases/测试用例-*.md` 是设计提案，不是已落地测试清单**；某用例是否存在只以 `src/test`、`e2e/*.spec.ts` 与测试报告为准。
- **覆盖率按模块钉版，不是全仓双 100%**：`audit` / `design` / `dispatch` / `flow-compiler` / `message` / `script` = 100/100；`flow` = 99/97；`workforce` = 99/99；`sla` = 97/89；`intake` = 97/90；`common` = 95/85；`runtime` = 95/85；`uwoc-intranet` = 91/84（2026-12-08 首钉后按残差补 8 条用例到 94.06/92.07；同日人资上游适配器批 +21 条用例后实测 94.32/93.36；2026-12-09 部门树批净 +7 条用例后实测 95.17/93.49，零 excludes——残差 = `LinkageError` 防御臂 + 自检条件短路臂与消息回落臂 + `Nothing` 占位方法的编译器合成臂 + 部门树深度上限与 `childCount` 的脏树组合臂，逐族写在构建注释）；`uwoc-workforce` = 90/77（2026-12-08 按 `cleanTest` 后**仅单测面**实测 80.60/70.11 钉 79/69；2026-12-10 代理表 IT 6 条真 PG 首跑后实测 91.60/78.93 上调；同日缺面级联收口批 +9 条单测后实测 93.28/79.52，同日 web 面 + 运维面批 +46 条用例（含 1 条 IT）后实测 **95.40/82.95**，两次**阈值都不动**——不跟每次实测上调，余量留给后续改动）；`uwoc-common` = 83/74（实测 84.98/75.76，零 excludes）；`uwoc-grid` = 85/75（仅单测面 79.38/66.02 钉 78/65；2026-12-10 `GridPersistenceIT` 10 条真 PG 首跑后实测 86.09/76.13 上调；排除 `domain` = Table/Row + Exposed 仓的 SQL 面）；`uwoc-config` = 89/83（实测 90.02/84.88，2026-12-10 IT 首跑**同值不动**——该模块 IT 全走裸 SQL、不执行主代码；排除 `site.domain` + `dispatch.domain` 同因）——四个 UWOC 业务模块同为按 `cleanTest` 后实测各留 ≥1pt 钉；`uwoc-grid` / `uwoc-workforce` / `uwoc-config` 的 `*IT.kt` 族已于 2026-12-10 在 podman 宿主真跑并据此上调。阈值写在各自 `build.gradle.kts` 的 `verify.bound`；`excludes` 只覆盖协议层 / 数据载体 / 序列化合成物，残差在构建脚本注释逐族登记。「双 100%」只对仍为 100/100 的模块成立，不得靠扩大 excludes 或下调阈值掩盖行为面缺口。
- **覆盖率棘轮**：`pnpm kover:ratchet` 冻结 12 个核心模块的 `minValue` 与 `excludes` 条目上限（UWOC 模块登记随模块一并缺席）；下调阈值 / 扩大排除 / 摘门禁 / 新增未登记模块即红。上调或收窄须同步 `BASELINE`，**严禁贴着实测值钉门槛**（留 ≥1pt 余量）。
- **单测框架 = Kotest（2026-12-09 增量迁移批）**：Kotest 6.2.7 经 **`kotest-runner-junit6`** 以引擎身份接入 JUnit Platform（对齐 boot BOM 供版 junit-platform 6.0.3；`kotest-runner-junit5` 不匹配 platform 6 已否），断言统一 `kotest-assertions-core`；版本唯一出处 = `gradle/libs.versions.toml` + `kortex-bom` 的 `api(platform(kotest-bom))`，**子模块不硬编码**。**JUnit Platform / Jupiter / Testcontainers 必须保留**——`kotest-extensions-spring` 按 spring 5.3.39 编译与本仓 spring 7 不同源不可用，全部 `@SpringBootTest` 装配面（47 文件 / ~608 例）与 `@ParameterizedTest` / `@Nested` / `@TempDir` / `@EnabledIf` 文件一律留 JUnit。迁移纪律：按模块分批、已迁模块内风格统一（FunSpec / BehaviorSpec / StringSpec）、**`*Test.kt` 的 spec 体首行 `isolationMode = IsolationMode.InstancePerTest`**（Kotest 缺省单实例会让 spec 体内夹具跨用例泄漏，JUnit5 是 per-method）、**`*IT.kt` 不加**（会把 spec 级钩子按用例重跑、容器反复重建）。红线 = 零删用例 / 零 skip / 零断言放宽；逐文件以「HEAD 的 `@Test` 条数 == spec 内 `test(` 条数 + 用例名集合全等」机器核对。过程与逐模块门禁数据见 `docs/design/archive/Kotest单测框架迁移报告.md`。
- **报告必须与校验同源**：本地复现跑 `./gradlew cleanTest test koverXmlReport koverVerify`；引用旧 `report.xml` 下结论无效。
- 冒烟：首屏壳级品牌锚 + `main` 已挂载 + 非 404；后端未起的 502/503/504 按环境口径精确豁免并明示条数，404 / 500 / JS 异常一律红。
- 架构守卫：Kotlin 侧 ArchUnit JVM **单文件 500 物理行预算**（`SourceFileLineBudgetTest`，现存例外仅 `BpmnParser` 569，按节点族拆分）；前端 ArchUnitTS 9 规则 + 基础组件单源三条，均随 `pnpm test` / `:kortex-app:test` 进 check 链。
- **`./gradlew fqnCheck` = 架构规则 6（禁止全限定类名）的执行器**（2026-12-08）：根 `build.gradle.kts` 起 `tools/fix-kotlin-fqn.py --check`，挂在每个 Kotlin 模块的 `check` 上，代码位置上残留「可 import 成短名」的点号链即红。脚本只动代码位置——注释 / KDoc / 字符串 / 反引号标识符由显式栈词法屏蔽，KDoc 里的 FQN 链接不算违规；拿不准的一律报「待人工」不硬改。例外走 `config/fqn/allowlist.txt`（`路径 :: 点号链 :: 理由` 三段，缺理由即红），**失效条目同样红**（VETERANS 同款棘轮）。同一支脚本 `--apply` 即批量改写（改完跑 `ktlintFormat` 收尾）；解释器缺省 Windows `python` / 其余 `python3`，可 `-Pfqn.python=<可执行文件>` 覆盖，缺解释器 = 任务起不来即红。
- QuickJS 宿主函数保留键有黄金向量（`ScriptFunctionAllowlistGuardTest`），增删须同步；富文本唯一 `dangerouslySetInnerHTML` 落点须过 mXSS / 协议混淆矩阵；事务原子性 IT 的 outbox/audit 若为 stub，不得冒称真表零残留。
- E2E 时间/随机依赖收口 `e2e/helpers/seed.ts`（`E2E_WINDOW_KEY` / `E2E_RUN_ID`）；`playwright.config.ts` 加载时剥离宿主代理与 `SERVER__PORT`，保证裸跑可重复。

## 必须继承的架构规则（Kortex 核心 / 表单域）

1. **契约优先**：`openapi/` 是接口唯一来源，后端不渲染页面；改接口先改 spec 再生成，破坏性变更走 diff 门禁。
2. **组件类型注册表（D20）**：widget 权威源 = `kx_form_widget`，三来源 BUILTIN/CUSTOM/PLUGIN；**dataType 封闭集不开放注册**；默认组件全表唯一不可停用；运行时数据不进表单版本快照。
3. **版本绑定（R1/R6）**：发布快照锁定「表单版本 + 引用表结构版本集」；运行中实例固定使用发起时快照。
4. **表结构先行（R6）**：DDL 动态建表独立成步（内置表建模器，列类型 = 具体 PG 类型直选，索引可定义，人工审核通道）；DDL **只增不删**——白名单 = `CREATE_TABLE` / `ADD_COLUMN` / `CREATE_INDEX` / `ALTER_COL_TYPE`，不删列、不改名，类型只可无损放大、不收窄不跨类型族，回滚 SQL 归档；表单字段强制绑定列（发布校验拦截未绑定），一表单族一表组（跨 `form_key` 禁共表）。设计见表单域核心设计 §4.10。
5. **后端分层**：`core / domain / infra / web` 四层按子域镜像；`*Tables.kt` 与行 POJO 收 `domain/table/`，`*Repository*.kt` 收 `domain/repository/`，映射器收各层根 `mapper/`；域内不建 `common/` 杂物包；单测树同步镜像。展开权威 = `包结构规范.md`。
6. **Kotlin 禁止全限定类名**：先 import 再用短名；冲突用别名 import（生成 wire DTO 侧 `Mdl*` / `Wire*`，契约/core 侧 `Domain*`）。执行器 = `./gradlew fqnCheck`（`tools/fix-kotlin-fqn.py --check`，随各模块 `check` 链）；确要保留的点号链进 `config/fqn/allowlist.txt` 逐条写理由，棘轮同 500 行预算门禁——清单里失效的条目也红。
7. **Exposed 纪律**：仅作运行时映射 / 查询 DSL，禁运行期建表；平台自有表变迁 = **Liquibase 只作 DDL 执行器**（2026-12-11 裁定，取代 Exposed Migrations diff + 自建薄 runner；取舍、实测与旧库接管 = `specs/architecture/liquibase-cutover.md`）——Kotlin `Table` 仍是 schema 唯一权威源，`V*.sql` 原文人工审核入库，`db.changelog-master.yaml` 逐条 `sqlFile` 登记且 changelog 内**零 DDL**；历史表 `kx_database_changelog` + 锁表、顺序 / 校验和 / 幂等 / contexts 全归 Liquibase；回滚 SQL 随迁移人工归档不自动执行；更新走乐观锁 CAS；平台自有表时间列一律 `timestamptz`（D42：naive TIMESTAMP 实测差 8h）。新脚本 = 一加文件 + 一登记同批提交，漏登记与形状漂移由 `LiquibaseChangelogGuardTest` 机器拦。
8. **前端**：表单状态机 = TanStack Form（不引 Redux/Zustand）；样式只用 StyleX 原子样式（token 唯一出处 = `UI风格与布局规范.md` §1 + `packages/ui/src/tokens.css`）；路由代码式集中（单点 `routes.tsx`）；服务端状态走 TanStack Query；**基础组件统一从 `@kortex/ui` 来**——裸 `button/input/select/textarea/a`、裸 `table`、可点击静态元素只允许出现在 `packages/ui/src` 内部（无存量豁免）。
9. **表达式单栈 QuickJS（D2）**：表单校验 / 计算 / 默认值与流程网关条件同栈，服务端 QuickJS 沙箱求值，不下放前端；一套超时 / 配额 / 异常隔离机制。
10. **引用方向单向 = 文档 → 代码**：代码侧（注释 / KDoc / 测试名 / 日志与异常文案 / `openapi` 的 `description`·`summary`）**不引用文档**——不写文档标题、`docs/**` 路径、`§` 章节号、`测试用例-*.md`、`AGENTS.md` 或任何 `*.md` 文件名。代码是唯一真相：注释只讲**为什么**与**口径本身**（写「全局口径 F-2」「异常上报 10100 状态流转段」这类业务口径名，不写「某档 §三」）；要指向实现就指类型 / 函数名或 `file:line`。文档侧可以（且应当）引代码，反向引用即成双向循环，文档一改代码就集体过期。例外：原仓 / 参考仓的 `file:line` 锚与裁定编号（R / D / FL / T / M0x、F-M0x-xx、BF-*、C-1·E-1·F-2 口径 ID）——它们指向代码位置或裁定，不是文档引用。
11. **项目名写法 = Kortex**：注释、文档性文字、契约 `info.title`、构建描述一律写 **Kortex**（对照「原仓 / 参考仓 / 旧仓」时写「本仓」，不写 `Kortex2`）。`Kortex2` 只保留在运行标识与品牌文案里：启动类 `Kortex2Application`、`apps/web/index.html` 的 `<title>` 与 `packages/i18n` 的 `APP_TITLE` 文案、以及与之配对的 `tools/verify-web-build.mjs` 品牌锚——这几处同属运维 / 产物口径，改名须一整批联动并过 `pnpm smoke:web`，不夹带在注释改名里。Gradle `rootProject.name` 与 `spring.application.name` 已按项目名裁定改为 `Kortex`。

## 设计模式（代码级定式）

横切面已落 `kortex-common`（改横切面即改此模块，不动各域）；域内定式随落码沿用。

| 定式                      | 落点                                                                                   | 要点                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                         |
| ------------------------- | -------------------------------------------------------------------------------------- | ---------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| 统一响应信封              | `common` `api/ApiEnvelope` + `web/EnvelopeKotlinSerializationHttpMessageConverter`     | `{code, message, data, traceId, messageKey}`；spec 不逐端点包裹；成功由 converter 统一包装，已是信封原样透传，非 JSON 不包装；以运行时类型自构 serializer 编码。                                                                                                                                                                                                                                                                                                                                                             |
| 全局异常收口              | `common` `web/GlobalExceptionHandler`                                                  | 全部错误同构信封 + `messageKey`；占位端点抛 `KortexException(50101)`，不落 50001 假象；handler 返回类型须显式带泛型实参。                                                                                                                                                                                                                                                                                                                                                                                                    |
| 错误码段位                | `common` `api/ErrorCodes`                                                              | 五位 = 三位 HTTP 状态 + 段内序号；新码先查 `错误码占用表.md` 再取号。                                                                                                                                                                                                                                                                                                                                                                                                                                                        |
| 单例 Json + MVC 装配      | `common` `json/KJson` + `web/KortexWebConfiguration`                                   | 全仓唯一 `Json`；HTTP 面与 JSONB 列解码共用；平台包控制器统一挂 `/api` 前缀。                                                                                                                                                                                                                                                                                                                                                                                                                                                |
| 表组合                    | `common` `db/AuditColumns`                                                             | 审计四件套接口混入平台自有表；时间列恒 `timestamptz` + `OffsetDateTime` 载体（D42）。                                                                                                                                                                                                                                                                                                                                                                                                                                        |
| 表变迁执行器              | `kortex-app` `assembly/migration/` + `migrations/db.changelog-master.yaml`             | Liquibase 逐条 `sqlFile` 登记人工审核过的 `V*.sql`（`splitStatements: false` 护 `DO $$` 块 / `encoding: UTF-8` / `relativeToChangelogFile: true`）；顺序 / 校验和 / 锁 / 幂等归它；dev 种子段挂 `context: dev-seed`，缺省 profile 用非空哨兵 `platform`（contexts 留空 = 不过滤 ⇒ 种子会进生产）。存量旧库首启由 `LiquibaseLegacyHistoryConfiguration` 在 update 前用独立连接跑基线归一，零手工接管。                                                                                                                        |
| Table + Row 载体          | 域 `domain/table/*Tables.kt`                                                           | `Table` 仅运行时映射声明（禁 `SchemaUtils`）；行 POJO `*Row` 为纯数据，唯一持久化接触点 = 伴生 `of(ResultRow)`；索引在 `init` 显式命名。                                                                                                                                                                                                                                                                                                                                                                                     |
| Repository + 事务         | 域 `domain/repository/`                                                                | 仓不发起新事务，`@Transactional` 声明在 core 服务层；读恒过滤逻辑删除位；更新走乐观锁 CAS（`version_no`）。                                                                                                                                                                                                                                                                                                                                                                                                                  |
| Spring 织入宿主（Kotlin） | 根 `build.gradle.kts` 的 allopen 白名单 + `kortex-app` arch `SpringProxyReadinessTest` | Kotlin 类与成员缺省 final，两半各炸一次：**类 final** ⇒ CGLIB 子类建不出来，装配期即 `Cannot subclass final class`；**成员 final** ⇒ 子类建得出来但那方法覆写不了，Advice **静默不织入**、方法体跑在 objenesis 造的零字段代理上（运行期 NPE，门禁与启动自检都看不见）。`kotlin.spring` 只开放**带 stereotype** 的类；`@Bean` 手工登记的类须自带**类级** `@Transactional`/`@Cacheable`/`@Async` 触发 allopen——插件不认方法级注解。白名单 = `uwoc-grid` / `uwoc-workforce` / `uwoc-config`；`kortex-*` 未开 = 有意的范围决定。 |
| 分层调用                  | `web → core → domain` 单向                                                             | web 实现生成接口、`mapper/` 收口 DTO；core 编排事务与入参钳制（page ≥ 1、size 1..200）；infra 承载出站技术细节。                                                                                                                                                                                                                                                                                                                                                                                                             |
| 组件注册表（D20）         | `kx_form_widget` + 域 core `WidgetRegistry`                                            | widget 权威源；三来源；dataType 封闭集；默认组件全表唯一。                                                                                                                                                                                                                                                                                                                                                                                                                                                                   |
| 前端注册表 / 管线         | `form-runtime` `registry/`、`condition/`、`pipeline/`                                  | 字段渲染注册表 + 联动条件求值 + mask/sanitize/normalize 顺序管线。                                                                                                                                                                                                                                                                                                                                                                                                                                                           |

## 架构优化（相对原仓的已定改良）

| 面          | 原仓                                           | Kortex 核心                                                                                                             | 理由 / 代价                                                                                                                                                                                                         |
| ----------- | ---------------------------------------------- | ----------------------------------------------------------------------------------------------------------------------- | ------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| schema 迁移 | Liquibase（compiled changelog 与实体两套定义） | Kotlin `Table` 唯一权威源 + 人工审核的 `V*.sql` 原文，**Liquibase 只作执行器**（changelog 逐条登记 SQL 文件、内零 DDL） | 既消 changelog 双源（SQL 原文即权威）又拿回执行器 / 历史表 / 锁 / contexts；代价 = 无自动回滚、PG 列类型漏检须人工核对（2026-11-05 换自研 runner、2026-12-11 换回的账见 `specs/architecture/liquibase-cutover.md`） |
| JSON 序列化 | Jackson                                        | kotlinx.serialization 全仓统一（KJson 三开关）                                                                          | 与 Kotlin 类型 / 空安全一致、多态显式；代价 = 未知键默认抛错与 converter 泛型擦除，已定式收口                                                                                                                       |
| 依赖管理    | dependency-management 插件 + bom strictly      | 纯 `platform()`：`kortex-bom` + boot BOM，版本唯一出处 `gradle/libs.versions.toml`                                      | 冲突消解自动取高版；代价 = 上抬组合放弃原仓实测背书（重验项见技术栈）                                                                                                                                               |
| 可复现构建  | 未钉 toolchain                                 | `jvmToolchain(25)` 集中声明 + foojay resolver                                                                           | 本机与 CI 同源 JDK 25；CI 无 JDK 自动下载兜底                                                                                                                                                                       |

## UWOC 业务层隔离规则（硬约束）

**目标**：Kortex 核心可独立演进、可整体替换；UWOC 业务改动不外溢。

### 包与模块

- 包根唯一：Kortex = `dev.yidafu.kortex.*`，UWOC = `com.hzwaterit.uwoc.*`。**一个源文件只属于一个包根**；Kortex 文件禁止 import UWOC，UWOC 文件可 import Kortex。
- 模块命名：`modules/uwoc-<域>` / Gradle `:uwoc-<域>` / 包 `com.hzwaterit.uwoc.<域>`，在 `settings.gradle.kts` 显式注册。业务域按 grid-service 的域边界切（工单 / 网格 / 热线 / 抄表 / 巡检 / 计漏 / 一网统管 …），不按技术层切。
- `uwoc-common` 只放 UWOC 共享内核（业务枚举 / 公共 DTO / 公共校验），不放 Kortex 横切面；Kortex 横切面继续留在 `kortex-common`。UWOC 契约生成物单独收口（模块名随首批落地登记，**禁止混入 `kortex-api`**）。
- 新模块沿用 `web / core / domain / infra` 四层（权威 = `包结构规范.md`）与单测树镜像；业务逻辑不得塞进 `kortex-app`。唯一按外部系统切子包的模块 = `uwoc-intranet`（`intranet.base` / `intranet.auth`）——它无自有聚合与持久化，不套四层。

### 依赖

- `uwoc-*` 编译期依赖白名单 = `kortex-api` / `kortex-common` / 同层 `uwoc-common` / UWOC 契约生成模块；需要 Kortex 领域能力时，在 `kortex-api` 增端口（additive）或由 `kortex-app` 注入，**不直接 import `kortex-design` / `kortex-runtime` / `kortex-flow` 等域模块**。
- `kortex-*` 域模块的依赖中不得出现 `uwoc-*`；`kortex-app` 是唯一可同时依赖两层的组装根，只允许「登记依赖 + 包扫描 / 装配入口」，不 import UWOC 业务类型、不夹带业务逻辑。
- **依赖白名单唯一例外 = `uwoc-intranet`**（2026-12-08）：额外允许 Spring Cloud（OpenFeign + LoadBalancer，仅编译期；服务发现由装配根的 nacos starter 在运行期供给）+ 两个公司 jar（`isTransitive = false`）+ 其运行时补件（hutool-core/crypto、bcprov、三件 Jackson 数据类型模块、commons-lang3）。此扩容只此一模块，不得外溢——其余 `uwoc-*` 或任何 `kortex-*` 出现公司 SDK 类型 / Feign 即 ArchUnit 红。
- 跨层协作：UWOC core 调 Kortex 走 `kortex-api` 端口（接口 + DTO）；Kortex 通知 UWOC 走出箱事件 / 端口，不反向依赖。

### 契约

- UWOC 接口同样 spec-first：新增 `openapi/uwoc-*.yaml`（按域拆），纳入 `contract:gen` / `contract:check` / `contract:breaking`；生成物与手写端口分目录，不混进 Kortex 的 `kortex-api` 手写包；契约模块命名随首批落地登记。
- 既有 Kortex spec 只允许**新增**可选字段 / 新端点；不得为 UWOC 需求改既有字段语义或删改端点。破坏性变更按门禁流程走并重钉 `contract-baseline`。

### 数据

- UWOC 自有表独立命名空间，不在 `kx_` 前缀下混建；表结构变更与 Kortex 段同一条 Liquibase 链（同一份 `db.changelog-master.yaml` 登记、同一张历史表 `kx_database_changelog`），使用独立号段（上游已用 `V200/V201/V202/V206`，本检出无该段），**禁止改写已应用的 Kortex 迁移脚本**。
- 读写 Kortex 表只经 Kortex 端口 / 服务；不得直接引用 Kortex 的 `domain/table` / `domain/repository`，也不得跨层 join Kortex 表（确有需要时在 Kortex 侧加只读端口）。

### 构建与门禁

- `uwoc-*` 与 Kortex 同构建、同门禁：`./gradlew build`（编译 + ktlint + detekt + 单测 / IT）、ArchUnit 包依赖方向 + 500 行预算、kover 钉版；新增模块须在 `pnpm kover:ratchet` 的 `BASELINE` 登记，否则棘轮红。
- 触及 `dev.yidafu.kortex` / `kortex-*` 的提交必须在说明中标注 `core change` + 原因 + 回归范围；能用新增端口 / 装配解决的不改核心实现。

### 前端

- `apps/web` = Kortex 平台前端；`uwoc-frontend` = 大工单中心产品前端（仓外）。本仓不新增 Vue、不把 `uwoc-frontend` 作为子目录 / submodule 引入，也不在 `apps/web` 里实现 UWOC 产品页面。

## 模块解耦与替换边界

模块之间一律解耦，以「方便替换」为设计约束；新增模块 / 依赖边按本节核对：

- **依赖方向单向无环**：`kortex-app（组装根）→ {kortex-* 域模块, uwoc-* 业务模块} → {kortex-api, kortex-common}`；域模块 / 业务模块之间零横向依赖（UWOC 同层仅允许依赖 `uwoc-common` 与契约生成模块）；common / api 不反向依赖任何域或业务模块；`kortex-bom` 只出版本约束无代码。
- **域间零依赖**：Kortex 域模块之间禁止编译期依赖；跨域协作走 `kortex-api` 契约接口或 app 组装层编排。
- **UWOC 层**：`uwoc-*` 是 Kortex 之上的业务层，依赖白名单 = `kortex-api` / `kortex-common` / `uwoc-common` / UWOC 契约生成模块（唯一例外 = `uwoc-intranet` 额外依赖 Spring Cloud + 公司 SDK，见「UWOC 隔离规则 · 依赖」）；Kortex 域模块不依赖 UWOC；`kortex-app` 是唯一同时装配两层的组装根。UWOC 模块整体可替换，稳定面 = 契约 + core 服务 + 自有迁移。
- **shared kernel 纪律**：`kortex-common` 只放平台横切面（信封 / 异常 / Json / 审计列 / 迁移 / MVC 装配 / actor / crypto），域业务类型禁止进 common；膨胀时按面拆分，仍守方向规则。
- **替换边界 = 各自稳定面**：前后端之间 = openapi 契约（`kortex-api` 生成物）；域实现 = 模块整体替换，稳定面 = 生成接口实现 + core 服务 + 迁移脚本；持久化栈 = 联动替换 `common.db` + `domain/table` + `domain/repository` + 迁移链路（`*Row` 纯数据存活，core/web 不动）。
- **前端同理**：form-designer / form-runtime 互不依赖，共享面收敛在 api-client / ui / i18n；form-runtime 依赖白名单 = api-client / i18n / test-utils / ui（2026-12-06 起含 ui，视觉基线单源），form-designer 在 form-runtime 之上，bpmn 只依赖 i18n。

## 工程陷阱（实证，勿凭印象推翻）

**契约与序列化**

- openapi-generator kotlin-spring 7.25 **无视** `serializationLibrary=kotlinx_serialization`：落地 = `additionalModelTypeAnnotations=@kotlinx.serialization.Serializable`（值须带 `@`）+ jackson-annotations compileOnly；`typeMappings` / `importMappings` 值必须短名，否则生成畸形类名（如 `KotlinxdatetimeInstant`）。
- **枚举 wire 值**：生成器只出 Jackson 注解，kotlinx 按**常量名**收发；契约值小写（`varchar`）而常量名大写（`VARCHAR`）会 40001 / 前端静默失效。落地 = 生成后统一补 `@Serializable` + 常量级 `@SerialName(<@JsonValue 值>)`（`annotateEnumWireValues`，形态不匹配即构建失败），存量已在合并迁移中按终态出数。`@RequestParam`/`@PathVariable` 枚举走 Spring `StringToEnum`（按常量名，不经 kotlinx）。
- **时间载体** = `kotlinx.datetime.Instant`（无 java.time 内置 serializer；0.7+ 无 java 互转，走 `Instant.fromEpochMilliseconds`）。
- **信封不能走 `ResponseEnvelopeAdvice`**：Spring 按方法声明返回类型选 serializer，advice 换体会 CCE；落地 = 自研 converter + `ServerHttpMessageConvertersCustomizer`。Spring 7 泛型 converter 构造器须显式传媒体类型，否则启动炸。
- **Jackson 可彻底移除**（app 全配置面排除 starter-jackson / spring-boot-jackson）；但 **actuator 无 Jackson 不可用**（HealthComponent 非 `@Serializable` → 500），观测面用自研 `/api/health`。
- **Boot 4.1**：`TestRestTemplate` 迁 `spring-boot-resttestclient` 且不随 `@SpringBootTest` 自动装配——IT 用 `RestClient` + `@LocalServerPort`；converter 定制通道在独立模块。
- **kotlinx 严格语义**：未知键默认抛错（与 Jackson 相反）；`encodeDefaults=false`，DTO 默认值 ↔ OpenAPI optional 须进契约样例回归。

**后端运行时**

- **Exposed 1.6**：`eq/and/less` 收敛为 `org.jetbrains.exposed.v1.core` 顶层函数；`update({ 条件 }) {}` 首参是条件 lambda；CAS 增量 = 读后写（`it[versionNo] = expected + 1`）；starter 只暴露 `SpringTransactionManager` + `DatabaseInitializer`，**无裸 `Database` bean**。
- **表变迁实测坑（Liquibase 时代，2026-12-11）**：`splitStatements` 缺省按 `;` 拆句，会把 `DO $$ … $$ END;` 从中间截断 ⇒ 每段 `sqlFile` 显式 `splitStatements: false`；执行器是 prepared statement，SQL 里 jsonb 的 `?` 算子被判成参数占位符（「未设定参数值 1」/ `syntax error at or near "$1"`）⇒ 判键一律写 `jsonb_exists(x, 'k')`；`contexts` 留空 = **不过滤**（dev 种子段会进生产），缺省 profile 因此写非空哨兵 `platform`；Liquibase 开跑时把历史表一次性读入内存，**同一趟内写入的行对本趟不可见** ⇒ 旧库归一必须趟外用独立连接跑；`Liquibase.close()` 连带关掉它拿到的那条 JDBC 连接（复用同一条连接做后续清场即「This connection has been closed」）；5.0.4 历史表列名 `context`→**`contexts`**，`exectype` / `deployment_id` 是 `VARCHAR(10)`（哨兵词要短）。
- **Exposed DSL 无事务上下文**：裸读路径会 50001，读也用 `tx.inTransaction { }` 包裹（web 层实证）。
- **quickjs-kt 1.0.15** 按 coroutines 1.11 编译，运行时 coroutines 必须 ≥1.11，否则 `NoSuchMethodError`。
- **Kotlin 陷阱**：块注释可嵌套（注释里写 `migrations/*.sql` 会吞到 EOF；**KDoc 里写「只挂 `/api/*`」同样中招**——`/*` 直接开新注释层，把类体一起吞掉，报的是 `Missing '}` + `Unclosed comment` 这种看不出根因的错，注释里一律写「`/api` 前缀」）；byte→hex 必须 `(it.toInt() and 0xFF).toString(16).padStart(2, '0')`；`NotImplementedError` 是 `Error` 不是 `Exception`（占位抛 `KortexException(50101)`）；`?: Nothing 函数` 会编出不可达合成臂（改 `?: throw fn()`）。
- **公司 SDK 的 `catch (Exception)` 拦不住缺类的 `LinkageError`**（2026-12-08 登录态批实证）：`UserUtils.getUser(false)` 内部 try/catch 只捕 `Exception`，公司 jar 以 `isTransitive = false` 引入时缺 hutool / BC / Jackson 数据类型模块会以 `NoClassDefFoundError` / `ExceptionInInitializerError` 直穿到调用方。落地口径：解析面对 `LinkageError` 单独 catch，**降级到令牌路线 + 一次性 ERROR 日志**（不冒充「未登录」、也不 500 打死业务），并配 `AuthRuntimeReadinessCheck` 启动期主动 touch 这些依赖面。
- **公司 Feign `fallbackFactory` 把上游故障伪装成「成功但无数据」**（2026-12-09 部门树批读 jar 源码实证）：`UserFactory` / `DepartmentFactory` 的**每个**方法失败时都 `return ResultUtils.success()` = code 200 + `data == null`，与「权威查无」信封完全同形、零日志。它只在 Feign 走熔断通道时才生效（`feign.circuitbreaker.enabled=true` **且**容器有 `CircuitBreakerFactory`；本仓两者缺省都不成立，全仓 grep 无 resilience4j / sentinel，`runtimeClasspath` 亦无 ⇒ 目前惰性）。落地 = ① 适配器把 `data == null` 判 50301 而非空集；② `BaseServiceChannelEnabledTest` 机器钉住该属性不为 true（开熔断 = 先让公司把 fallback 改成错误信封）。**别把公司 `Result` 的 `data == null` 当「查无」直接吞。**
- **`isTransitive = false` 会让公司 Feign 接口连代理都建不出来**（同批实证，报错误导性极强）：`DepartmentClient.page(@SpringQueryMap DepartmentQuery)` 的参数经公司 `BaseQuery` 在**方法签名**里引用 MyBatis-Flex `QueryChain` / `QueryWrapper`，切断传递面后 `SpringMvcContract` 解析该接口即抛 `NoClassDefFoundError: com/mybatisflex/core/query/QueryChain`——发生在**建 bean 期**（`FactoryBean threw exception on object creation`），堆栈不指向缺失的依赖，只指向被注册的那个类。接入任何公司 client 前先读它**全部方法参数类型**的传递面；带 ORM 查询基类的接口一律自写窄接口（本仓 = `UwocDepartmentTreeClient`，只声明要用的那一面、不挂 `fallbackFactory`、CRUD 面在编译面上就不存在）。
- **公司工具类靠静态自举实例工作，禁扫描下必须显式 `@Bean` 登记**：`EnvironmentUtils` 是 `@Component` + `@PostConstruct` 把 `instance` 赋给自己，`getActive()` 读它——不登记 bean 就 NPE，而这个 NPE 恰被公司自己的 try/catch 吞成「未登录」→ **全站静默匿名、零日志**。同类坑：`UserUtils` / `HeaderUtils` / `HttpServletUtils` 从 Spring `RequestContextHolder` 取请求，**不看过滤器入参**；我们的身份过滤器 order 在 Boot `RequestContextFilter`（-105）之前，调公司 API 前必须自己 bind/restore `ServletRequestAttributes`（`CompanyLoginUserResolver.withRequestContext`）。
- **公司 `EnvironmentUtils.getActive()` 缺省值是 `dev`**（`@Value("${spring.profiles.active:dev}")`）：`dev` profile 下公司走令牌路线（问 base-service），非 dev 才走网关头 SM4 路线。本仓不另造 mode 开关（承 grid-service 口径），故 **profile 名本身就是路线开关**——起服选错 profile = 走错路线，启动自检 `AuthRuntimeReadinessCheck` 会把「dev 但没有 UserClient bean」这类错配直接变成启动失败。
- **迁移链号段与历史表**：链已按**空库重建口径**合并（2026-12-11 上游同步批）：旧 V1–V33 收起为 V1–V10 + V900/V901 = 12 段，产物内零非注释 ALTER；**旧库不能直接升**——应用过旧链（旧文件名 + 旧 checksum）的库必须 drop 重建，旧链遗留行（`V13__*` 这类）刻意不被切换期基线承认。换到 Liquibase 后新库历史表 = `kx_database_changelog`：缺省 profile **10 行** EXECUTED、开 `dev-seed` **12 行**（断言见 `LiquibaseMigrationIT` / `DevSeedBootIT`）；存量旧库首启由基线把旧 runner 的 `kx_migration_history` 归一成 12 行（`md5sum` 留空 = 不比校验和、`deployment_id='baseline'` 可事后分辨归一行），旧表保留不删——审计留痕兼「这库切换前迁过」的探测位。接管口径与验库 SQL = `specs/architecture/liquibase-cutover.md`。

**前端与门禁**

- **TypeScript 双轨**：根 devDep `typescript=5.9.3` 供 openapi-typescript（TS7 下 `ts.factory` 崩），各包用 TS7；JSX 文件必须 `.tsx`。
- **vite preview** 缺省绑 IPv6 `::1`（127.0.0.1 恒拒连）→ `--host 127.0.0.1`；vite 8 从 package.json `bin` 动态解析直启 node，避免 pnpm exec 中间进程孤儿化占端口。
- **contract:gen 生成物与 oxfmt 冲突**：`packages/api-client/src/gen/**` 必须排除 oxfmt，否则两门禁永远一红一绿。
- **kover 陷阱**：`koverVerify` 可能消费陈旧 `report.xml`；解析用 `root.findall('counter')`（`iter` 双计）且属性是 `missed/covered`；`useJacoco()` 下「结构不可达防御臂」也算缺口——直调或摘除，别留防御死臂。
- **StyleX**：`stylex.create` 内跨文件常量只认 `*.stylex` 主题文件——组件样式一律字面量内联；oxlint react 插件 `set-state-in-effect` / `immutability` 是硬错。
- **detekt 的真口径 = `detektMain` / `detektTest`，单跑 `:m:detekt` 是假绿**（2026-12-08 实证）：detekt 2.0 下 plain `detekt` 任务无默认源集（根 `build.gradle.kts` 注释早写明，但跑起来照样 BUILD SUCCESSFUL），且带类型解析的规则（`UseCheckOrError`、`MemberNameEqualsClassName` …）只有类型解析版报得出来——本批 `AuthRuntimeReadinessCheck`（2 条）+ `CompanyAuthWiring`（1 条）就是这么漏过去、直到 `./gradlew build` 才红。模块级快跑口径 = `:m:detektMain :m:detektTest :m:ktlintCheck`（`check`/`build` 才含前者）。
- **冒烟与 bootRun 互斥**：冒烟只豁免后端未起的 502/503/504；后端在线且缺 `X-Actor-Id` 时 401 会让 smoke 红。跑 `pnpm gate` / `smoke:web` 前先停 `bootRun`；改了后端代码必须重启在服进程（否则陈旧 JVM 报 `NoClassDefFoundError` 50001）。

**环境**

- Testcontainers 用 podman：`podman machine start` + `DOCKER_HOST` + `TESTCONTAINERS_RYUK_DISABLED=true`；PG 镜像经 `docker.m.daocloud.io/library/postgres:19-alpine` 拉取后 `podman tag` 短名（19 GA 前用 `18-alpine` 占位）。
- **Windows 上的 podman 接入口径**（2026-12-08 本机实证，IT 全链跑通）：`podman.exe` 装在 `%LOCALAPPDATA%\Programs\Podman` 且**不在 PATH**（须手工补 PATH）；`DOCKER_HOST` 只能用命名管道 `npipe:////./pipe/podman-machine-default`——`podman machine inspect` 给的 `PodmanSocket.Path` 是 `%TEMP%` 下的 `.sock`，Testcontainers 打不开；机器上同时装了 Docker Desktop 也**别用** `npipe:////./pipe/docker_engine`（本机 daemon 起不来，管道是死的）。镜像 tag 要打两个名字：`postgres:19-alpine` 与 `docker.io/library/postgres:19-alpine`（podman 把短名归一到 `localhost/…`，Testcontainers 按 docker.io 全名找本地镜像会落空去直连 Docker Hub）。
- **`org.gradle.parallel=true` + 多模块并发 Testcontainers 会出假红**（2026-12-08 实证，同机 `--max-workers=1` 复跑即绿）：全量 `build` 并发跑到 5 模块同时起容器时翻过两条——`DispatchDomainIT`「geo 三资产…」（`matchByAdminCode` 区划码**等长并列**时取「首现序」，而仓查询无 `ORDER BY` → 并行扫描 / 堆序变了就换命中行）与 `FlowConcurrencyIT` fork-join 用例（计时敏感）。口径：本机跑全量后端门禁带 `--max-workers=1`；两条用例的根因（并列裁决不确定 / 计时断言）另挂账，不得当作「我们的改动坏了」也不要靠重跑碰运气当绿灯。
- 宿主 `SERVER__PORT` 会经 Spring relaxed binding 覆盖 `server.port`；`HTTP(S)_PROXY` 指向本地代理时本机探测回 502 → 跑 E2E / bootRun 前 unset 或显式指定端口，curl 加 `--noproxy '*'`。
- 文档站：`dev` 与 `build` 互斥（共用 `.docusaurus`）；config / 依赖变更先 `docusaurus clear`；跨构建须重启 `serve`；Docusaurus 剥数字前缀（已钉 `numberPrefixParser: false`）且 `_` 前缀永不注册，站内引用仓内文件一律写纯文本不写链接。
- Windows 宿主跑后端门禁的三处实证坑：① ArchUnit 反查源码用 `Path.toString()` 出反斜杠，与正斜杠写的键 / 例外清单永不相交 ⇒ `SourceFileLineBudgetTest` 覆盖面归零误红（2026-12-08 已统一 `replace('\\','/')` 口径修正）；② Docker Desktop 可能「装了但起不来」（`docker version` 报 unable to start），此时 Testcontainers IT 全族不可跑，只能跑单测面——如实标注未执行，不得冒称全链绿；③ PowerShell 读中文文件出乱码（用文件读工具而非 `Get-Content`），递归目录扫描易超时（用 glob / grep 工具）；④ PowerShell `-replace` **默认大小写不敏感**（`-replace 'Hr([A-Z])'` 连 `thread` / `throw` / `chromium` 一起改，实测损坏 26 文件）——批量重命名一律 `-creplace`，写回用 `[System.IO.File]::WriteAllText` + `UTF8Encoding($false)`（PS 5.1 无 `utf8NoBOM`），改完必查 `git diff` 并以 `git checkout -- .` 还原到已提交态重来。
- Windows 宿主前端链的四处实证坑（2026-12-08 实测）：① `pnpm install` 直跑反复 `EPERM: operation not permitted, symlink`（未开开发者模式不能建符号链接）⇒ **`pnpm install --node-linker=hoisted` 可通**（601 包 37s，不改仓库配置、不入库 `.npmrc`）；② `PATH` 上的 `bash` 是 **WSL bash**（`/home/...` + `/mnt/c/...`），而 worktree 的 `.git` 指针文件写的是 Windows 绝对路径 ⇒ WSL git 认不出 worktree（`main` 都解析不了），要跑 shell 门禁要么 `export GIT_DIR=/mnt/d/gitlab/Kortex/.git GIT_WORK_TREE=<worktree>` 指主库公共目录，要么直调 Git Bash `C:\Program Files\Git\bin\bash.exe`；③ `.sh` 文件在 `core.autocrlf=true` 的 Windows 检出里变 CRLF ⇒ `set -euo pipefail` 报 `set: pipefail: invalid option name`，`pnpm contract:gen` / `contract:breaking` 恒红——已用根 `.gitattributes` 钉 `*.sh text eol=lf`（新检出须删除文件重新 checkout 才生效）；④ **`pnpm test` 与全量 Gradle 并发跑会出「无失败块的假红」**——
  实证：`pnpm test` 退出码非零、日志里没有任何失败块（8 个包逐包单跑全部 exit 0，随后整跑两次 109 文件 / 929
  用例全绿）⇒ 串行跑（FE 门禁与全量 Gradle 不同时开），且**别按首跑的红色退出码下结论**，先复跑定位到具体包。
- **Windows 版 oasdiff 解析 git ref 里的路径用反斜杠**（`main:openapi\common.yaml`）⇒ 载 base spec 时报 `path 'openapi\common.yaml' exists on disk, but not in 'main'`，六个域误判 BREAKING。用 **Linux 版 oasdiff**（WSL 内 `~/.local/bin`）+ 上面的 `GIT_DIR` 口径即绿；CI 在 Ubuntu 上跑不受影响。
- 原仓 `CODE_STATUS*.md` 是巨型状态快照，不是文档，勿当权威读。
- **内网接入面坐标与 JSON 边界**：Boot 4.1 上的可用组合 = `spring-cloud-dependencies:2025.1.5` + `spring-cloud-alibaba-dependencies:2025.1.0.0`（解出 nacos-client 3.1.1 / spring-cloud-openfeign-core 5.0.4 / feign-core 13.6.1 / loadbalancer 5.0.5）。Jackson 2 随 nacos-client 与 Feign **自然进入且无需排除**（`exclude(group = "com.fasterxml.jackson")` 这种写法压根匹配不到 `com.fasterxml.jackson.core`）；真正要守的是 Boot 的两个 Jackson **MVC** 模块继续排除，否则 Spring 7 的 `MappingJackson2HttpMessageConverter` 会挤掉 kotlinx 转换器面。
- **nacos-client 3.x 独立查询客户端的命名空间键**：naming 读 `namespace`、config 读 `namespaceId`，只设后者会让查询落 `public` 返回空列表（实证：注册明明成功，探针 `getAllInstances` 恒空）。临时实例注册后须等首个心跳（5s）才转 healthy，断言「在册」用 `healthyOnly=false` + 短轮询。
- **nacos starter 在类路径 = 默认 profile 会主动连 Nacos 并把启动打死**（2026-12-07 实证回归）：只把 `spring.config.import` 关进 profile **不够**——① nacos-config 有启动期 `spring.config.import` 强制检查，② nacos-discovery 的服务自动注册 `@ConditionalOnMissingProperty` 默认开，WebServer 一起来就按缺省 `127.0.0.1:8848` 注册，连不上即 `failFast` → `Failed to start bean 'webServerStartStop'`。缺省 profile 必须显式关三处：`spring.cloud.nacos.config.import-check.enabled=false`、`spring.cloud.nacos.discovery.enabled=false`、`spring.cloud.service-registry.auto-registration.enabled=false`（`application.yaml`，nacos profile 逐项显式打开）。**且 `@SpringBootTest(webEnvironment=NONE)` 看不见这类崩溃**（注册挂在 WebServer 启动事件上）——「缺省 profile 零 Nacos」的门控用例必须用 `RANDOM_PORT`，光看 bean 不存在也不够（`BaseServiceChannelDisabledByDefaultTest` 已钉住）。
- **nacos-client 日志目录 = `JM.LOG.PATH`**（默认 `${user.home}/logs/nacos`）：HOME 不可写的运行环境须显式指到可写目录，否则每 5s 刷 `ResilientFileOutputStream ... 拒绝访问` 的 ERROR（不影响功能，但淹日志）。
- **Windows 路径分隔符是门禁的真雷**（本机已修，写新门禁照此）：路径判断一律 `invariantSeparatorsPath`、索引键一律 POSIX `/`——`absolutePath.contains("/build/generated/")` 在 Windows 上让 ktlint/detekt 的生成码排除完全失效，`Path.toString()` 直取当键让 500 行预算门禁只解析到 0 个文件。
- **Gradle 任务 UP-TO-DATE 会掩盖排除逻辑变更**：`exclude { }` 的 lambda 不是任务输入，改完须 `--rerun-tasks` 才见效（实证：改完仍红、强制重跑即绿）。`-Dfile.encoding` 在 Windows 缺省 GBK，会把 openapi 的中文描述生成成乱码 KDoc，已钉在 `gradle.properties`。
- **dev PG 实测 14.16**（文档钉 PG 19）：V1–V28 共 24 个迁移脚本在 14 上全部应用通过、起服与读写正常；这是「低版本可用」的证据，不等于按 19 背书，反之亦然。
- **公司 jar 的 `isTransitive = false` 代价 = 它用到的外部依赖必须逐件补**（2026-12-08 登录态批实测）：解析公司登录态要 `hutool-core` + `hutool-crypto` + `bcprov-jdk18on`（SM4 引擎在 BC provider）+ **三件 Jackson 数据类型模块**（`jackson-module-parameter-names` / `jackson-datatype-jdk8` / `jackson-datatype-jsr310`——公司 `JsonUtils.OBJECT_MAPPER` 的静态初始化直接注册它们）+ `commons-lang3`。少任何一件不是「静默返回 null」而是 `LinkageError` 直穿（见上条）；`AuthRuntimeReadinessCheck` 启动期把这几件各 touch 一遍，缺件从「运行期随机崩」变成「启动即失败并点名缺哪件」。
- **pwsh 的 `Get-Content -Raw` + `Set-Content -Encoding utf8` 会把中文写成乱码并加 BOM**（本机实证，两个测试文件被毁过一次）：改含中文的源文件一律用编辑工具的定向替换，**不要**让 PowerShell 往返读写；写新文件用文件写入工具（UTF-8 无 BOM）。

## 工作方式

- **先判层**：动代码前先确认改的是 Kortex 核心还是 UWOC 业务层；业务需求默认落 `com.hzwaterit.uwoc` / `modules/uwoc-*`，不改 `dev.yidafu.kortex` / `kortex-*`。
- **写 Kortex 核心代码**前先读原仓对应文件，行为对齐原实现；结构可清理优化，不必逐行照抄。
- **写 UWOC 业务代码**前先读 `grid-service/docs/工单核心业务逻辑/**` 与 `docs/工单业务流程/**` 对应类型档，行为对齐老项目；状态语义 / 派单与人员解析 / 删除链路 / 编号规则等业务口径不得凭空发明。
- **前端需求**一律落 `uwoc-frontend`（仓外）；本仓只交付 `openapi/` 契约与后端实现，不在 `apps/web` 里做大工单中心产品页面。
- **重写须先论证很大收益**（2026-11-05 裁定）：推倒重写前必须给出「重写相对增量修改收益很大」的明确论证；论证不足一律在现有基础上修改。默认增量，重写是例外。
- **本文件维护**：只记长期有效事实、裁定与当前状态指针；批次流水 / 逐批门禁数据写 `docs/design/archive/AGENTS-批次历史.md`，不在本文件堆叠；真实命令、目录结构、新裁定随变更及时更新。
