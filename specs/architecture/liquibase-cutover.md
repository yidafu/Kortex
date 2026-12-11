# Liquibase 切换裁定与旧库接管（2026-12-11）

> 代码落点：`kortex-app/src/main/resources/migrations/`（12 个审核过的 `V*.sql` + `db.changelog-master.yaml` +
> `db.changelog-legacy-baseline.yaml`）、`kortex-app/src/main/kotlin/dev/yidafu/kortex/assembly/migration/`
> （切换期钩子）、装配根 `application.yaml` 的 `spring.liquibase.*`。
> 机器守卫：`LiquibaseChangelogGuardTest`（登记完整性与形状）、`LiquibaseMigrationIT` / `LiquibaseCutoverBootIT` /
> `DevSeedBootIT`（真库行为）。本文只写**为什么**与**怎么操作**——行为本身以测试与代码为准。

## 1. 裁定

**平台自有表的 DDL 执行器 = Liquibase，全仓唯一。** 依赖 = `spring-boot-starter-liquibase`（版本随 boot BOM，
实测解析为 liquibase-core 5.0.4），配置面 = `spring.liquibase.*`。执行器 / 历史表 / 校验和 / 锁表 / contexts
**全交它**，本仓不再自带任何迁移执行器。

同批退役：`kortex-common` 的 `MigrationRunner`（及其 3 个测试）、`exposed-migration-core` /
`exposed-migration-jdbc` 两个依赖与 `libs.versions.toml` 里的别名、`kortex.migration.*` 配置键
（唯一的运维开关 `KORTEX_MIGRATION_ENABLED` 保留，现指向 `spring.liquibase.enabled`）。

**DDL 的权威源没有变**：Kotlin `Table` 声明 + 人工审核入库的 `migrations/V*.sql` 原文。changelog 只做
**逐条登记**（`sqlFile`），里面**一个字的 DDL 都不写**。

为什么是这套组合，四条账：

- **不是 Exposed Migrations**：它只把 `Table` 差异 diff 成 SQL，**没有执行器、没有历史表、没有锁、没有回滚**。
  上一批为了把它接上运行期，本仓自己写了一遍 `MigrationRunner`（版本号数值排序、sha256 校验、单文件单事务、
  已应用脚本被改即 fail-fast）。那份代码加上它欠的锁与并发语义，就是这次要消掉的东西——执行器不该是本项目自研的。
- **不是 Flyway**：能力同档，但 boot BOM 供的是 Liquibase（版本受 boot 管理，不额外钉版），且业务基线仓
  grid-service 用 Liquibase——公司运维对它的历史表与 `DATABASECHANGELOG` 语义有既有心智。
- **不把 DDL 写进 changelog（YAML/XML/`<sql>`）**：那会把同一条 DDL 存在两处（`V*.sql` 与 changelog），
  正是原仓 compiled changelog 与实体两套定义的病根。审核面 = SQL 原文，能直接 `psql` 复演，这才是可审的迁移。
- **不自建第二套 runner**：见上；本批新增的钩子是**唯一**的例外，且它不执行任何 DDL、不管顺序、不算校验和
  （见 §3 与 §5 的退役条件）。

## 2. 怎么加一个新迁移

1. 写 `kortex-app/src/main/resources/migrations/V11__xxx.sql`。号段：Kortex 核心 `V1–V199`、
   UWOC 业务段 `V200–V899`（上游已用 `V200/V201/V202/V206`；本检出未引入该段）、dev 种子段 `V900+`。
2. 在 `db.changelog-master.yaml` **末尾**追加一段，形状照抄现有段：

   ```yaml
   - changeSet:
       id: V11
       author: kortex
       changes:
         - sqlFile:
             path: V11__xxx.sql
             relativeToChangelogFile: true
             splitStatements: false
             encoding: UTF-8
   ```

3. 只有 dev 种子段才加 `context: dev-seed`。
4. `./gradlew build`：漏登记、登记了不存在的文件、声明序不是数值升序、`splitStatements` / `encoding` /
   `relativeToChangelogFile` 形状漂移，一律由 `LiquibaseChangelogGuardTest` 红。**一加文件 + 一登记，两件事同批。**

红线与口径：

- **禁止改写已应用的脚本**（改一个字节 → 历史表里的 MD5 校验和不再匹配 → 启动期校验失败；这条是 Liquibase
  的既有语义，本批未刻意复现该失败路径）。回滚 SQL 随迁移人工归档，不自动执行。
- **注释也算改写**。`V900` / `V901` 头部注释仍写着旧门控键 `kortex.migration.dev-seed`——该键已随自建 runner
  一起退役，现行开关是 `SPRING_LIQUIBASE_CONTEXTS=dev-seed`，但**注释刻意留着不改**：改注释同样会让新建库
  （历史表里有校验和的那些）在启动期失败。读到那两行注释时以本文为准。
  反过来，切换批改过 `V901` 的 jsonb `?` → `jsonb_exists`（执行器把它判成参数占位符，见上）之所以安全，
  正因为存量旧库的归一行 `md5sum` 留空 = 不比校验和——本机 `kortex2` 真起服已验（§4）。
