# AGENTS.md — Kortex2

## 项目定位（先读）

Kortex2 是对现有 Kortex（`/Users/yidafu/github/Kortex`，**只读参考仓，勿在本工作区改动它**）中**表单系统**的全栈重新实现。2026-11-05 用户裁定：范围 = 后端 + 前端，技术栈沿用原 Kortex 选型。只重实现表单子系统及其直接依赖面，不复制整个平台。2026-11-05 用户告知：**原仓已废弃**（不再演进），角色从活的参照转为冻结行为基线 + 文档存档；Kortex2 为表单域唯一存续实现，无回退目标，落地验证从「值得做」升级为「必须做」。

原系统中「表单系统」的边界（对照参考实现时按此取材）：

| 层         | 原仓位置                                                           | 内容                                                                                                                                                                                  |
| ---------- | ------------------------------------------------------------------ | ------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| 前端设计器 | `packages/form-designer`（@kortex/form-designer）                  | 设计器工作台：canvas / widget-panel / property-panel（basic/options/validation/linkage/compute/agg/semantic/storage/default 属性卡）/ schema / sql-keywords / agg-rules               |
| 前端渲染器 | `packages/form-runtime`（@kortex/form-runtime）                    | 动态表单渲染：renderer / fields / registry / condition（联动）/ subtable* / validate / json-schema / dict / mask / sanitize / pipeline / normalize                                    |
| 后端表单域 | `modules/kortex-design` → `dev.yidafu.kortex.design.modeling.form` | core（FormDef / FormField / FormLayout / FormVersion / FormPublish / WidgetRegistry 等服务）、domain/repository + domain/table、web（Forms / FormWidgets / FormMetaAggregate 控制器） |
| 契约       | `openapi/design.yaml`                                              | spec-first；`/forms*`、`/form-widgets*` 端点是前后端唯一接口来源                                                                                                                      |
| 依赖包     | `packages/{api-client, ui, i18n, test-utils}`                      | 契约客户端 / StyleX 组件层 / 文案 / dev-only 测试装配                                                                                                                                 |

## 权威文档（改敏感区前必读，均在原仓）

- `docs/design/tech/M03-表单设计器.md` — 表单设计器设计权威
- `docs/design/tech/M04-元数据与表结构治理.md` — 表单驱动建表 / DDL 审核通道
- `docs/design/tech/M05-节点表单绑定.md` — 节点级字段权限与绑定
- `docs/design/tech/M07-业务单据.md` — 运行态数据读写（§12 自由表组为设计权威章节）
- `docs/decisions.md` — 决策全文；表单相关关键决策：**D20**（组件类型注册表）、D34、D35、D40、D44
- 原仓根 `AGENTS.md` 有 45KB，勿通读，按需 grep 表单相关条目
- **本仓** `docs/design/表单域核心设计.md` — Kortex2 表单域落码设计权威（2026-11-06，P2/P3/P4/P6 依据）：系统性模式映射（后端 12 + 前端 7 + 运行态扩展点 8 项）、运行态写接管双载体（§4，裁定 R1–R3）、扩展点目录、职责覆盖矩阵、rewrite-plan 分步取材对照；`docs/rewrite-plan.md` — 重写里程碑计划（P0–P6 步进纪律）

## 技术栈（基线沿用原 Kortex，偏离处以裁定注明）

