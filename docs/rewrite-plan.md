# Kortex2 表单系统重写方案 —— 分步小步快跑

- 前提：原仓（`/Users/yidafu/github/Kortex`）2026-11-05 起废弃，冻结为行为基线 + 文档存档；Kortex2 为表单域唯一存续实现。范围 = 表单子系统及其直接依赖面（后端 + 前端）。
- 工作方式：写码前先读原仓对应实现，行为对齐、结构可优化；步内同样适用「重写须论证很大收益」裁定，默认增量。
- 收益论证结论（2026-11-05）：范围收敛 ~92%（取材面 ~3.4 万行 / 原仓 40.6 万行）+ 栈上抬与序列化换血两条「增量代价≈重写」项 + 结构改良一次兑现。判定成立。

## 1 现状基线（2026-11-05 实测）

| 项 | 状态 |
|---|---|
| 后端脚手架 | 已落：kortex-bom（platform 约束）、kortex-common（信封/异常/KJson/审计列/迁移 runner/MVC 装配，7 文件）、kortex-api 与 kortex-design（**空壳，仅 build.gradle.kts**）、kortex-app（入口 + ScaffoldBootIT + migrations/.gitkeep） |
| 契约 | openapi/design.yaml 仅 **1 path 占位**（36 行）；common.yaml 113 行；切片工具链已备（`tools/contract-gen/`：extract-form-slice / gen / check-breaking） |
| 前端 workspace | 骨架已落：apps/web 壳（Vite+React+路由+smoke 测试）、六包占位（api-client 含 gen/design.d.ts、test-utils 含 stubFetch、ui 含 tokens.css）、`pnpm gate` 全门禁脚本 + tools/verify-web-build.mjs 产物冒烟 |
| git | 已 init，main **无首 commit**（oasdiff 基线 tag 未打） |
| 未落 | 契约切片本体、kortex-design 域代码（0 行）、QuickJS 表达式栈、form-runtime / form-designer 实现、Playwright E2E |

**与 AGENTS.md 的偏差（P0.1 回填）**：
1. 「kortex-design form 子域纵切片（kx_form_def 清单读链路）已落」——不实，模块空壳；
2. 「入口模块 :kortex-app 未落」——过时，入口与 boot IT 已在；
3. toolchain 表述——原仓实测根 build.gradle.kts:24-30 已钉 Java toolchain 25（缺 Kotlin 侧 jvmToolchain），Kortex2 真实增量是 Kotlin 侧统一钉版；
4. TS 版本口径——根 devDep typescript 5.9.3，与「TypeScript 7」表述需在 apps 层核对后统一。

## 2 步进纪律（小步快跑协议）

1. 步长半天~一天，可再拆；每步字段：**目标 / 原仓取材 / 落点 / 验证门禁**。
2. 步内流程：读原仓取材 → 落码/迁移 → 测试 → 全仓门禁绿（`./gradlew test` + `pnpm gate`）→ commit（格式 `P2.3: <内容>`）→ 里程碑尾更新 AGENTS.md。
3. 迁移步固定含人工核对（Exposed Migrations PG 列类型漏检风险）。
4. 行为分歧、取材清单外的范围冲动 → 记入「待裁定」，不擅自偏离。
5. 每里程碑出口打 tag（p1…p6），可回退锚点。

## 3 原仓取材速查

| 面 | 原仓路径 | 规模 |
|---|---|---|
| 表单后端域 | `modules/kortex-design/.../design/modeling/form/{core,domain,web,infra}` | main 5,370 / test 1,179 行 |
| 版本/发布/校验 | 同模块 `release/`、`process/` 子包（落码时按需确认） | — |
| 表达式栈（D2） | `modules/kortex-platform/.../platform/{quickjs,script,config}`；消费面 `kortex-runtime/.../FormDataWriteScriptExecutor.kt` | 20 文件 |
| 渲染器 | `packages/form-runtime`（registry/condition/pipeline/subtable/validate/dict/mask/sanitize/normalize/json-schema/fields） | 8,958 行 |
| 设计器 | `packages/form-designer`（canvas/widget-panel/property-panel/schema/sql-keywords/agg-rules）+ `apps/web/src/pages/design/**` | 3,958 + ~14,228 行 |
| 契约源 | 原仓 `openapi/design.yaml`（90 path，取 21 表单面） | 3,967 行 |
| 文档 | `docs/design/tech/{M03,M04,M05,M07}.md`、`docs/decisions.md`（D2/D20/D34/D35/D40/D44） | 378KB + 578 行 |

