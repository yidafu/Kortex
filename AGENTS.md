# AGENTS.md — Kortex2

## 项目定位（先读）

Kortex2 是对现有 Kortex（`/Users/yidafu/github/Kortex`，**只读参考仓，勿在本工作区改动它**）中**表单系统**的全栈重新实现。2026-11-05 用户裁定：范围 = 后端 + 前端，技术栈沿用原 Kortex 选型。只重实现表单子系统及其直接依赖面，不复制整个平台。2026-11-05 用户告知：**原仓已废弃**（不再演进），角色从活的参照转为冻结行为基线 + 文档存档；Kortex2 为表单域唯一存续实现，无回退目标，落地验证从「值得做」升级为「必须做」。

原系统中「表单系统」的边界（对照参考实现时按此取材）：

| 层         | 原仓位置                                                                                                                | 内容                                                                                                                                                                                                                                                                                                                                                                |
| ---------- | ----------------------------------------------------------------------------------------------------------------------- | ------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| 前端设计器 | `packages/form-designer`（@kortex/form-designer）                                                                       | 设计器工作台：canvas / widget-panel / property-panel（basic/options/validation/linkage/compute/agg/semantic/storage/default 属性卡）/ schema / sql-keywords / agg-rules                                                                                                                                                                                             |
| 前端渲染器 | `packages/form-runtime`（@kortex/form-runtime）                                                                         | 动态表单渲染：renderer / fields / registry / condition（联动）/ subtable* / validate / json-schema / dict / mask / sanitize / pipeline / normalize                                                                                                                                                                                                                  |
| 后端表单域 | `modules/kortex-design` → `dev.yidafu.kortex.design.modeling.form` + 顶级子域 dict / wotype（工单元数据，D41 迁出形态） | form：core（FormDef / FormField / FormLayout / FormVersion / FormPublish / WidgetRegistry 等服务）、domain/repository + domain/table、web（Forms / FormWidgets / FormMetaAggregate 控制器）；dict（字典类型/项 kx_dict_type + kx_dict_item，FLAT/TREE）；wotype（工单类型三级树 kx_wo_type + 业务号前缀 + 表单单值绑定）——2026-11-06 补充，设计 = 表单域核心设计 §5 |
| 契约       | `openapi/design.yaml`                                                                                                   | spec-first；`/forms*`、`/form-widgets*` 端点是前后端唯一接口来源                                                                                                                                                                                                                                                                                                    |
| 依赖包     | `packages/{api-client, ui, i18n, test-utils}`                                                                           | 契约客户端 / StyleX 组件层 / 文案 / dev-only 测试装配                                                                                                                                                                                                                                                                                                               |

**运行规模假设（2026-11-06 用户提供，容量与裁剪的统一设计输入，全仓单一出处）**：集团 1 万人；承载内部全部工单业务，种类 30+（巡检 / 告警 / 热线 / 现场处置四类为代表）；活跃工单用户约 1,000；接入渠道多源（2026-11-06 补充，举例非穷举）：电话录入 / APP 自助 / 系统 API / IoT 告警自动创建 / 热线系统推送 / 轮询拉取业务系统；统计报表口径（2026-11-06 补充，用户提供，两批）：维度 = **部门（人员）× 日 × 工单类型** 三轴聚合（= 原仓 D29 报表五维 DEPT/WO_TYPE/PROCESS/HANDLER/DATE 中四维；PROCESS 维随表单域 R1 去流程化自然消失）；职责（指标族）= 受理量、按时率、超时率、满意度、人员绩效（按时/超时判定权威 = SLA 域 conclusion 词表 ON_TIME/OVERDUE；满意度/人员绩效事实源 ≈ 原仓 handlerFacts 评价分/办理面）；实现形态 = **双层**——实时看板（今日受理 / 在途 / 临期）走聚合表或缓存、月度全员报表走离线批处理。推算包络（非用户口径，压测前仅作容量核对）：人均日经手 10–20 单 → 全网日增 1–2 万单，告警类风暴为峰值主源；机器通道（API / 告警 / 推送 / 拉取）重试与风暴重复 → 创建面幂等必选（common.yaml 幂等参数既有位）、告警去重窗口随压测定参，写路径负载不以人工交互节奏为上界。结构性结论：单 PG 单库 + kortex-app 模块化单体装配充裕，分库分表 / 多租户展开不做（tenant_id 仅预留位）；统计实现随双层形态（不做在线大聚合）：看板聚合表 / 缓存写入基数 = 部门数 × 工单类型 30+（日增低几百组）量级可控，离线批处理不占在线容量；各域消费结论见域设计文档（表单域 §1.3 / 分派域 §2 / 人员组织域 §2）。

## 权威文档（改敏感区前必读，均在原仓）

