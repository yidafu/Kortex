# E2E（P6.1 主链路 → 一期全链 E2E）

Playwright E2E——落位 spec 两档：

| spec                               | 定位                                                                                        | 状态                                                       |
| ---------------------------------- | ------------------------------------------------------------------------------------------- | ---------------------------------------------------------- |
| `designer-main-path.spec.ts`       | **P6.1 设计器主链路**（2026-11-05 裁定）：设计器搭表单 → 发布 → 渲染器回填提交              | 绿（2026-11-14 达成，`1 passed (6.9s)`——回归基线保绿纪律） |
| `flow-approval-full-chain.spec.ts` | **切片 D 全链 E2E = 一期验收门禁**（2026-11-09 分期裁定「Playwright 升格全链 E2E 含审批」） | 骨架就绪待合流（BE-FLOW / 契约面并行落码中）               |

主链路权威出处：`docs/rewrite-plan.md` P6.1 行 + `docs/design/表单域核心设计.md` §4.10.2 +
`docs/design/测试用例-表单域.md` §7（用例基线）。全链扩链锚 = WB3 提交断点 + WB5 详情回显
断点（工单工作台读面 §8.4）+ 流程域 §9.2 扩链（搭流程 → 绑定 → 发布 → 流转 → 驳回 → 完成）。

## 全链 E2E（flow-approval-full-chain.spec.ts，切片 D）

### 步骤清单（test.describe.serial 九段）

| #   | 段                                                         | 断言要点                                                                                                                                         |
| --- | ---------------------------------------------------------- | ------------------------------------------------------------------------------------------------------------------------------------------------ |
| ①   | 设计器搭审批表单                                           | 双内容块（申请信息 / 审批意见）+ 三字段 + storage 三列绑定 + 保存三写 + 表结构就绪标                                                             |
| ②   | 发布携 approvalKey + slaKey（**API 直调**）                | `published=true` + 表单状态 PUBLISHED                                                                                                            |
| ③   | WB3 发起建单（UI 两步向导）                                | 状态 **PENDING_APPROVAL**（= approvalKey 发布绑定生效的真闸门）+ 业务号含类型前缀                                                                |
| ④   | 审批通过 `POST /flow/tasks/{taskId}/complete vote=APPROVE` | 派单落位 PENDING_ACCEPT（自动派单直达，或落池 PENDING_DISPATCH → 手动 DISPATCH 指派补位）+ handlerActor 非空                                     |
| ⑤   | 接单 `POST /form-data/{bk}/actions ACCEPT`                 | PENDING_ACCEPT → PROCESSING（迁移表 #7 首响时点写）                                                                                              |
| ⑥   | 办结 `CLOSE/RESOLVED`                                      | CLOSED + closeReason=RESOLVED + completed_at 非空 + 迁移时间线含 APPROVE/ACCEPT/CLOSE 且 seq 升序                                                |
| ⑦   | 取消支：审批驳回 `complete vote=REJECT`                    | **CANCELLED + closeReason=APPROVAL_REJECTED**（WorkOrderStateMachine 迁移表 #4 权威——非 CLOSED，见裁量注记）                                     |
| ⑧   | 超期支：过期 deadlineAt 建单                               | tier-1 列表 `deadlineFilter=OVERDUE` 命中（主表直判）+ tier-2 详情 `deadline.sla.escalated=true`（TTR 越限标记位——结论词为终态口径，见裁量注记） |
| ⑨   | 流程轨迹 `GET /flow/instances/{bk}/timeline`               | 主链单 + 驳回支单轨迹非空（活动/任务明细在案）                                                                                                   |

### 前置（相对主链路的增量）

1. **webServer bootRun 环境位**（playwright.config.ts 已配）：
   - `KORTEX_MIGRATION_DEVSEED=true`——开 dev 种子门控（`kortex.migration.dev-seed`）：V13 人员
     组织种子（demo-alice 审批 / demo-bob 处置主体）+ BE-FLOW 审批种子模板（V17 dev_seed 段）；
   - `KORTEX_SLA_SCAN_DEADLINECRON='0/10 * * * * ?'`——超期扫描 cron 60s → 10s（tier-2 断言免长等；
     无 SLA 单据扫描空转，主链路不受扰）。
2. **审批种子模板 defKey / 审批人身份**：`e2e/helpers/flow-api.ts` 顶部常量
   （`SEED_APPROVAL_DEF_KEY` / `SEED_APPROVER` / `SEED_HANDLER`，可环境变量覆写）——已按
   BE-FLOW 种子落地形态定案（defKey `std-approval`，审批表单 `seed-approval-sheet`，publishConfig
   `{"approvalKey":"std-approval"}`；审批人 demo-alice / 处置人 demo-bob）。