- 后端：Kotlin 2.4.10 + JDK 25（LTS）+ Spring Boot 4.1（WebMVC）+ JetBrains Exposed 1.6.1 + Exposed Migrations（`exposed-migration-core`/`-jdbc`，diff 生成 SQL + 自建薄 runner，取代 Liquibase，2026-11-05 裁定；联动上抬 1.5→1.6.x，落地验证）+ PostgreSQL 19（2026-11-05 裁定；GA 2026-11-19，落地期镜像先 `18-alpine` 占位、GA 后切 19）；Gradle 9.8.2（原仓 9.7.1，绿地取当日最新 stable，2026-11-05）。JSON 序列化 = kotlinx.serialization 1.12.0（2026-11-05 裁定，取代 Jackson；运行时基于 Kotlin 2.4.10 构建，`org.jetbrains.kotlin.plugin.serialization` 随 Kotlin 钉 2.4.10）：Boot 4.x 检测到 `Json` 即自动装配 `KotlinSerializationJsonHttpMessageConverter`，但 **Jackson 共存时 Spring 优先 Jackson** → jackson 须从 starter 排除或显式重排 converter 优先级（actuator 等框架内部对 jackson 的残余依赖能否彻底移除，落地验证；4.1 已修 codec 定制不生效 bug #51842）；全仓统一单例 `Json` 配置并强制 `ignoreUnknownKeys=true`（kotlinx 默认未知键抛错，与 Jackson 宽松默认方向相反，spec 演进容错必须开），`encodeDefaults`/`explicitNulls` 与 OpenAPI required/optional 语义显式对齐。虚拟线程最大限度启用（JDK 25，2026-11-05 裁定）：`jvmToolchain(25)` 显式钉版（原仓未钉 toolchain，兼作可复现性改进）；`spring.threads.virtual.enabled=true` 显式声明作文档化（Boot 4.1+JDK 25 多篇实测口径为默认 VT，落地以官方文档校准）；JEP 491（JDK 24+）synchronized 不再 pin 虚拟线程 → quickjs-kt JNI 与 JDBC 驱动 pinning 风险解除；Hikari 池按 PG 会话预算独立设定（VT 不解除连接池瓶颈）；JFR `jdk.VirtualThreadPinned` 纳入压测留证；Exposed 事务虚拟线程回归 + QuickJS 求值压测；结构化并发/Scoped Values 在 25 仍 preview，禁 `--enable-preview`。detekt 2.0.0-alpha.6（基于 Kotlin 2.4.10 编译、JDK 25 验证；**硬门禁**——2026-11-05 继承原仓批13 口径随空脚手架直接落地，config/detekt/detekt.yml 逐条偏差写理由，违规即 check 红）。Kotlin 2.4.10 为绿地上抬（原仓 2.3.21，2026-11-05 裁定），放弃原仓实测组合背书，落地需重验：KSP 2.4.x 组合、quickjs-kt 的 coroutines 钉版是否可随 boot BOM 供版退役、Kotlin 2.4 对 jvmTarget 25 的支持矩阵（钉版事实：central 现有 2.4.21 stable 同线 patch，上抬随下次裁定）
- 前端：React 19 + TypeScript 7 + Vite 8（rolldown/oxc）+ StyleX + Radix Primitives + TanStack Query/Router/Form/Table；React Compiler 启用（2026-11-05 裁定，推翻原仓「暂缓」立场；启用配方照原仓趟通口径：`oxc-transform-react` + `react({ compiler: { logDiagnostics: true } })`，rolldown 链下 Babel 插件不可用。两项代价：落地时量化 chunk 增量，与首包目标冲突时回报裁定；编译产物语义不经 vitest 转换链，由产物冒烟 + Playwright E2E 兜底）；禁手写 rolldown 分组（原仓白屏事故：chunk 循环依赖 → CJS 互操作，构建门禁拦不住，产物级冒烟为唯一可信门禁）
- 契约：spec-first OpenAPI → openapi-generator（Kotlin 接口收口，`serializationLibrary=kotlinx_serialization` 生成 `@Serializable` DTO，2026-11-05 随 JSON 裁定；生成物不入库每构建再生成）+ openapi-typescript（前端类型，生成物入库走 diff 门禁）；继承原仓 oasdiff breaking 门禁（tag 基线 `contract-baseline`，ERR 拦/WARN 放行；git init 后先打基线 tag）
- 测试：JUnit 5 + Testcontainers（PostgreSQL）；Vitest + Testing Library + 自研 stubFetch 请求桩（不引 MSW）；Playwright 最小 E2E 1 条主链路（设计器搭表单 → 发布 → 渲染器回填提交，2026-11-05 裁定）

## 当前状态与脚手架