- `docs/design/tech/M03-表单设计器.md` — 表单设计器设计权威
- `docs/design/tech/M04-元数据与表结构治理.md` — DDL 审核通道 / 表结构治理基线（「表单驱动」触发链不继承——R6 反转为表结构先行 + 引用绑定，2026-11-06，见本仓表单域核心设计 §4.10）
- `docs/design/tech/M05-节点表单绑定.md` — 节点级字段权限与绑定
- `docs/design/tech/M07-业务单据.md` — 运行态数据读写（§12 自由表组为设计权威章节）
- `docs/decisions.md` — 决策全文；表单相关关键决策：**D20**（组件类型注册表）、D34、D35、D40、D44
- 原仓根 `AGENTS.md` 有 45KB，勿通读，按需 grep 表单相关条目
- **本仓** `docs/design/表单域核心设计.md` — Kortex2 表单域落码设计权威（2026-11-06，P2/P3/P4/P6 依据）：系统性模式映射（后端 12 + 前端 7 + 运行态扩展点 8 项）、运行态写接管双载体（§4，裁定 R1–R6——R4〔2026-11-06 用户裁定，§4.9〕：工单主表基本信息列集〔截止时间/坐标/主子类型/开始处理/完成时刻〕+ 所有工单普适延期，deadline_at 权威上移主表；R5〔同日〕：机器主体 sys:* + 渠道溯源双列 source_channel/source_system；R6〔同日，§4.10〕：表结构先行——建表独立成步〔内置表建模器 + 审核通道〕+ 表单引用绑定〔强制全绑定 / 一表单族一表组〕，kortex-design 切子域优先）、扩展点目录、职责覆盖矩阵、rewrite-plan 分步取材对照；§4.11 工单表单与工单状态机执行器（2026-11-07 用户裁定 R11——工单表单 = 工作台非审批附属品；自研对象 = 状态机执行器非通用流程引擎，职责封闭四项；基础字段 handler/pool/description/priority + 六态 PENDING_APPROVAL/PENDING_DISPATCH/PENDING_ACCEPT/PROCESSING/CLOSED/CANCELLED；审批与工单分流，工单不建流程实例）；§4.13 流程表单二次开发预留（2026-11-08 用户裁定 R12，激进档——三面：R12-a 节点视图解析 = E8 槽位 SpiRegistry 化〔流程域 M05 表驱动默认实现经 app 装配 FlowViewResolutionApi 桥，二开 Plugin 整体替换，不链式〕/ R12-b QuickJS 宿主函数库 = E17 `ScriptFunctionContributor`〔表单三键 + E2 共用，函数名进发布校验引用集、实现不进快照，**A3 顺带落缝**〕/ R12-c 任务生命周期同步钩子 = E18 `TaskFormHook`〔onTaskCreated seed 供给 → kx_flow_task.seed_json 经前端组合三读消费；onTaskSubmit 任务级 veto；均流程域命令事务内，边界不变式五条〕；渲染包组装维持不开放，流程侧落点 = 流程域核心设计 §2.14）；§5 工单元数据子域（2026-11-06 补充：dict / wotype 顶级子域 + widget 取材补强，裁定 R7–R10——R7 顶级子域 + 主数据纪律谱 / R8 聚合面并入 design.yaml 单文件 + 开放面裁〔rewrite-plan 待裁定①提案答案〕/ R9 声明性无读点缓存不建 / R10 wotype 无 BUILTIN seed + process 反查随去流程化裁）；`docs/design/包结构规范.md` — 全仓包结构规范（2026-11-06）：仓库布局/模块与包基/域内双范式判据/四层定式/命名/生成物与迁移落位/前端包约定/新结构准入，规则 5 与模块解耦裁定的结构面展开权威；`docs/design/UI风格与布局规范.md` — 全前端视觉与页面布局权威（2026-11-09）：token 唯一值表（双主题 light-dark，承 12 份 UI 设计稿既成体系 + 原仓 kortex.css 收口纪律）/AppShell 与导航三分区/页面五原型/主体内容布局四类型 L1–L4（封闭集，顶层布局唯一 + 嵌套 ≤2 + 禁三栏并列〔P3 除外〕与同屏双侧栏）/状态色映射/StyleX 实装口径/设计稿对照义务，规则 8 的 token 与布局面展开权威（原仓 kortex.css 降为取材参考）；`docs/rewrite-plan.md` — 重写里程碑计划（P0–P6 主链批次定义 + M1–M8 全域排期执行序权威——2026-11-07 依赖图重排裁定，批次 ID 不重命名锚点零破坏）；`docs/design/Kortex概要设计.md` — 全系统概要设计（2026-11-08，汇编态读序入口：定位/总体架构/域职责地图/技术栈/横切内核/关键机制/数据架构/里程碑，不承载裁定）

## 技术栈（基线沿用原 Kortex，偏离处以裁定注明）

- 后端：Kotlin 2.4.10 + JDK 25（LTS）+ Spring Boot 4.1（WebMVC）+ JetBrains Exposed 1.6.1 + Exposed Migrations（`exposed-migration-core`/`-jdbc`，diff 生成 SQL + 自建薄 runner，取代 Liquibase，2026-11-05 裁定；联动上抬 1.5→1.6.x，落地验证）+ PostgreSQL 19（2026-11-05 裁定；GA 2026-11-19，落地期镜像先 `18-alpine` 占位、GA 后切 19）；Gradle 9.8.2（原仓 9.7.1，绿地取当日最新 stable，2026-11-05）。JSON 序列化 = kotlinx.serialization 1.12.0（2026-11-05 裁定，取代 Jackson；运行时基于 Kotlin 2.4.10 构建，`org.jetbrains.kotlin.plugin.serialization` 随 Kotlin 钉 2.4.10）：Boot 4.x 检测到 `Json` 即自动装配 `KotlinSerializationJsonHttpMessageConverter`，但 **Jackson 共存时 Spring 优先 Jackson** → jackson 须从 starter 排除或显式重排 converter 优先级（actuator 等框架内部对 jackson 的残余依赖能否彻底移除，落地验证；4.1 已修 codec 定制不生效 bug #51842）；全仓统一单例 `Json` 配置并强制 `ignoreUnknownKeys=true`（kotlinx 默认未知键抛错，与 Jackson 宽松默认方向相反，spec 演进容错必须开），`encodeDefaults`/`explicitNulls` 与 OpenAPI required/optional 语义显式对齐。虚拟线程最大限度启用（JDK 25，2026-11-05 裁定）：`jvmToolchain(25)` 显式钉版（原仓未钉 toolchain，兼作可复现性改进）；`spring.threads.virtual.enabled=true` 显式声明作文档化（Boot 4.1+JDK 25 多篇实测口径为默认 VT，落地以官方文档校准）；JEP 491（JDK 24+）synchronized 不再 pin 虚拟线程 → quickjs-kt JNI 与 JDBC 驱动 pinning 风险解除；Hikari 池按 PG 会话预算独立设定（VT 不解除连接池瓶颈）；JFR `jdk.VirtualThreadPinned` 纳入压测留证；Exposed 事务虚拟线程回归 + QuickJS 求值压测；结构化并发/Scoped Values 在 25 仍 preview，禁 `--enable-preview`。detekt 2.0.0-alpha.6（基于 Kotlin 2.4.10 编译、JDK 25 验证；**硬门禁**——2026-11-05 继承原仓批13 口径随空脚手架直接落地，config/detekt/detekt.yml 逐条偏差写理由，违规即 check 红）。Kotlin 2.4.10 为绿地上抬（原仓 2.3.21，2026-11-05 裁定），放弃原仓实测组合背书，落地需重验：KSP 2.4.x 组合、quickjs-kt 的 coroutines 钉版是否可随 boot BOM 供版退役、Kotlin 2.4 对 jvmTarget 25 的支持矩阵（钉版事实：central 现有 2.4.21 stable 同线 patch，上抬随下次裁定）
- 前端：React 19 + TypeScript 7 + Vite 8（rolldown/oxc）+ StyleX + Radix Primitives + TanStack Query/Router/Form/Table；React Compiler 启用（2026-11-05 裁定，推翻原仓「暂缓」立场；启用配方照原仓趟通口径：`oxc-transform-react` + `react({ compiler: { logDiagnostics: true } })`，rolldown 链下 Babel 插件不可用。两项代价：落地时量化 chunk 增量，与首包目标冲突时回报裁定；编译产物语义不经 vitest 转换链，由产物冒烟 + Playwright E2E 兜底）；禁手写 rolldown 分组（原仓白屏事故：chunk 循环依赖 → CJS 互操作，构建门禁拦不住，产物级冒烟为唯一可信门禁）
- 契约：spec-first OpenAPI → openapi-generator（Kotlin 接口收口，`serializationLibrary=kotlinx_serialization` 生成 `@Serializable` DTO，2026-11-05 随 JSON 裁定；生成物不入库每构建再生成）+ openapi-typescript（前端类型，生成物入库走 diff 门禁）；继承原仓 oasdiff breaking 门禁（tag 基线 `contract-baseline`，ERR 拦/WARN 放行；git init 后先打基线 tag）
- 测试：JUnit 5 + Testcontainers（PostgreSQL）；Vitest + Testing Library + 自研 stubFetch 请求桩（不引 MSW）；Playwright 最小 E2E 1 条主链路（设计器搭表单 → 发布 → 渲染器回填提交，2026-11-05 裁定）