3. **就绪闸门（待合流语义）**：`beforeAll` 先探测 `GET /flow/tasks/todo`（SYSTEM 身份，信封
   code=0 = 已就绪）；未就绪整组 skip——门禁不红，BE-FLOW 合流后自动真跑。

### 裁量注记（联跑迭代对齐点）

- **发布走 API 直调**：UI 发布弹框一期无审批配置卡（approvalKey 无 UI 入口）——`POST
/forms/{formKey}/publish` body 携 `{approvalKey, slaKey}`；**契约对齐点** = 合流后
  design.yaml PublishConfigView 形态（契约面代理增补 approvalKey），偏离即改
  helpers/flow-api.ts 单点。步骤③ PENDING_APPROVAL 断言是绑定生效的真闸门（预合流后端
  忽略 body 亦能发布成功，③ 必红——预期待合流形态）。
- **审批驳回断言目标 = CANCELLED + APPROVAL_REJECTED**：任务书表述「CLOSED」与
  `WorkOrderStateMachine` 迁移表 #4（`REJECT → CANCELLED, terminalReason=APPROVAL_REJECTED`）
  不符——**以状态机为断言权威**；如需 CLOSED 语义属产品裁定变更，改状态机不改 spec。
- **派单 = 自动派单优先 + 落池手动 DISPATCH 补位**：E2E 类型未配分派规则资产，自动派单
  可能落兜底池（§4.11.6 结果应用 3）——spec 对两态均容忍，落池时以
  `targetHandlerActor=demo-bob` 手动指派（迁移表 #6），保证 ⑤⑥ 可续。
- **超期断言双层（十三跑定案口径）**：tier-1（列表命中）无扫描依赖建单即可断言；
  tier-2 断言对象 = 详情 `deadline.sla.escalated=true`——TTR-ABSOLUTE 越限判定 = deadline_at < now，
  扫描器 ② 段 `mark_overdue` 与 ③A 段 `escalated_at` 同轮落位（实测 4s，库值取证十二跑遗留行）。
  **结论词 `sla.conclusion` 不得作为在途断言对象**：设计口径 = 终态判定词（onClosed
  writeConclusionAuto CASE 落标——SLA域 §2.5.7-⑫），在途恒 NULL；详情段 SLA 摘要字段 =
  conclusion/escalated 两键（工单工作台读面 §2-4:182），deadlineMark 四态 = 列表投影专属字段。
- **审批意见字段以 string 输入框承载**：设计器 AddFieldDialog 只选 dataType（无 widget 面），
  string 缺省映射输入框；textarea 档 = 渲染包 widget 映射缺省面事项，非本 spec 断言面。
- **窗口键错开**：本 spec 子码 `${w}0200` / prefix `F${w}` / 表 `k2_e2e_flow_${w}`，与主链路
  （`0100` / `E${w}` / `k2_e2e_main_${w}`）同窗共存零冲突（R10 单值绑定互斥避让）。

### 流程 API 助手（e2e/helpers/flow-api.ts）

信封解包（code≠0 抛 `ApiEnvelopeError` 带 issues）+ X-Actor-Id 逐调用身份切换 + 幂等键头 +
流程域/工单命令面/SLA 策略面封装 + `probeFlowReadiness` 就绪探测 + 状态/待办/落标三轮询器。
**文件头注释 = 契约对齐点清单**（todo/complete/timeline/publish body 形态），联跑迭代优先改该单点。

## 前置（本地跑门禁口径；CI 候选语义）

1. **Playwright 浏览器二进制**（运行时一次性动作，不进 prepare 脚本——避免拖慢每次 install）：

   ```bash
   npx playwright install chromium
   # 官方源超时/过慢时：PLAYWRIGHT_DOWNLOAD_HOST=https://npmmirror.com/mirrors/playwright/ npx playwright install chromium
   ```

2. **本地 PostgreSQL**（127.0.0.1:5432，与 `application.yaml` 缺省一致；
   `KORTEX_DATASOURCE_URL/USERNAME/PASSWORD` 环境变量可覆写）：

   ```bash
   psql -h 127.0.0.1 -U postgres -c \
     "CREATE DATABASE kortex2 ENCODING 'UTF8' TEMPLATE template0 LC_COLLATE 'C' LC_CTYPE 'C';"
   ```

   **必须显式 UTF8**：迁移脚本含中文正文（em-dash 等），本机 PG 集群缺省编码可能是
   EUC_CN——裸 `CREATE DATABASE kortex2` 继承集群编码，迁移应用即报
   `character ... has no equivalent in encoding "EUC_CN"`（2026-11-14 实证）。

