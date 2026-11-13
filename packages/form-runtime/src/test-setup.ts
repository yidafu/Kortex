// 组件测试公共装桩沉淀 @kortex/test-utils（AGENTS.md 测试栈裁定：不引 MSW，自研轻桩）。
// jest-dom 匹配器挂载经相对路径直采 setup 文件（@kortex/test-utils ./setup 子路径的
// typesVersions 类型声明缺位——相对路径绕开包导出解析，行为等价）。
// vitest 未开 globals：testing-library 自动 cleanup 依赖全局 afterEach，此处显式挂载。
import "../../test-utils/src/setup";
import { afterEach } from "vitest";
import { cleanup } from "@testing-library/react";

afterEach(cleanup);