## 当前状态与脚手架

**当前阶段＝实施·一期·切片 A（2026-11-07 用户批准切片落码方案 v2，解除 2026-11-06「设计期不编码」裁定；2026-11-09 分期裁定见下段——一期 = 切片 A→B→C→D，顶层执行序权威 = `docs/rewrite-plan.md` §4.8）**：垂直切片 A/B 两轮——切片 A（本轮，写面先行）= 表单运行态写接口 + 参数校验：Phase 0 工程与契约底座（**已完成**：`:kortex-runtime`/`:kortex-dispatch` 注册、quickjs-kt 1.0.15〔coroutines 1.11 地板〕/jts-core 1.20.0 依赖、契约三域切片 design 37 + dispatch 22 + runtime.yaml 手铸 10、kortex-api 三域生成 + ConditionNode 手写密封族、/ping 删除）→ A1 平台底座子集（已提交）→ **A2 表单设计态最小面（2026-11-12 落码完成**：modeling.form 五表 kx_form_def/field/layout/version/widget + wotype 最小读面 kx_wo_type〔管理面 CRUD 随 C1，R10 无 seed〕；core 十九件 = 谓词族/状态机/事件词表/快照装配〔R6 二元锁定 bindings+tableVersions〕/发布校验链九条/五服务/绑定写面 + owner 首绑锁定环；契约 +2 端点 /forms/{formKey}/bindings GET·PUT；web /forms 族 18 端点 + /form-widgets 2 读端点〔延后面 50101 占位随 C1〕；WidgetSeedCatalog 24 BUILTIN + 幂等 seeder；迁移 V2；错误码 40425-40428/40927 等登记）→ **A3 QuickJS 栈（2026-11-12 落码完成**：新模块 `kortex-script`〔落位裁定 = 独立平台模块，承原仓 kortex-platform 拆分先例 + common 不膨胀纪律〕：P3.1 沙箱本体 BoundScriptEvaluator〔每求值一独立运行时 + 创建/关闭 Mutex 串行；ScriptLimits 缺省 100ms/32MB/64KB 上界 60s/256MB/1MB；compile = 体积/入口形态/双探针确定性，evaluate = 三键与 buildWriteData 共用底座〕+ E17 缝 ScriptFunctionContributor〔HostResult 封闭集/ScriptFunction/SpiRegistry 注册〔typeKey script-function-contributor + E8 占位随 SpiTypeKeys 续编〕/注册期校验六条/插件启停过滤〕；kortex-design 接线 Check09Scripts〔三键编译+零值试算〔样例映射同原仓〕+旧表达式键递归拦截〕+ FormScriptKeys + QuickJsScriptEvaluatorAdapter；quickjs-kt 1.0.15 四实证入 §4.13.2 注记〔KxError 须 class extends Error 才透传 message/绑定异常原样穿透且脚本可 catch（KX-HOST-ERR 前缀）/close 幂等/payload 通道为真嵌套 JSON〕；两模块 kover 双 100% + 121 测试）→ A3 后续（P3.1 + R12-b 函数库缝：`ScriptFunctionContributor` SPI 随 SpiTypeKeys 续编，表单域核心设计 §4.13.2）→ **A4 运行态写面（2026-11-12 落码完成，提交 ddcb98c**：kortex-runtime 全量——V4 迁移〔kx_work_order §4.9.1 全列集 + kx_wo_transition/kx_wo_pool/kx_wo_extension/kx_form_data_version + kx_form_def.publish_config 增列〕；WorkOrderStateMachine 纯函数〔六态 11 迁移〕+ WorkOrderCommandService〔三层幂等 + 同事务四件套 + SLA 接线恰一次；建单自动派单走 dispatchForWorkOrder 无注解直调——REQUIRES_NEW 看不见外层未提交行、REQUIRED 代理边界毒化建单事务，双坑实证〕+ DocumentSubmitService〔创建/更新两时点 + deadline·坐标定值链〕+ WriteTakeoverDispatcher〔三路互斥 + buildWriteData JSON 文本契约 + $ref 同批解析〕+ SubmitValidator 九规则链 + ExtensionService 普适延期〔固化审批人 + deadline 第二写入口〕+ DynamicTableGateway〔JDBC 收口 + 行界 B1 + 列类型 CAST——PG 严格类型无隐式转换实证〕；kortex-api runtime 手写契约包〔SubmitModels/FormDataWrite·Script·Read/RuntimePorts 端口族〕；RuntimePortDefaults 端口 stub 落池〔@ConditionalOnMissingBean〕；WorkOrderDispatchPort=stub 落池〔切片 B 换真〕/SLA no-op〔C4 换真〕/审批缺席〔D 换真〕；68 测试全绿 + app 起服 V3+V4 应用通过；**kover 技术债钉 95/83**〔并发防御臂单线程不可达——requireCas/conflictOf/replayOf/parseApprovers 已上提直测，C9 真并发 IT 收口回 100，全仓唯一显式登记的偏离〕）→ A5 收口（本轮）。切片 B（下一轮，分派域整段）= D1+D2+geo/GRID（§2.4.5 文件树全量）+ WorkOrderDispatchPort 真实（WorkOrderDispatchAdapter + poolKey 派生）+ R11-c 派单接线换真。逐段产出物/验收口径见 `docs/rewrite-plan.md` §4.7「垂直切片注记」；设计文档保持权威、随码同步回填（承载偏离/序列化形态等已回填各域文档）；分派域落码暂缓（随切片 B 启动）、前端双包（P4/P5）暂缓解除（随一期切片 C 落地，2026-11-09 分期裁定）；既有双链门禁维持绿。

**分期裁定（2026-11-09，一期/二期/三期）**：一期开发目标 = `docs/工单业务流程` 覆盖的工单能够**走完全部流程（新建 + 运行）**，控制功能点、聚焦核心；先导三族 = 20100 营帐（通用建单）/ 60100 一网统管告警（机器建单）/ 80100 水力模型（流程引擎转换样板档）。两项范围裁定：① **一期含最小审批面**——F0–F5（审批任务面）由 M6 前移一期切片 D，BPMN 子集 = 审批前置段最小面（种子预置固定审批模板，F6–F8 后移二期），80100 一期即走通含审批全链；② **前端全含**——渲染器 P4 + 设计器 P5 + 工作台最小面（WB3/WB1/WB2/WB4）落一期切片 C，Playwright 主链路升格全链 E2E（含审批）= 一期验收门禁。一期切片序：A（进行中）→ B（分派域整段，既定）→ C（C1 P2.7/dict/wotype 端点收口 → C2 平台底座补全 + 自研 /api/health 登记 → C3 W3/W4 端口 + P3.2 → C4 SLA 最小 S0–S2 → C5 渲染器 → C6 设计器 → C7 P6.2 + P6.3 最小 → C8 工作台最小面 → C9 P6.4 汇合 + R11-a..e + P6.1 + P6.5）→ D（F0–F5 + R11-f 审批桥最小真实化 + 全链 E2E 收口）。一期显式顺延（控制功能点）：F6–F8、S3/S4/S6–S8、RS 全量（fake 班表）、N2–N5（超期提醒）、R 全量统计、A3/A5/A6、I4/I5、WB5/WB6、D2 写回真实化/D4/D6、P6.3 全量、中后置审核全项（P0-1 缺口二期随流程域完备统一收口）；P0-2 出站回写立项三期。一期最小深度：超期仅标记不提醒；延期/终止 = 直接改 + 审计留痕（审批化随场外审批聚合二期）。权威 = `docs/rewrite-plan.md` §4.8「分期规划」——批次 ID 零改动，M 表执行位凡冲突处以 §4.8 为准；首包预算口径统一 = P4.1 定初值、P6.5 收口。