**前后端空脚手架已落地、双链全绿（2026-11-05；用户裁定：脚手架不携带域实现与真实契约内容）**。目录结构（镜像原仓布局）：入口 `kortex-app` 留仓库根，域模块居 `modules/`，前端 pnpm workspace 同置仓库根（工程名 kortex-ui），两条构建链互不感知：

```
kortex-app/               # 装配入口：Boot 启动类 + application.yaml（VT/数据源/迁移配置）+ migrations/（空，随域落码进 SQL）
modules/
  kortex-bom/             # java-platform 版本约束（exposed 全家 / kotlinx-serialization-json / kotlinx-datetime）
  kortex-common/          # 平台横切内核：KJson 单例 / ApiEnvelope+ErrorCodes / 全局异常处理 /
                          # KortexWebConfiguration（/api 前缀 + 信封 converter 装配）/ AuditColumns / MigrationRunner
  kortex-api/             # 契约生成收口（openapi-generator kotlin-spring；生成物不入库每构建再生成）
  kortex-design/          # 表单设计域空壳（零源码，依赖面备齐；包基 dev.yidafu.kortex.design.modeling.form）
openapi/
  design.yaml             # 探针契约：仅 GET /ping（双端生成管线验证用）
  common.yaml             # 平台共享组件：分页/幂等参数 + ErrorEnvelope/FieldIssue + 标准错误响应
apps/web/                 # 前端入口：home 占位页 + AppShell；React Compiler 已启用（oxc-transform-react）
packages/
  api-client/             # 契约客户端（openapi-fetch + 信封解包中间件 + ApiError；gen/ 入库走 diff 门禁）
  form-designer / form-runtime / ui   # 空壳包（依赖面备齐；ui 带 tokens.css token 基线）
  i18n / test-utils       # zh-CN 基线 + initLocale；setup + stubFetch 请求桩
tools/
  contract-gen/scripts/   # gen.sh（FE 类型）/ check-breaking.sh（oasdiff 门禁）/ extract-form-slice.{sh,rb}（表单契约一键重提）
  verify-web-build.mjs    # 产物冒烟门禁（pnpm smoke:web）
```

表单契约内容零携带：随 M03 落码跑 `bash tools/contract-gen/scripts/extract-form-slice.sh` 从原仓一键重提（`/forms*`、`/form-widgets*` 路径 + schema $ref 闭包完整），届时删 /ping 探针并随提交重钉 contract-baseline。

命令基线（实测口径）：

```bash
# 前端（pnpm 10.34.5；本机 PATH 已指 /opt/homebrew/opt/pnpm/bin，.zshrc 已改）
pnpm install
pnpm dev              # apps/web 开发服（/api → localhost:8080，KORTEX_API_TARGET 可覆写）
pnpm build            # vite build（React Compiler 启用）
pnpm smoke:web        # build + 产物冒烟（唯一可信产物门禁）
pnpm typecheck        # 各包 tsc --noEmit（pnpm -r --if-present）
pnpm lint             # oxlint -c oxlint.json .
pnpm fmt              # oxfmt .
pnpm test             # vitest run（workspace projects）
pnpm contract:gen     # openapi/design.yaml → packages/api-client/src/gen/design.d.ts（入库走 diff 门禁）
pnpm contract:check   # contract:gen + git diff --exit-code
pnpm contract:breaking  # oasdiff vs tag contract-baseline（--fail-on ERR；基线随首 commit 建立）

# 后端（Gradle 9.8.2 wrapper，腾讯镜像；JDK 25 = homebrew openjdk@25 经 gradle.properties 直采，CI 由 foojay 自动供给）
podman machine start  # 先决
export DOCKER_HOST=unix://$(podman machine inspect --format '{{.ConnectionInfo.PodmanSocket.Path}}')
export TESTCONTAINERS_RYUK_DISABLED=true
./gradlew build       # 门禁全链：编译 + ktlint + detekt（均硬门禁）+ IT（ScaffoldBootIT：PG 真库装配探针）
./gradlew :kortex-api:openApiGenerateDesign   # 后端契约生成单跑检查（compileKotlin 已依赖）
./gradlew bootRun     # 本地起服（需本地 PG：KORTEX_DATASOURCE_* 环境变量，缺省 127.0.0.1:5432/kortex2）
```