- `splitStatements: false` 是硬要求：Liquibase 缺省按 `;` 拆句，会把 `DO $$ … $$ END;` 块从中间截断。
- 脚本里**不要用 jsonb 的 `?` 算子**：执行器走 prepared statement，`?` 被判成参数占位符（真库报错
  「未设定参数值 1」/ `syntax error at or near "$1"`）。判键写 `jsonb_exists(col, 'k')`（V901 已按此改）。
- 幂等靠 Liquibase 的记账，不靠脚本自己写 `IF NOT EXISTS`；但**种子段**（V900/V901）例外——它可能被反复
  重放（切 contexts），因此按显式 id + 存在性判断写。

## 3. 已迁移过的库怎么接管（零手工、零重复 DDL）

链路（首启一次，全自动）：

1. 钩子 `LiquibaseLegacyHistoryConfiguration` 检出旧 runner 的历史表 `kx_migration_history`；
2. 有 → 在**另一条 JDBC 连接**上跑 `migrations/db.changelog-legacy-baseline.yaml`：把旧历史表里真应用过的
   12 个版本登记进 `kx_database_changelog`（`exectype='EXECUTED'`、`md5sum` 留空 = 不比校验和、
   `deployment_id='baseline'` 便于事后分辨「归一行」与「真跑行」；V900/V901 打 `contexts='dev-seed'`）；
3. 正式 `update()` 读到的是已含基线行的历史快照 ⇒ `Run: 0`，一台 DDL 都不重放；
4. 没有旧表的库（新库）钩子整体跳过，Liquibase 从 V1 正常建。
5. 第二次起服：基线 changeSet 自己也在历史表里 ⇒ 整条链空跑（`Database is up to date`）。旧历史表刻意不删
   （审计轨迹 + 钩子的探测位）。

V900/V901 为什么要特意打 `contexts='dev-seed'`：正式链里这两段带同一个 context，缺省 profile（哨兵
`platform`）会把它们滤掉；基线若不给它们标 contexts，它们就成了「无 context 的已应用行」，一旦有人开
`dev-seed` 重放种子段即显式主键冲突。`kx_person == 3` 就是这条的回归哨兵（`LiquibaseCutoverBootIT`）。

### 真库实测钉住的事实（都写进了代码注释）

- **Liquibase 在开跑时把历史表一次性读入内存**，同一趟内写入的行对本趟不可见。⇒ 把基线当正式链的
  首个 changeSet 会失败：实测它写完 12 行后 Liquibase 仍从 V1 重放。基线必须趟外先跑完。
- **钩子点位** = `Customizer<Liquibase>` bean：`SpringLiquibase.createLiquibase()` 末尾回调，之后才
  `performUpdate()` ⇒ 这是「历史快照被读进内存之前」唯一的框架位点（字节码核对 bci 142–153）。
- **`Liquibase.close()` 会连带关掉它拿到的那条 JDBC 连接**——复用同一条连接做后续清场即
  「This connection has been closed」。
- **`contexts` 留空 = 不过滤**（不是「只跑无 context 的段」）⇒ 缺省 profile 必须是**非空哨兵** `platform`，
  否则 dev 种子进生产。开种子 = `SPRING_LIQUIBASE_CONTEXTS=dev-seed`，**不得置空**。
- **Testcontainers 的 `getJdbcUrl()` 是 `jdbc:tc:` 驱动代理 URL**，裸 `DriverManager` 拿它连 = 另起一个容器；
  真身 URL = `jdbc:postgresql://host:${getMappedPort(5432)}/db`。
- 5.0.4 的历史表列名：`context`（4.x）已改名 **`contexts`**；`exectype` / `deployment_id` 是
  `VARCHAR(10)`（所以哨兵词要短），`md5sum` `VARCHAR(35)`。

### 被否掉的接管方案（为什么是「一趟前基线 + 独立 changelog」）

| 方案                                                                | 为什么不用                                                                                                                                    |
| ------------------------------------------------------------------- | --------------------------------------------------------------------------------------------------------------------------------------------- |
| `changelogSync`（或 `changelogSyncSQL` 人工执行）                   | 要运维在每台存量库上手工跑一次；且它把链上**全部** changeSet 无条件标为已执行——新库误用即「空库 + 满历史」的静默坏状态，比重复 DDL 更难发现。 |
| 正式链每段挂 `preConditions` + `sqlCheck` / `changeSetExecuted`     | 切换期噪声永久留在正式链里（12 段各背一条探测），判据散在 12 处不可整体审；且仍绕不开「本趟写入不可见」这一条。                               |
| 自定义 `HistoryService` 实现                                        | 接管的是 Liquibase 内部记账抽象，框架升级面最大；且「哪一行是被标的、哪一行是真跑的」不再可读（丢失 `deployment_id` 这种可查证据）。          |
| 在 `ApplicationPreparedEvent` / 高优先级 `ApplicationRunner` 里抢跑 | 时序不成立：Boot 的 `liquibase` bean 在 `refresh()` 期就 `afterPropertiesSet()`，任何 runner / 事件监听都在它之后。                           |