**流程域裁定（2026-11-07）**：维持自建引擎；流程规范 = **BPMN 2.0 子集**（固定约束，不另设 DSL/流程规范；「流程规范设计」不作为设计议题）；**BPMN XML 作者/交换层 + 发布期编译 IR + 运行时只执行 IR**（BPMN XML 保留 bpmn-js/审计/Flowable 退路；IR 为紧凑执行图，引擎零 XML 解析）；设计面收敛到内核/IR/执行语义/持久化/调度/历史/迁移（**2026-11-10 拆分**：引擎本体——FL 裁定 §0 / 原仓基线 §1 / 七件套 §2.3–§2.9 / 差分门禁 §2.11——自流程域核心设计.md 拆出为 `docs/design/流程引擎核心设计.md`，节号零改动，域装配面〔契约 §2.10/配置 §2.12/边界 §2.13/二开 §2.14/步进 §5〕留原文件；详见该文 §0/§2.3；内核组件/命令管线/行为模型/关键算法的落码评审粒度展开 = 同文 §2.5.5–§2.5.8，2026-11-07 补充；**FL0–FL9 已于 2026-11-07 批准生效**，涟漪已回填——表单域 §4.1 触发收窄 / §4.8 编排器族 / §4.10.3 三元分流 / R1 表述收窄 + D2 单栈修订〔本文件规则 9〕、SLA/分派域联裁先行回填、消息域 §7-14 解除阻塞、统计域 PROCESS 维挂流程域待裁定③、packages/bpmn 登记入包结构规范 §3.3；流程域 §7 待裁定条目仍为提案态，随里程碑排期联裁）。

**切片 C2/C5 并行落码批（2026-11-13，五路子代理并行 + 主会话集线，提交 0d3cae5/cece37a）**：① 审计 A1+A2（kortex-audit 新模块：audit.yaml 三读契约 + V8 迁移〔kx_op_log/kx_op_log_detail 复合主键预留 + REVOKE 双账号〕+ AuditRecorderImpl〔MANDATORY 同事务三表写 + 掩码内建三规则 fail-safe + 明细 2000 上限〕+ 双账号权限 IT，kover 六指标双百）；② 接入 I1+I2（kortex-intake 新模块：凭证六操作〔签发 fail-fast/状态机 CAS 40445·40944/rotate 一事务/secret 明文仅一次〕+ AK 验签链〔OpenApiAuthFilter order=-10 双闸 41302/三态同码 40141/常数时间比对〕+ CryptoBox〔AES-GCM enc:v1:，common crypto/ 横切，kortex.crypto.key〕+ IdempotencyPortImpl〔三结果型 begin〔23505 支路/5s 轮询〕+ REQUIRES_NEW 短事务 + CleanupJob〕，43 用例 kover 98.38/91.04 钉版〔残差三类注记挂账 I3/I4〕）；③ 消息 N1（kortex-message 新模块：message.api 契约〔KEvent 七字段 Instant+scope 三键+ActorSnapshot/eventType 禁连字符校验；OutboxPublisher MANDATORY F-M10-05-01；MessageEvents 33 常量起步集——dispatch.completed/cc 起步即登记〔§11-10 清偿〕〕+ 出箱实现〔insertIgnore/SKIP LOCKED 认领/FAILED 退避 60s×2^n 封顶 30min/上限 8/afterCommit wakeUp/就绪门〕+ V11 匹配列，29 用例 kover 六指标全百）；④ 人员组织 W0–W2（kortex-workforce：workforce.yaml 36 path/46 op + V10 五表 + 组织树〔HierarchyMatrix 层级矩阵覆写键/move 子树守卫/停用阻断 40910〕/班组树/人员〔生命周期状态机/主属三规则/画像聚合/skill-keys〕，kover 双百；W3 角色代理/W4 五端口随 C3）；⑤ C5 渲染器 P4（form-runtime 74 文件：registry 三级降级链/engine〔DynamicForm Facade + H1–H4 钩子族 + 提交锁〕/24 widget 全键/条件 8 算子/SUBMIT_STEPS 提交管线/字典批量预取/子表 CSV，136 用例 + oracle 锚双链，pnpm gate 全链绿）；⑥ **契约收编**（幂等/发件箱契约自 common 物理迁 kortex-api intake.api/message.api 手写契约包〔kortex-api 新增 api→common 依赖边，KEvent 引 ActorSnapshot〕；common outbox/idempotency 两包删除；PlatformTables 收缩为 FormDataChangeTable 单文件单权威〔跨域平台表：runtime 写壳 + audit 读面双消费〕；runtime/design/flow 14 文件切换〔KEvent 字段形态适配 8 构造点 + 幂等四态→三结果型〔旧 InFlight 40902 随 Conflict 合并退役〕+ afterCompletion 绑定 abandon〔回滚放行同键重试——旧底座「complete 先于业务提交」缺陷一并修复〕〕；flow 补 kortex-api 依赖边，双百保住）；⑦ 自研 `/api/health`（待裁定⑩前移项：信封包装 + db isValid 探测 + UP/DOWN 503；actuator 关闭重估选项随之关闭）；⑧ MigrationRunner 版本号数值排序修复（字典序 V10<V2 实测坑）；⑨ app 装配 audit/intake/message/workforce 四域 + kortex.crypto.key 配置位；gen.sh/oasdiff 扩三域输入源 + 三 d.ts 入库 + contract-baseline 重钉。五路并行执行注记：账号 5 小时限额两度触发（11:44 三路中断 13:44 重置恢复、14:27 workforce 尾段由主会话接手补齐 kover 双百）；dispatch 模块为并行会话在制品全程未触碰。