## 门禁（严格要求，2026-11-05 继承原仓门禁体系落地）

**原则（承原仓）：门禁是退出码语义——非零即红，无静默跳过；跳过门禁 = 未完成。**

| 门禁     | 命令              | 口径                                                                                                                                                                                                                                      |
| -------- | ----------------- | ----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| 后端全链 | `./gradlew build` | 编译 + **ktlint**（.editorconfig 口径，`ktlint*Check` 并入 check 链，生成目录排除）+ **detekt**（`detektMain`/`detektTest` 挂 check 链，默认规则集 + config/detekt/detekt.yml 逐条理由偏差，不留 baseline）+ 单测/IT                      |
| 前端全链 | `pnpm gate`       | typecheck（TS7 工作区）→ oxlint → **oxfmt --check**（生成物目录排除）→ vitest → contract:check（重生成 + git diff --exit-code）→ contract:breaking（oasdiff vs tag contract-baseline，ERR 拦）→ smoke:web（产物级冒烟，唯一可信产物门禁） |

- detekt 调优基线整体继承原仓 `config/detekt/detekt.yml`（批13 清账口径：真问题修代码、系统性误报逐条写理由调本文件）；Kortex2 侧新增偏差须随变更评审写明理由。
- ktlint 14.2.0 承原仓：Gradle 侧零配置，格式口径唯一出处仓库根 `.editorconfig`；生成目录（/build/generated/）双工具（ktlint/detekt）均按绝对路径断言排除。
- 生成物 `packages/api-client/src/gen/**` 不进 oxfmt（`.oxfmtrc.json` ignorePatterns 承原仓）——否则 contract:gen 重生成与 oxfmt 格式口径互相打架，两个门禁互斥（2026-11-05 实证）。
- 契约破坏性变更基线 tag `contract-baseline` 随首提交建立；有意收紧时随变更重钉：`git tag -f contract-baseline <commit>`。

### 2026-11-05 落地实证（技术栈裁定的验证结论，勿凭印象推翻）

