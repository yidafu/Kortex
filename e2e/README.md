# E2E（P6.1 主链路 → 一期全链 E2E 扩链锚）

Playwright E2E——当前落位 spec = **P6.1 设计器主链路 1 条**（2026-11-05 裁定）：
**设计器搭表单 → 发布 → 渲染器回填提交**。权威出处：`docs/rewrite-plan.md` P6.1 行 +
`docs/design/表单域核心设计.md` §4.10.2 + `docs/design/测试用例-表单域.md` §7（用例基线）；
运行态延伸段（WB3 建单向导）不并入本条（最小集纪律，工作台读面核心设计 §5-2）。

**一期验收口径（2026-11-09 分期裁定）**：Playwright 主链路升格**全链 E2E 含审批** =
一期验收门禁，落地随切片 D——扩链锚 = WB3 提交断点 + WB5 详情回显断点（工单工作台
读面 §8.4）+ 流程域 §9.2 扩链（搭流程 → 绑定 → 发布 → 流转 → 驳回 → 完成）。本 spec
为全链 E2E 的设计器段基座，切片 D 按锚扩链不另起 spec（2026-11-14 评审批同步口径）。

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
                #   2) ./gradlew bootRun（8080，迁移 V1..V15 随启动应用；就绪判定 = /api/health）
```

- `reuseExistingServer: !CI`：本地已有 4173/8080 在服则直接复用（并行会话 WIP 期
  主仓 `./gradlew bootRun` 可能编不过——可从 HEAD 干净 worktree 起 bootRun，前端主仓是干净的）。
- 失败留证：`e2e/out/` 下 trace（retain-on-failure）+ 截图（only-on-failure）。

## 测试内前置资产（API 供给，非 UI）

| 资产             | 端点链                                                            | 原因                                                                                                                                  |
| ---------------- | ----------------------------------------------------------------- | ------------------------------------------------------------------------------------------------------------------------------------- |
| 工单类型二级节点 | `POST /wo-types` ×2（根 + 子节点带 prefix）                       | Check03；类型管理页未落（随 C1 UI 批）                                                                                                |
| ACTIVE 数据表    | `POST /tables` → `/schema-plans/generate` → `approve` → `execute` | Check12 强制全绑定；走真审核通道（真 DDL）                                                                                            |
| 表单↔类型绑定    | `PUT /forms/{formKey}/binding`                                    | **无 UI 入口**（清单页 dialog 只有 formKey/名称；建模工作台绑定总览只读）——可测性缺口，登记待 UI 批                                   |
| 操作人身份       | 页面请求统一携 `X-Actor-Id: SYSTEM`                               | 前端 api-client 不带身份头；设计域写端点 `ActorContext.require()` 40101（auth 面落码前最小载体）——可测性缺口，登记待 auth/actor UI 批 |

## 已知限制

- **终断点 = preview 提交试算 toast 回显（不落库）**：FD6 预览口径；真建单走 WB3 向导链
  （运行态延伸段），属 P6.4 候选、不并入本条。
- **数据残留**：每次运行新增 1 表单 + 1 类型号（无物理删除）+ 1 表（ACTIVE 不可删）+ 块/绑定行。
  窗口键（`windowKey` = 分钟级滚动 10..99 两数字段）保证 90 个窗口内无冲突；同窗重跑或
  跨窗残留冲突时：`DROP DATABASE kortex2` 重建（见前置）后重启后端即可。
- **同窗并发第二跑会红**（表单键/前缀占用）——`workers: 1` 单跑纪律，CI 串行即可。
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

**P6.1 验收门禁 = 本 spec 绿（2026-11-14 达成，`1 passed (6.9s)`）**。
