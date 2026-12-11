// 目录：contract/ = 后端契约端口，canvas/ = 画布面板本体，property/ = 属性轨（cards/ 按族分卡）。
// 导出面白名单：画布面板 + 外置属性面板 + 后端契约端口。
// 属性卡（基本 / 扩展 / 服务任务 / 流程配置 / 连线条件）是面板内部实现，不进公共面。
export {
  flowErrorCode,
  type FlowCanvasApi,
  type FlowCanvasIssue,
  type FlowDraftSaveInput,
  type FlowDraftSaveResult,
  type FlowPublishInput,
  type FlowPublishResult,
  type FlowValidateInput,
  type FlowValidateResult,
} from "./contract/api";
export { default } from "./canvas/flow-canvas";
export {
  FlowCanvas,
  FlowNodeProperties,
  type FlowCanvasProps,
  type FlowCanvasSession,
} from "./canvas/flow-canvas";
export { FlowPropertiesPanel, type SelectedShape } from "./property/property-panel";