- **契约生成（kotlinx 裁定的落地口径）**：openapi-generator kotlin-spring 7.25 **无视** `serializationLibrary=kotlinx_serialization`（静默回退 Jackson 注解，实证）。落地 = `additionalModelTypeAnnotations=@kotlinx.serialization.Serializable` 全模型补注（值必须带 `@` 前缀，否则生成裸限定名语法错误）+ jackson-annotations compileOnly（生成物 Jackson 注解运行时惰性）；typeMappings 值必须**短名**（带点号值被 sanitize 成畸形类名如 `KotlinxdatetimeInstant`）。
- **契约时间载体**：`kotlinx.datetime.Instant`（0.8.0；java.time.Instant 无 kotlinx 内置 serializer——编译实证；kotlinx-datetime 0.7+ 移除 java 互转扩展，转换走 `Instant.fromEpochMilliseconds(...)`）。生成器 DateTime→短名 `Instant` + importMappings 全限定。
- **信封包装（ResponseEnvelopeAdvice 路线不可行）**：Spring 的 converter 选择与 serializer 解析均按**方法声明的返回类型**——advice 换体（DTO→信封/String）即 ClassCastException（实证）。落地 = 自研 `EnvelopeKotlinSerializationHttpMessageConverter`（覆写 Spring 7 新签名，运行时类型自解析 serializer 编信封），经 Boot `ServerHttpMessageConvertersCustomizer` → Spring 7 builder `withKotlinSerializationJsonConverter` 顶掉 kotlin-serialization 槽位。
- **Spring 7 converter 细坑**：泛型化 `KotlinSerializationStringHttpMessageConverter<T : StringFormat>`；构造器**不再自带默认媒体类型**——必须显式传，否则 content negotiation 聚合空列表（`MediaType List must not be empty`，context 启动炸）。
- **Jackson 可彻底移除**：kortex-app 全配置面排除 starter-jackson/spring-boot-jackson 模块 + com.fasterxml/tools.jackson 两组 → runtimeClasspath 零 jackson，平台面全绿。**actuator 无 Jackson 不可用**（HealthComponent 非 @Serializable 无 converter 可写 → 500，IT 实证）——actuator 暂缓引入，观测面落码时自研 `/api/health` 或重估最小 Jackson 面。
- **Boot 4.1 模块拆分**：TestRestTemplate 迁 spring-boot-resttestclient 且其自动装配不随 @SpringBootTest 生效——IT 用 `RestClient` + `@LocalServerPort`；converter 定制通道独立模块 spring-boot-http-converter。
- **Exposed 1.6 API**：eq/and 收敛为 `org.jetbrains.exposed.v1.core` 顶层函数（SqlExpressionBuilder 作用域对象 ERROR 级弃用）；exposed-spring-boot4-starter / exposed-migration-core/-jdbc 1.6.1 在架 ✓；薄迁移 runner 真 PG 实证通过（含 checksum fail-fast 语义）。
- **Kotlin 2.4.10**：钉版沿用裁定；central 现有 2.4.21 stable（同线 patch），上抬随下次裁定。detekt 2.0.0-alpha.6 规则集重排（LongParameterList 已不在 style 组）；已转硬门禁（调优基线继承原仓 config/detekt/detekt.yml）。
- **TypeScript 双轨**：根 devDep typescript=5.9.3 供 openapi-typescript peer（其依赖经典 ts.factory，TS7 下 `ts.factory undefined` 即崩）；各包 devDep ^7.0.2（TS7 工作区 typecheck 全绿）。TS7 注意：JSX 文件必须 `.tsx`。i18next/react-i18next peer 声明 `^5||^6` 对 TS7 警告可容忍。
- **React Compiler**：apps/web devDep `oxc-transform-react@^0.157.0`（plugin-react 6.2.1 peer `<0.157` 警告可容忍）+ `react({ compiler: { logDiagnostics: true } })`；产物构建全绿，首包 index chunk 118KB gzip。
- **产物冒烟工具链**：vite preview 缺省绑 **IPv6 localhost（::1）**——127.0.0.1 探测恒拒连，须 `--host 127.0.0.1` 显式钉 IPv4；vite 8 exports 不暴露 bin 子路径，从 package.json bin 字段动态解析后以本 node 直启（不经 pnpm exec 中间进程，kill 不孤儿化占端口）。
- **门禁互斥坑**：contract:gen 重生成的 d.ts 与 oxfmt 格式口径不一致——生成物必须排除出 oxfmt（`.oxfmtrc.json` ignorePatterns 承原仓），否则 fmt:check 与 contract:check 永远一红一绿（2026-11-05 实证）。

## 必须继承的架构规则（表单域相关）

1. **契约优先**：openapi/ 是接口唯一来源，后端不渲染页面；改接口先改 spec 再生成，破坏性变更走 diff 门禁。
2. **组件类型注册表（D20）**：widget 层权威源 `kx_form_widget` 表，三来源 BUILTIN/CUSTOM/PLUGIN；**dataType 封闭集不开放注册**；默认组件全表唯一不可停用；**运行时数据不进表单版本快照**。
3. **版本三元组**：流程版本 + 表单版本 + 表结构版本绑定；发布打快照，运行中实例固定使用发起时版本。
4. **表单驱动建表**：DDL 只增不删；发布时人工审核执行并记录回滚 SQL。
5. **后端分层**：core/domain/infra/web 四层按子域镜像（表单子域落位 `modeling/form/{core,domain,infra,web}`）；映射器收编各层根 `mapper/` 包；`*Tables.kt` 与行 POJO 收编 `domain/table/`、`*Repository*.kt` 收编 `domain/repository/`；域内不建 common/ 杂物包；单测树同步镜像。
6. **Kotlin 禁止全限定类名**：先 import 再用短名；冲突用别名 import（生成 wire DTO 侧 `Mdl*`/`Wire*`，契约/core 侧 `Domain*`）。
7. **Exposed 纪律**：仅作运行时映射/查询 DSL，禁运行期建表；平台自有表变迁走 **Exposed Migrations**（2026-11-05 裁定，取代 Liquibase）：Kotlin `Table` 对象为 schema 唯一权威源，dev/CI 由 `MigrationUtils` 对 live PG（Testcontainers）diff 生成 SQL 脚本 → 人工审核入库 → 启动时自建薄 runner 按历史表（版本 + 校验和）顺序应用；Exposed Migrations 自身无执行器/历史表/回滚，回滚 SQL 随迁移人工归档；乐观锁 CAS 更新；平台自有表时间列一律 timestamptz（D42 教训：naive TIMESTAMP 实测差 8h）。
8. **前端**：表单状态机 = TanStack Form（不引 Redux/Zustand）；样式只用 StyleX 原子样式（token 对齐原仓 `docs/design/ui/assets/kortex.css`）；路由代码式集中（单点路由表）；服务端状态走 TanStack Query。
9. **表达式双栈（D2）**：业务规则表达式（表单校验/计算/默认值）在服务端 QuickJS 沙箱求值，不下放前端执行。

