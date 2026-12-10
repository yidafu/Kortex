import type Modeler from "bpmn-js/lib/Modeler";
import { is } from "bpmn-js/lib/util/ModelUtil";
import type { KortexBusinessObject } from "./kortex-extensions";

/**
 * 连线条件表达式读写助手（标准 BPMN 面，非 kortex 扩展族）。
 *
 * 条件挂 `bpmn:SequenceFlow@conditionExpression`（`bpmn:FormalExpression` 正文）、默认流挂
 * `bpmn:ExclusiveGateway@default`——两者都是 BPMN 2.0 内建属性（bpmn-moddle 自带描述符，
 * 无需 kortex 扩展）。编译器（BpmnParser）只读这两处，白名单外的自定义族会被判 SUBSET_*，
 * 故条件编辑不走 extension-write。
 *
 * 写通道与扩展写入助手同源：一律 `modeling.updateProperties`（命令栈可撤销 + 元素标脏重绘），
 * 不直改 businessObject。`default` 是 UpdatePropertiesHandler 的 referencePropertyNames 成员，
 * 传图元即自动解包为 businessObject，并把新旧默认流一并标脏（默认流斜线标记自动重绘）。
 *
 * 撤销粒度：形态切换（设默认 + 清条件）是两次 updateProperties = 两步撤销，任一中间态都保持
 * XML 合法（默认流与条件互斥语义由后写者收尾）；单命令合并需注册自定义 handler，随后续批再议。
 */

/** `bpmn:FormalExpression` 最小面（body = 表达式正文；language 缺省 = uel，不写） */
export interface FlowExpression {
  $type: string;
  body?: string;
  language?: string;
}

/**
 * 连线 / 网关 businessObject 最小面（标准 BPMN 属性）。
 * 继承 KortexBusinessObject = 同一 moddle 实例两读面（条件族 + kortex 扩展族），
 * 属性面板拿一个 businessObject 即可同时喂两套助手，无需二次 cast。
 */
export interface FlowBusinessObject extends KortexBusinessObject {
  $type: string;
  id?: string;
  name?: string;
  conditionExpression?: FlowExpression;
  /** exclusiveGateway@default 指向的连线 businessObject */
  default?: FlowBusinessObject;
  /** moddle 容器回指（Process / SubProcess——声明序 = 引擎求值序的权威源） */
  $parent?: { flowElements?: FlowBusinessObject[] };
}

/** 图元最小面（connection / shape / 外部 label 共用；缺字段按 undefined 处理） */
export interface FlowElementLike {
  id: string;
  businessObject: FlowBusinessObject;
  /** 外部标签元素指回其目标图元（点选连线名选中的是 label） */
  labelTarget?: FlowElementLike;
  /** 连线源图元（导入期/未接线时可能缺失） */
  source?: FlowElementLike;
  outgoing?: FlowElementLike[];
}

/** 连线的分支形态：条件分支（求值）/ 默认分支（源排他网关的兜底出边） */
export type FlowBranchKind = "condition" | "default";

interface Modeling {
  updateProperties(element: unknown, properties: Record<string, unknown>): void;
}

interface ModdleFactory {
  create(typeName: string, attrs?: Record<string, unknown>): FlowExpression;
}

/**
 * 写通道入口的最小图元面：属性面板的选中面（SelectedShape）可直接传入。
 * label 元素传入时由调用方先过 resolveFlowTarget 归一。
 */
export interface FlowWritableElement {
  businessObject: FlowBusinessObject;
}

/** 条件正文（无表达式 = 空串，引擎按无条件出边处理） */
export function readFlowCondition(businessObject: FlowBusinessObject): string {
  return businessObject.conditionExpression?.body ?? "";
}

/** 连线名（外部标签正文同源；未命名 = 空串） */
export function readFlowName(businessObject: FlowBusinessObject): string {
  return businessObject.name ?? "";
}

/**
 * 属性写入的目标图元归一：点选连线名得到的是 diagram-js label（id = `<目标>_label`，
 * businessObject 与目标共享）。不改法则只标脏 label，连线本体不重绘、面板 key 也取错 id。
 */
export function resolveFlowTarget(element: FlowElementLike): FlowElementLike {
  return element.labelTarget ?? element;
}

/** 连线源图元（无源 = undefined，调用方据此不渲染写面） */
export function flowSource(element: FlowElementLike): FlowElementLike | undefined {
  return element.source;
}