**设计依据（P2.0 产出）**：后端表单域与 form-runtime 的落码结构见 `docs/design/表单域核心设计.md`——系统性模式映射（原仓痛点 file:line 证据 → 新结构）、职责覆盖矩阵（原仓 34 文件零遗漏）、§6 对本计划 P2/P4 各步的取材与落点对照。P2/P4 各步执行时以该文为结构权威。

## 4 里程碑与步骤

### P0 基线收口（仓可提交、门禁可跑、风险前置）

| # | 步骤 | 取材 / 说明 | 验证门禁 |
|---|---|---|---|
| 0.1 | 现状回填 AGENTS.md | 修 §1 所列 4 处偏差 | 文内自洽，git diff 评审 |
| 0.2 | 门禁全链路首跑 | podman + Testcontainers 环境联调 | `./gradlew test` + `pnpm gate` 全绿 |
| 0.3 | git 首 commit + `contract-baseline` tag | oasdiff 门禁前提 | tag 存在，`pnpm contract:breaking` 跑通 |
| 0.4 | 组合重验 spike（丢弃式） | quickjs-kt 1.0.15 × coroutines ≥1.11 供版（platform() 口径钉版补丁能否退役）；detekt alpha.6 跑通 | spike 结论记入 AGENTS.md 重验清单 |
| 0.5 | 文档归档掘取 | M03/M04/M05/M07 + decisions.md 全文拷入 `docs/`（存档），表单相关决策做摘要索引 | docs/ 就位 |

### P1 契约切片（spec-first 双侧类型落地）

| # | 步骤 | 取材 / 说明 | 验证门禁 |
|---|---|---|---|
| 1.1 | 运行并校准 extract-form-slice | 原仓 design.yaml 90 path → 21 表单面 path + 依赖 components | 生成 spec 评审：21 path、无悬空 $ref |
| 1.2 | kortex-api 生成链路 | openapi-generator Kotlin 接口（kotlinx_serialization，生成物不入库） | `./gradlew :kortex-api:build` 产接口 |
| 1.3 | 前端类型再生成 + 门禁闭环 | openapi-typescript → api-client/src/gen | `pnpm contract:check` + `contract:breaking` 绿 |

### P2 后端表单域（读 → 写 → widget → 版本）

| # | 步骤 | 取材 / 说明 | 验证门禁 |
|---|---|---|---|
| 2.1 | `kx_form_def` Table + 首迁移 | Exposed Migrations：Table → diff SQL → 人工审核 → runner | 迁移脚本评审 + ScaffoldBootIT 起服应用成功 |
| 2.2 | GET /forms 清单 | form/core+domain+web 对齐（分页钳制 1..200、信封） | Testcontainers IT 对齐原仓行为样例 |
| 2.3 | 表单详情读 | fields/layout JSONB 经 KJson 解码（`ignoreUnknownKeys` 语义回归） | IT + 契约样例反序列化测试 |
| 2.4 | 创建 / 更新 | draft 语义、乐观锁 CAS | IT（并发更新冲突用例） |
| 2.5 | widget 注册表（D20） | `kx_form_widget` + BUILTIN 种子迁移 + GET /form-widgets*（3 path）；dataType 封闭集校验、默认组件唯一 | IT + 种子数据断言 |
| 2.6 | 版本 / 发布快照 | `kx_form_version` / publish；版本三元组挂点留接口 | IT：发布打快照、快照不可变 |
| 2.7 | 切片内端点收口 | FormMetaAggregate 等剩余 path；50101 占位清零 | 21 path 全实现或有显式延后裁定 |

### P3 表达式栈（D2，服务端 QuickJS）

| # | 步骤 | 取材 / 说明 | 验证门禁 |
|---|---|---|---|
| 3.1 | 沙箱本体移植 | platform/{quickjs,script}：Runner/Limits/求值接口；coroutines 供版结论落地 | 单测：超时/配额/异常隔离 |
| 3.2 | 接入表单校验/计算/默认值 | form core 对应服务 | 集成测试：表单级求值绿 |

