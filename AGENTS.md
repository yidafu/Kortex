# AGENTS.md — Kortex2

> 本文件只保留**长期有效**的工程事实、裁定与当前状态指针。批次流水与过程记录归档在 `docs/design/archive/AGENTS-批次历史.md`（本地归档，沿用该目录不入库的现状；原文亦可从旧版 `AGENTS.md` 的 git 历史取得）；新增批次写归档，不在本文件堆叠。

## 项目定位（先读）

Kortex2 是 Kortex（`/Users/yidafu/github/Kortex`，**只读参考仓，勿改动**）中**表单系统**的全栈重实现（绿地）。范围 = 表单子系统及其直接依赖面（后端 + 前端），不复制整个平台。原仓 2026-11-05 起废弃冻结，角色 = 行为基线 + 文档存档；Kortex2 为表单域唯一存续实现。

原系统「表单系统」的边界（对照取材时按此）：

| 层         | 落点                                       | 内容                                                                                                                                                                      |
| ---------- | ------------------------------------------ | ------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| 前端设计器 | `packages/form-designer`                   | canvas / widget-panel / property-panel（basic/options/validation/linkage/compute/agg/semantic/storage/default）/ schema / sql-keywords / agg-rules                        |
| 前端渲染器 | `packages/form-runtime`                    | renderer / fields / registry / condition / subtable / validate / json-schema / dict / mask / sanitize / pipeline / normalize                                              |
| 后端表单域 | `modules/kortex-design`（+ dict / wotype） | FormDef / FormField / FormLayout / FormVersion / FormPublish / WidgetRegistry；dict（FLAT/TREE：`kx_dict_type`/`kx_dict_item`）；wotype（三级树 + 业务号前缀 + 表单绑定） |
| 契约       | `openapi/*.yaml`                           | spec-first；前后端唯一接口来源                                                                                                                                            |
| 依赖包     | `packages/{api-client,ui,i18n,test-utils}` | 契约客户端 / StyleX 组件层 / 文案 / 测试装配                                                                                                                              |

**运行规模假设**（容量与裁剪的统一设计输入）：集团 1 万人、30+ 工单类型、活跃用户约 1,000；渠道多源（电话 / APP / API / IoT 告警 / 热线 / 轮询）。统计口径 = 部门（人员）× 日 × 工单类型；指标族 = 受理量、按时率、超时率、满意度、人员绩效（按时/超时权威 = SLA `conclusion` 词表）；双层实现 = 实时看板（聚合表/缓存）+ 月度离线批处理。

容量结论：日增 1–2 万单，告警风暴为峰值主源 → **创建面幂等必选**、告警去重窗口随压测定参；单 PG 单库 + `kortex-app` 模块化单体充裕，不做分库分表 / 多租户展开（`tenant_id` 仅预留）；看板聚合基数 = 部门 × 30+ 类型，日增低几百组，量级可控。

## 权威文档（改敏感区前必读）

**原仓**（只读）：

- `docs/design/tech/M03-表单设计器.md`、`M04-元数据与表结构治理.md`、`M05-节点表单绑定.md`、`M07-业务单据.md`（§12 自由表组）。
- `docs/decisions.md` — 表单相关关键决策：**D20**（组件类型注册表）、D34、D35、D40、D44。
- 原仓根 `AGENTS.md` 45KB，勿通读，按需 grep。

**本仓**（`docs/design/`）：

- `表单域核心设计.md` — 后端表单域 + form-runtime 设计权威：R1–R6 写接管、R11 工单状态机、R12 二开预留、R13 块模型、§5 dict/wotype。
- `流程引擎核心设计.md` — 自建 BPMN 引擎（FL0–FL9、T0/T1、差分门禁）；`流程域核心设计.md` — 域装配/契约/边界/二开。
- `表单设计器核心设计.md`（R14）；`流程表单设计核心设计.md`（R15，七步工作台）；`工单工作台读面核心设计.md`。
- 其余域：`分派域` / `SLA域` / `人员组织域` / `排班值班域` / `消息通知域` / `审计域` / `接入集成域` / `统计报表域` 核心设计。
- `包结构规范.md` — 模块 / 包 / 四层 / 命名 / 新结构准入；`UI风格与布局规范.md` — token 与布局唯一权威；`UI后台路由与页面布局方案.md`；`错误码占用表.md`。
- `数据模型与ER图.md` — 数据面横切权威：73 张平台自有表的分域 ER 图（Mermaid）+ 逻辑关系字典 + 链路数据契约 + 逐表逐列数据字典 + 迁移/未落表面；表结构变更须同步。
- `docs/rewrite-plan.md` — 里程碑与分期执行序权威（§4.8）；`docs/design/Kortex概要设计.md` — 汇编态读序入口。
- `docs/design/ui/**` — HTML 设计稿；站内引用一律 `pathname:///design-ui/...`。

