<p align="center">
  <img src="website/static/img/logo.svg" width="88" height="88" alt="Kortex2 logo" />
</p>

<h1 align="center">Kortex2</h1>

<p align="center">
  表单驱动的工单平台 · 全栈重实现<br/>
  <sub>Spec-first · 模块化单体 · BPMN 2.0 子集 · 可审计</sub>
</p>

<p align="center">
  <img alt="Kotlin" src="https://img.shields.io/badge/Kotlin-2.4.10-7F52FF?logo=kotlin&amp;logoColor=white" />
  <img alt="Spring Boot" src="https://img.shields.io/badge/Spring_Boot-4.1.2-6DB33F?logo=springboot&amp;logoColor=white" />
  <img alt="PostgreSQL" src="https://img.shields.io/badge/PostgreSQL-19-4169E1?logo=postgresql&amp;logoColor=white" />
  <img alt="React" src="https://img.shields.io/badge/React-19-61DAFB?logo=react&amp;logoColor=black" />
  <img alt="TypeScript" src="https://img.shields.io/badge/TypeScript-7-3178C6?logo=typescript&amp;logoColor=white" />
  <img alt="backend tests" src="https://img.shields.io/badge/backend_tests-1804-2ea44f" />
  <img alt="frontend tests" src="https://img.shields.io/badge/frontend_tests-928-2ea44f" />
  <img alt="e2e" src="https://img.shields.io/badge/e2e-24-2ea44f" />
</p>

Kortex2 是 [Kortex](../Kortex)（只读参考仓，已废弃冻结）中**表单子系统及其直接依赖面**的全栈重实现（绿地，2026-11 起）。范围覆盖表单设计与渲染、表结构建模、工单状态机与工作台、BPMN 子集流程引擎、分派、SLA、人员组织、消息通知、审计与机器接入；后端为单库模块化单体，前端为 React SPA，前后端经 spec-first OpenAPI 契约协作。

> **当前状态（2026-12-06）**：一期全链闭环已完成——设计 → 发布 → 建单 → 审批 → 分派 → 接单 → 办结。后端 15 个 Gradle 工程 / 203 个测试类 / 1804 用例（一期口径，后续批次用例数以各模块测试报告为准），前端 109 个 vitest 文件 / 928 用例，Playwright E2E 4 个 spec / 24 用例（真后端 + 真 PG）。三条权威门禁：`pnpm gate`、`./gradlew build`、`pnpm e2e`。

## 目录