**表建模器提前批（2026-11-12，用户裁定「实现独立数据表（DDL）的设计页面功能」全栈）**：P6.2 主体自切片 C7 提前落码（先例 = kortex-flow T0；切片 A 主线 A2–A5 不受影响，独立成批）。产出五面：① UI 第 15 稿 `docs/design/ui/表单域/数据表建模器.html`（四页签：表清单/建模画布/方案与审核/DDL 台账；独立资产页 + 会话深链 `?from=modeling` 双形态）——表单设计器稿「表建模与审核」页签降级为「表结构引用」、工作台向导第②步落点改指本稿；② 契约 design.yaml 增 14 端点（/tables 7 + /schema-plans 6 + /ddl-change-logs 1，tag Tables/SchemaPlans/DdlLogs）+ SchemaPlanChange 手写密封族（kortex-api handWrittenSchemas，四变体 = 白名单四类）；③ 后端 kortex-design modeling.table 子域全量（五表 kx_table_registry/kx_schema_plan/kx_schema_change/kx_schema_version/kx_ddl_change_log + form 侧 kx_form_field_binding〔绑定写面/端点随 A2/C1〕；core 五服务 + StructureDiffer 白名单 diff 引擎 + DdlRenderer + CurrentSchemaReader + TableSeedCatalog〔kx_work_order 平台登记 + wo_alarm_record 示例〕+ web 三控制器；迁移 V1__design_modeling_table.sql〔Table 对象人工对照手写，Exposed Migrations diff 工具挂账基建批〕）；④ 前端 `/design/tables`（apps/web 管理路由，四页签真实页面 + TanStack Form 新建表 + stubFetch 组件测试；packages/ui TopNav 三分区壳件 + tokens.css §1 值表全量回填〔触发点 = 本批消费，§8 口径〕；api-client 增 fetchImpl 注入与 baseUrl 绝对化〔undici Request 相对 URL 实证坑〕）；⑤ 落码定案回填表单域核心设计 §4.10.4（端点清单/五表 DDL/状态机/相容矩阵值/白名单即时校验/seed 清单/错误码 40423-40426·40963·42247-42249）。门禁：kortex-design kover INSTRUCTION/BRANCH 双 100%（排除 domain/web 协议层与数据载体——口径见 build 脚本注；46 测试含 Testcontainers 全链 IT：建→审→执→登记→drift→checksum 篡改→部分回滚→回滚失败容错）；错误码占用表同步登记；contract-baseline 重钉 HEAD（Phase 0 删 /ping 漏重钉欠账顺带清偿）。

**工单表单裁定（2026-11-07，R11）**：工单表单 = **工单的工作台**，不是审批的附属品——生命周期不止于审批通过，审批之后才进入分派 → 接单 → 处理 / SLA → 回复 → 转派 → 关闭的主战场；工单表单是运营数据锚点（申请人看处理人/进度/预计响应；处理人只看本人技能组/工单池；主管做负载/时效/异常追溯）。**自研对象 = 工单状态机执行器，不是通用流程引擎**，职责严格封闭四项：① 工单状态的合法跃迁；② SLA 计时与超时触发（arm/disarm + 消费，不算策略/不跑扫描）；③ 派单路由的规则执行（组装触发 + 应用结果，规则资产与算法归分派域）；④ 审计事件的幂等记录（迁移日志 + event_id + outbox 同事务）。基础字段（标题/描述/优先级/状态/申请人/处理人/所属工单池/SLA 截止时间）由工单领域模型固化持有，主表为权威。**审批与工单分流**：审批前置段归流程域 BPMN 引擎（`kx_flow_task` 仅审批任务面）；工单不建流程实例、不进引擎变量/历史/迁移面，保持扁平六态（PENDING_APPROVAL / PENDING_DISPATCH / PENDING_ACCEPT / PROCESSING / CLOSED / CANCELLED）。若工单需求出现并行/会签/定时改道/流程变量/版本迁移，建模为审批流程，不扩状态机。设计权威：`docs/design/表单域核心设计.md` §4.11；边界见 `流程域核心设计.md` §2.13、`分派域核心设计.md` §7-8 注记、`工单工作台读面核心设计.md` §2-3/§7-2。

**设计器形态裁定（2026-11-10，R14）**：**业务建模工作台**——把「配置一个工单业务」收拢为以工单类型为锚的建模会话（表单画布 + 流程画布 + 块×节点绑定矩阵 + 类型卡同台，`/design/modeling/$typeCode`）。八项裁定 R14-a..h：形态 = **配置会话整合**（画布专门化保留、零新资产/零新版本轴/零持久化会话）；锚点 = wo_type（解析链 wo_type → form〔R10 单值〕→ 引用流程集；无审批类型降级四步会话）；绑定总览 = 工作台一等面（两稿对望页矩阵上收，只读总览 + 深链流程画布 formBinding 卡编辑）；一期 = 最小壳随切片 C6（建模路由壳 + 两画布 mount 嵌入 + 绑定总览只读 + **建模步骤条**五步五态〔✓/●/○/⛔ 四态一期，⚠ 随跨域预检二期〕）；发布 = 序列引导不合并管线（联合发布事务二期专项裁定）；包形态 = apps/web 路由层编排（form-designer / packages/bpmn 暴露 mount 边界，不新增包）。**追补 R14-i（同日）**：两画布稿（表单/流程设计器）按**工作台内嵌画布形态**重出——面包屑 = `设计 / 业务建模 · {wo_type} / 画布`、画布顶部会话上下文条（返回工作台 + 步骤条迷你态〔current 跟随画布〕+ 会话资产锚）、AppShell 设计分区主入口 = 工作台（两画布 = 深链，`/design/forms/$formKey` 保留 FD2 单宿主）；画布本体不动（R14-a 不变）。**追补 R14-j（2026-11-12）**：**搭建向导 = 步骤条硬锁序列引导运行形态**（「设计稿里需要搭建向导将表单和流程串起来」）——第 13 稿扩第 6 页签、载体并入工作台（同路由同组件，零新页面资产，R14-a 三零保持）；硬锁 = 当前步达标才解锁下一步（已达标步可回看重编辑，后续步条件预览可见操作锁定）；达标判据取**当前就绪**口径（≠ 步骤条 done 资产态口径——自由模式 = 资产地图、向导模式 = 行动清单）；空会话自动进入 + 显式入口可重进、⑤ 走完自动落回自由模式；原仓五步向导映射（step4 节点分派不入向导——FD7 归分派域留深链出口；WizardRail → stepbar 硬锁模式）；一期随 C6（硬锁纯前端推导零新端点）、FR7 降级同步四步；**画布侧**：三稿（表单设计器/流程设计器/流程表单设计）会话上下文条感知向导——返回去向 = 向导页签 + 迷你态后续步锁定形 + 「搭建向导 · 第 N 步」胶囊，画布本体不动（向导导航主权留工作台；稿面右上「向导态」切换钮演示）。权威 = `docs/design/表单设计器核心设计.md` §2-11（R14-j 行 + §2-11-4 画布侧行）+ `UI风格与布局规范.md` §4 P3 变体与会话基底/§7 stepbar（含迷你态 + 硬锁模式 + 迷你态向导形）+ 第 13 稿 `docs/design/ui/表单域/业务建模工作台.html`；流程域 §2.14 互指。

**前后端空脚手架已落地、双链全绿（2026-11-05；用户裁定：脚手架不携带域实现与真实契约内容）**。目录结构（镜像原仓布局）：入口 `kortex-app` 留仓库根，域模块居 `modules/`，前端 pnpm workspace 同置仓库根（工程名 kortex-ui），两条构建链互不感知：