## 4. 怎么验一台库接过得对不对

```sql
select count(*) from kx_database_changelog;                                  -- 缺省 profile 10；开过 dev-seed 12
select count(*) from kx_database_changelog where deployment_id = 'baseline'; -- 走过旧库接管的库才有 12
select count(*) from kx_database_changelog where exectype <> 'EXECUTED';     -- 必须 0
select count(*) from kx_database_changelog where id like 'baseline-%';       -- 恒 1（基线自身的记账行）
```

起服日志两条正向证据：`检出旧 runner 历史表 kx_migration_history…`，随后
`Running Changeset: migrations/db.changelog-legacy-baseline.yaml::baseline-legacy-kx-migration-history::kortex`
⇒ `Database is up to date, no changesets to execute` / `Run: 0`。

**上游真库取证（2026-12-11，`./gradlew :kortex-app:bootRun` 打本机 `kortex2`）**：那台库正是切换前的真实形态——
`kx_migration_history` 16 行 + 全部表已在 + `kx_database_changelog` 空表。起服日志两截（上游链 16 段；本检出链
12 段，同样的日志形状只是计数换成 12 / 10）：

```
Running Changeset: migrations/db.changelog-legacy-baseline.yaml::baseline-legacy-kx-migration-history::kortex
Run: 1 / Previously run: 0            ← 基线那一趟（独立连接）
Database is up to date, no changesets to execute
Run: 0 / Previously run: 16 / Context mismatch: 2   ← 正式链：一条 DDL 都没重放（本检出对应 12 / 2）
```

历史表终态 = 17 行（16 归一 + 1 基线 changeSet 行；本检出 13 = 12 + 1）、`contexts='dev-seed'` 2 行、非 `EXECUTED` 0 行；起服 4.5s。
**第二趟**（再次 `bootRun`）历史表行数不变、`max(orderexecuted)` 不变、`/api/health` 200 ⇒ 「之后每次起服
都是空跑」不是推论，是真库观察。钩子那条 INFO 日志每次起服都会打（它确实每次都把基线 changelog 交给
Liquibase，由 Liquibase 判「无待应用」）——留着是刻意的：它同时是「这台库来自旧 runner」的运维提示。

**号段事实**：本地 `kortex2`、E2E 库、公司测试库都是旧 runner 迁过 12 段的库 ⇒ 走上文链路。
若某台库的历史表里是**旧链（V1–V33）遗留行**（`V13__*` 这种），基线刻意不认（12 个 token 是硬编码清单）——
这类库按 AGENTS 口径 **drop 重建**，不做二次归一。基线是一次性产物：**新增脚本不往它的 `VALUES` 清单里加**，
新脚本本来就不在清单里，照常应用。

## 5. 这份钩子怎么退役

前提 = 所有存量库都已走过一次新链（判据：`select count(*) from kx_database_changelog where
deployment_id = 'baseline'` 在每台库上都已经是历史事实，且没人再依赖 `kx_migration_history` 的读）。
动作 = 删 `LiquibaseLegacyHistoryConfiguration` + `db.changelog-legacy-baseline.yaml` +
`LiquibaseCutoverBootIT`，并去掉 `LiquibaseChangelogGuardTest` 里那条「基线只活在独立 changelog 且与正式链
同源」的断言（守卫会红着提醒，不会静默放过）。`kx_migration_history` 是数据不是代码，留着或单独一次 DROP
都行，不与退役绑定。

## 6. 切换批暴露的两条装配面坑（与本仓通用，不只迁移）

- **boot 4 的自动配置类换了包名**：`spring.autoconfigure.exclude` 里写 boot 3 的
  `org.springframework.boot.autoconfigure.jdbc.DataSourceAutoConfiguration` 等于没写（真身已挪到
  `org.springframework.boot.jdbc.autoconfigure.*`，Liquibase 在 `org.springframework.boot.liquibase.autoconfigure.*`）。
  缺省态门禁探针因此一直悄悄连着 `application.yaml` 的缺省数据源；切换批之前没有执行器所以无副作用，
  Liquibase 一进装配面就让它在真库上跑整条链（`relation "kx_table_registry" already exists`）。
  教训 = **探针类上下文必须显式排除数据源与迁移**，排除串要用 boot 4 的真身包名。
- **钩子对「没有 Liquibase 的上下文」要延迟取用**：装配根的探针可以排除 Liquibase 自动配置，此时
  `LiquibaseProperties` bean 不存在；构造器直连注入 = 上下文加载失败。本钩子自带
  `@EnableConfigurationProperties(LiquibaseProperties::class)`（与 Boot 注册的是同一个 bean，重复登记幂等），
  数据源经 `ObjectProvider` 到真要跑基线时才解析。