/** 是否排他网关（唯一读 `@default` 的节点族；并行网关出线不求值） */
export function isExclusiveGateway(element: FlowElementLike): boolean {
  return is(element, "bpmn:ExclusiveGateway");
}

/** 排他网关默认流 id（未设 = null） */
export function readDefaultFlowId(gateway: FlowBusinessObject): string | null {
  if (!is(gateway, "bpmn:ExclusiveGateway")) return null;
  const id = gateway.default?.id;
  return typeof id === "string" && id !== "" ? id : null;
}

/** 该连线是否其源网关的默认流（非网关源 / 无默认流恒 false） */
export function isDefaultFlow(
  source: FlowBusinessObject | undefined,
  flow: FlowBusinessObject,
): boolean {
  const defaultId = source === undefined ? null : readDefaultFlowId(source);
  return defaultId !== null && defaultId === flow.id;
}

/** 出边连线（按图元 outgoing 数组；展示顺序请再过 declarationIndexOf 排序） */
export function outgoingFlows(element: FlowElementLike): FlowElementLike[] {
  return (element.outgoing ?? []).filter((flow) => is(flow, "bpmn:SequenceFlow"));
}

/**
 * 同容器（Process / SubProcess）内 sequenceFlow 的声明序 = 引擎求值序（IR 边序取 flowElements
 * 数组序，排他网关按此序取首个为真条件）。数组序与画布 outgoing 序不保证一致，故显式取声明序。
 * 未入容器 = -1。
 */
export function declarationIndexOf(flow: FlowElementLike): number {
  const elements = flow.businessObject.$parent?.flowElements;
  if (!Array.isArray(elements)) return -1;
  return elements.filter((child) => is(child, "bpmn:SequenceFlow")).indexOf(flow.businessObject);
}

/**
 * 写条件正文（经 modeling.updateProperties）。空体 = 整体摘除 conditionExpression——
 * 实测写空 body 会留下 `<bpmn:conditionExpression/>` 空元素（后端按无条件读，但 XML 脏）。
 * 不写 `language`：缺省即 uel，非 uel 值必被 V4_LANGUAGE 拦在发布档。
 */
export function writeFlowCondition(
  modeler: Modeler,
  element: FlowWritableElement,
  body: string,
): void {
  const modeling = modeler.get<Modeling>("modeling", true);
  const trimmed = body.trim();
  if (trimmed === "") {
    modeling.updateProperties(element, { conditionExpression: null });
    return;
  }
  const moddle = modeler.get<ModdleFactory>("moddle", true);
  modeling.updateProperties(element, {
    conditionExpression: moddle.create("bpmn:FormalExpression", { body: trimmed }),
  });
}

/** 写连线名（updateProperties 触发 LabelBehavior 级联建/更新外部标签——不直接调 updateLabel） */
export function writeFlowName(modeler: Modeler, element: FlowWritableElement, name: string): void {
  const modeling = modeler.get<Modeling>("modeling", true);
  modeling.updateProperties(element, { name });
}

/** 设/摘排他网关默认流（flow 传 null = 摘除；传图元由 handler 解包为 businessObject） */
export function setDefaultFlow(
  modeler: Modeler,
  gatewayElement: FlowWritableElement,
  flowElement: FlowWritableElement | null,
): void {
  const modeling = modeler.get<Modeling>("modeling", true);
  modeling.updateProperties(gatewayElement, { default: flowElement });
}

/**
 * 切连线分支形态（连线属性卡的单一入口，源网关自 element.source 取）：
 * - default：设网关默认流 + 摘条件（默认边不求值，留着是死配置）；
 * - condition：该线现为默认流则摘默认（条件正文由卡内另行提交）。
 * 源非排他网关时无默认流可设，只回写条件（调用方据此禁用 default 档）。
 */
export function applyFlowBranchKind(
  modeler: Modeler,
  element: FlowElementLike,
  kind: FlowBranchKind,
): void {
  const target = resolveFlowTarget(element);
  const source = target.source;
  if (kind === "default") {
    if (source === undefined || !isExclusiveGateway(source)) return;
    setDefaultFlow(modeler, source, target);
    // 仅当确有条件正文时才摘——无正文还写一次 = 平白多一步空撤销
    if (readFlowCondition(target.businessObject) !== "") {
      writeFlowCondition(modeler, target, "");
    }
    return;
  }
  if (
    source !== undefined &&
    isExclusiveGateway(source) &&
    isDefaultFlow(source.businessObject, target.businessObject)
  ) {
    setDefaultFlow(modeler, source, null);
  }
}