```
kortex-app/               # 装配入口：Boot 启动类 + application.yaml（VT/数据源/迁移/crypto 键配置）+ migrations/（V1–V11：V2 设计态/V3 平台三表/V4 运行态/V5 dict·wotype/V7 分派/V8 审计/V9 接入凭证/V10 人员组织/V11 出箱匹配列）
modules/
  kortex-bom/             # java-platform 版本约束（exposed 全家 / kotlinx-serialization-json / kotlinx-datetime）
  kortex-common/          # 平台横切内核：KJson 单例 / ApiEnvelope+ErrorCodes / 全局异常处理 /
                          # KortexWebConfiguration（/api 前缀 + 信封 converter 装配）/ AuditColumns / MigrationRunner
  kortex-api/             # 契约生成收口（openapi-generator kotlin-spring；生成物不入库每构建再生成）
  kortex-design/          # 表单设计域（2026-11-12 P6.2 提前批落码 modeling.table 表结构子域全量；同日 A2 批落码 modeling.form 设计态最小面〔五表+发布校验链+绑定写面+widget 种子〕+ wotype 最小读面；dict/wotype 管理面随 C1）
  kortex-runtime/         # 表单运行态模块（2026-11-12 A4 全量落码：六态命令面/写接管双载体/九规则/动态表网关三件套；
                          # kover 95/83 技术债钉底〔C9 收口回 100〕；V4 迁移；端口 stub 落池——B/C4/D 批换真）
  kortex-dispatch/        # 分派域（2026-11-13 B-core 落码提交 693ac3b：六阶段管道 + 12 类分派器 + geo/GRID
                          #   + 决策/沙箱/纠偏 + 22 端点，130 用例 kover 钉版 98.77/91.69〔残差挂账 B-finish〕）
  kortex-flow/            # 流程域引擎内核（2026-11-10 落码：T0 内核 + 命令面 15 命令 + 七件套骨架；单测 171 用例，Kover（JaCoCo 引擎）INSTRUCTION/BRANCH 双 100% 门禁随 check；2026-11-12 增 ProcessCompilerPort 编译端口 + API 载体，FormBindingIr.formVersion 转 nullable〔编译期不可知，发布解析回填〕）
  kortex-flow-compiler/   # BPMN 2.0 XML → IR 编译器（2026-11-12 落码：自写 DOM 解析器〔DOCTYPE 禁收 + secure processing，待裁定②落定自写档〕+ V1/V4/V5 编译器本地校验 + 确定性 ir_hash〔SHA-256 规范 JSON〕；实现 ProcessCompilerPort，仅发布路径装配、内核零 parser 依赖；Kover 双 100% 门禁同 kortex-flow 口径；包基 dev.yidafu.kortex.flow.compiler）
  kortex-script/          # 表达式栈平台模块（2026-11-12 A3 批落码：P3.1 QuickJS 沙箱 + E17 宿主函数库缝；kover 双 100%）
  kortex-sla/             # SLA 域模块壳（注册待 C4 批 S0–S2 落码）
  kortex-workforce/       # 人员组织域（2026-11-13 C2 批 W0–W2 落码：workforce.yaml 36 path/46 op + V10 五表
                          #   + 组织树〔层级矩阵/move/停用阻断〕/班组树/人员〔状态机/主属规则/画像〕；kover 双百；
                          #   W3 角色代理/W4 五端口随 C3）
  kortex-audit/           # 审计域（2026-11-13 C2 批 A1+A2 落码：audit.yaml 三读契约 + V8 双表〔复合主键预留
                          #   + REVOKE 双账号〕+ AuditRecorderImpl MANDATORY 同事务三表写 + 掩码内建三规则；
                          #   kover 六指标双百；A3 查询端点实现一期顺延）
  kortex-intake/          # 接入集成域（2026-11-13 C2 批 I1+I2 落码：intake.yaml 凭证管理面/开放面契约 + V9
                          #   + 凭证六操作 + AK 验签链〔三态同码/常数时间比对〕+ CryptoBox + IdempotencyPortImpl
                          #   三结果型；43 用例 kover 98.38/91.04 钉版；I3–I5 一期顺延）
  kortex-message/         # 消息通知域（2026-11-13 C2 批 N1 落码：出箱 MANDATORY + insertIgnore + SKIP LOCKED
                          #   认领 + FAILED 退避 + afterCommit wakeUp + V11 匹配列；29 用例 kover 六指标全百；
                          #   N2–N5 一期顺延；message.api 契约 = KEvent/OutboxPublisher/MessageEvents）
openapi/
  design.yaml             # 表单设计域契约（原仓切片 37 path：/forms*、/form-widgets*、/dict-types*、/wo-types + extension.yaml 聚合面——2026-11-07 切片 Phase 0）
  dispatch.yaml           # 分派域契约（原仓切片 22 path = D1 15 + geo 族 7 + resolve 新增——随切片 B 落码）
  runtime.yaml            # 运行态契约（K2 原生手铸 /form-data 族 10 path，R11 面——表单域 §4.11.8 注记）
  audit.yaml              # 审计域契约（A1 三读端点：op-logs 清单/详情 + trace 链路——2026-11-13 C2）
  intake.yaml             # 接入集成域契约（凭证管理面六操作 + 开放面三端点契约先行〔I3 实现延后〕——2026-11-13 C2）
  workforce.yaml          # 人员组织域契约（W0 携带面 36 path/46 op；延后 75 path = 排班值班 62 + 同步族 13——2026-11-13 C2）
  common.yaml             # 平台共享组件：分页/幂等参数 + ErrorEnvelope/FieldIssue + 标准错误响应
apps/web/                 # 前端入口：home 占位页 + AppShell；React Compiler 已启用（oxc-transform-react）
packages/
  api-client/             # 契约客户端（openapi-fetch + 信封解包中间件 + ApiError；gen/ 入库走 diff 门禁）
  form-designer / ui      # 空壳包（依赖面备齐；ui 带 tokens.css token 基线）
  form-runtime            # 表单渲染器（2026-11-13 C5 批 P4 全量落码提交 cece37a：registry/engine/24 widget/
                          #   条件求值/提交管线/字典四查法/子表；136 用例 + oracle 锚；headless 零视觉依赖）
  i18n / test-utils       # zh-CN 基线 + initLocale；setup + stubFetch 请求桩
tools/
  contract-gen/scripts/   # gen.sh（FE 类型）/ check-breaking.sh（oasdiff 门禁）/ extract-form-slice.{sh,rb}（表单契约一键重提）
  verify-web-build.mjs    # 产物冒烟门禁（pnpm smoke:web）
website/                  # 设计文档站（Docusaurus 3.10.2，npm 独立链不进 pnpm workspace；内容直连 ../docs 不搬移）
```

