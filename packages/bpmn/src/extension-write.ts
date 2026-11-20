import type Modeler from "bpmn-js/lib/Modeler";
import type { KortexBusinessObject, KortexExtensionElement } from "./kortex-extensions";

/**
 * kortex: 扩展元素写入助手（建模器通道）：经 modeling.updateProperties 落扩展属性——
 * 属性面板（表单绑定/办理人/会签/超时/消息/操作/分派/流程级）统一由此写，不直改 businessObject。
 */

interface Modeling {
  updateProperties(element: unknown, properties: Record<string, unknown>): void;
}

interface ModdleFactory {
  create(typeName: string, attrs?: Record<string, unknown>): KortexExtensionElement;
}

/** 可写入的图元（bpmn-js shape/connection，持 businessObject） */
export interface KortexWritableElement {
  businessObject: KortexBusinessObject;
}

function extensionValues(bo: KortexBusinessObject): KortexExtensionElement[] {
  return [...(bo.extensionElements?.values ?? [])] as KortexExtensionElement[];
}

/** 按扩展类型整体替换（upsert）：properties 传 moddle 属性平面（camelCase） */
export function writeKortexExtension(
  modeler: Modeler,
  element: unknown,
  type: string,
  properties: Record<string, unknown>,
): void {
  const modeling = modeler.get<Modeling>("modeling", true);
  const moddle = modeler.get<ModdleFactory>("moddle", true);
  const bo = (element as KortexWritableElement).businessObject;
  const values = extensionValues(bo);
  const next = moddle.create(type, properties);
  const index = values.findIndex((value) => value.$type === type);
  if (index >= 0) {
    values[index] = next;
  } else {
    values.push(next);
  }
  modeling.updateProperties(element, {
    extensionElements: moddle.create("bpmn:ExtensionElements", { values }),
  });
}

/** 按扩展类型移除：清空后连同空容器一并摘除 */
export function removeKortexExtension(modeler: Modeler, element: unknown, type: string): void {
  const modeling = modeler.get<Modeling>("modeling", true);
  const moddle = modeler.get<ModdleFactory>("moddle", true);
  const bo = (element as KortexWritableElement).businessObject;
  const values = extensionValues(bo).filter((value) => value.$type !== type);
  modeling.updateProperties(element, {
    extensionElements:
      values.length > 0 ? moddle.create("bpmn:ExtensionElements", { values }) : undefined,
  });
}