3. **不需要 podman/Docker**：bootRun 直连本地 PG；Testcontainers 仅后端 IT 需要，E2E 不触。

## 运行

```bash
pnpm e2e        # playwright test：webServer 双进程自动拉起
                #   1) pnpm --filter @kortex/web build + vite preview --port 4173
                #   2) ./gradlew bootRun（8080，迁移 V1.. 随启动应用 + devSeed 种子；就绪判定 = /api/health）
pnpm e2e -- designer-main-path            # 回归基线单跑
pnpm e2e -- flow-approval-full-chain.spec # 全链单跑（BE-FLOW 合流后）
```

- `reuseExistingServer: !CI`：本地已有 4173/8080 在服则直接复用（并行会话 WIP 期
  主仓 `./gradlew bootRun` 可能编不过——可从 HEAD 干净 worktree 起 bootRun，前端主仓是干净的）。
  **注意**：复用在服 bootRun 时，webServer env（devSeed / 扫描 cron）不会施加——全链跑需
  自行带 env 起服或清掉在服进程。
- 失败留证：`e2e/out/` 下 trace（retain-on-failure）+ 截图（only-on-failure）。

## 测试内前置资产（API 供给，非 UI）

| 资产             | 端点链                                                            | 原因                                                                                                                                  |
| ---------------- | ----------------------------------------------------------------- | ------------------------------------------------------------------------------------------------------------------------------------- |
| 工单类型二级节点 | `POST /wo-types` ×2（根 + 子节点带 prefix）                       | Check03；类型管理页未落（随 C1 UI 批）                                                                                                |
| ACTIVE 数据表    | `POST /tables` → `/schema-plans/generate` → `approve` → `execute` | Check12 强制全绑定；走真审核通道（真 DDL）                                                                                            |
| 表单↔类型绑定    | `PUT /forms/{formKey}/binding`                                    | **无 UI 入口**（清单页 dialog 只有 formKey/名称；建模工作台绑定总览只读）——可测性缺口，登记待 UI 批                                   |
| SLA 策略         | `POST /sla-policies`（ABSOLUTE TTR）                              | 全链超期支资产（sla.yaml S0）；键冲突 40993 容忍复用                                                                                  |
| 操作人身份       | 页面请求统一携 `X-Actor-Id: SYSTEM`（流程操作切种子人）           | 前端 api-client 不带身份头；设计域写端点 `ActorContext.require()` 40101（auth 面落码前最小载体）——可测性缺口，登记待 auth/actor UI 批 |

## 已知限制

- **主链路终断点 = preview 提交试算 toast 回显（不落库）**：FD6 预览口径；真建单由全链 spec
  WB3 向导链承载（切片 D 起）。
- **数据残留**：每次运行新增表单 ×2（主链路 + 全链，无物理删除）+ 类型号 ×2 + 表 ×2
  （ACTIVE 不可删）+ 块/绑定/工单行。窗口键（`windowKey` = 分钟级滚动 10..99 两数字段）
  保证 90 个窗口内无冲突；同窗重跑或跨窗残留冲突时：`DROP DATABASE kortex2` 重建（见前置）
  后重启后端即可。
- **同窗并发第二跑会红**（表单键/前缀占用）——`workers: 1` 单跑纪律，CI 串行即可。
- **全链 spec 依赖 dev 种子人名**（demo-alice/demo-bob）：V13 种子重命名需同步
  helpers/flow-api.ts 常量（或 E2E_SEED_APPROVER / E2E_SEED_HANDLER 环境变量覆写）。
- gradle 冷启动首次编译较慢；webServer 超时 600s 兜底。

## 已修复红板（2026-11-14，P6.1 首跑战果 → 同日收口绿）

首跑在 HEAD 915a5fd 即红——三处后端缺陷全部为**信封 converter / 契约实现面**问题，
既有门禁（后端 IT 直调 core 服务、前端 vitest stubFetch、smoke 静态产物）天然覆盖不到，
P6.1 真 HTTP 链路首次曝光。同日全部修复并固化守卫：

