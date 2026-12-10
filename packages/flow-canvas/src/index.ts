// 导出面白名单：画布面板 + 外置属性面板 + 后端契约端口。
// 属性卡（bindings/assignee/operations/flow/gateway）是面板内部实现，不进公共面。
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
} from "./api";
export { default } from "./flow-canvas";
export {
  FlowCanvas,
  FlowNodeProperties,
  type FlowCanvasProps,
  type FlowCanvasSession,
} from "./flow-canvas";
export { FlowPropertiesPanel, type SelectedShape } from "./flow-canvas-properties";