## 技术栈

- **后端**：Kotlin 2.4.10 + JDK 25（LTS）+ Spring Boot 4.1（WebMVC）+ Exposed 1.6.1 + Exposed Migrations（`exposed-migration-core`/`-jdbc`，diff 生成 SQL + 自建薄 runner，取代 Liquibase）+ PostgreSQL 19 + Gradle 9.8.2。JSON = kotlinx.serialization 1.12.0（Jackson 从 app 全配置面排除；单例 `Json { ignoreUnknownKeys = true }`；`encodeDefaults`/`explicitNulls` 与 OpenAPI required/optional 对齐）。虚拟线程默认启用（`jvmToolchain(25)` 显式钉版 + `spring.threads.virtual.enabled=true`，禁 `--enable-preview`）。ktlint + detekt 双硬门禁，kover 按模块钉版。
- **前端**：React 19 + TypeScript 7 + Vite 8（rolldown/oxc）+ StyleX + Radix Primitives + TanStack Query/Router/Form/Table。React Compiler 启用（`oxc-transform-react` + `logDiagnostics`）；**禁手写 rolldown 分组**（原仓白屏事故），产物冒烟为唯一可信产物门禁。ArchUnitTS 9 条架构规则（radix 单点消费 / openapi-fetch 单门 / 包依赖方向白名单 / 页面边界 / 双面无环 / 基础组件单源三条）随 vitest 进 `pnpm gate`；react-doctor + codopsy 为评估位不拦 gate。
- **契约**：spec-first OpenAPI → openapi-generator（Kotlin 接口 + kotlinx DTO，生成物不入库）+ openapi-typescript（d.ts 入库走 diff 门禁）；oasdiff vs tag `contract-baseline`（ERR 拦 / WARN 放行）。
- **测试**：JUnit 5 + Testcontainers（真 PG）；Vitest + Testing Library + 自研 `stubFetch`（不引 MSW）；Playwright 全链 E2E（真后端 + 真 PG，双 webServer 自动拉起）。

## 当前状态（2026-12-06）

**一期已闭环**（切片 A→B→C→D）：设计 / 建表 / 发布 → 建单 → 审批 → 分派 → 接单 / 办结全链贯通，全链 E2E 已覆盖取消、超期与轨迹支路。规模见根 `README.md`：后端 15 个 Gradle 工程 / 1804 用例，前端 109 个 vitest 文件 / 928 用例，E2E 4 个 spec / 24 用例。首包预算 = **≤160KB gzip**（当前 ~156KB）。

**一期后已落**（详见归档）：S3 人工催办 / S4 升级链 / S6 TTO 与首响越限；N2–N5 通知全量；服务任务 T1（仅可重放 SPI 同步直执；事务内 HTTP 关闭）；中后置审批闸 P0-1；后台路由与页面布局重构；流程绑定解绑；流程表单七步工作台视觉收口；新建表页重做；步⑥ 分派参数表单化；基础组件单源收编（form-runtime 直接依赖 `@kortex/ui`）。

**复审整改已提交**：2026-12-07 架构复审 TD-01–TD-09（TD-10 差分 oracle 仍挂账）；证据与关闭条件见 `specs/architecture/architecture-review.md`。

**主要挂账**：