| #   | 缺陷（首跑实证）                                                                                                                                      | 修复（C9 批落码）                                                                                                                                                                              | 守卫                                                                                                |
| --- | ----------------------------------------------------------------------------------------------------------------------------------------------------- | ---------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- | --------------------------------------------------------------------------------------------------- |
| A   | `ResponseEntity<Unit>` 响应写失败 → 50001（PUT fields/layout/bindings/binding/discard 全数；事务已提交数据在库，UI 表现「保存被拒」）                 | converter `canWrite` 对 kotlin.Unit 短路放行（无 @Serializable 注解致父类谓词恒拒）+ `writeInternal` Unit 臂落 data:null 信封                                                                  | kortex-app `EnvelopeWireIT` 用例①                                                                   |
| B   | 裸 `List<T>` 响应写失败 → 50001（`serializer(data::class.createType())` 丢泛型实参；fields/bindings/versions GET、wo-types tree、compat-matrix 全数） | converter `writeInternal` 改**消费框架按声明类型解析的 serializer 形参**（泛型实参保全）；ApiEnvelope 透传支路改防御性 JsonElement walker（异常处理器泛型 envelope 二次 50001 一并消除）       | `EnvelopeWireIT` 用例② + 42201 FieldIssue 信封透传实证                                              |
| C   | `GET /form-meta` 契约有控制器缺 → 40401（AddFieldDialog「添加」恒禁用，无法添加任何字段）                                                             | kortex-design `FormMetaAggregateController` 落码（三段聚合）；**dataType 族词表大小写漂移一并修正**（生成枚举 kotlinx 发射条目名 vs 词表小写——spec 三处 DataType $ref 改裸字符串，零破坏放宽） | `EnvelopeWireIT` 用例②（form-meta 三段断言）+ 设计器页 wire 大小写消费面（registry/form-meta 窄化） |

另修：use-form-designer 保存 onSuccess 漏失效 `["form"]` 查询（schemaReady 就绪标不刷新——
E2E 步骤⑤「表结构未就绪」实证）；spec 前置工单类型改存在性探测真幂等（窗口键 90 分钟周期
重跑同键撞 42236）。

**P6.1 验收门禁 = 主链路 spec 绿（2026-11-14 达成）**；**全链 spec 绿 = 一期验收门禁达成**
（切片 D 合流后收口，红板记录续表于此）。

## 全链 E2E 联跑红板（2026-11-14，切片 D 十三跑收口绿）

全链 spec 从 9 skipped（BE-FLOW 未合流）起跑，十三轮联跑迭代至 10 passed。暴露缺陷全数
同日修复——E2E 缺陷发现价值再次实证（真建单写链路 A4 后首次全量行使，五处潜伏缺陷中四处
为「既有门禁覆盖不到的列宽/装配面」问题）：

| #   | 缺陷（联跑实证）                                                                                  | 修复（D 批）                                                                          |
| --- | ------------------------------------------------------------------------------------------------- | ------------------------------------------------------------------------------------- |
| 1   | flow 控制器 CGLIB 代理失败（kortex-flow 缺 kotlin-spring 插件，final 类无法代理）→ 起服崩         | build.gradle.kts + `alias(libs.plugins.kotlin.spring)` + kotlin-reflect               |
| 2   | ApplicationRunner 字母序先于迁移：FlowApprovalSeed 先于 V17 查表 → 起服崩                         | MigrationRunner `@Order(0)`（迁移恒先于种子/调度 runner）                             |
| 3   | flow 端点 50001：读面裸调 Exposed DSL 无事务上下文                                                | FlowTaskController/FlowDefinitionController 读路径 `tx.inTransaction` 包裹            |
| 4   | 建单 eventId 67>64 溢出（`"$eventId-wo"`——A4 期 outbox stub 潜伏，D 全链首真跑即爆）              | DocumentSubmitService eventId 改独立 sha256（CREATE-WO 语义入摘要）                   |
| 5   | 命令摘要 98>64 溢出（`command.toString()` 直存 request_hash varchar(64)——T0 Fake 无列宽校验潜伏） | CommandDispatcher.digestOf 改 sha256 hex 恰 64                                        |
| 6   | 42201 成员表未声明 business_key：E2E 表资产缺链接列（建模声明列口径——设计语义，seed 示例有列）    | spec 表资产补 business_key 列 + 窗口键 +1 错开（旧表 DDL 只增不删不可修）             |
| 7   | 40422 类型绑定守卫：窗口键 90 分钟周期重跑撞旧表单                                                | 主链路 spec **表单反查收养模式**（GET /wo-types/{code}/form 探测 → 已绑定即收养跳建） |
| 8   | 42264 WO_DEADLINE_PAST：超期支过去式 deadline 建单被拒                                            | 改 +5s 未来时限建单后自然过期（6s 等待）                                              |
| 9   | ⑧ 段轮询对象错位：conclusion 在途恒 NULL（终态词——十二跑 120s 空转）                              | 断言对象切 `sla.escalated`（见裁量注记；库值取证 overdue_at/escalated_at 同轮落位）   |

**全链 spec 绿 = 2026-11-14 达成（10 passed，13 跑）——一期验收门禁组件齐**。同日 kortex-flow
kover 收口两波负路径 IT（FlowGateArmsIT + FlowResidualArmsIT 17 用例）+ 残差钉版 99/97
（build 脚本六族注记）。