## 设计模式（代码级定式，落码与评审对照）

横切面已落 `kortex-common`（全仓共用，改横切面即改此模块，不动各域）；域内定式为约定谱（空脚手架期无域代码），随 M03 落码沿用。

| 定式                    | 落点                                                                                      | 要点                                                                                                                                                                                                                                                                                                                                                 |
| ----------------------- | ----------------------------------------------------------------------------------------- | ---------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| 统一响应信封            | `kortex-common` `api/ApiEnvelope` + `web/EnvelopeKotlinSerializationHttpMessageConverter` | `{code, message, data, traceId, messageKey}`；spec 不逐端点包裹（数据面建模），成功由 converter 写路径统一包装；已是信封原样透传；非 JSON 响应不包装；以运行时类型自构 serializer 编码（kotlinx 泛型擦除 + Spring 按声明类型选 serializer 双坑，advice 路线不可行，缘由见文件头注释与落地实证）                                                      |
| 全局异常收口            | `kortex-common` `web/GlobalExceptionHandler`                                              | 全部错误同构信封 + `messageKey`（FE i18n 稳定检索键）；脚手架占位端点抛 `NotImplementedError` → 50101 显式可辨，不落 50001 假象；handler 返回类型必须显式带泛型实参（kotlinx converter 依静态返回类型取 serializer）                                                                                                                                 |
| 错误码段位              | `kortex-common` `api/ErrorCodes`                                                          | 五位 = 三位 HTTP 状态 + 段内序号；新错误码随域落码在各自 api 包扩段内条目                                                                                                                                                                                                                                                                            |
| 单例 Json + MVC 装配    | `kortex-common` `json/KJson` + `web/KortexWebConfiguration`                               | 全仓唯一 `Json`（三开关语义见环境坑），HTTP 面与 JSONB 列解码共用；`platformJson` bean 供 Boot 4.1 探测；信封 converter 经 `ServerHttpMessageConvertersCustomizer.withKotlinSerializationJsonConverter` 顶槽装配（Jackson 全家从 kortex-app 全配置面排除，落地实证见当前状态节）；平台包（`dev.yidafu.kortex.**`）控制器统一挂 `/api` 前缀（包谓词） |
| 表组合                  | `kortex-common` `db/AuditColumns`                                                         | 审计四件套（create_by/create_time/update_by/update_time）接口混入平台自有表；时间列恒 timestamptz + `OffsetDateTime` 载体（D42）                                                                                                                                                                                                                     |
| 薄迁移 runner           | `kortex-common` `migration/MigrationRunner`                                               | `ApplicationRunner` 启动按文件名升序应用 `classpath:migrations/*.sql`；历史表记（版本 + sha256），已应用脚本被改即 fail-fast；单文件单事务（半途失败整体回滚）；`kortex.migration.enabled=false` 仅限显式豁免                                                                                                                                        |
| Table + Row 载体        | 域 `domain/table/*Tables.kt`                                                              | `Table` 对象仅运行时映射声明（D21 禁 SchemaUtils）；行 POJO `*Row` 为纯数据类型，唯一持久化接触点 = 伴生 `of(ResultRow)`（持久化栈替换时连伴生一起换，类型本身存活，core/web 不动）；与 spec 同源的 enum 就近声明（如 `FormStatus`）；索引在 `init` 显式命名                                                                                         |
| Repository + 声明式事务 | 域 `domain/repository/`                                                                   | 仓不发起新事务，`@Transactional` 声明在 core 服务层（exposed-spring-boot4-starter 桥接为 Exposed 事务）；读恒过滤逻辑删除位；更新走乐观锁 CAS（version_no）                                                                                                                                                                                          |
| 分层调用                | `web → core → domain` 单向                                                                | web 实现生成接口、`mapper/` 收口 DTO 映射（规则 5/6 Wire↔Domain 命名）；core 编排事务与入参钳制（分页 page ≥ 1、size 1..200 在服务层钳制）；infra 随落码承载出站技术细节                                                                                                                                                                             |
| 组件注册表（D20）       | `kx_form_widget` 表 + 域 core WidgetRegistry 服务                                         | widget 权威源，三来源 BUILTIN/CUSTOM/PLUGIN；dataType 封闭集不开放注册；默认组件全表唯一（规则 2，随 widget 域落码）                                                                                                                                                                                                                                 |
| 前端注册表/管线         | `form-runtime` `registry/`、`condition/`、`pipeline/`                                     | 字段渲染注册表 + 联动条件求值 + mask/sanitize/normalize 顺序管线（随渲染器落码，行为对齐原仓）                                                                                                                                                                                                                                                       |