- 二期：WB6 home；无分页参数读端点的前端分页降级；api-client message 导出面；Flowable 8 差分 oracle 未立项（当前证据 = 单测 + Testcontainers IT + E2E）。
- 流程域兼容：存量 `carrier=HTTP` 服务任务与无发布配置快照的历史表单版本均被 fail-closed 拒绝，需人工核验后改配置/补录；V32 仅为 dev 种子固化（2026-12-07 复审批次）。
- 流程域：`flow.task.created` 未发射 + `claimed/completed` 载荷缺 taskId（TTO 时钟暂降级仅 TTR）；`kx_sla_node_binding` CRUD 与节点停留段；`receiveTask` 未收编；`failureMode=ROUTE` + 错误边界事件；`BpmnParser` 按节点族拆分（现 569 行，唯一行数例外）。
- 分派（2026-12-06 S1 批 + 同日补批）：已绑定 BPMN 的表单可在步骤⑥配置工单族派单；步骤⑦固化 `wo_dispatch_ref`，建单钉 `dispatch_release_id`，在途单不读新版本；无流程表单作者面仍待补；`dispatch_refs` 四项已全接（ruleKey/ruleVersion 钉版 + `fallbackChain` 声明序 + 条目级 `multiPersonStrategy`），节点表单投影按 `form` 段**扁平**直带（DSL 变量 = 裸字段键；整段 `{form,task,env}` 直传是恒假条件事故根因）；candidateOnly 决策行同事务**直插**——写失败如实上抛（PG 语句错即事务中止，吞掉会在 commit 期变 UnexpectedRollbackException），非 candidate 路径仍 shortTx 隔离；决策行完整出箱化留 S2；RR 计数器仍 REQUIRES_NEW（RR 策略规则在任务族命令事务内仍取第二连接）；`kortex.flow.assignment.mode` 三态闭集启动期校验；`WO_TRANSFER` 无生产触发方（G7 后半）；`KORTEX_HIKARI_MAX_POOL` 须 ≥ 2× 峰值命令并发（部署口径，README 待标注）。
- E2E：宿主缺口须同时设 `E2E_BACKEND_URL`；本地库 `e2e-flow-17` / `e2e-flow-37` 残留按 `e2e/README.md` 清理。
- UI：契约扩列前部分列占位（`DictType.itemCount` / `TaskSummary` 发起人 / `DraftRow` 业务号等）；死信分页 hook 形参化。
- 批次历史与逐批门禁数据：`docs/design/archive/AGENTS-批次历史.md`。

## 关键裁定（长期有效）

- **分期**（2026-11-09）：一期 = 走完整个工单流程（新建 + 运行），含最小审批面与前端全含；二期 = F6–F8、统计报表、排班、通知全量、WB6 等；三期 = P0-2 出站回写。权威 `docs/rewrite-plan.md` §4.8。
- **流程域**（2026-11-07，FL0–FL9）：自建引擎；流程规范 = **BPMN 2.0 子集**；BPMN XML 为作者/交换层，发布期编译 IR，运行时只执行 IR（引擎零 XML 解析）；不另设 DSL / 流程规范设计议题。
- **R11 工单表单**：工单表单 = **工单工作台**，不是审批附属品；自研对象 = 工单状态机执行器（状态跃迁 / SLA 计时触发 / 派单规则执行 / 审计幂等记录）；审批与工单分流，工单六态扁平（PENDING_APPROVAL / PENDING_DISPATCH / PENDING_ACCEPT / PROCESSING / CLOSED / CANCELLED），不建流程实例。
- **R14 业务建模工作台**：以 `wo_type` 为锚的建模会话（表单画布 + 流程画布 + 块×节点绑定矩阵 + 类型卡同台）；零新资产 / 零新版本轴 / 零持久化会话；搭建向导 = 硬锁序列引导（当前就绪口径，非资产地图口径）。
- **R1–R6 摘要**：发布快照锁定「表单版本 + 表结构版本集」；表结构先行独立成步（DDL 白名单只增不删）；字段强制全绑定、一表单族一表组；工单主表字段上移（deadline 等）；机器主体 `sys:*` + `source_channel`/`source_system`。

## 代码地图

