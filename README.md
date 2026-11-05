# Kortex2

对 [Kortex](../Kortex)（只读参考仓）表单系统的全栈重实现（绿地）。项目定位、技术栈裁定、
架构规则与落地实证见 [AGENTS.md](AGENTS.md)（权威文档，先读）。

当前状态：**空脚手架**（2026-11-05 裁定）——构建链与契约管线就绪、验证门禁全绿，域实现零代码。

## 结构

```
kortex-app/               # 后端装配入口（Boot 4.1 启动类 / application.yaml / 平台迁移脚本）
modules/                  # Gradle 多模块：kortex-bom / kortex-common / kortex-api / kortex-design
openapi/                  # spec-first 契约唯一来源（design.yaml 探针 + common.yaml 共享组件）
apps/web/                 # 前端入口（Vite 8 + React 19 + React Compiler + StyleX + TanStack）
packages/                 # api-client / form-designer / form-runtime / i18n / test-utils / ui
tools/                    # contract-gen 脚本（FE 类型生成 / oasdiff 门禁 / 表单契约重提）+ 产物冒烟
```

## 命令

```bash
# 前端
pnpm install && pnpm dev        # 开发服（/api → localhost:8080）
pnpm build && pnpm smoke:web    # 构建 + 产物冒烟门禁
pnpm typecheck && pnpm lint && pnpm test
pnpm contract:gen               # openapi → packages/api-client/src/gen（入库走 diff 门禁）
pnpm contract:breaking          # oasdiff vs tag contract-baseline

# 后端（先决：podman machine start + DOCKER_HOST/TESTCONTAINERS_RYUK_DISABLED，见 AGENTS.md 环境坑）
./gradlew build                 # 编译 + detekt + Testcontainers IT
./gradlew :kortex-api:openApiGenerateDesign   # 后端契约生成检查
./gradlew bootRun               # 需本地 PG（KORTEX_DATASOURCE_*，缺省 127.0.0.1:5432/kortex2）
```