## 架构优化（相对原仓的已定改良，含理由与代价）

「结构可清理优化，不必逐行照抄」（工作方式）的已定项；栈级偏离与重验义务见技术栈节，不在此重复。

| 面          | 原仓                                                                                | Kortex2                                                                                                         | 理由 / 代价                                                                                                    |
| ----------- | ----------------------------------------------------------------------------------- | --------------------------------------------------------------------------------------------------------------- | -------------------------------------------------------------------------------------------------------------- |
| schema 迁移 | Liquibase                                                                           | Kotlin `Table` 对象为唯一权威源：Exposed Migrations diff 生成 SQL → 人工审核入库 → 自建薄 runner 执行（规则 7） | 消 changelog 双源、迁移即代码；代价 = 无自动回滚（SQL 随迁移人工归档）、PG 列类型漏检须人工核对（环境坑）      |
| JSON 序列化 | Jackson                                                                             | kotlinx.serialization 全仓统一（KJson 单例三开关）                                                              | 与 Kotlin 类型系统/空安全一致、多态显式；代价 = 未知键默认抛错与 converter 泛型擦除，均已定式收口（环境坑）    |
| 依赖管理    | spring-dependency-management 插件 + bom strictly 钉版（quickjs-kt coroutines 补丁） | 纯 `platform()` 口径：`kortex-bom`（java-platform）+ boot BOM，版本唯一出处 `gradle/libs.versions.toml`         | Gradle 冲突消解自动取高版，钉版补丁随表达式栈落地验证后退役；代价 = 上抬组合放弃原仓实测背书（重验项见技术栈） |
| 可复现构建  | 未钉 toolchain                                                                      | `jvmToolchain(25)` 集中声明于根构建 + foojay resolver                                                           | 本机与 CI 同源 JDK 25，构建可复现；CI 无本机 JDK 由 resolver 自动下载兜底                                      |

## 模块解耦与替换边界（2026-11-05 用户裁定）

模块之间一律解耦，以「方便替换」为设计约束；新增模块/依赖边按本节核对：