```
kortex-app/            # 装配根：Boot 启动类 + application.yaml + migrations/（V1–V33，含 dev_seed 段）
modules/
  kortex-bom           # java-platform 版本约束（exposed 全家 / kotlinx-serialization / kotlinx-datetime）
  kortex-common        # 横切内核：KJson / ApiEnvelope + ErrorCodes / 信封 converter / 全局异常 / ActorFilter /
                       #   AuditColumns / MigrationRunner / CryptoBox（无领域类型）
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
openapi/               # design / dispatch / runtime / audit / intake / workforce / sla / message / common
apps/web/              # React SPA：routes.tsx 单点路由 + workbench / design / admin / messages 四区
packages/              # api-client / ui / form-designer / form-runtime / bpmn / i18n / test-utils
tools/                 # contract-gen（gen / check-breaking / extract）/ verify-web-build / kover-ratchet / codopsy
e2e/                   # Playwright specs + helpers + README
specs/                 # 技术复审与提案（architecture-review）
testcases/             # 设计提案用例（不是已落地测试清单）
website/               # Docusaurus 文档站（npm 独立链，不进 pnpm workspace）
```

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
export DOCKER_HOST=unix://$(podman machine inspect --format '{{.ConnectionInfo.PodmanSocket.Path}}')
export TESTCONTAINERS_RYUK_DISABLED=true
./gradlew build       # 门禁全链：编译 + ktlint + detekt + 单测/IT
./gradlew :kortex-api:openApiGenerateDesign   # 后端契约生成单跑检查
./gradlew bootRun     # 本地起服（KORTEX_DATASOURCE_*，缺省 127.0.0.1:5432/kortex2）