契约已切片（2026-11-07 切片 Phase 0，随切片首提交入库并重钉 contract-baseline）：`extract-form-slice.rb` 已扩多源选择器（design = `/forms*`、`/form-widgets*`、`/dict-types*`、`/wo-types` 顶级 CRUD + 原仓 extension.yaml 聚合面 `/dicts*`、`/form-meta`、`/wo-types/tree|children|form`〔R10 裁 /process 反查〕——表单域核心设计 §5.6/R8 口径；dispatch = D1 15 path + geo 族 7 + §7-4 新增 resolve）；runtime.yaml = K2 原生 R11 运行态面手铸（表单域 §4.11.8 注记）。双侧生成三域验证绿（openapi-typescript ×3 + openApiGenerate Design/Runtime/Dispatch），前端 gen/ 三份 d.ts 随提交入库。

设计文档站（2026-11-07 落地，Docusaurus 3.10.2 / Node 24 / npm 11；复刻手册含踩坑清单：~/.zcode/workspace/78d0367d-bd7a-494c-b40e-733410848873/DOCUSAURUS-SETUP.md）：站点根 = `website/`——仓库根 package.json 已被 kortex-ui pnpm workspace 占用，手册「站点根=仓库根」不适用；`website/` 不匹配 workspace patterns，npm 独立链与前端 gate 互不感知。内容**直连仓库 `docs/` 不搬移**（权威文档路径零改动，AGENTS.md 引用不动；docs 内仅新增 `design/README.md` 分类索引〔Docusaurus + GitHub 双用〕与 `_category_.json` 分类标签）。侧边栏 = **手写显式分类树**（`website/sidebars.js`，2026-11-07 用户裁定目录分组；因 docs 内 20+ 处 `.md` 路径文本互引〔rewrite-plan / AGENTS.md / 域文档互指〕且文档由并行会话批量产出，物理搬移会大面积破坏引用并撞并行会话——故**虚拟分组**：doc id 与路径零改动，「核心设计 / 测试用例」两级分类 + 侧边栏短 label，页面标题仍为 H1 全称；核心设计排序 = **架构读序**〔主链 → 主链支撑 → 主数据 → 横切，2026-11-07 用户裁定；sidebars.js 与 design/README 总览同序镜像〕；顶层排序 = **业务读序**〔2026-11-09 用户裁定：概要设计（升顶层居首）→ 工单业务流程 → 产品说明 → 设计文档 → 重写计划——系统是什么 → 业务做什么 → 用户用什么 → 怎么实现 → 怎么执行〕）。**新增文档须同步登记 sidebars.js**：`website/scripts/check-sidebar.mjs` 前置于 docs:dev / docs:build，漏登记 / 死条目即非零退出（纪律自动化；唯一例外 = `design/archive/` 裁定归档——2026-11-09 用户裁定退出侧边栏导航，页面仍在站内生成供 README 索引与域文档正文指针共 39 处 markdown 链接跳转，check-sidebar 同步排除该前缀不要求登记）。README 索引 doc id = `design/README`（3.10 保留 README stem，仅路由 slug 剥离为 /docs/design）；collapsed 分组子项不渲染进非活动页静态 HTML（浏览器端展开由路由数据加载，非缺陷）。`onBrokenLinks: 'throw'` + `markdown.format: 'detect'`（.md 纯 Markdown 不走 MDX，存量文档零改动）。**dev 与 build 互斥**（2026-11-07 实证：`docusaurus start` 与 `build` 共用 `website/.docusaurus`，dev 运行中跑 build 会清写 `@generated/*` 致 dev 崩〔Can't resolve '@generated/routes'〕且 webpack 持久缓存随之损坏〔ENOENT `client-development-*/1.pack`〕——dev 服须先停再 build；dev 异常退出后重启前先清 `website/node_modules/.cache/webpack` 与 `website/.docusaurus`）。**mermaid 已启用**（2026-11-07，手册 §4.2 按需装配兑现）：`@docusaurus/theme-mermaid` 入 `themes` + `markdown.mermaid: true`；设计文档图面换 mermaid（范围裁定 = **依赖/端口图、流程编排图转 mermaid；包结构文件树〔`├──` 带 # 注释〕保留文本形态**——转图反而丢注释密度且不可读；Kotlin 伪代码内箭头不是图不动）。`website/scripts/check-mermaid.mjs` 前置于 docs:dev / docs:build：jsdom 供 DOM 全局（Node ≥21 自带 navigator getter 须 defineProperty 覆盖）无头 `mermaid.parse` 全量 ```mermaid 围栏，语法错即非零退出。实证坑三条：① mermaid 为纯客户端渲染，SSG HTML 零痕迹属正常，curl grep 验不了渲染（验收须真开浏览器查 `svg[id^=mermaid]`）；② `.docusaurus` webpack 持久缓存对 `markdown.mermaid` 开关不敏感，启用/关闭后 build 产物仍是旧渲染路径——**config 改动后必须 `docusaurus clear` 再 build**；③ `docusaurus serve` 进程跨构建存活时持旧构建清单，新哈希 chunk 404 → 全站页崩（react-helmet 'add' 错为表象）——**跨构建须重启 serve**。图面定式：依赖图端口子图纵排用不可见边链（`~~~`，子图 `direction TB` 在成员节点有外部连边时会被忽略）；节点注释全量保真进 `<br/>` 标签或 ※ 附注节点。oxlint / oxfmt ignorePatterns 均排除 `website/**`（文档站自含格式口径，防双门禁互斥重演）；`.zcode/**` 入 oxfmt 排除（会话产物非仓内容）。**doc id 口径两坑（2026-11-09 实证，工单业务流程梳理批量曾因此 docs:build 整批红）**：① Docusaurus 默认剥文件名数字前缀（`01-xxx.md` → doc id `xxx`，前缀转 sidebar_position）——docs 插件已钉 `numberPrefixParser: false`（编号/工单类型码 `80100-` 是语义载荷，必须保留在 id 与 URL 里；改 config 后照例 clear）；② `_` 前缀文件/目录（`_src/`、`_模板与口径.md` 等）Docusaurus 硬忽略、永不可注册为 doc id——check-sidebar.mjs 同口径跳过该前缀，站内引用这些路径的 markdown 链接在 `onBrokenLinks: 'throw'` 下直接构建红（2026-11-09 梳理批量 42 处断链已就地降级为纯文本，链接目标在仓不在站的引用一律写纯文本不写 `[]()`）。**UI 设计稿静态挂载（2026-11-09）**：`docusaurus.config.js` 内联插件 `k2-design-ui-static`——dev `configureDevServer` 直读 `../docs/design/ui` 挂 `/design-ui`（含路径穿越防护）、build `postBuild` 拷入 `outDir/design-ui`（内容仍零搬移）；正文引用一律写 `pathname:///design-ui/〈域目录〉/〈稿名〉.html` 直链（免 onBrokenLinks 检查），remark 插件 `k2DesignUiLinkTarget` 构建期统一补 `target=_blank`——**Docusaurus SPA 会拦截同源非路由链接的现页导航（真点击无效果，2026-11-09 实证），`_blank` 硬导航是唯一可靠通路**；serve 侧 `.html` 自动 301 归一无后缀（浏览器自动跟随，最终 200 text/html），设计稿仍不进路由/侧边栏。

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