- **依赖方向单向无环**：`kortex-app（组装根）→ 域模块（kortex-design…）→ {kortex-api, kortex-common}`；common / api 不反向依赖域模块；kortex-bom 只出版本约束无代码。现状依赖图已合规（common、api 零项目依赖，design 单向两出边）。
- **域间零依赖**：域模块之间禁止编译期依赖；跨域协作走 kortex-api 契约接口或 app 组装层编排（当前单域，规约先行）。
- **shared kernel 纪律**：kortex-common 只放平台横切面（信封/异常/Json/审计列/迁移/MVC 装配），域业务类型禁止进 common；common 膨胀时按面拆分（如 web/db 分立），拆分仍守本节方向规则。
- **替换边界 = 各自稳定面**：
  - 前后端之间：openapi 契约（kortex-api 生成物），两侧实现整体可换；
  - 域实现：以模块为单位整体替换，对外稳定面 = 生成接口实现（web）+ core 服务 + 迁移脚本（表结构）；
  - 持久化栈（Exposed/PG）：联动替换 common.db + 域 `domain/table` + `domain/repository` + 迁移链路，core/web 契约面不动（`*Row` 纯数据存活，见设计模式节）。
- **前端同理**：form-designer / form-runtime 互不依赖，共享面收敛在 api-client / ui / i18n（pnpm workspace 落地时执行）。

## 环境坑（继承自原仓）

- Testcontainers 用 podman（非 Docker Desktop）：`podman machine start` 后设 `DOCKER_HOST=unix://$(podman machine inspect --format '{{.ConnectionInfo.PodmanSocket.Path}}')` 并加 `TESTCONTAINERS_RYUK_DISABLED=true`；PG 镜像经 `docker.m.daocloud.io/library/postgres:19-alpine` 拉取后 `podman tag` 为短名（19 GA 前 `18-alpine` 占位；镜像源对新版同步有延迟，拉不到时回退官方源）。
- Exposed Migrations（1.6.1 口径）：自身只做 diff→SQL 生成，无执行器/历史表/回滚（官方文档甚至建议配 Flyway/Liquibase 执行——我们以自建 runner 取代）；列**类型**变更检测仅 H2 完整，PG 上可能漏检，生成脚本必须人工核对；手写 SQL 执行后需 `db.dialectMetadata.resetCaches()`；`generateMigrationScript()` 同名文件直接覆盖。
- kotlinx.serialization 严格语义（1.12.0）：未知键默认**抛错**（Jackson 默认忽略，方向相反）——HTTP 入口与 JSONB 列解码共用统一 `Json { ignoreUnknownKeys = true }` 单例；默认值字段默认不编码（`encodeDefaults=false`），DTO 默认值 ↔ OpenAPI optional 的语义映射需进契约样例回归，否则 oasdiff 放行的加字段变更可能在运行时炸。
- quickjs-kt（最新即 1.0.15）按 kotlinx-coroutines 1.11 编译（module metadata 硬依赖 `requires 1.11.0`）：运行时 coroutines 供版 <1.11 即 `NoSuchMethodError`（`$default` 合成方法无 ABI 保证，方向性 = 运行时须 ≥ 编译期）；硬规则只有「coroutines ≥ 1.11」。原仓因 dependency-management 插件压过 metadata 约束传播才需要 bom strictly + 插件级覆盖——Kortex2 走 platform() 口径时 Gradle 自动取高版，落地验证后钉版补丁可退役。
- Kotlin 块注释**可嵌套**：注释内出现 `/*`（如 KDoc 写 `migrations/*.sql`）会开永不闭合的嵌套注释，直到 EOF 才报 Unclosed comment——注释里写路径通配避开 `/` 紧随 `*`（2026-11-05 实证）。
- Byte 转十六进制：`byte.toString(16)` 负字节出 `-xx`、`String.format("%02x", byte)` 负字节出 8 位符号扩展——必须 `(it.toInt() and 0xFF).toString(16).padStart(2, '0')`（2026-11-05 实证，迁移 runner checksum 踩过）。
- 原仓的 `CODE_STATUS*.md` 是巨型状态快照，不是文档，勿当权威读。

## 工作方式

- 写 Kortex2 代码前先读原仓对应文件，行为对齐原实现；结构可清理优化，不必逐行照抄。
- **重写须先论证很大收益**（2026-11-05 裁定）：对既有代码（Kortex2 已落代码，或原仓对应实现的行为基线）推倒重写前，必须先给出「重写相对增量修改收益很大」的明确论证；论证不足一律在现有基础上修改。默认增量，重写是例外。
- 本文件随脚手架落地及时更新：真实命令、目录结构、新增用户裁定。