# 文档站（website/，npm 独立链；serve 缺省绑 IPv6 localhost，curl 用 localhost）
pnpm docs:dev         # 前置 check-sidebar + check-mermaid
pnpm docs:build       # 0 错误 0 警告为过；config/依赖变更后先 docusaurus clear
pnpm docs:serve       # 跨构建须重启进程
```

## 门禁

**原则（承原仓）：门禁是退出码语义——非零即红，无静默跳过；跳过门禁 = 未完成。**

| 门禁     | 命令                         | 口径                                                                                                                          |
| -------- | ---------------------------- | ----------------------------------------------------------------------------------------------------------------------------- |
| 后端全链 | `./gradlew build`            | 编译 + ktlint（`.editorconfig` 口径）+ detekt（默认规则集 + `config/detekt/detekt.yml` 逐条理由偏差，不留 baseline）+ 单测/IT |
| 前端全链 | `pnpm gate`                  | typecheck → oxlint → oxfmt --check → vitest → kover:ratchet → contract:check → contract:breaking → smoke:web                  |
| E2E 全链 | `pnpm e2e`                   | 真后端 + 真 PG；`KORTEX_CRYPTO_KEY` 由 `playwright.config.ts` 注入；一键全链 = `pnpm gate:full`                               |
| CI 强制  | `.github/workflows/gate.yml` | 三独立 job（FE / BE / E2E）归档 JUnit / kover / trace；JDK 钉 21、oasdiff 钉 1.32.1；**本仓无 remote，尚未真机跑过**          |

- 生成物 `packages/api-client/src/gen/**` 排除 oxfmt（否则 contract:gen 与 fmt:check 互相打架）；`website/**` 不进门禁。
- `contract-baseline` 随变更重钉：`git tag -f contract-baseline <commit>`；破坏性变更须随变更说明。
- **`testcases/测试用例-*.md` 是设计提案，不是已落地测试清单**；某用例是否存在只以 `src/test`、`e2e/*.spec.ts` 与测试报告为准。
- **覆盖率按模块钉版，不是全仓双 100%**：`audit` / `design` / `dispatch` / `flow-compiler` / `message` / `script` = 100/100；`flow` = 99/97；`workforce` = 99/99；`sla` = 97/89；`intake` = 97/90；`common` = 95/85；`runtime` = 95/85。阈值写在各自 `build.gradle.kts` 的 `verify.bound`；`excludes` 只覆盖协议层 / 数据载体 / 序列化合成物，残差在构建脚本注释逐族登记。「双 100%」只对仍为 100/100 的模块成立，不得靠扩大 excludes 或下调阈值掩盖行为面缺口。
- **覆盖率棘轮**：`pnpm kover:ratchet` 冻结 12 个模块的 `minValue` 与 `excludes` 条目上限；下调阈值 / 扩大排除 / 摘门禁 / 新增未登记模块即红。上调或收窄须同步 `BASELINE`，**严禁贴着实测值钉门槛**（留 ≥1pt 余量）。
- **报告必须与校验同源**：本地复现跑 `./gradlew cleanTest test koverXmlReport koverVerify`；引用旧 `report.xml` 下结论无效。
- 冒烟：首屏壳级品牌锚 + `main` 已挂载 + 非 404；后端未起的 502/503/504 按环境口径精确豁免并明示条数，404 / 500 / JS 异常一律红。
- 架构守卫：Kotlin 侧 ArchUnit JVM **单文件 500 物理行预算**（`SourceFileLineBudgetTest`，现存例外仅 `BpmnParser` 569，按节点族拆分）；前端 ArchUnitTS 9 规则 + 基础组件单源三条，均随 `pnpm test` / `:kortex-app:test` 进 check 链。
- QuickJS 宿主函数保留键有黄金向量（`ScriptFunctionAllowlistGuardTest`），增删须同步；富文本唯一 `dangerouslySetInnerHTML` 落点须过 mXSS / 协议混淆矩阵；事务原子性 IT 的 outbox/audit 若为 stub，不得冒称真表零残留。
- E2E 时间/随机依赖收口 `e2e/helpers/seed.ts`（`E2E_WINDOW_KEY` / `E2E_RUN_ID`）；`playwright.config.ts` 加载时剥离宿主代理与 `SERVER__PORT`，保证裸跑可重复。

## 必须继承的架构规则（表单域相关）

1. **契约优先**：`openapi/` 是接口唯一来源，后端不渲染页面；改接口先改 spec 再生成，破坏性变更走 diff 门禁。
2. **组件类型注册表（D20）**：widget 权威源 = `kx_form_widget`，三来源 BUILTIN/CUSTOM/PLUGIN；**dataType 封闭集不开放注册**；默认组件全表唯一不可停用；运行时数据不进表单版本快照。
3. **版本绑定（R1/R6）**：发布快照锁定「表单版本 + 引用表结构版本集」；运行中实例固定使用发起时快照。
4. **表结构先行（R6）**：DDL 动态建表独立成步（内置表建模器，列类型 = 具体 PG 类型直选，索引可定义，人工审核通道）；DDL **只增不删**——白名单 = `CREATE_TABLE` / `ADD_COLUMN` / `CREATE_INDEX` / `ALTER_COL_TYPE`，不删列、不改名，类型只可无损放大、不收窄不跨类型族，回滚 SQL 归档；表单字段强制绑定列（发布校验拦截未绑定），一表单族一表组（跨 `form_key` 禁共表）。设计见表单域核心设计 §4.10。
5. **后端分层**：`core / domain / infra / web` 四层按子域镜像；`*Tables.kt` 与行 POJO 收 `domain/table/`，`*Repository*.kt` 收 `domain/repository/`，映射器收各层根 `mapper/`；域内不建 `common/` 杂物包；单测树同步镜像。展开权威 = `包结构规范.md`。
6. **Kotlin 禁止全限定类名**：先 import 再用短名；冲突用别名 import（生成 wire DTO 侧 `Mdl*` / `Wire*`，契约/core 侧 `Domain*`）。
7. **Exposed 纪律**：仅作运行时映射 / 查询 DSL，禁运行期建表；平台自有表变迁走 Exposed Migrations（Kotlin `Table` 为 schema 唯一权威源，dev/CI diff 生成 SQL → 人工审核入库 → 启动时薄 runner 按历史表校验和应用）；Exposed Migrations 自身无执行器 / 历史表 / 回滚，回滚 SQL 随迁移人工归档；更新走乐观锁 CAS；平台自有表时间列一律 `timestamptz`（D42：naive TIMESTAMP 实测差 8h）。
8. **前端**：表单状态机 = TanStack Form（不引 Redux/Zustand）；样式只用 StyleX 原子样式（token 唯一出处 = `UI风格与布局规范.md` §1 + `packages/ui/src/tokens.css`）；路由代码式集中（单点 `routes.tsx`）；服务端状态走 TanStack Query；**基础组件统一从 `@kortex/ui` 来**——裸 `button/input/select/textarea/a`、裸 `table`、可点击静态元素只允许出现在 `packages/ui/src` 内部（无存量豁免）。
9. **表达式单栈 QuickJS（D2）**：表单校验 / 计算 / 默认值与流程网关条件同栈，服务端 QuickJS 沙箱求值，不下放前端；一套超时 / 配额 / 异常隔离机制。

## 设计模式（代码级定式）

横切面已落 `kortex-common`（改横切面即改此模块，不动各域）；域内定式随落码沿用。

| 定式                 | 落点                                                                               | 要点                                                                                                                                                                            |
| -------------------- | ---------------------------------------------------------------------------------- | ------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| 统一响应信封         | `common` `api/ApiEnvelope` + `web/EnvelopeKotlinSerializationHttpMessageConverter` | `{code, message, data, traceId, messageKey}`；spec 不逐端点包裹；成功由 converter 统一包装，已是信封原样透传，非 JSON 不包装；以运行时类型自构 serializer 编码。                |
| 全局异常收口         | `common` `web/GlobalExceptionHandler`                                              | 全部错误同构信封 + `messageKey`；占位端点抛 `KortexException(50101)`，不落 50001 假象；handler 返回类型须显式带泛型实参。                                                       |
| 错误码段位           | `common` `api/ErrorCodes`                                                          | 五位 = 三位 HTTP 状态 + 段内序号；新码先查 `错误码占用表.md` 再取号。                                                                                                           |
| 单例 Json + MVC 装配 | `common` `json/KJson` + `web/KortexWebConfiguration`                               | 全仓唯一 `Json`；HTTP 面与 JSONB 列解码共用；平台包控制器统一挂 `/api` 前缀。                                                                                                   |
| 表组合               | `common` `db/AuditColumns`                                                         | 审计四件套接口混入平台自有表；时间列恒 `timestamptz` + `OffsetDateTime` 载体（D42）。                                                                                           |
| 薄迁移 runner        | `common` `migration/MigrationRunner`                                               | 启动按版本号**数值**升序应用 `classpath:migrations/*.sql`；历史表记（版本 + sha256），已应用脚本被改即 fail-fast；单文件单事务；`kortex.migration.enabled=false` 仅限显式豁免。 |
| Table + Row 载体     | 域 `domain/table/*Tables.kt`                                                       | `Table` 仅运行时映射声明（禁 `SchemaUtils`）；行 POJO `*Row` 为纯数据，唯一持久化接触点 = 伴生 `of(ResultRow)`；索引在 `init` 显式命名。                                        |
| Repository + 事务    | 域 `domain/repository/`                                                            | 仓不发起新事务，`@Transactional` 声明在 core 服务层；读恒过滤逻辑删除位；更新走乐观锁 CAS（`version_no`）。                                                                     |
| 分层调用             | `web → core → domain` 单向                                                         | web 实现生成接口、`mapper/` 收口 DTO；core 编排事务与入参钳制（page ≥ 1、size 1..200）；infra 承载出站技术细节。                                                                |
| 组件注册表（D20）    | `kx_form_widget` + 域 core `WidgetRegistry`                                        | widget 权威源；三来源；dataType 封闭集；默认组件全表唯一。                                                                                                                      |
| 前端注册表 / 管线    | `form-runtime` `registry/`、`condition/`、`pipeline/`                              | 字段渲染注册表 + 联动条件求值 + mask/sanitize/normalize 顺序管线。                                                                                                              |

## 架构优化（相对原仓的已定改良）

| 面          | 原仓                                      | Kortex2                                                                            | 理由 / 代价                                                                                   |
| ----------- | ----------------------------------------- | ---------------------------------------------------------------------------------- | --------------------------------------------------------------------------------------------- |
| schema 迁移 | Liquibase                                 | Kotlin `Table` 唯一权威源：Exposed Migrations diff → 人工审核 → 薄 runner          | 消 changelog 双源、迁移即代码；代价 = 无自动回滚、PG 列类型漏检须人工核对                     |
| JSON 序列化 | Jackson                                   | kotlinx.serialization 全仓统一（KJson 三开关）                                     | 与 Kotlin 类型 / 空安全一致、多态显式；代价 = 未知键默认抛错与 converter 泛型擦除，已定式收口 |
| 依赖管理    | dependency-management 插件 + bom strictly | 纯 `platform()`：`kortex-bom` + boot BOM，版本唯一出处 `gradle/libs.versions.toml` | 冲突消解自动取高版；代价 = 上抬组合放弃原仓实测背书（重验项见技术栈）                         |
| 可复现构建  | 未钉 toolchain                            | `jvmToolchain(25)` 集中声明 + foojay resolver                                      | 本机与 CI 同源 JDK 25；CI 无 JDK 自动下载兜底                                                 |

## 模块解耦与替换边界

模块之间一律解耦，以「方便替换」为设计约束；新增模块 / 依赖边按本节核对：

- **依赖方向单向无环**：`kortex-app（组装根）→ 域模块 → {kortex-api, kortex-common}`；common / api 不反向依赖域模块；`kortex-bom` 只出版本约束无代码。
- **域间零依赖**：域模块之间禁止编译期依赖；跨域协作走 `kortex-api` 契约接口或 app 组装层编排。
- **shared kernel 纪律**：`kortex-common` 只放平台横切面（信封 / 异常 / Json / 审计列 / 迁移 / MVC 装配 / actor / crypto），域业务类型禁止进 common；膨胀时按面拆分，仍守方向规则。
- **替换边界 = 各自稳定面**：前后端之间 = openapi 契约（`kortex-api` 生成物）；域实现 = 模块整体替换，稳定面 = 生成接口实现 + core 服务 + 迁移脚本；持久化栈 = 联动替换 `common.db` + `domain/table` + `domain/repository` + 迁移链路（`*Row` 纯数据存活，core/web 不动）。
- **前端同理**：form-designer / form-runtime 互不依赖，共享面收敛在 api-client / ui / i18n；form-runtime 依赖白名单 = api-client / i18n / test-utils / ui（2026-12-06 起含 ui，视觉基线单源），form-designer 在 form-runtime 之上，bpmn 只依赖 i18n。

## 工程陷阱（实证，勿凭印象推翻）

**契约与序列化**

- openapi-generator kotlin-spring 7.25 **无视** `serializationLibrary=kotlinx_serialization`：落地 = `additionalModelTypeAnnotations=@kotlinx.serialization.Serializable`（值须带 `@`）+ jackson-annotations compileOnly；`typeMappings` / `importMappings` 值必须短名，否则生成畸形类名（如 `KotlinxdatetimeInstant`）。
- **枚举 wire 值**：生成器只出 Jackson 注解，kotlinx 按**常量名**收发；契约值小写（`varchar`）而常量名大写（`VARCHAR`）会 40001 / 前端静默失效。落地 = 生成后统一补 `@Serializable` + 常量级 `@SerialName(<@JsonValue 值>)`（`annotateEnumWireValues`，形态不匹配即构建失败），存量迁移 `V20__normalize_column_type_wire.sql`。`@RequestParam`/`@PathVariable` 枚举走 Spring `StringToEnum`（按常量名，不经 kotlinx）。
- **时间载体** = `kotlinx.datetime.Instant`（无 java.time 内置 serializer；0.7+ 无 java 互转，走 `Instant.fromEpochMilliseconds`）。
- **信封不能走 `ResponseEnvelopeAdvice`**：Spring 按方法声明返回类型选 serializer，advice 换体会 CCE；落地 = 自研 converter + `ServerHttpMessageConvertersCustomizer`。Spring 7 泛型 converter 构造器须显式传媒体类型，否则启动炸。
- **Jackson 可彻底移除**（app 全配置面排除 starter-jackson / spring-boot-jackson）；但 **actuator 无 Jackson 不可用**（HealthComponent 非 `@Serializable` → 500），观测面用自研 `/api/health`。
- **Boot 4.1**：`TestRestTemplate` 迁 `spring-boot-resttestclient` 且不随 `@SpringBootTest` 自动装配——IT 用 `RestClient` + `@LocalServerPort`；converter 定制通道在独立模块。
- **kotlinx 严格语义**：未知键默认抛错（与 Jackson 相反）；`encodeDefaults=false`，DTO 默认值 ↔ OpenAPI optional 须进契约样例回归。

**后端运行时**

- **Exposed 1.6**：`eq/and/less` 收敛为 `org.jetbrains.exposed.v1.core` 顶层函数；`update({ 条件 }) {}` 首参是条件 lambda；CAS 增量 = 读后写（`it[versionNo] = expected + 1`）；starter 只暴露 `SpringTransactionManager` + `DatabaseInitializer`，**无裸 `Database` bean**。
- **Exposed Migrations**：列**类型**变更检测仅 H2 完整，PG 可能漏检，生成脚本必须人工核对；手写 SQL 执行后需 `db.dialectMetadata.resetCaches()`；`generateMigrationScript()` 同名文件直接覆盖。
- **Exposed DSL 无事务上下文**：裸读路径会 50001，读也用 `tx.inTransaction { }` 包裹（web 层实证）。
- **quickjs-kt 1.0.15** 按 coroutines 1.11 编译，运行时 coroutines 必须 ≥1.11，否则 `NoSuchMethodError`。
- **Kotlin 陷阱**：块注释可嵌套（注释里写 `migrations/*.sql` 会吞到 EOF）；byte→hex 必须 `(it.toInt() and 0xFF).toString(16).padStart(2, '0')`；`NotImplementedError` 是 `Error` 不是 `Exception`（占位抛 `KortexException(50101)`）；`?: Nothing 函数` 会编出不可达合成臂（改 `?: throw fn()`）。
- **MigrationRunner** 版本号按**数值**排序（字典序 `V10 < V2` 实测坑）；`devSeed` 缺省 false，`dev_seed_` 段整体跳过不记历史。

**前端与门禁**

- **TypeScript 双轨**：根 devDep `typescript=5.9.3` 供 openapi-typescript（TS7 下 `ts.factory` 崩），各包用 TS7；JSX 文件必须 `.tsx`。
- **vite preview** 缺省绑 IPv6 `::1`（127.0.0.1 恒拒连）→ `--host 127.0.0.1`；vite 8 从 package.json `bin` 动态解析直启 node，避免 pnpm exec 中间进程孤儿化占端口。
- **contract:gen 生成物与 oxfmt 冲突**：`packages/api-client/src/gen/**` 必须排除 oxfmt，否则两门禁永远一红一绿。
- **kover 陷阱**：`koverVerify` 可能消费陈旧 `report.xml`；解析用 `root.findall('counter')`（`iter` 双计）且属性是 `missed/covered`；`useJacoco()` 下「结构不可达防御臂」也算缺口——直调或摘除，别留防御死臂。
- **StyleX**：`stylex.create` 内跨文件常量只认 `*.stylex` 主题文件——组件样式一律字面量内联；oxlint react 插件 `set-state-in-effect` / `immutability` 是硬错。
- **冒烟与 bootRun 互斥**：冒烟只豁免后端未起的 502/503/504；后端在线且缺 `X-Actor-Id` 时 401 会让 smoke 红。跑 `pnpm gate` / `smoke:web` 前先停 `bootRun`；改了后端代码必须重启在服进程（否则陈旧 JVM 报 `NoClassDefFoundError` 50001）。

**环境**

- Testcontainers 用 podman：`podman machine start` + `DOCKER_HOST` + `TESTCONTAINERS_RYUK_DISABLED=true`；PG 镜像经 `docker.m.daocloud.io/library/postgres:19-alpine` 拉取后 `podman tag` 短名（19 GA 前用 `18-alpine` 占位）。
- 宿主 `SERVER__PORT` 会经 Spring relaxed binding 覆盖 `server.port`；`HTTP(S)_PROXY` 指向本地代理时本机探测回 502 → 跑 E2E / bootRun 前 unset 或显式指定端口，curl 加 `--noproxy '*'`。
- 文档站：`dev` 与 `build` 互斥（共用 `.docusaurus`）；config / 依赖变更先 `docusaurus clear`；跨构建须重启 `serve`；Docusaurus 剥数字前缀（已钉 `numberPrefixParser: false`）且 `_` 前缀永不注册，站内引用仓内文件一律写纯文本不写链接。
- 原仓 `CODE_STATUS*.md` 是巨型状态快照，不是文档，勿当权威读。

## 工作方式

- 写 Kortex2 代码前先读原仓对应文件，行为对齐原实现；结构可清理优化，不必逐行照抄。
- **重写须先论证很大收益**（2026-11-05 裁定）：推倒重写前必须给出「重写相对增量修改收益很大」的明确论证；论证不足一律在现有基础上修改。默认增量，重写是例外。
- **本文件维护**：只记长期有效事实、裁定与当前状态指针；批次流水 / 逐批门禁数据写 `docs/design/archive/AGENTS-批次历史.md`，不在本文件堆叠；真实命令、目录结构、新裁定随变更及时更新。