# 文档站（website/，npm 独立链；根脚本转发，serve 缺省绑 IPv6 localhost——curl 用 localhost 不用 127.0.0.1）
pnpm docs:dev         # 开发服（热更新，localhost:3000；前置 check-sidebar + check-mermaid 校验）
pnpm docs:build       # 全站构建（0 错误 0 警告为过；前置同上；config/依赖变更后先 docusaurus clear——.docusaurus 缓存已 gitignore）
pnpm docs:serve       # 预览构建产物（跨构建须重启进程，见当前状态节坑③）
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
- 文档站 `website/` 不进门禁（npm 独立链；oxlint/oxfmt 均排除 `website/**`）；其自身验收 = `pnpm docs:build` 0 错 0 警 + `pnpm docs:serve` curl 抽查首页/分类索引/深层章节全 200。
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
- **契约生成三域扩展（2026-11-07 切片 Phase 0 实证）**：oneOf+discriminator 家族（ConditionNode）经 `schemaMappings` 跳过生成器建模 + 手写密封族贯穿——kotlinx 栈 = sealed interface + `@JsonClassDiscriminator` + `@SerialName`，叶子 8 操作符按「一类一序列名」约束展开 8 个子类（原仓 Jackson @JsonTypeInfo/@JsonSubTypes 不迁移）；`typeMappings` 增 `number→Double`（无 format 的 number 生成器缺省出 BigDecimal，kotlinx 无内置 serializer），且 **Double 也要 importMappings 全限定 `kotlin.Double`**——typeMappings/importMappings 值一律被生成器补 import 语句，基础类型裸短名输出非法 import 即编译崩；handWrittenSchemas 值同走「短名 typeMappings + 全限定 importMappings」对。
- **Exposed 1.6.1 写链 DSL 实证**：`update({ 条件 }) {}` 首参 lambda 为条件（非 where{} 块）；eq/and/less 均为 `org.jetbrains.exposed.v1.core` 顶层函数（import 后短名用）；CAS 增量 = 读后写（`it[versionNo] = expected + 1`，非表达式内联）；AuditColumns 盖戳助手 `stampCreated`/`stampUpdated` 已收编（原仓 2026-11-01 收口件平移，UpdateBuilder 扩展）。
- **exposed-spring-boot4-starter bean 面（1.6.1 反编译实证）**：暴露 `SpringTransactionManager(DataSource, DatabaseConfig)`（Spring tx 桥）+ `DatabaseInitializer`，**无裸 Database bean**——`@Transactional(REQUIRES_NEW)` 方法内直接走 Exposed DSL 即运行在桥接事务上（幂等 begin/complete 独立短事务形态；事务管理器经注入 `PlatformTransactionManager` 使用）。
- **平台机制承载裁定（切片 A）**：`SpiRegistry`（spi/）、`AuditRecorder`（api/audit/）、`IdempotencyPort`+Service、`OutboxPublisher`+`KEvent`、平台三表 Table（`db/table/PlatformTables.kt`：kx_idempotency_record / kx_outbox_event / kx_form_data_change）落 kortex-common——common 不能反向依赖 kortex-api（接口落 api 则实现无处落的承载悖论），域落码时收编（接入集成域 §2-4 / 消息域 §3 / 表单域 §2.4-9 已回填偏离注记）；`ErrorCodes` 平台共享段扩 40901/40902/40903/40302/40490（错误码占用表平台公共段已核对一致）；`KortexException`（五位码前三位映射 HTTP 状态）+ `ActorContext`/`ActorContextFilter`（X-Actor-Id 头，auth 面落码前最小身份载体）同批落 common。

## 必须继承的架构规则（表单域相关）

1. **契约优先**：openapi/ 是接口唯一来源，后端不渲染页面；改接口先改 spec 再生成，破坏性变更走 diff 门禁。
2. **组件类型注册表（D20）**：widget 层权威源 `kx_form_widget` 表，三来源 BUILTIN/CUSTOM/PLUGIN；**dataType 封闭集不开放注册**；默认组件全表唯一不可停用；**运行时数据不进表单版本快照**。
3. **版本绑定（R1/R6 修订）**：发布快照锁定「表单版本 + 引用表结构版本集」；运行中实例固定使用发起时快照。
4. **表结构先行（R6）**：DDL 动态建表独立成步（内置表建模器——列类型 = 具体 PG 类型直选〔varchar(length)/bigint 等〕、索引可定义；人工审核通道；DDL 只增不删——白名单 = CREATE_TABLE/ADD_COLUMN/CREATE_INDEX/ALTER_COL_TYPE，不删列、不改名，类型只可无损放大〔varchar(64)→varchar(128) 型〕、不收窄不跨类型族，回滚 SQL 归档）；表单配置直接引用注册表并绑定字段↔列——强制全绑定（发布校验拦截未绑定项）、一表单族一表组（跨 form_key 禁共表）；设计落点见表单域核心设计 §4.10。
5. **后端分层**：core/domain/infra/web 四层按子域镜像（表单子域落位 `modeling/form/{core,domain,infra,web}`）；映射器收编各层根 `mapper/` 包；`*Tables.kt` 与行 POJO 收编 `domain/table/`、`*Repository*.kt` 收编 `domain/repository/`；域内不建 common/ 杂物包；单测树同步镜像。结构面展开权威（模块/包基/双范式判据/命名/准入）见 `docs/design/包结构规范.md`。
6. **Kotlin 禁止全限定类名**：先 import 再用短名；冲突用别名 import（生成 wire DTO 侧 `Mdl*`/`Wire*`，契约/core 侧 `Domain*`）。
7. **Exposed 纪律**：仅作运行时映射/查询 DSL，禁运行期建表；平台自有表变迁走 **Exposed Migrations**（2026-11-05 裁定，取代 Liquibase）：Kotlin `Table` 对象为 schema 唯一权威源，dev/CI 由 `MigrationUtils` 对 live PG（Testcontainers）diff 生成 SQL 脚本 → 人工审核入库 → 启动时自建薄 runner 按历史表（版本 + 校验和）顺序应用；Exposed Migrations 自身无执行器/历史表/回滚，回滚 SQL 随迁移人工归档；乐观锁 CAS 更新；平台自有表时间列一律 timestamptz（D42 教训：naive TIMESTAMP 实测差 8h）。
8. **前端**：表单状态机 = TanStack Form（不引 Redux/Zustand）；样式只用 StyleX 原子样式（token 唯一出处 = `docs/design/UI风格与布局规范.md` §1 + `packages/ui/src/tokens.css`，2026-11-09 起；原仓 `docs/design/ui/assets/kortex.css` 降为取材参考）；路由代码式集中（单点路由表）；服务端状态走 TanStack Query。
9. **表达式单栈 QuickJS（D2，2026-11-07 流程域 FL2 修订：原「双栈」中的 JUEL 乃 Flowable 原生 UEL 倒逼，自建引擎后收敛单栈）**：业务规则表达式（表单校验/计算/默认值）与流程网关条件同栈，在服务端 QuickJS 沙箱求值，不下放前端执行；一套超时/配额/异常隔离机制。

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
