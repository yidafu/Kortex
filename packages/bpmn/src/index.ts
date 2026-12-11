// bpmn-js/diagram-js 官方样式（palette/缩放控件/选择框的定位与形态全靠它——缺失即画布裸结构）
import "bpmn-js/dist/assets/diagram-js.css";
import "bpmn-js/dist/assets/bpmn-js.css";
// palette 图标字形（bpmn-font webfont）——缺它 palette 条目渲染为空方块（视觉上"空白竖条"）
import "bpmn-js/dist/assets/bpmn-font/css/bpmn-embedded.css";
// Kortex 画布主题（点阵背景/选中光晕/控件融色；元素色由 KortexRenderer 落）
import "./theme.css";
// bpmn-js 封装（mount 边界）：kortex: 扩展属性 moddle 描述符（与 kortex-flow-compiler
// 解析白名单同步演进）、建模器/查看器 React 封装与 XML 序列化；属性面板随流程设计器批次落地
export {
  KORTEX_NAMESPACE_URI,
  KORTEX_PREFIX,
  KortexModdleDescriptor,
  type ApprovalPolicy,
  type FormVersionPolicy,
  type RejectMode,
  type TransferredHandlerVisibility,
} from "./descriptor";
export {
  KORTEX_THEME_BASE_CONFIG,
  KortexThemeModule,
  KortexRenderer,
  type KortexRendererConfig,
  type SubtitleProvider,
} from "./kortex-renderer";
export { deriveTaskSubtitle } from "./subtitle";
export { KortexPaletteModule, KortexPaletteProvider } from "./palette";
export {
  BOUNDARY_TIMER_DEFAULT_DURATION,
  KortexContextPadModule,
  KortexContextPadProvider,
} from "./context-pad";
export { KortexI18nModule, KortexI18nProvider } from "./i18n";
export {
  createKortexModeler,
  exportXml,
  importXml,
  type CreateModelerOptions,
  type ImportResult,
  type Modeler,
} from "./modeler";
export { blankProcessXml } from "./blank-diagram";
/** std-approval 验收样本（V17 dev 种子对齐副本——画布往返/端点体断言共用，单一出处） */
export { STD_APPROVAL_XML } from "./fixtures/std-approval";
export {
  createKortexViewer,
  setViewerMarkers,
  viewerImportXml,
  zoomFitCanvas,
  type CreateViewerOptions,
  type NavigatedViewer,
} from "./viewer";
export {
  removeKortexExtension,
  writeKortexExtension,
  type KortexWritableElement,
} from "./extension-write";
export {
  readElementDocumentation,
  readElementId,
  readElementName,
  writeElementDocumentation,
  writeElementName,
  type BasicBusinessObject,
  type BasicDocumentation,
  type BasicElementLike,
} from "./basic-properties";
export {
  applyFlowBranchKind,
  declarationIndexOf,
  flowSource,
  isDefaultFlow,
  isExclusiveGateway,
  outgoingFlows,
  readDefaultFlowId,
  readFlowCondition,
  readFlowName,
  resolveFlowTarget,
  setDefaultFlow,
  writeFlowCondition,
  writeFlowName,
  type FlowBranchKind,
  type FlowBusinessObject,
  type FlowElementLike,
  type FlowExpression,
  type FlowWritableElement,
} from "./flow-conditions";
export {
  readKortexExtension,
  readKortexExtensions,
  type KortexBusinessObject,
  type KortexExtensionElement,
} from "./kortex-extensions";
export { BpmnModeler, type BpmnModelerProps } from "./bpmn-modeler";
export { BpmnViewer, type BpmnViewerProps, type ViewerHighlight } from "./bpmn-viewer";