- [核心特性](#核心特性)
- [界面](#界面)
- [系统架构](#系统架构)
- [技术栈](#技术栈)
- [目录结构](#目录结构)
- [快速开始](#快速开始)
- [质量与测试](#质量与测试)
- [契约优先](#契约优先)
- [文档](#文档)
- [路线图](#路线图)
- [贡献](#贡献)
- [许可证](#许可证)

## 核心特性

- **设计态闭环**：表单设计器、数据表建模器（DDL 白名单 + 人工审核）、流程表单七步工作台、BPMN 画布与业务建模会话，资产与发布版本全程可追溯。
- **表结构先行**：建表独立成步（CREATE TABLE / ADD COLUMN / CREATE INDEX / ALTER COL_TYPE 白名单），表单字段强制绑定列，发布快照锁定「表单版本 + 表结构版本集」。
- **运行态状态机**：工单六态迁移（待审批 / 待分派 / 待接单 / 处理中 / 已关闭 / 已取消），人工与机器双通道建单，三层幂等 + 同事务审计 / 事件 / SLA 副作用。
- **BPMN 2.0 子集**：BPMN XML 作者层 → 发布期编译 IR → 运行时只执行 IR；支持审批前置、会签、中后置审批闸与按节点渲染。
- **分派与 SLA**：指认/认领双模型、12 类原子派单器与规则管道；TTO/TTR 双钟、催办、升级链、任务时限与越限事件。
- **组织与消息**：组织树 / 班组 / 人员 / 角色 / 代理 / 负载；出箱事件、通知规则 / 模板 / 渠道、站内通知中心与死信管理。
- **机器接入**：OpenAPI 凭证签发与验签、`sys:*` 机器主体、幂等重放、渠道溯源。
- **工程质量内建**：契约 diff 门禁、按模块覆盖率棘轮、ArchUnit / ArchUnitTS 架构守卫、产物级冒烟与全链 E2E。

## 界面

<p align="center">
  <img src="docs/design/ui/_proposal/shots/proposal-orders.jpg" width="49%" alt="工单工作台" />
  <img src="docs/design/ui/_proposal/shots/05-designer.jpg" width="49%" alt="表单设计器" />
</p>

<p align="center">
  <sub>UI 交互稿渲染（<a href="docs/design/ui/README.md">docs/design/ui</a>）· 非运行时截图，实际界面以实现为准</sub>
</p>

全部页面族均有自包含 HTML 交互稿（零构建、浏览器直开），索引见 [docs/design/ui/README.md](docs/design/ui/README.md)；视觉与布局规则见 [UI 风格与布局规范](docs/design/UI风格与布局规范.md)。

## 系统架构

```mermaid
flowchart TB
    subgraph Client["前端"]
        Web["apps/web<br/>React 19 · Vite 8 · TanStack"]
        Packages["packages/*<br/>ui · form-runtime · form-designer · bpmn · flow-canvas · table-designer"]
    end

    API["/api<br/>Spring Boot 4.1 · REST + 统一信封"]

    subgraph Domain["后端域模块"]
        Design["kortex-design<br/>表单 / 表建模 / dict / wotype"]
        Runtime["kortex-runtime<br/>表单数据 / 工单状态机 / 工作台读面"]
        Flow["kortex-flow + flow-compiler<br/>BPMN 子集 → IR → 执行"]
        Support["dispatch · sla · workforce<br/>message · audit · intake · script"]
    end

    PG[("PostgreSQL 19")]
    Spec["openapi/*.yaml<br/>spec-first 契约"]

    Web --> Packages
    Web --> API
    Packages --> API
    API --> Design
    API --> Runtime
    API --> Flow
    API --> Support
    Design --> PG
    Runtime --> PG
    Flow --> PG
    Support --> PG
    Spec -. 生成后端 DTO .-> API
    Spec -. 生成前端类型 .-> Packages
```

部署形态为单 JAR / 单进程：前端 Vite 产物并入 Spring Boot `classpath:/static`，`/api` 与页面同源，无独立 Node 或 Nginx 运行时依赖。

## 技术栈

| 层           | 选型                                                                         |
| ------------ | ---------------------------------------------------------------------------- |
| 语言与运行时 | Kotlin 2.4.10 · JDK 25（虚拟线程）                                           |
| 后端框架     | Spring Boot 4.1.2 · WebMVC                                                   |
| 持久化       | PostgreSQL 19（目标；16+ 可运行）· Exposed 1.6.1 · Liquibase（DDL 执行器）   |
| 序列化       | kotlinx.serialization 1.12.0（全仓唯一 `Json`，未知键容错）                  |
| 表达式       | QuickJS 服务端沙箱（quickjs-kt 1.0.15），校验 / 计算 / 默认值 / 网关条件同栈 |
| 契约         | OpenAPI 3 · openapi-generator 7.25 · openapi-typescript                      |
| 前端         | React 19 · TypeScript 7 · Vite 8 · StyleX · Radix · TanStack                 |
| 流程         | BPMN 2.0 子集 · bpmn-js 18 · 自研 IR 编译器与执行器                          |
| 测试         | JUnit 5 · Testcontainers · Vitest 4 · Testing Library · Playwright           |
| 构建与文档   | Gradle 9.8.2 · pnpm 10.34.5 · Docusaurus                                     |

## 目录结构

```
kortex-app/             Spring Boot 装配入口、SPA 单 JAR、迁移脚本（V1–V27，26 份）
modules/                后端域模块（14）
  kortex-bom            依赖 BOM
  kortex-common         响应信封 / JSON / 异常 / 审计列 / 迁移 runner / Actor
  kortex-api            OpenAPI 生成 DTO + 手写端口契约
  kortex-design         表单设计态、表建模、dict / wotype
  kortex-runtime        表单数据读写、工单状态机、工作台读面
  kortex-flow           BPMN 子集执行器（任务 / 调度 / 历史）
  kortex-flow-compiler  BPMN XML → 执行 IR 编译器 + 发布校验
  kortex-dispatch       分派管道 / 派单器 / 规则
  kortex-sla            时限策略 / 扫描 / 催办 / 升级
  kortex-workforce      组织 / 班组 / 人员 / 角色 / 代理 / 负载
  kortex-message        出箱事件 / 规则 / 模板 / 渠道 / 通知
  kortex-audit          操作日志与明细
  kortex-intake         机器接入凭证 / 验签 / 幂等收口
  kortex-script         QuickJS 沙箱与宿主函数 SPI
openapi/                spec-first 契约（8 域 + common）
apps/web/               Vite 8 + React 19 + TS7 + StyleX + TanStack 前端
packages/               api-client / bpmn / flow-canvas / form-designer / form-runtime / i18n / table-designer / test-utils / ui
e2e/                    Playwright：主链路 / 全链 / 节点渲染 / 路由重定向
tools/                  契约生成、oasdiff、kover 棘轮、产物冒烟、打包、codopsy
testcases/              QA 用例文档（提案态，非证据）
docs/                   设计权威（域设计 / 架构概览 / 重写计划 / 产品文档）
website/                Docusaurus 文档站
deploy/                 测试环境部署清单
```

## 快速开始

**前置**：JDK 25（Gradle toolchain，缺失时 foojay 自动供给）、Node.js 22+、pnpm 10.34.5、Docker 或 podman（Testcontainers）、PostgreSQL 16+、Chrome/Chromium（产物冒烟）。podman 与代理等环境坑见 [AGENTS.md](AGENTS.md)。

```bash
# 1) 前端依赖
corepack enable
pnpm install

# 2) 启动后端（需本地 PG；缺省 127.0.0.1:5432/kortex2）
export KORTEX_CRYPTO_KEY="$(openssl rand -base64 48)"   # 必填，空值启动 fail-fast
export KORTEX_DATASOURCE_URL="jdbc:postgresql://127.0.0.1:5432/kortex2"
export KORTEX_DATASOURCE_USERNAME=postgres
export KORTEX_DATASOURCE_PASSWORD=admin123
./gradlew bootRun

# 3) 启动前端（/api 代理 → localhost:8080）
pnpm dev
```

需要演示数据时，以 `SPRING_LIQUIBASE_CONTEXTS=dev-seed ./gradlew bootRun` 起服即应用 dev 种子段（V900/V901：组织 / 人员 / 审批模板；缺省 profile 的种子过滤口径见 `AGENTS.md`）。

常用命令：

| 命令                                          | 作用                                                          |
| --------------------------------------------- | ------------------------------------------------------------- |
| `pnpm dev`                                    | 前端开发服（Vite，`/api` → `localhost:8080`）                 |
| `pnpm build`                                  | 前端生产构建                                                  |
| `pnpm smoke:web`                              | 构建 + 产物冒烟（直开关键路由校验真实页面）                   |
| `pnpm test`                                   | Vitest 单测 / 组件测试                                        |
| `pnpm gate`                                   | 前端全链门禁（typecheck → lint → fmt → vitest → 契约 → 冒烟） |
| `pnpm e2e`                                    | Playwright 全链 E2E（需后端 + PG）                            |
| `pnpm gate:full`                              | `pnpm gate` + `pnpm e2e`                                      |
| `pnpm contract:gen`                           | OpenAPI → 前端类型（`packages/api-client/src/gen`）           |
| `pnpm contract:breaking`                      | oasdiff 破坏性变更检查（基线 tag `contract-baseline`）        |
| `./gradlew build`                             | 后端全链：编译 + ktlint + detekt + 单测/IT + koverVerify      |
| `./gradlew bootRun`                           | 启动后端                                                      |
| `./gradlew :kortex-api:openApiGenerateDesign` | 后端契约生成检查                                              |
| `bash tools/package.sh`                       | 前端产物 + 后端 → `dist/kortex-app-*.jar` 单 JAR              |
| `pnpm docs:dev`                               | 文档站本地开发（Docusaurus）                                  |
| `pnpm docs:build`                             | 文档站静态构建                                                |

E2E 的库 / 种子 / 端口前置见 [e2e/README.md](e2e/README.md)；单 JAR 部署步骤见 [deploy/测试环境部署清单.md](deploy/测试环境部署清单.md)。

## 质量与测试

| 层            | 框架                               | 命令              | 当前规模            |
| ------------- | ---------------------------------- | ----------------- | ------------------- |
| 后端单元/集成 | JUnit 5 + Testcontainers（真 PG）  | `./gradlew build` | 203 类 / 1804 用例  |
| 前端          | Vitest 4 + Testing Library + jsdom | `pnpm test`       | 109 文件 / 928 用例 |
| 端到端        | Playwright（真后端 + 真 PG）       | `pnpm e2e`        | 4 spec / 24 用例    |

门禁原则：**退出码语义，非零即红，无静默跳过**。

- **覆盖率棘轮**：12 个挂 kover 的模块逐模块钉版；门槛只许上调、排除清单只许收窄（`pnpm kover:ratchet`）。
- **架构守卫**：ArchUnit 单文件 500 行预算；ArchUnitTS 9 条规则（包依赖方向、基础组件单源等）随 vitest 进 gate。
- **契约门禁**：`pnpm contract:check` 校验生成物零漂移；`pnpm contract:breaking` 对比 `contract-baseline`，ERR 拦截、WARN 放行。
- **产物门禁**：`pnpm smoke:web` 直开 29 条关键路由并校验真实页面挂载；首包 gzip 预算 ≤160KB，禁手写 rolldown 分组。
- **CI**：`.github/workflows/gate.yml` 三个独立 job（前端 / 后端干净构建 / E2E），归档 JUnit、kover 与 trace。本仓暂无 remote，CI 尚未在真机 runner 验证。

> `testcases/测试用例-*.md` 是**设计提案、不是已落地测试清单**。用例是否存在并被执行，只以 `src/test`、`e2e/*.spec.ts` 与 Gradle / Vitest 报告为准。

## 契约优先

`openapi/` 是接口唯一来源（8 域契约 + `common.yaml` 共享组件）。改接口先改 spec，再生成两侧代码：

```bash
# 后端：生成 Kotlin DTO（生成物不入库，每构建再生成）
./gradlew :kortex-api:openApiGenerateDesign

# 前端：生成 TypeScript 类型（生成物入库，走 diff 门禁）
pnpm contract:gen
pnpm contract:check

# 破坏性变更：oasdiff 对比基线 tag
pnpm contract:breaking
git tag -f contract-baseline <commit>   # 有意收紧时重钉基线
```

后端生成接口经统一响应信封（`{code, message, data, traceId, messageKey}`）输出；错误码段位与登记表见 [docs/design/错误码占用表.md](docs/design/错误码占用表.md)。

## 文档

| 文档                                                               | 内容                                                       |
| ------------------------------------------------------------------ | ---------------------------------------------------------- |
| [AGENTS.md](AGENTS.md)                                             | 协作规则、技术栈裁定、当前状态、门禁与架构规则（权威）     |
| [docs/design/Kortex概要设计.md](docs/design/Kortex概要设计.md)     | 全系统汇编读序入口：定位 / 架构 / 域地图 / 里程碑          |
| [docs/design/README.md](docs/design/README.md)                     | 各域核心设计索引 + UI 交互稿                               |
| [docs/rewrite-plan.md](docs/rewrite-plan.md)                       | 重写里程碑、批次定义与分期规划                             |
| [docs/design/UI风格与布局规范.md](docs/design/UI风格与布局规范.md) | token 唯一值表 / AppShell / 页面布局 / 组件规范            |
| [docs/design/表单域核心设计.md](docs/design/表单域核心设计.md)     | 表单域落码设计权威（写接管 / 工单状态机 / 元数据子域）     |
| [docs/design/流程引擎核心设计.md](docs/design/流程引擎核心设计.md) | BPMN 子集引擎：定义 / IR / 执行语义 / 持久化 / 调度 / 历史 |
| [openapi/](openapi/)                                               | spec-first 契约（8 域 + common）                           |
| [testcases/README.md](testcases/README.md)                         | QA 用例文档索引（提案态，非验收证据）                      |
| [e2e/README.md](e2e/README.md)                                     | E2E 前置、断言口径与历史红板                               |
| [deploy/测试环境部署清单.md](deploy/测试环境部署清单.md)           | 单 JAR 测试环境部署                                        |

文档站：`pnpm docs:dev` 本地预览，`pnpm docs:build` 构建静态站点。

文档站部署：`.github/workflows/docs.yml` 在 `main` 分支的 `docs/`、`website/` 变更后构建并发布到 GitHub Pages（也可手动触发）。首次需在仓库 Settings → Pages → Source 选 **GitHub Actions**；站点地址默认按仓库推导为 `<owner>.github.io/<repo>/`，自定义域名或子路径部署用仓库变量 `DOCS_SITE_URL`（协议+域名，不含路径）和 `DOCS_BASE_URL`（以 `/` 开头和结尾，根路径填 `/`）覆盖。

## 路线图

| 阶段 | 状态        | 范围                                                                                                                                                        |
| ---- | ----------- | ----------------------------------------------------------------------------------------------------------------------------------------------------------- |
| 一期 | ✅ 已完成   | 设计 → 发布 → 建单 → 审批 → 分派 → 接单 → 办结全链；设计器 / 运行态 / 工作台；流程引擎、分派、SLA、组织、消息、审计、机器接入；中后置审批闸、会签与全链 E2E |
| 二期 | 🚧 持续推进 | 统计报表、排班值班全量、流程引擎族换轨、审批与流程深化；部分批次（SLA 催办/升级/任务时限、消息通知 N2–N5）已提前落码                                        |
| 三期 | 🧭 规划     | 出站回写与更完整的外部系统集成                                                                                                                              |

批次级执行序与验收口径以 [docs/rewrite-plan.md](docs/rewrite-plan.md) 为准。

## 贡献

- 动手前先读 [AGENTS.md](AGENTS.md)：项目定位、架构规则、门禁与「当前状态」是唯一权威。
- 改接口先改 `openapi/`；改设计敏感区先读对应域设计文档，落码后同步回填。
- 提交前跑对应门禁：前端 `pnpm gate`、后端 `./gradlew build`、全链 `pnpm e2e`；非零即红，不做静默跳过。
- 提交信息沿用 Conventional Commits（如 `feat(web): ...`、`fix(flow): ...`、`docs: ...`）。
- 本仓当前未配置远端；托管与 PR 流程确定后按平台模板补充。

## 许可证

本仓为内部项目，暂未声明开源许可证。对外分发前请先补充 `LICENSE`。

---

<p align="center"><sub>Built with Kotlin · Spring Boot · PostgreSQL · React · Vite · StyleX · TanStack · QuickJS · bpmn-js</sub></p>