### P4 form-runtime 渲染器（designer→runtime 单向依赖，先建被依赖方）

| # | 步骤 | 取材 / 说明 | 验证门禁 |
|---|---|---|---|
| 4.1 | 包内架构起步 | registry + renderer 骨架 + api-client/TanStack Query/Form 接线 | vitest + typecheck 绿 |
| 4.2 | 基础字段集第一批 | 原仓 fields 清单首批 + validate | 组件测试对齐行为样例 |
| 4.3 | 联动 + 管线 + 字典 | condition / mask/sanitize/normalize / dict（字典契约若缺 → 走 P1 门禁增补） | 组件测试 + 契约门禁 |
| 4.4 | subtable + json-schema + 字段集收尾 | 剩余 fields | 手动冒烟页（apps/web 挂渲染路由）+ 产物冒烟 |

### P5 form-designer 设计器

| # | 步骤 | 取材 / 说明 | 验证门禁 |
|---|---|---|---|
| 5.1 | canvas + widget-panel 基础 | M03 + 原仓 designer | 交互冒烟 |
| 5.2 | property-panel：basic/options 卡 | 对齐属性卡行为 | 组件测试 |
| 5.3 | validation / linkage / compute 卡 | 联动 P3 求值 | 组件测试 |
| 5.4 | agg / semantic / storage / default 卡 + schema 视图 + sql-keywords / agg-rules | — | 组件测试 |
| 5.5 | 工作台页接入 | apps/web 路由 + 保存/发布流 | 真后端冒烟：搭 → 存 → 发布 |

### P6 主链路 E2E + 治理深化

| # | 步骤 | 取材 / 说明 | 验证门禁 |
|---|---|---|---|
| 6.1 | Playwright 主链路 1 条 | 设计器搭表单 → 发布 → 渲染器回填提交 | E2E 绿（CI 候选） |
| 6.2 | M04 表单驱动建表 | DDL 只增不删 + 人工审核通道 + 回滚 SQL 归档 | 审核流 IT |
| 6.3 | M05 节点表单绑定 | 字段权限/绑定面，按直接依赖裁剪 | IT |
| 6.4 | M07 §12 自由表组运行态 | 读写链，裁剪深度见待裁定② | IT |
| 6.5 | 对齐回归收口 | 逐 widget/管线对照清单；React Compiler chunk 量化 vs 首包预算；AGENTS.md 状态节收口为真实命令/结构 | 清单全勾 + 全门禁绿 |

## 5 技术组合重验清单（随步兑现）

- Kotlin 2.4.10：KSP 2.4.x（引入时）、jvmTarget 25 支持矩阵、detekt 2.0.0-alpha.6（P0.4）；
- quickjs-kt 1.0.15 × coroutines ≥1.11 供版，platform() 口径钉版补丁退役判定（P0.4 spike → P3.1 落地）；
- kotlinx converter 优先级（Jackson 排除后 Boot 4.1 装配；ScaffoldBootIT 已部分覆盖，P2 起持续回归）；
- Exposed 1.6.1：PG 列类型 diff 漏检 → 每个迁移步人工核对（纪律 §2.3）；
- React Compiler：P4 起量化 chunk 增量，与首包预算冲突即回报裁定。

## 6 待裁定

1. 字典（dict）契约是否扩入切片——P4.3 按渲染器实际消费面提案；
2. M05 / M07 裁剪深度（绑定与运行态读写做到哪层）——**提案已给出**（2026-11-06 `docs/design/表单域核心设计.md` §4 裁定 R1–R3：单据模型去流程化 + 接管管道收口 + 全量扩展点目录，随 P2.0(续) 批准生效；简化绑定面是否增建 P6.3 落码时再议）；
3. Kortex2 首包预算数值（React Compiler 冲突裁定基准）——P4.1 定基线；
4. CI 引入与否及跑哪条门禁——P1 后可议。

## 7 总完成判据

21 契约端点全实现；渲染器/设计器行为对齐清单过；Playwright 主链路绿；四文档 + 相关决策掘取归档完毕；AGENTS.md「当前状态」收口为可运行命令 + 真实目录结构；全仓门禁（`./gradlew test` + `pnpm gate`）绿。
