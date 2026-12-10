// 组件测试公共装配（packages/form-designer 同款口径）：jest-dom 匹配器经 test-utils 挂载；
// vitest 未开 globals：testing-library 自动 cleanup 依赖全局 afterEach，此处显式挂载。
import "../../test-utils/src/setup";
import { afterEach } from "vitest";
import { cleanup } from "@testing-library/react";

afterEach(cleanup);
