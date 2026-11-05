# openapi/ — 契约唯一来源（spec-first，架构规则 1）

| 文件          | 内容                                                                              |
| ------------- | --------------------------------------------------------------------------------- |
| `design.yaml` | 设计域 API（表单子系统切片：`/forms*`、`/form-widgets*`）                         |
| `common.yaml` | 共享契约组件（分页参数、幂等键、错误信封 ErrorEnvelope/FieldIssue、标准错误响应） |

## 消费方式

- **后端（Kotlin）**：`./gradlew :kortex-api:openApiGenerate`（openapi-generator kotlin-spring，
  `additionalModelTypeAnnotations=kotlinx.serialization.Serializable` 补 @Serializable——生成器 7.25
  不支持 serializationLibrary=kotlinx_serialization 静默回退，落地实证见 AGENTS.md 技术栈）。
  生成物不入库，每构建再生成；`compileKotlin` 依赖生成任务。
- **前端（TypeScript）**：`pnpm contract:gen`（openapi-typescript，经 redocly bundle 内联 common.yaml
  外部引用）。生成物入库 `packages/api-client/src/gen/`，`pnpm contract:check` 为 diff 门禁。
- **破坏性变更门禁**：`pnpm contract:breaking`（oasdiff vs tag `contract-baseline`，--fail-on ERR）。
  有意收紧时随变更推进基线：`git tag -f contract-baseline <commit>`。

## 来源与演进

本切片由原仓 Kortex `openapi/design.yaml` 表单路径机械提取（$ref 闭包完整，见仓库首提交说明）。
改接口先改本目录 spec 再生成；字段语义注释随表单子系统落码逐步回填。
